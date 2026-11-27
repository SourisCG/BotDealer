/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.scene.layout.VBox;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiBreakpointsTest {

	@Test
	void mapsWidthsToTheExpectedTierAtTheBoundaries() {
		assertEquals(UiBreakpoints.Tier.NARROW, UiBreakpoints.of(0));
		assertEquals(UiBreakpoints.Tier.NARROW, UiBreakpoints.of(899.9));
		assertEquals(UiBreakpoints.Tier.MEDIUM, UiBreakpoints.of(900));
		assertEquals(UiBreakpoints.Tier.MEDIUM, UiBreakpoints.of(1099.9));
		assertEquals(UiBreakpoints.Tier.WIDE, UiBreakpoints.of(1100));
	}

	@Test
	void tierStyleClassIsLowercase() {
		assertEquals("wide", UiBreakpoints.styleClass(UiBreakpoints.Tier.WIDE));
		assertEquals("medium", UiBreakpoints.styleClass(UiBreakpoints.Tier.MEDIUM));
		assertEquals("narrow", UiBreakpoints.styleClass(UiBreakpoints.Tier.NARROW));
	}

	@Test
	void applyToReplacesThePreviousTierClass() {
		VBox root = new VBox();

		Responsive.applyTo(root, 1280);
		assertTrue(root.getStyleClass().contains("wide"));

		Responsive.applyTo(root, 760);
		assertFalse(root.getStyleClass().contains("wide"));
		assertTrue(root.getStyleClass().contains("narrow"));
		assertEquals(1, root.getStyleClass().stream()
			.filter(style -> style.equals("wide") || style.equals("medium") || style.equals("narrow"))
			.count());
	}
}
