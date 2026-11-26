/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs an external command with an argument <b>list</b> — never a shell string — and
 * bounded output.
 *
 * <p>Used for yt-dlp and Deno. Security rules baked in here: no shell interpolation,
 * a hard timeout that destroys the process tree, a cap on how many output lines are kept,
 * and stderr captured separately so callers can log it without leaking user data into
 * the console.</p>
 *
 * <p>Both pipes are drained concurrently while the process runs. Reading them
 * sequentially would block until the child closed them, which defeats the timeout and
 * deadlocks as soon as the child fills the pipe that is not being read.</p>
 */
public final class ProcessRunner {

	private static final Logger log = LoggerFactory.getLogger(ProcessRunner.class);

	private static final int MAX_LINES = 500;
	private static final long DRAIN_JOIN_MILLIS = 5_000;

	private ProcessRunner() {
	}

	/** Outcome of a finished (or killed) process. */
	public record Result(int exitCode, List<String> stdout, String stderr, boolean timedOut) {

		public boolean ok() {
			return !timedOut && exitCode == 0;
		}

		/** First non-blank stdout line, which is what yt-dlp prints for --get-url. */
		public String firstLine() {
			return stdout.stream().filter(line -> !line.isBlank()).findFirst().orElse("");
		}
	}

	public static Result run(List<String> command, Duration timeout) {
		return run(command, timeout, Map.of());
	}

	public static Result run(List<String> command, Duration timeout, Map<String, String> extraEnvironment) {
		ProcessBuilder builder = new ProcessBuilder(command);
		builder.environment().putAll(extraEnvironment);
		builder.redirectErrorStream(false);

		Process process = null;
		InputStream stdoutStream = null;
		InputStream stderrStream = null;
		try {
			process = builder.start();
			try {
				process.getOutputStream().close();
			} catch (IOException ignored) {
				// The child does not need stdin; a closed pipe is the expected state.
			}

			List<String> stdout = Collections.synchronizedList(new ArrayList<>());
			List<String> stderr = Collections.synchronizedList(new ArrayList<>());
			stdoutStream = process.getInputStream();
			stderrStream = process.getErrorStream();
			Thread stdoutDrainer = drain(stdoutStream, stdout);
			Thread stderrDrainer = drain(stderrStream, stderr);

			long timeoutMillis = Math.max(0L, timeout.toMillis());
			boolean finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
			if (!finished) {
				destroyTree(process);
				process.waitFor(5, TimeUnit.SECONDS);
				closeQuietly(stdoutStream);
				closeQuietly(stderrStream);
				join(stdoutDrainer);
				join(stderrDrainer);
				log.warn("Command timed out after {}ms: {}", timeoutMillis, command.get(0));
				return new Result(-1, List.copyOf(stdout), String.join("\n", stderr), true);
			}

			join(stdoutDrainer);
			join(stderrDrainer);
			return new Result(process.exitValue(), List.copyOf(stdout), String.join("\n", stderr), false);
		} catch (IOException e) {
			destroyTree(process);
			return new Result(-1, List.of(), e.getClass().getSimpleName() + ": " + e.getMessage(), false);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			destroyTree(process);
			closeQuietly(stdoutStream);
			closeQuietly(stderrStream);
			return new Result(-1, List.of(), "interrupted", false);
		}
	}

	private static Thread drain(InputStream stream, List<String> lines) {
		return Thread.ofVirtual().name("process-output").start(() -> {
			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(stream, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if (lines.size() < MAX_LINES) {
						lines.add(line);
					}
				}
			} catch (IOException e) {
				log.debug("Could not read process output: {}", e.toString());
			}
		});
	}

	private static void destroyTree(Process process) {
		if (process == null) {
			return;
		}
		process.descendants().forEach(handle -> {
			try {
				handle.destroyForcibly();
			} catch (RuntimeException e) {
				log.debug("Could not destroy descendant {}: {}", handle.pid(), e.toString());
			}
		});
		process.destroyForcibly();
	}

	private static void join(Thread thread) {
		try {
			thread.join(DRAIN_JOIN_MILLIS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static void closeQuietly(InputStream stream) {
		if (stream == null) {
			return;
		}
		try {
			stream.close();
		} catch (IOException e) {
			log.debug("Could not close process stream: {}", e.toString());
		}
	}
}
