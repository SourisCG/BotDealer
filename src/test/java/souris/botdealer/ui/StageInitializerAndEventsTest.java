/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.geometry.Rectangle2D;
import javafx.scene.Parent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationContext;
import souris.botdealer.i18n.I18nService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StageInitializerAndEventsTest {

	@Test
	void stageReadyEventExposesStageAndRejectsNull() {
		Stage stage = mock(Stage.class);
		StageReadyEvent event = new StageReadyEvent(stage);

		assertSame(stage, event.getStage());
		assertSame(stage, event.getSource());
		assertThrows(IllegalArgumentException.class, () -> new StageReadyEvent(null));
	}

	@Test
	void stageInitializerConfiguresDimensionsInitializesRouterShowsStartViewAndRevealsStage() {
		Stage stage = mock(Stage.class);
		UiRouter router = mock(UiRouter.class);
		when(router.currentView()).thenReturn(View.WIZARD);
		StageInitializer initializer = new StageInitializer(router,
			() -> new Rectangle2D(0, 0, 1920, 1080));

		initializer.onApplicationEvent(new StageReadyEvent(stage));

		InOrder order = inOrder(stage, router);
		order.verify(stage).setMinWidth(720);
		order.verify(stage).setMinHeight(520);
		order.verify(stage).setWidth(1100);
		order.verify(stage).setHeight(720);
		order.verify(stage).centerOnScreen();
		order.verify(router).init(stage);
		order.verify(router).showStartView();
		order.verify(stage).show();
		order.verify(router).currentView();
	}

	@Test
	void stageInitializerClampsTheInitialSizeToSmallScreens() {
		Stage stage = mock(Stage.class);
		UiRouter router = mock(UiRouter.class);
		StageInitializer initializer = new StageInitializer(router,
			() -> new Rectangle2D(0, 0, 800, 600));

		initializer.onApplicationEvent(new StageReadyEvent(stage));

		verify(stage).setWidth(720);
		verify(stage).setHeight(540);
		verify(stage).centerOnScreen();
	}

	@Test
	void fxViewLoaderRejectsMissingAndNullPathsBeforeTouchingToolkit() {
		FxViewLoader loader = new FxViewLoader(mock(ApplicationContext.class), mock(I18nService.class));

		IllegalArgumentException missingLoad = assertThrows(IllegalArgumentException.class,
			() -> loader.load("/fxml/does-not-exist.fxml"));
		assertTrue(missingLoad.getMessage().contains("/fxml/does-not-exist.fxml"));

		IllegalArgumentException missingWithController = assertThrows(IllegalArgumentException.class,
			() -> loader.loadWithController("/fxml/missing.fxml"));
		assertTrue(missingWithController.getMessage().contains("/fxml/missing.fxml"));

		assertThrows(NullPointerException.class, () -> loader.load(null));
	}

	@Test
	void loadedViewRecordExposesRootAndController() {
		Parent root = new VBox();
		Object controller = new Object();
		FxViewLoader.LoadedView loaded = new FxViewLoader.LoadedView(root, controller);

		assertSame(root, loaded.root());
		assertSame(controller, loaded.controller());
		assertEquals(new FxViewLoader.LoadedView(root, controller), loaded);
	}
}
