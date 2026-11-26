/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.security;

import souris.botdealer.TestTokens;

import java.util.Locale;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenPatternsTest {

	private static final String TOKEN = TestTokens.FAKE;

	@Test
	void recognisesAValidTokenShape() {
		assertTrue(TokenPatterns.looksLikeDiscordToken(TOKEN));
		assertTrue(TokenPatterns.looksLikeDiscordToken("  " + TOKEN + "  "));
	}

	@Test
	void rejectsNonTokens() {
		assertFalse(TokenPatterns.looksLikeDiscordToken(null));
		assertFalse(TokenPatterns.looksLikeDiscordToken(""));
		assertFalse(TokenPatterns.looksLikeDiscordToken("hello world"));
		assertFalse(TokenPatterns.looksLikeDiscordToken("abc.def.ghi"));
	}

	@Test
	void redactsTokensInsideSentences() {
		String message = "GET /users/@me failed for " + TOKEN + " (403)";
		String redacted = TokenPatterns.redact(message);

		assertFalse(redacted.contains("GxXxXx"));
		assertTrue(redacted.contains(TokenPatterns.REDACTED));
		assertTrue(redacted.contains("GET /users/@me failed for"));
	}

	@Test
	void redactionIsStableForCleanMessages() {
		assertEquals("nothing to hide", TokenPatterns.redact("nothing to hide"));
	}

	@Test
	void maskKeepsOnlyTheLastFourCharacters() {
		assertEquals("\u2022\u2022\u2022\u2022" + TOKEN.substring(TOKEN.length() - 4),
			TokenPatterns.maskForDisplay(TOKEN));
	}

	@Test
	void maskHandlesShortAndEmptyInput() {
		assertEquals("", TokenPatterns.maskForDisplay(null));
		assertEquals("", TokenPatterns.maskForDisplay("   "));
		assertEquals("\u2022\u2022\u2022\u2022", TokenPatterns.maskForDisplay("ab"));
		assertEquals("\u2022\u2022\u2022\u2022", TokenPatterns.maskForDisplay("abcd"));
		assertEquals("\u2022\u2022\u2022\u2022bcde", TokenPatterns.maskForDisplay("  abcde  "));
	}

	@Test
	void recognizesMfaTokensAndMinimumSegmentBoundaries() {
		assertTrue(TokenPatterns.looksLikeDiscordToken(TestTokens.FAKE_MFA));
		assertTrue(TokenPatterns.looksLikeDiscordToken("MFA." + "A".repeat(20)));
		assertFalse(TokenPatterns.looksLikeDiscordToken("mfa." + "A".repeat(19)));

		String minClassic = String.join(".", "A".repeat(20), "B".repeat(5), "C".repeat(20));
		assertTrue(TokenPatterns.looksLikeDiscordToken(minClassic));
		assertFalse(TokenPatterns.looksLikeDiscordToken(String.join(".", "A".repeat(19), "B".repeat(5), "C".repeat(20))));
		assertFalse(TokenPatterns.looksLikeDiscordToken(String.join(".", "A".repeat(20), "B".repeat(4), "C".repeat(20))));
		assertFalse(TokenPatterns.looksLikeDiscordToken(String.join(".", "A".repeat(20), "B".repeat(5), "C".repeat(19))));
		assertFalse(TokenPatterns.looksLikeDiscordToken("prefix " + TOKEN));
	}

	@Test
	void matchesAndRedactsClassicTokensEndingInHyphen() {
		String trailingHyphenToken = String.join(".",
			"MTE5ODc2NTE5OTk5OTk5OTk5", "Gx_x-x", "abcdefghijklmnopqrs-");

		assertTrue(TokenPatterns.looksLikeDiscordToken(trailingHyphenToken),
			"valid base64url classic token ending with '-' must be recognized");
		assertEquals("auth=" + TokenPatterns.REDACTED + " done",
			TokenPatterns.redact("auth=" + trailingHyphenToken + " done"),
			"classic token ending with '-' must be completely redacted");
	}

	@Test
	void redactsMultipleTokensAcrossLinesAndAdjacentPunctuation() {
		String text = "Bot (" + TOKEN + ")\nmfa=\"" + TestTokens.FAKE_MFA + "\" alt=" + TestTokens.FAKE_ALTERNATE;
		String redacted = TokenPatterns.redact(text);

		assertEquals("Bot (" + TokenPatterns.REDACTED + ")\nmfa=\"" + TokenPatterns.REDACTED + "\" alt="
			+ TokenPatterns.REDACTED, redacted);
		assertEquals("", TokenPatterns.redact(null));
		assertEquals("", TokenPatterns.redact(""));
	}

	@Test
	void normalizeIsLocaleIndependent() {
		Locale previous = Locale.getDefault();
		try {
			Locale.setDefault(Locale.forLanguageTag("tr"));
			assertEquals("", TokenPatterns.normalize(null));
			assertEquals("title_id", TokenPatterns.normalize("  TITLE_ID  "));
		} finally {
			Locale.setDefault(previous);
		}
	}
}
