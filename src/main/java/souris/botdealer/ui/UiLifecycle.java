/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

/** A controller that holds listeners or timers and must release them when replaced. */
public interface UiLifecycle {

	void dispose();
}
