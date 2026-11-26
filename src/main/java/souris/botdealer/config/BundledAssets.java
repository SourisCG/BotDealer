/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Access to the assets shipped inside the jar or next to the packaged application.
 *
 * <p>Voices live on the classpath under {@code /bundled/voices} so even the standalone jar
 * works offline. External engines (yt-dlp, Deno) ship in {@code <app>/lib/app/engines}
 * inside native installers (read-only) and are seeded once into the writable data folder
 * so they can self-update.</p>
 */
@Component
public class BundledAssets {

	private static final Logger log = LoggerFactory.getLogger(BundledAssets.class);
	private static final Object SEED_LOCK = new Object();

	private final boolean seedingEnabled;

	@Autowired
	public BundledAssets() {
		this(true);
	}

	private BundledAssets(boolean seedingEnabled) {
		this.seedingEnabled = seedingEnabled;
	}

	/** Test helper: disables classpath and disk seeding so temp directories stay isolated. */
	public static BundledAssets disabled() {
		return new BundledAssets(false);
	}

	/** Root of the bundled on-disk content, or empty when running from sources. */
	public Optional<Path> root() {
		if (!seedingEnabled) {
			return Optional.empty();
		}
		String appPath = System.getProperty("jpackage.app-path");
		if (appPath != null && !appPath.isBlank()) {
			Path launcher = Path.of(appPath);
			Path appDir = launcher.getParent() == null ? null : launcher.getParent().getParent();
			if (appDir != null) {
				Path candidate = appDir.resolve("lib").resolve("app");
				if (Files.isDirectory(candidate)) {
					return Optional.of(candidate);
				}
			}
		}
		Path dev = Path.of("target", "app");
		return Files.isDirectory(dev) ? Optional.of(dev) : Optional.empty();
	}

	/** A named folder inside the bundled content, e.g. {@code engines} or {@code voices}. */
	public Optional<Path> directory(String name) {
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		return root().flatMap(base -> {
			Path normalizedBase = base.toAbsolutePath().normalize();
			Path candidate = normalizedBase.resolve(name).normalize();
			if (!candidate.startsWith(normalizedBase)) {
				log.warn("Refusing bundled path outside the app image: {}", name);
				return Optional.empty();
			}
			return Files.isDirectory(candidate) ? Optional.of(candidate) : Optional.empty();
		});
	}

	/**
	 * Copies bundled files from classpath {@code /bundled/<name>} and/or disk directory
	 * {@code <bundledRoot>/<name>} into {@code target}, skipping files that already exist.
	 *
	 * @return the relative paths that were copied
	 */
	public List<String> seed(String name, Path target) {
		if (!seedingEnabled || name == null || name.isBlank()) {
			return List.of();
		}
		List<String> copied = new ArrayList<>();
		synchronized (SEED_LOCK) {
			seedFromClasspath(name, target, copied);
			seedFromDirectory(name, target, copied);
		}
		if (!copied.isEmpty()) {
			log.info("Seeded {} bundled file(s) for '{}' into {}", copied.size(), name, target);
		}
		return copied;
	}

	private void seedFromClasspath(String name, Path target, List<String> copied) {
		String baseResource = "/bundled/" + name;
		try (InputStream manifest = BundledAssets.class.getResourceAsStream(baseResource + "/manifest.txt")) {
			if (manifest == null) {
				return;
			}
			Files.createDirectories(target);
			Path normalizedTarget = target.normalize();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(manifest, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					String entry = line.strip();
					if (entry.isEmpty() || entry.startsWith("#")) {
						continue;
					}
					Path destination = normalizedTarget.resolve(entry).normalize();
					if (!destination.startsWith(normalizedTarget) || Files.exists(destination)) {
						continue;
					}
					try (InputStream resource = BundledAssets.class.getResourceAsStream(baseResource + "/" + entry)) {
						if (resource == null) {
							log.warn("Missing bundled classpath resource {}/{}", baseResource, entry);
							continue;
						}
						Files.createDirectories(destination.getParent());
						Path staging = destination.resolveSibling("." + destination.getFileName() + ".part");
						Files.copy(resource, staging, StandardCopyOption.REPLACE_EXISTING);
						makeExecutableIfBinary(staging);
						Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING);
						copied.add(entry);
					}
				}
			}
		} catch (IOException e) {
			log.warn("Could not seed classpath bundle '{}': {}", name, e.toString());
		}
	}

	private void seedFromDirectory(String name, Path target, List<String> copied) {
		Optional<Path> source = directory(name);
		if (source.isEmpty()) {
			log.debug("No on-disk bundled '{}' folder found", name);
			return;
		}
		try {
			Files.createDirectories(target);
			Path normalizedTarget = target.toAbsolutePath().normalize();
			try (Stream<Path> files = Files.walk(source.get())) {
				for (Path file : files.filter(Files::isRegularFile).toList()) {
					String relative = source.get().relativize(file).toString();
					Path destination = normalizedTarget.resolve(relative).normalize();
					if (!destination.startsWith(normalizedTarget) || Files.exists(destination)) {
						continue;
					}
					Files.createDirectories(destination.getParent());
					Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING);
					makeExecutableIfBinary(destination);
					copied.add(relative);
				}
			}
		} catch (IOException e) {
			log.warn("Could not seed the bundled '{}' folder: {}", name, e.toString());
		}
	}

	/** Grants the executable bit for files that have no extension (binaries on POSIX). */
	private static void makeExecutableIfBinary(Path path) {
		String fileName = path.getFileName().toString();
		if (fileName.contains(".")) {
			return;
		}
		path.toFile().setExecutable(true, true);
	}

	public static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	}
}
