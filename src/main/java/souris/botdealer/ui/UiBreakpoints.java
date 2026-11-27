/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.Locale;

/**
 * Width breakpoints shared by responsive layout helpers and scene styling.
 */
public final class UiBreakpoints {

	public static final double WIDE_MIN = 1100;
	public static final double MEDIUM_MIN = 900;

	public enum Tier {
		WIDE,
		MEDIUM,
		NARROW
	}

	private UiBreakpoints() {
	}

	public static Tier of(double width) {
		if (width >= WIDE_MIN) {
			return Tier.WIDE;
		}
		if (width >= MEDIUM_MIN) {
			return Tier.MEDIUM;
		}
		return Tier.NARROW;
	}

	public static String styleClass(Tier tier) {
		return tier.name().toLowerCase(Locale.ROOT);
	}
}
