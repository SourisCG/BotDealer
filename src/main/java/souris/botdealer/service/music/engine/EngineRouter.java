/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.music.engine;

import java.util.Locale;
import java.util.Optional;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.settings.MusicEngine;

/**
 * Decides how a request is resolved, and implements the AUTO fallback.
 *
 * <pre>
 *   YOUTUBE_DIRECT : in-process only
 *   YTDLP          : yt-dlp only (stream URL, then a cached download)
 *   AUTO           : in-process first; on failure, yt-dlp; if the stream cannot be
 *                    played, download into the cache and play the file
 * </pre>
 *
 * <p>The fallback runs on the LavaPlayer loader thread that reported the failure, which
 * is a background thread; a blocking yt-dlp call there is acceptable and keeps the
 * orchestration in one place.</p>
 */
@Service
public class EngineRouter {

	private static final Logger log = LoggerFactory.getLogger(EngineRouter.class);

	private final AppSettingsService settings;
	private final StreamResolver ytDlp;
	private final EngineInstaller installer;
	private final ObjectProvider<DirectLoader> directLoader;

	private static final long STATUS_CACHE_MILLIS = 30_000;
	private volatile EngineStatus cachedStatus;
	private volatile long cachedStatusAt;

	public EngineRouter(AppSettingsService settings, StreamResolver ytDlp, EngineInstaller installer,
			ObjectProvider<DirectLoader> directLoader) {
		this.settings = settings;
		this.ytDlp = ytDlp;
		this.installer = installer;
		this.directLoader = directLoader;
	}

	/** The engine chosen in Settings. */
	public MusicEngine mode() {
		return MusicEngine.fromStored(settings.get(AppSettingKey.MUSIC_ENGINE));
	}

	/** Whether the in-process engine is registered (the playback layer provides it). */
	public boolean isDirectAvailable() {
		DirectLoader loader = directLoader.getIfAvailable();
		return loader != null && loader.isAvailable();
	}

	/** Current capabilities, for the Music screen. */
	public EngineStatus status() {
		MusicEngine currentMode = mode();
		EngineStatus cached = cachedStatus;
		if (cached != null && cached.mode() == currentMode
				&& System.currentTimeMillis() - cachedStatusAt < STATUS_CACHE_MILLIS) {
			return cached;
		}
		Optional<String> ytDlpVersion = ytDlp.version();
		boolean ytDlpAvailable = ytDlp.isAvailable();
		EngineStatus fresh = new EngineStatus(currentMode, isDirectAvailable(), ytDlpAvailable,
			installer.deno().isPresent(), ytDlpVersion.orElse(""),
			ytDlp.denoVersion().orElse(""), installer.enginesDir());
		cachedStatus = fresh;
		cachedStatusAt = System.currentTimeMillis();
		return fresh;
	}

	/**
	 * Loads a request, applying the configured engine and the AUTO fallback.
	 *
	 * @param query user input: a YouTube URL or a search phrase
	 */
	public void load(String query, AudioLoadResultHandler handler) {
		MusicEngine engine = mode();
		log.debug("Loading with engine {}: {}", engine, query);

		String directQuery;
		try {
			directQuery = validatedDirectQuery(query);
		} catch (RuntimeException e) {
			handler.loadFailed(friendly(e));
			return;
		}

		switch (engine) {
			case YOUTUBE_DIRECT -> requireDirect().load(directQuery, handler);
			case YTDLP -> loadViaYtDlp(query, handler, true);
			case AUTO -> loadWithFallback(directQuery, handler);
		}
	}

	/**
	 * The in-process source also accepts local files and arbitrary HTTP URLs, which is
	 * useful for internal stream/download resolution but must never be reachable from a
	 * user request. URLs and path-like inputs are therefore vetted as YouTube targets.
	 */
	private static String validatedDirectQuery(String query) {
		String trimmed = query == null ? "" : query.strip();
		String lower = trimmed.toLowerCase(Locale.ROOT);
		boolean pathLike = trimmed.startsWith("/") || trimmed.startsWith("\\")
			|| trimmed.startsWith("~") || lower.startsWith("file:")
			|| trimmed.matches("^[A-Za-z]:[\\\\/].*");
		if (YtDlpTargets.looksLikeUrl(trimmed) || pathLike) {
			return YtDlpTargets.normalize(trimmed);
		}
		return query;
	}

	private static FriendlyException friendly(Throwable cause) {
		String message = cause.getMessage() == null ? "Invalid music request" : cause.getMessage();
		return new FriendlyException(message, FriendlyException.Severity.COMMON, cause);
	}

	/** Resolves a stream URL through yt-dlp, for the Music screen's "test engine" action. */
	public Optional<String> testYtDlp(String query) {
		return ytDlp.resolveStreamUrl(YtDlpTargets.normalize(query));
	}

	// ------------------------------------------------------------------ strategies

	private void loadWithFallback(String query, AudioLoadResultHandler handler) {
		DirectLoader direct = directLoader.getIfAvailable();
		if (direct == null || !direct.isAvailable()) {
			loadViaYtDlp(query, handler, true);
			return;
		}
		direct.load(query, new AudioLoadResultHandler() {
			@Override
			public void trackLoaded(AudioTrack track) {
				handler.trackLoaded(track);
			}

			@Override
			public void playlistLoaded(AudioPlaylist playlist) {
				handler.playlistLoaded(playlist);
			}

			@Override
			public void noMatches() {
				log.info("Direct engine found nothing; falling back to yt-dlp");
				loadViaYtDlp(query, handler, true);
			}

			@Override
			public void loadFailed(com.sedmelluq.discord.lavaplayer.tools.FriendlyException exception) {
				log.info("Direct engine failed ({}); falling back to yt-dlp", exception.getMessage());
				loadViaYtDlp(query, handler, true);
			}
		});
	}

	/**
	 * yt-dlp path: try the direct stream URL first (no disk), then a cached download.
	 *
	 * @param allowDownload false when only a stream is acceptable
	 */
	private void loadViaYtDlp(String query, AudioLoadResultHandler handler, boolean allowDownload) {
		if (!ytDlp.isAvailable()) {
			handler.loadFailed(new com.sedmelluq.discord.lavaplayer.tools.FriendlyException(
				"The yt-dlp engine is not installed",
				com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON,
				new IllegalStateException("yt-dlp missing")));
			return;
		}
		DirectLoader direct = directLoader.getIfAvailable();
		if (direct == null || !direct.isAvailable()) {
			handler.loadFailed(new com.sedmelluq.discord.lavaplayer.tools.FriendlyException(
				"The in-process engine is not available",
				com.sedmelluq.discord.lavaplayer.tools.FriendlyException.Severity.COMMON,
				new IllegalStateException("direct loader missing")));
			return;
		}

		String target;
		try {
			target = YtDlpTargets.normalize(query);
		} catch (RuntimeException e) {
			// The fallback often runs on a LavaPlayer loader thread; never let a bad
			// query disappear as an uncaught exception there.
			handler.loadFailed(friendly(e));
			return;
		}
		Optional<String> streamUrl = ytDlp.resolveStreamUrl(target);

		if (streamUrl.isPresent()) {
			direct.load(streamUrl.get(), new AudioLoadResultHandler() {
				@Override
				public void trackLoaded(AudioTrack track) {
					handler.trackLoaded(track);
				}

				@Override
				public void playlistLoaded(AudioPlaylist playlist) {
					handler.playlistLoaded(playlist);
				}

				@Override
				public void noMatches() {
					downloadAndLoad(target, query, handler, allowDownload);
				}

				@Override
				public void loadFailed(com.sedmelluq.discord.lavaplayer.tools.FriendlyException exception) {
					log.info("Resolved stream could not be played ({}); trying a cached download",
						exception.getMessage());
					downloadAndLoad(target, query, handler, allowDownload);
				}
			});
			return;
		}
		downloadAndLoad(target, query, handler, allowDownload);
	}

	private void downloadAndLoad(String target, String originalQuery, AudioLoadResultHandler handler,
			boolean allowDownload) {
		if (!allowDownload) {
			handler.noMatches();
			return;
		}
		String baseName = YtDlpTargets.videoId(originalQuery).orElseGet(() -> "track-" + Integer.toHexString(
			originalQuery.hashCode()));
		Optional<java.nio.file.Path> file = ytDlp.download(target, baseName);
		if (file.isEmpty()) {
			handler.noMatches();
			return;
		}
		DirectLoader direct = directLoader.getIfAvailable();
		if (direct == null) {
			handler.noMatches();
			return;
		}
		direct.loadFile(file.get(), handler);
	}

	private DirectLoader requireDirect() {
		DirectLoader loader = directLoader.getIfAvailable();
		if (loader == null || !loader.isAvailable()) {
			throw new ResolutionException("music.error.directUnavailable");
		}
		return loader;
	}
}
