/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exhaustive edge-case, Unicode, control-character, and boundary tests for
 * {@link TtsTextSanitizer}.
 */
class TtsTextSanitizerTest {

	private final TtsTextSanitizer sanitizer = new TtsTextSanitizer();

	@Test
	void exposesDefaultMaxLengthAndAppliesItInSingleArgOverload() {
		assertEquals(300, TtsTextSanitizer.DEFAULT_MAX_LENGTH);

		String input = "word ".repeat(100);
		TtsTextSanitizer.Result result = sanitizer.sanitize(input);

		assertFalse(result.empty());
		assertTrue(result.text().length() <= TtsTextSanitizer.DEFAULT_MAX_LENGTH);
		assertFalse(result.text().endsWith(" "));
	}

	@Test
	void stripsAllDiscordMentionFormatsWithoutTouchingOrdinaryAngleBrackets() {
		String raw = "<@111> <@!222> <@&333> <#444> 2 < 5 and <3";

		TtsTextSanitizer.Result result = sanitizer.sanitize(raw);

		assertFalse(result.empty());
		assertEquals("2 < 5 and <3", result.text());
	}

	@Test
	void stripsStaticAndAnimatedCustomEmoji() {
		String raw = "hi <:wave_2:1234567890> there <a:party_parrot:987654321>!";

		assertEquals("hi there !", sanitizer.sanitize(raw).text());
	}

	@Test
	void stripsAllDiscordMarkdownCharacters() {
		String raw = "***bold*** __under__ ~~strike~~ `inline` ```code``` ||spoiler||";

		assertEquals("bold under strike inline code spoiler", sanitizer.sanitize(raw).text());
	}

	@Test
	void stripsHttpAndHttpsLinksCaseInsensitivelyAndHandlesMultipleUrls() {
		String lower = "check http://a.example/x and https://b.example/y?a=1&b=2 <https://c.example>";
		assertEquals("check and", sanitizer.sanitize(lower).text());

		String upper = "look at HTTPS://EXAMPLE.COM/SOME/PATH today";
		assertEquals("look at today", sanitizer.sanitize(upper).text());
	}

	@Test
	void doesNotSwallowTextBetweenTwoAngleBracketedUrls() {
		String raw = "<https://first.example>hola<https://second.example>";

		assertEquals("hola", sanitizer.sanitize(raw).text());
	}

	@Test
	void preservesUrlsWhenStripLinksIsFalse() {
		String raw = "<@123> visit https://example.com/a/b **now**";

		TtsTextSanitizer.Result result = sanitizer.sanitize(raw, 300, false);

		assertEquals("visit https://example.com/a/b now", result.text());
		assertFalse(result.empty());
	}

	@Test
	void stripsNonWhitespaceControlCharactersAndRejectsControlOnlyInput() {
		assertTrue(sanitizer.sanitize("\u0000\u0007\u0008\u001B\u007F\u009F").empty());
		assertFalse(sanitizer.isSpeakable("\u0000\u0007\u001B"));

		TtsTextSanitizer.Result mixed = sanitizer.sanitize("hola\u0000\u0007\u001B\u007Fmundo");
		assertFalse(mixed.empty());
		assertTrue(mixed.text().chars().noneMatch(Character::isISOControl),
			"control characters must not reach Piper JNI: " + mixed.text());
		assertTrue(mixed.text().contains("hola"));
		assertTrue(mixed.text().contains("mundo"));
	}

	@Test
	void preservesMultilingualUnicodeAndCollapsesUnicodeWhitespace() {
		String raw = "\u2003\u3000Café\t\tcrème\r\n日本語\u2003\u2003Привет\u3000";

		TtsTextSanitizer.Result result = sanitizer.sanitize(raw);

		assertFalse(result.empty());
		assertEquals("Café crème 日本語 Привет", result.text());
	}

	@Test
	void truncatesExactlyAtWordBoundaryOrForcesSplitWhenWordIsTooLong() {
		// Exact length == maxLength must not truncate
		assertEquals("hello world", sanitizer.sanitize("hello world", 11, true).text());

		// Space right at index maxLength keeps the whole prefix before space
		assertEquals("abcd", sanitizer.sanitize("abcd efgh", 4, true).text());

		// Space in upper half (>= maxLength / 2) cuts cleanly on word boundary
		assertEquals("alpha beta", sanitizer.sanitize("alpha beta gamma", 12, true).text());

		// Space below half (< maxLength / 2) falls back to hard cut at maxLength
		assertEquals("hi superlong", sanitizer.sanitize("hi superlongword", 12, true).text());
	}

	@Test
	void neverSplitsUtf16SurrogatePairsDuringTruncation() {
		// 9 ASCII chars + 2-char emoji = 11 UTF-16 code units; maxLength = 10 lands mid-surrogate
		String ninePlusEmoji = "aaaaaaaaa\uD83D\uDE00";
		TtsTextSanitizer.Result first = sanitizer.sanitize(ninePlusEmoji, 10, true);
		assertTrue(first.text().length() <= 10);
		assertNoUnpairedSurrogates(first.text());
		assertEquals("aaaaaaaaa", first.text());

		// Repeated surrogate pairs cut at odd boundary
		String emojis = "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00";
		TtsTextSanitizer.Result second = sanitizer.sanitize(emojis, 5, true);
		assertTrue(second.text().length() <= 5);
		assertNoUnpairedSurrogates(second.text());
		assertEquals("\uD83D\uDE00\uD83D\uDE00", second.text());

		// Limit 1 cannot hold a 2-char surrogate pair; must return empty rather than broken surrogate
		TtsTextSanitizer.Result tiny = sanitizer.sanitize("\uD83D\uDE00abc", 1, true);
		assertTrue(tiny.text().length() <= 1);
		assertNoUnpairedSurrogates(tiny.text());
		assertTrue(tiny.empty());
	}

	@Test
	void treatsEmptyWhitespaceStrippedAndNonPositiveMaxLengthAsEmpty() {
		assertTrue(sanitizer.sanitize("").empty());
		assertTrue(sanitizer.sanitize(" \t\r\n ").empty());
		assertTrue(sanitizer.sanitize("\u2003\u3000").empty());
		assertTrue(sanitizer.sanitize("**__~~``||").empty());
		assertTrue(sanitizer.sanitize("<@123> <a:e:1> https://example.com").empty());

		TtsTextSanitizer.Result zero = sanitizer.sanitize("hello", 0, true);
		assertTrue(zero.empty());
		assertEquals("", zero.text());

		TtsTextSanitizer.Result negative = sanitizer.sanitize("hello", -5, true);
		assertTrue(negative.empty());
		assertEquals("", negative.text());
	}

	private static void assertNoUnpairedSurrogates(String text) {
		for (int i = 0; i < text.length(); i++) {
			char ch = text.charAt(i);
			if (Character.isHighSurrogate(ch)) {
				assertTrue(i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1)),
					"unpaired high surrogate at index " + i);
				i++;
			} else {
				assertFalse(Character.isLowSurrogate(ch), "unpaired low surrogate at index " + i);
			}
		}
	}
}
