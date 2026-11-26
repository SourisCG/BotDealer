/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.Map;

import javafx.scene.input.Clipboard;
import javafx.scene.input.DataFormat;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UiUtilsTest {

	@Test
	@SuppressWarnings("unchecked")
	void copyToClipboardWritesPlainTextContent() {
		Clipboard clipboard = mock(Clipboard.class);
		try (MockedStatic<Clipboard> clipboardStatic = mockStatic(Clipboard.class)) {
			clipboardStatic.when(Clipboard::getSystemClipboard).thenReturn(clipboard);

			UiUtils.copyToClipboard("https://discord.com/developers/applications");

			ArgumentCaptor<Map<DataFormat, Object>> contentCaptor = ArgumentCaptor.forClass(Map.class);
			verify(clipboard).setContent(contentCaptor.capture());
			assertEquals("https://discord.com/developers/applications",
				contentCaptor.getValue().get(DataFormat.PLAIN_TEXT));
		}
	}

	@Test
	void openUrlUsesDesktopBrowserWhenSupported() throws Exception {
		Desktop desktop = mock(Desktop.class);
		when(desktop.isSupported(Desktop.Action.BROWSE)).thenReturn(true);
		try (MockedStatic<Desktop> desktopStatic = mockStatic(Desktop.class)) {
			desktopStatic.when(Desktop::isDesktopSupported).thenReturn(true);
			desktopStatic.when(Desktop::getDesktop).thenReturn(desktop);

			boolean opened = UiUtils.openUrl("https://discord.com/developers/applications");

			assertTrue(opened);
			verify(desktop).browse(URI.create("https://discord.com/developers/applications"));
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void openUrlFallsBackToClipboardWhenDesktopUnsupportedOrBrowseThrows() throws Exception {
		Clipboard clipboard = mock(Clipboard.class);
		Desktop desktop = mock(Desktop.class);
		when(desktop.isSupported(Desktop.Action.BROWSE)).thenReturn(true);
		doThrow(new IOException("no browser")).when(desktop).browse(any(URI.class));

		try (MockedStatic<Desktop> desktopStatic = mockStatic(Desktop.class);
				MockedStatic<Clipboard> clipboardStatic = mockStatic(Clipboard.class)) {
			clipboardStatic.when(Clipboard::getSystemClipboard).thenReturn(clipboard);

			desktopStatic.when(Desktop::isDesktopSupported).thenReturn(false);
			assertFalse(UiUtils.openUrl("https://example.test/one"));

			desktopStatic.when(Desktop::isDesktopSupported).thenReturn(true);
			desktopStatic.when(Desktop::getDesktop).thenReturn(desktop);
			assertFalse(UiUtils.openUrl("https://example.test/two"));
			assertFalse(UiUtils.openUrl("not a valid uri with spaces"));

			ArgumentCaptor<Map<DataFormat, Object>> captor = ArgumentCaptor.forClass(Map.class);
			verify(clipboard, org.mockito.Mockito.times(3)).setContent(captor.capture());
			assertEquals("https://example.test/one", captor.getAllValues().get(0).get(DataFormat.PLAIN_TEXT));
			assertEquals("https://example.test/two", captor.getAllValues().get(1).get(DataFormat.PLAIN_TEXT));
			assertEquals("not a valid uri with spaces", captor.getAllValues().get(2).get(DataFormat.PLAIN_TEXT));
		}
	}
}
