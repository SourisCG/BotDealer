/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.scene.layout.TilePane;

/**
 * Tile pane that collapses from two columns to one when the available width is too
 * small for readable cards.
 */
public class ResponsiveTilePane extends TilePane {

	public static final double DEFAULT_TWO_COLUMN_MIN_WIDTH = 640;

	private double twoColumnMinWidth = DEFAULT_TWO_COLUMN_MIN_WIDTH;

	public ResponsiveTilePane() {
		super();
		widthProperty().addListener((observable, oldValue, newValue) ->
			updateColumns(newValue.doubleValue()));
	}

	public double getTwoColumnMinWidth() {
		return twoColumnMinWidth;
	}

	public void setTwoColumnMinWidth(double twoColumnMinWidth) {
		this.twoColumnMinWidth = twoColumnMinWidth;
		updateColumns(getWidth());
	}

	private void updateColumns(double width) {
		if (width <= 0) {
			return;
		}
		int columns = width >= twoColumnMinWidth ? 2 : 1;
		if (getPrefColumns() != columns) {
			setPrefColumns(columns);
		}
	}
}
