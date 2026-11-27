/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.List;
import java.util.Map;

import javafx.beans.value.ChangeListener;
import javafx.geometry.Bounds;
import javafx.scene.Parent;
import javafx.scene.Scene;

/**
 * Applies width breakpoint style classes to a scene root or standalone parent.
 *
 * <p>JavaFX has no media queries, so the active tier is published as a style class
 * ({@code wide}, {@code medium}, {@code narrow}) and CSS rules key off it.</p>
 */
public final class Responsive {

	private static final String SCENE_LISTENER_KEY = Responsive.class.getName() + ".scene";
	private static final String NODE_LISTENER_KEY = Responsive.class.getName() + ".node";

	private static final List<String> TIERS = List.of(
		UiBreakpoints.styleClass(UiBreakpoints.Tier.WIDE),
		UiBreakpoints.styleClass(UiBreakpoints.Tier.MEDIUM),
		UiBreakpoints.styleClass(UiBreakpoints.Tier.NARROW)
	);

	private Responsive() {
	}

	/** Installs breakpoint styling on a scene root, reacting to scene width changes. */
	public static void apply(Scene scene) {
		if (scene == null) {
			return;
		}
		Parent root = scene.getRoot();
		if (root != null) {
			applyTo(root, scene.getWidth());
		}
		Map<Object, Object> properties = scene.getProperties();
		if (properties == null || properties.containsKey(SCENE_LISTENER_KEY)) {
			return;
		}
		var width = scene.widthProperty();
		if (width == null) {
			return;
		}
		ChangeListener<Number> listener = (observable, oldValue, newValue) -> {
			Parent currentRoot = scene.getRoot();
			if (currentRoot != null) {
				applyTo(currentRoot, newValue.doubleValue());
			}
		};
		width.addListener(listener);
		properties.put(SCENE_LISTENER_KEY, listener);
	}

	/** Installs breakpoint styling on a standalone parent such as a dialog pane. */
	public static void apply(Parent node) {
		if (node == null) {
			return;
		}
		applyTo(node, node.getLayoutBounds().getWidth());
		Map<Object, Object> properties = node.getProperties();
		if (properties.containsKey(NODE_LISTENER_KEY)) {
			return;
		}
		ChangeListener<Bounds> listener = (observable, oldValue, newValue) ->
			applyTo(node, newValue.getWidth());
		node.layoutBoundsProperty().addListener(listener);
		properties.put(NODE_LISTENER_KEY, listener);
	}

	public static void applyTo(Parent node, double width) {
		if (node == null) {
			return;
		}
		node.getStyleClass().removeAll(TIERS);
		node.getStyleClass().add(UiBreakpoints.styleClass(UiBreakpoints.of(width)));
	}
}
