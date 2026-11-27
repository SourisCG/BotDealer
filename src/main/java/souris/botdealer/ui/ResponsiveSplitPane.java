/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.geometry.Orientation;
import javafx.scene.control.SplitPane;

/**
 * Split pane that stacks its items vertically when there is not enough width for a
 * side-by-side master/detail layout.
 */
public class ResponsiveSplitPane extends SplitPane {

	public static final double DEFAULT_HORIZONTAL_THRESHOLD = 760;

	private double horizontalThreshold = DEFAULT_HORIZONTAL_THRESHOLD;

	public ResponsiveSplitPane() {
		super();
		widthProperty().addListener((observable, oldValue, newValue) ->
			updateOrientation(newValue.doubleValue()));
	}

	public double getHorizontalThreshold() {
		return horizontalThreshold;
	}

	public void setHorizontalThreshold(double horizontalThreshold) {
		this.horizontalThreshold = horizontalThreshold;
		updateOrientation(getWidth());
	}

	private void updateOrientation(double width) {
		if (width <= 0) {
			return;
		}
		Orientation target = width >= horizontalThreshold
			? Orientation.HORIZONTAL
			: Orientation.VERTICAL;
		if (getOrientation() != target) {
			setOrientation(target);
			setDividerPositions(target == Orientation.HORIZONTAL ? 0.62 : 0.55);
		}
	}
}
