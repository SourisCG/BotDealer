/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.security;

import souris.botdealer.TestTokens;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Validates the token checker against a local stub of Discord's API, so tests never
 * touch the network and never need a real token.
 */
class TokenValidatorTest {

	private static final String TOKEN = TestTokens.FAKE;

	private static final String IDENTITY_JSON = """
		{"id":"119876519999999999","username":"botdealer","global_name":"BotDealer",
		 "avatar":"a_1234567890abcdef","bot":true}
		""";

	private HttpServer server;
	private final AtomicReference<String> receivedAuthorization = new AtomicReference<>();

	@AfterEach
	void stopServer() {
		if (server != null) {
			server.stop(0);
			server = null;
		}
	}

	private TokenValidator validatorReturning(int status, String body) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/users/@me", exchange -> {
			receivedAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
			byte[] payload = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, payload.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(payload);
			}
		});
		server.start();
		URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/users/@me");
		return new TokenValidator(new ObjectMapper(), endpoint);
	}

	@Test
	void acceptsAValidTokenAndReadsTheIdentity() throws Exception {
		TokenValidator validator = validatorReturning(200, IDENTITY_JSON);

		TokenValidation result = validator.validate(TOKEN);

		assertTrue(result.isValid());
		assertEquals(TokenValidation.Status.VALID, result.status());
		BotIdentity identity = result.identity();
		assertEquals("botdealer", identity.username());
		assertEquals("BotDealer", identity.displayName());
		assertTrue(identity.bot());
		assertTrue(identity.avatarUrl().startsWith("https://cdn.discordapp.com/avatars/"));
		assertTrue(identity.avatarUrl().endsWith(".gif?size=128"), "animated avatars must use .gif");
	}

	@Test
	void sendsTheTokenInTheAuthorizationHeaderOnly() throws Exception {
		TokenValidator validator = validatorReturning(200, IDENTITY_JSON);

		validator.validate(TOKEN);

		assertEquals("Bot " + TOKEN, receivedAuthorization.get());
	}

	@Test
	void reportsInvalidTokens() throws Exception {
		TokenValidation result = validatorReturning(401, "{\"message\":\"401: Unauthorized\"}").validate(TOKEN);

		assertFalse(result.isValid());
		assertEquals(TokenValidation.Status.INVALID, result.status());
		assertEquals("wizard.token.result.invalid", result.messageKey());
	}

	@Test
	void reportsRateLimiting() throws Exception {
		TokenValidation result = validatorReturning(429, "{}").validate(TOKEN);

		assertEquals(TokenValidation.Status.RATE_LIMITED, result.status());
	}

	@Test
	void reportsUnexpectedHttpStatusWithoutLeakingTheToken() throws Exception {
		TokenValidation result = validatorReturning(500, "boom").validate(TOKEN);

		assertEquals(TokenValidation.Status.HTTP_ERROR, result.status());
		assertEquals("500", result.detail());
		assertFalse(result.toString().contains(TOKEN), "the token must never appear in a result");
	}

	@Test
	void rejectsMalformedInputWithoutCallingDiscord() {
		TokenValidation result = new TokenValidator(new ObjectMapper(), URI.create("http://127.0.0.1:1/users/@me"))
			.validate("definitely-not-a-token");

		assertEquals(TokenValidation.Status.MALFORMED, result.status());
		assertEquals("wizard.token.result.malformed", result.messageKey());
	}

	@Test
	void reportsNetworkFailures() {
		TokenValidation result = new TokenValidator(new ObjectMapper(), URI.create("http://127.0.0.1:1/users/@me"))
			.validate(TOKEN);

		assertEquals(TokenValidation.Status.NETWORK_ERROR, result.status());
		assertEquals("wizard.token.result.network", result.messageKey());
	}

	@Test
	void reportsForbiddenAsInvalidAndStripsWhitespaceFromHeader() throws Exception {
		TokenValidator validator = validatorReturning(403, "{\"message\":\"403: Forbidden\"}");

		TokenValidation result = validator.validate("  \n" + TOKEN + "\t ");

		assertEquals(TokenValidation.Status.INVALID, result.status());
		assertEquals("Bot " + TOKEN, receivedAuthorization.get());
	}

	@Test
	void doesNotFollowRedirectsToPreventAuthorizationHeaderLeakage() throws Exception {
		AtomicBoolean redirectedHit = new AtomicBoolean(false);
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		int port = server.getAddress().getPort();
		server.createContext("/users/@me", exchange -> {
			exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/redirected");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/redirected", exchange -> {
			redirectedHit.set(true);
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		server.start();

		TokenValidator validator = new TokenValidator(new ObjectMapper(),
			URI.create("http://127.0.0.1:" + port + "/users/@me"));

		TokenValidation result = validator.validate(TOKEN);

		assertEquals(TokenValidation.Status.HTTP_ERROR, result.status());
		assertEquals("302", result.detail());
		assertFalse(redirectedHit.get(), "validator must never follow redirects with Bot Authorization header");
	}

	@Test
	void handlesBlankIdAndMalformedJsonAsHttpError200() throws Exception {
		TokenValidation missingId = validatorReturning(200, "{\"username\":\"bot\"}").validate(TOKEN);
		assertEquals(TokenValidation.Status.HTTP_ERROR, missingId.status());
		assertEquals("200", missingId.detail());

		stopServer();
		TokenValidation badJson = validatorReturning(200, "{not-valid-json").validate(TOKEN);
		assertEquals(TokenValidation.Status.HTTP_ERROR, badJson.status());
		assertEquals("200", badJson.detail());
	}

	@Test
	void resolvesStaticPngAvatarAndDefaultEmbedAvatars() throws Exception {
		TokenValidation staticAvatar = validatorReturning(200, """
			{"id":"119876519999999999","username":"dealer","global_name":null,
			 "avatar":"abcdef123456","bot":true}
			""").validate(TOKEN);
		assertTrue(staticAvatar.isValid());
		assertEquals("dealer", staticAvatar.identity().displayName());
		assertEquals("https://cdn.discordapp.com/avatars/119876519999999999/abcdef123456.png?size=128",
			staticAvatar.identity().avatarUrl());

		stopServer();
		TokenValidation defaultEmbed = validatorReturning(200, """
			{"id":"119876519999999999","username":"dealer","global_name":null,"avatar":null,"bot":false}
			""").validate(TOKEN);
		long expectedIndex = (119876519999999999L >> 22) % 6;
		assertEquals("https://cdn.discordapp.com/embed/avatars/" + expectedIndex + ".png",
			defaultEmbed.identity().avatarUrl());
		assertFalse(defaultEmbed.identity().bot());

		stopServer();
		TokenValidation nonNumericId = validatorReturning(200, """
			{"id":"not-a-snowflake","username":"dealer","avatar":null}
			""").validate(TOKEN);
		assertEquals("https://cdn.discordapp.com/embed/avatars/0.png", nonNumericId.identity().avatarUrl());
	}

	@Test
	@SuppressWarnings("unchecked")
	void restoresInterruptFlagWhenInterruptedDuringRequest() throws Exception {
		HttpClient mockClient = mock(HttpClient.class);
		when(mockClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
			.thenThrow(new InterruptedException("interrupted"));

		TokenValidator validator = new TokenValidator(new ObjectMapper(), URI.create("https://127.0.0.1/users/@me"));
		Field httpField = TokenValidator.class.getDeclaredField("http");
		httpField.setAccessible(true);
		httpField.set(validator, mockClient);

		try {
			TokenValidation result = validator.validate(TOKEN);
			assertEquals(TokenValidation.Status.NETWORK_ERROR, result.status());
			assertEquals("interrupted", result.detail());
			assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be preserved");
		} finally {
			Thread.interrupted();
		}
	}
}
