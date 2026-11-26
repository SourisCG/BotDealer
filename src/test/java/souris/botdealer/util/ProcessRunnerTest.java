/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.util;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessRunnerTest {

	@TempDir
	static Path sharedHelperDir;

	private static Path helperSource;
	private static Path helperClasses;
	private static boolean compiled;

	@BeforeAll
	static void prepareHelperProcess() throws Exception {
		helperSource = sharedHelperDir.resolve("Helper.java");
		helperClasses = Files.createDirectories(sharedHelperDir.resolve("classes"));
		String source = """
			import java.nio.charset.StandardCharsets;
			import java.nio.file.Files;
			import java.nio.file.Path;

			public class Helper {
				public static void main(String[] args) throws Exception {
					String mode = args[0];
					switch (mode) {
						case "echo" -> {
							System.out.println("");
							System.out.println("   ");
							System.out.println("first-non-blank");
							System.out.println(System.getenv("BOTDEALER_TEST_ENV"));
							System.err.println("err-1");
							System.err.println("err-2");
						}
						case "fail" -> {
							System.err.println("failing");
							System.exit(42);
						}
						case "flood" -> {
							int count = Integer.parseInt(args[1]);
							for (int i = 0; i < count; i++) {
								System.out.println("out-" + i);
								System.err.println("err-" + i);
							}
						}
						case "hang" -> {
							Thread.sleep(1500);
							System.out.println("finished-sleep");
						}
						case "stderr-heavy" -> {
							Thread watchdog = new Thread(() -> {
								try {
									Thread.sleep(2500);
									System.exit(2);
								} catch (InterruptedException ignored) {}
							});
							watchdog.setDaemon(true);
							watchdog.start();

							byte[] chunk = ("e".repeat(1023) + "\\n").getBytes(StandardCharsets.UTF_8);
							for (int i = 0; i < 256; i++) {
								System.err.write(chunk);
							}
							System.err.flush();
							System.out.println("ok-after-stderr");
						}
						case "spawn-child" -> {
							Path pidFile = Path.of(args[1]);
							String javaBin = args[2];
							String target = args[3];
							String useCp = args[4];
							ProcessBuilder pb = "true".equals(useCp)
								? new ProcessBuilder(javaBin, "-cp", target, "Helper", "sleep-only")
								: new ProcessBuilder(javaBin, target, "sleep-only");
							Process child = pb.start();
							Path tmp = pidFile.resolveSibling(pidFile.getFileName() + ".tmp");
							Files.writeString(tmp, Long.toString(child.pid()));
							Files.move(tmp, pidFile);
							Thread.sleep(2500);
						}
						case "sleep-only" -> Thread.sleep(2500);
						case "interrupt" -> {
							Files.writeString(Path.of(args[1]), "ready");
							Thread.sleep(2000);
						}
						default -> System.exit(99);
					}
				}
			}
			""";
		Files.writeString(helperSource, source);
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler != null) {
			int code = compiler.run(null, null, null, "-d", helperClasses.toString(), helperSource.toString());
			compiled = (code == 0);
		}
	}

	@Test
	void capturesStdoutStderrExtraEnvironmentAndFirstNonBlankLine() {
		ProcessRunner.Result result = ProcessRunner.run(
			helperCommand("echo"), Duration.ofSeconds(10), Map.of("BOTDEALER_TEST_ENV", "env-value"));

		assertTrue(result.ok());
		assertFalse(result.timedOut());
		assertEquals(0, result.exitCode());
		assertEquals("first-non-blank", result.firstLine());
		assertTrue(result.stdout().contains("env-value"));
		assertEquals("err-1\nerr-2", result.stderr());
	}

	@Test
	void capturesNonZeroExitCodeAndEmptyFirstLine() {
		ProcessRunner.Result result = ProcessRunner.run(helperCommand("fail"), Duration.ofSeconds(10));

		assertFalse(result.ok());
		assertFalse(result.timedOut());
		assertEquals(42, result.exitCode());
		assertEquals("", result.firstLine());
		assertTrue(result.stderr().contains("failing"));
	}

	@Test
	void capsCapturedOutputTo500LinesWithoutBlockingChild() {
		ProcessRunner.Result result = ProcessRunner.run(helperCommand("flood", "650"), Duration.ofSeconds(15));

		assertTrue(result.ok());
		assertEquals(500, result.stdout().size());
		assertEquals("out-0", result.stdout().getFirst());
		assertEquals("out-499", result.stdout().getLast());
		assertEquals(500, result.stderr().split("\n").length);
	}

	@Test
	void timesOutWhileChildIsStillRunningWithoutClosingStdout() {
		ProcessRunner.Result result = ProcessRunner.run(helperCommand("hang"), Duration.ofMillis(150));

		assertTrue(result.timedOut(), "hanging child that keeps stdout open must trigger timeout");
		assertFalse(result.ok());
		assertFalse(result.stdout().contains("finished-sleep"),
			"timed out child must be killed before completing its sleep");
	}

	@Test
	void drainsLargeStderrWithoutDeadlockingBeforeStdoutCloses() {
		ProcessRunner.Result result = ProcessRunner.run(helperCommand("stderr-heavy"), Duration.ofSeconds(5));

		assertTrue(result.ok(), "heavy stderr before stdout closes must not deadlock (exit=" + result.exitCode() + ")");
		assertEquals("ok-after-stderr", result.firstLine());
	}

	@Test
	void killsDescendantProcessesWhenParentTimesOut(@TempDir Path tempDir) throws Exception {
		Path pidFile = tempDir.resolve("grandchild.pid");
		String target = compiled ? helperClasses.toString() : helperSource.toString();

		ProcessRunner.Result result = ProcessRunner.run(
			helperCommand("spawn-child", pidFile.toString(), javaBinary(), target, Boolean.toString(compiled)),
			Duration.ofMillis(800));

		Long grandchildPid = Files.exists(pidFile)
			? Long.parseLong(Files.readString(pidFile).strip())
			: null;
		try {
			assertTrue(result.timedOut(), "parent process must time out");
			if (grandchildPid != null) {
				Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
				boolean alive = grandchild.isPresent() && grandchild.get().isAlive();
				assertFalse(alive, "descendant process " + grandchildPid + " must be terminated on timeout");
			}
		} finally {
			if (grandchildPid != null) {
				Optional<ProcessHandle> grandchild = ProcessHandle.of(grandchildPid);
				if (grandchild.isPresent()) {
					grandchild.get().destroyForcibly();
				}
			}
		}
	}

	@Test
	void handlesInterruptionByRestoringFlagAndDestroyingChild(@TempDir Path tempDir) throws Exception {
		Path marker = tempDir.resolve("started.marker");
		AtomicReference<Thread> workerThread = new AtomicReference<>();
		AtomicBoolean interruptedAfterRun = new AtomicBoolean(false);

		try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
			tempDir.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);

			CompletableFuture<ProcessRunner.Result> future = CompletableFuture.supplyAsync(() -> {
				workerThread.set(Thread.currentThread());
				try {
					ProcessRunner.Result r = ProcessRunner.run(
						helperCommand("interrupt", marker.toString()), Duration.ofSeconds(10));
					interruptedAfterRun.set(Thread.currentThread().isInterrupted());
					return r;
				} finally {
					Thread.interrupted();
				}
			});

			if (!Files.exists(marker)) {
				WatchKey key = watcher.poll(5, TimeUnit.SECONDS);
				if (key != null) {
					key.reset();
				}
			}
			Thread worker = workerThread.get();
			if (worker != null) {
				worker.interrupt();
			}

			ProcessRunner.Result result = future.get(5, TimeUnit.SECONDS);
			assertFalse(result.ok());
			assertEquals("interrupted", result.stderr());
			assertTrue(interruptedAfterRun.get(), "interrupt status must be preserved");
		}
	}

	private static List<String> helperCommand(String... args) {
		List<String> cmd = new ArrayList<>();
		cmd.add(javaBinary());
		if (compiled) {
			cmd.add("-cp");
			cmd.add(helperClasses.toString());
			cmd.add("Helper");
		} else {
			cmd.add(helperSource.toString());
		}
		cmd.addAll(List.of(args));
		return cmd;
	}

	private static String javaBinary() {
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
		return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
	}
}
