/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.List;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.Scene;
import javafx.scene.control.DialogPane;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UiStylesTest {

	private static final List<String> EXPECTED_SUFFIXES = List.of(
		"/css/base.fx.css",
		"/css/components.fx.css",
		"/css/controls.fx.css",
		"/css/effects.fx.css"
	);

	@Test
	void applyToNullSceneOrDialogPaneIsANoOp() {
		assertDoesNotThrow(() -> UiStyles.apply((Scene) null));
		assertDoesNotThrow(() -> UiStyles.apply((DialogPane) null));
	}

	@Test
	void applyToSceneAddsAllDesignSystemStylesheetsInOrderWithoutDuplicates() {
		Scene scene = mock(Scene.class);
		ObservableList<String> stylesheets = FXCollections.observableArrayList("custom:existing.css");
		when(scene.getStylesheets()).thenReturn(stylesheets);

		UiStyles.apply(scene);
		UiStyles.apply(scene);

		assertThat(stylesheets).hasSize(5);
		assertThat(stylesheets.getFirst()).isEqualTo("custom:existing.css");
		for (int i = 0; i < EXPECTED_SUFFIXES.size(); i++) {
			assertThat(stylesheets.get(i + 1)).endsWith(EXPECTED_SUFFIXES.get(i));
		}
	}

	@Test
	void applyToDialogPaneAddsAllStylesheetsIdempotently() {
		DialogPane pane = mock(DialogPane.class);
		ObservableList<String> stylesheets = FXCollections.observableArrayList();
		when(pane.getStylesheets()).thenReturn(stylesheets);

		UiStyles.apply(pane);
		UiStyles.apply(pane);

		assertThat(stylesheets).hasSize(4);
		for (int i = 0; i < EXPECTED_SUFFIXES.size(); i++) {
			assertThat(stylesheets.get(i)).endsWith(EXPECTED_SUFFIXES.get(i));
		}
	}
}
