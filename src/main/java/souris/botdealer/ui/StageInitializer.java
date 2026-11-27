/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.function.Supplier;

import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * Builds the primary stage once the FX toolkit is ready and asks the router for the
 * first screen (wizard on a fresh install, main shell afterwards).
 */
@Component
public class StageInitializer implements ApplicationListener<StageReadyEvent> {

	public static final double MIN_WIDTH = 720;
	public static final double MIN_HEIGHT = 520;
	public static final double PREFERRED_WIDTH = 1100;
	public static final double PREFERRED_HEIGHT = 720;
	private static final double SCREEN_FRACTION = 0.9;

	private static final Logger log = LoggerFactory.getLogger(StageInitializer.class);

	private final UiRouter router;
	private final Supplier<Rectangle2D> screenBounds;

	@Autowired
	public StageInitializer(UiRouter router) {
		this(router, () -> Screen.getPrimary().getVisualBounds());
	}

	StageInitializer(UiRouter router, Supplier<Rectangle2D> screenBounds) {
		this.router = router;
		this.screenBounds = screenBounds;
	}

	@Override
	public void onApplicationEvent(StageReadyEvent event) {
		Stage stage = event.getStage();
		Rectangle2D bounds = screenBounds.get();
		double maxWidth = bounds == null
			? PREFERRED_WIDTH
			: Math.max(MIN_WIDTH, bounds.getWidth() * SCREEN_FRACTION);
		double maxHeight = bounds == null
			? PREFERRED_HEIGHT
			: Math.max(MIN_HEIGHT, bounds.getHeight() * SCREEN_FRACTION);

		stage.setMinWidth(MIN_WIDTH);
		stage.setMinHeight(MIN_HEIGHT);
		stage.setWidth(Math.min(PREFERRED_WIDTH, maxWidth));
		stage.setHeight(Math.min(PREFERRED_HEIGHT, maxHeight));
		stage.centerOnScreen();
		router.init(stage);
		router.showStartView();
		stage.show();
		log.info("BotDealer UI started (first run: {})", router.currentView() == View.WIZARD);
	}
}
