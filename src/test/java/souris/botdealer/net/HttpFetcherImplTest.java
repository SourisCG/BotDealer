/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.net;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HttpFetcherImplTest {

	@TempDir
	Path tempDir;

	private static HttpFetcherImpl fetcherWithMockClient(HttpClient client) throws Exception {
		HttpFetcherImpl fetcher = new HttpFetcherImpl();
		Field field = HttpFetcherImpl.class.getDeclaredField("client");
		field.setAccessible(true);
		field.set(fetcher, client);
		return fetcher;
	}

	@Test
	void refusesNonHttpsUrlsWithoutMakingAnyRequest() throws Exception {
		HttpClient client = mock(HttpClient.class);
		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		Path target = tempDir.resolve("out.bin");

		for (String unsafe : new String[] {
			"http://example.com/file",
			"ftp://example.com/file",
			"file:///etc/passwd",
			"HTTPS://example.com/file",
			""
		}) {
			IOException textEx = assertThrows(IOException.class, () -> fetcher.getText(unsafe));
			assertTrue(textEx.getMessage().contains("non-https"));

			IOException dlEx = assertThrows(IOException.class, () -> fetcher.download(unsafe, target));
			assertTrue(dlEx.getMessage().contains("non-https"));
		}

		verifyNoInteractions(client);
	}

	@Test
	@SuppressWarnings("unchecked")
	void getTextReturnsBodyFor2xxAndSetsExpectedRequestHeaders() throws Exception {
		HttpClient client = mock(HttpClient.class);
		HttpResponse<String> response = mock(HttpResponse.class);
		AtomicReference<HttpRequest> captured = new AtomicReference<>();

		when(response.statusCode()).thenReturn(200);
		when(response.body()).thenReturn("release-manifest");
		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			captured.set(inv.getArgument(0));
			return response;
		});

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		assertEquals("release-manifest", fetcher.getText("https://example.com/manifest.txt"));

		HttpRequest req = captured.get();
		assertEquals("GET", req.method());
		assertEquals(Duration.ofMinutes(5), req.timeout().orElseThrow());
		assertTrue(req.headers().firstValue("User-Agent").orElse("").startsWith("BotDealer"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void getTextThrowsIOExceptionForNon2xxStatuses() throws Exception {
		HttpClient client = mock(HttpClient.class);
		HttpResponse<String> response = mock(HttpResponse.class);
		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		for (int status : new int[] {302, 403, 404, 500}) {
			when(response.statusCode()).thenReturn(status);
			IOException ex = assertThrows(IOException.class, () -> fetcher.getText("https://example.com/res"));
			assertTrue(ex.getMessage().contains("HTTP " + status));
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void getTextRestoresInterruptFlagAndWrapsInterruptedException() throws Exception {
		HttpClient client = mock(HttpClient.class);
		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
			.thenThrow(new InterruptedException("stopped"));

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		try {
			IOException ex = assertThrows(IOException.class, () -> fetcher.getText("https://example.com/res"));
			assertTrue(ex.getMessage().contains("Interrupted"));
			assertTrue(Thread.currentThread().isInterrupted(), "interrupt status must be preserved");
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void downloadAtomicallyReplacesExistingTargetAndCleansPartFile() throws Exception {
		HttpClient client = mock(HttpClient.class);
		HttpResponse<Path> response = mock(HttpResponse.class);
		Path target = tempDir.resolve("nested").resolve("engine.bin");
		Files.createDirectories(target.getParent());
		Files.writeString(target, "old-version");

		Path expectedPart = target.resolveSibling("engine.bin.part");
		byte[] payload = "new-binary-content".getBytes(StandardCharsets.UTF_8);

		when(response.statusCode()).thenReturn(200);
		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			Files.write(expectedPart, payload);
			return response;
		});

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		long size = fetcher.download("https://example.com/engine.bin", target);

		assertEquals(payload.length, size);
		assertArrayEquals(payload, Files.readAllBytes(target));
		assertFalse(Files.exists(expectedPart), ".part staging file must not remain after move");
	}

	@Test
	@SuppressWarnings("unchecked")
	void downloadDeletesPartFileAndLeavesOriginalUntouchedOnHttpError() throws Exception {
		HttpClient client = mock(HttpClient.class);
		HttpResponse<Path> response = mock(HttpResponse.class);
		Path target = tempDir.resolve("engine.bin");
		Files.writeString(target, "working-binary");
		Path expectedPart = target.resolveSibling("engine.bin.part");

		when(response.statusCode()).thenReturn(404);
		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			Files.writeString(expectedPart, "error-page");
			return response;
		});

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		IOException ex = assertThrows(IOException.class,
			() -> fetcher.download("https://example.com/missing", target));

		assertTrue(ex.getMessage().contains("HTTP 404"));
		assertFalse(Files.exists(expectedPart), ".part file must be deleted on HTTP error");
		assertEquals("working-binary", Files.readString(target));
	}

	@Test
	@SuppressWarnings("unchecked")
	void downloadDeletesPartFileWhenSendThrowsIOExceptionMidTransfer() throws Exception {
		HttpClient client = mock(HttpClient.class);
		Path target = tempDir.resolve("partial.bin");
		Path expectedPart = target.resolveSibling("partial.bin.part");

		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			Files.writeString(expectedPart, "half-downloaded-bytes");
			throw new IOException("connection reset");
		});

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		assertThrows(IOException.class, () -> fetcher.download("https://example.com/file.bin", target));

		assertFalse(Files.exists(expectedPart), ".part file must be cleaned up when download fails mid-stream");
		assertFalse(Files.exists(target));
	}

	@Test
	@SuppressWarnings("unchecked")
	void downloadDeletesPartFileAndRestoresInterruptOnInterruptedException() throws Exception {
		HttpClient client = mock(HttpClient.class);
		Path target = tempDir.resolve("interrupted.bin");
		Path expectedPart = target.resolveSibling("interrupted.bin.part");

		when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
			Files.writeString(expectedPart, "partial");
			throw new InterruptedException("cancelled");
		});

		HttpFetcherImpl fetcher = fetcherWithMockClient(client);
		try {
			assertThrows(IOException.class, () -> fetcher.download("https://example.com/file.bin", target));
			assertTrue(Thread.currentThread().isInterrupted(), "interrupt status must be preserved");
			assertFalse(Files.exists(expectedPart), ".part file must be cleaned up when interrupted");
		} finally {
			Thread.interrupted();
		}
	}
}
