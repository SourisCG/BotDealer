/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.scene.control.TableColumnBase;
import javafx.scene.control.TableView;

/**
 * Applies the constrained resize policy and hides low-priority columns when a table
 * becomes too narrow to show everything.
 */
public final class ResponsiveTableColumns {

	public record ColumnSpec(TableColumnBase<?, ?> column, double minTableWidth) {
	}

	private ResponsiveTableColumns() {
	}

	public static void configure(TableView<?> table, ColumnSpec... specs) {
		if (table == null) {
			return;
		}
		table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
		update(table, specs);
		table.widthProperty().addListener((observable, oldValue, newValue) ->
			update(table, specs));
	}

	private static void update(TableView<?> table, ColumnSpec[] specs) {
		double width = table.getWidth();
		if (width <= 0) {
			return;
		}
		for (ColumnSpec spec : specs) {
			if (spec.column() != null) {
				spec.column().setVisible(width >= spec.minTableWidth());
			}
		}
	}
}
