/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.List;

import javafx.scene.Scene;
import javafx.scene.control.DialogPane;

/**
 * Applies BotDealer's {@code .fx.css} stylesheets consistently to scenes and dialogs.
 */
public final class UiStyles {

	private static final String[] STYLESHEETS = {
		"/css/base.fx.css",
		"/css/components.fx.css",
		"/css/controls.fx.css",
		"/css/effects.fx.css"
	};

	private UiStyles() {
	}

	/** Applies all {@code .fx.css} stylesheets to a {@link Scene}. */
	public static void apply(Scene scene) {
		if (scene != null) {
			applyTo(scene.getStylesheets());
		}
	}

	/** Applies all {@code .fx.css} stylesheets to a {@link DialogPane}. */
	public static void apply(DialogPane pane) {
		if (pane != null) {
			applyTo(pane.getStylesheets());
		}
	}

	private static void applyTo(List<String> target) {
		for (String stylesheet : STYLESHEETS) {
			var url = UiStyles.class.getResource(stylesheet);
			if (url == null) {
				throw new IllegalStateException("Stylesheet missing from classpath: " + stylesheet);
			}
			String external = url.toExternalForm();
			if (!target.contains(external)) {
				target.add(external);
			}
		}
	}
}
