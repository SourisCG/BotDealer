/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.logging;

import souris.botdealer.TestTokens;
import souris.botdealer.security.TokenPatterns;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A Discord token must never survive the logging pipeline, even by accident.
 */
class RedactingConvertersTest {

	private static final String TOKEN = TestTokens.FAKE;

	private final RedactingMessageConverter messageConverter = new RedactingMessageConverter();
	private final RedactingThrowableConverter throwableConverter = new RedactingThrowableConverter();

	private static ILoggingEvent eventWith(String message) {
		ILoggingEvent event = mock(ILoggingEvent.class);
		when(event.getFormattedMessage()).thenReturn(message);
		return event;
	}

	@Test
	void masksClassicBotTokenInMessages() {
		String out = messageConverter.convert(eventWith("login with " + TOKEN + " done"));

		assertEquals("login with ***REDACTED-SECRET*** done", out);
		assertFalse(out.contains("GxXxXx"), "token fragment leaked into logs");
	}

	@Test
	void masksMfaTokens() {
		assertEquals("key=***REDACTED-SECRET***",
			messageConverter.convert(eventWith("key=" + TestTokens.FAKE_MFA)));
	}

	@Test
	void leavesNormalMessagesUntouched() {
		assertEquals("BotDealer UI started (locale=en)",
			messageConverter.convert(eventWith("BotDealer UI started (locale=en)")));
	}

	@Test
	void rendersNothingWhenThereIsNoThrowable() {
		assertEquals("", throwableConverter.convert(eventWith("no exception")));
	}

	@Test
	void masksTokensInsideStackTraces() {
		ILoggingEvent event = mock(ILoggingEvent.class);
		// A real proxy so the converter runs the real formatting path.
		IThrowableProxy proxy = new ThrowableProxy(new IllegalStateException("request failed for " + TOKEN));
		when(event.getThrowableProxy()).thenReturn(proxy);

		String rendered = throwableConverter.convert(event);

		assertTrue(rendered.contains("java.lang.IllegalStateException"));
		assertTrue(rendered.contains("request failed for"));
		assertFalse(rendered.contains("GxXxXx"), "token leaked through the stack trace");
	}

	@Test
	void handlesNullAndEmptyMessagesSafely() {
		assertEquals("", messageConverter.convert(eventWith(null)));
		assertEquals("", messageConverter.convert(eventWith("")));
	}

	@Test
	void masksMultipleTokensAcrossLinesInASingleMessage() {
		String raw = "first=" + TOKEN + "\nsecond=" + TestTokens.FAKE_MFA + " third=" + TestTokens.FAKE_ALTERNATE;
		String out = messageConverter.convert(eventWith(raw));

		assertEquals("first=" + TokenPatterns.REDACTED + "\nsecond=" + TokenPatterns.REDACTED
			+ " third=" + TokenPatterns.REDACTED, out);
		assertFalse(out.contains("GxXxXx"));
		assertFalse(out.contains("AbCdEf"));
		assertFalse(out.contains("V0BDb00K"));
	}

	@Test
	void masksTokensAcrossNestedExceptionCauseChainsAndSuppressedExceptions() {
		IllegalArgumentException root = new IllegalArgumentException("root secret " + TestTokens.FAKE_ALTERNATE);
		IllegalStateException middle = new IllegalStateException("mfa " + TestTokens.FAKE_MFA, root);
		RuntimeException outer = new RuntimeException("outer " + TOKEN, middle);
		outer.addSuppressed(new IllegalStateException("suppressed " + TOKEN));

		ILoggingEvent event = mock(ILoggingEvent.class);
		when(event.getThrowableProxy()).thenReturn(new ThrowableProxy(outer));

		String rendered = throwableConverter.convert(event);

		assertTrue(rendered.contains("java.lang.RuntimeException"));
		assertTrue(rendered.contains("Caused by: java.lang.IllegalStateException"));
		assertTrue(rendered.contains("Caused by: java.lang.IllegalArgumentException"));
		assertTrue(rendered.contains("Suppressed:"));
		assertTrue(rendered.contains(TokenPatterns.REDACTED));
		assertFalse(rendered.contains("GxXxXx"), "classic token leaked in cause or suppressed");
		assertFalse(rendered.contains("AbCdEf"), "alternate token leaked in root cause");
		assertFalse(rendered.contains("V0BDb00K"), "MFA token leaked in middle cause");
	}

	@Test
	void formatsFullLogbackPatternPreservingNewlinesAndRedactingMessageAndCause() {
		LoggerContext context = new LoggerContext();
		Logger logger = context.getLogger("test.redaction");

		PatternLayout layout = new PatternLayout();
		layout.setContext(context);
		layout.getInstanceConverterMap().put("safeMsg", RedactingMessageConverter::new);
		layout.getInstanceConverterMap().put("safeEx", RedactingThrowableConverter::new);
		layout.setPattern("%-5level %safeMsg%safeEx%n");
		layout.start();

		RuntimeException error = new RuntimeException("bad token " + TestTokens.FAKE_MFA);
		LoggingEvent event = new LoggingEvent(Logger.FQCN, logger, Level.ERROR,
			"connect failed for {}", error, new Object[] { TOKEN });

		String formatted = layout.doLayout(event);

		assertTrue(formatted.startsWith("ERROR connect failed for " + TokenPatterns.REDACTED));
		assertTrue(formatted.contains(System.lineSeparator()));
		assertTrue(formatted.contains("bad token " + TokenPatterns.REDACTED));
		assertFalse(formatted.contains("GxXxXx"));
		assertFalse(formatted.contains("V0BDb00K"));
	}
}
