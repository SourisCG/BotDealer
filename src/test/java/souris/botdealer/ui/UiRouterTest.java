/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.io.IOException;
import java.io.UncheckedIOException;

import javafx.collections.FXCollections;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UiRouterTest {

	private FxViewLoader viewLoader;
	private I18nService i18n;
	private AppSettingsService settings;
	private Stage stage;
	private Scene scene;
	private double[] sceneSize;
	private UiRouter router;

	@BeforeEach
	void setUp() {
		viewLoader = mock(FxViewLoader.class);
		i18n = mock(I18nService.class);
		settings = mock(AppSettingsService.class);
		stage = mock(Stage.class);
		scene = mock(Scene.class);
		when(scene.getStylesheets()).thenReturn(FXCollections.observableArrayList());
		sceneSize = new double[2];
		when(i18n.get("app.title")).thenReturn("BotDealer");
		when(viewLoader.loadWithController(View.WIZARD.fxmlPath()))
			.thenAnswer(inv -> new FxViewLoader.LoadedView(new VBox(), mock(Object.class)));
		when(viewLoader.loadWithController(View.SHELL.fxmlPath()))
			.thenAnswer(inv -> new FxViewLoader.LoadedView(new VBox(), mock(Object.class)));
		router = new UiRouter(viewLoader, i18n, settings, (root, width, height) -> {
			sceneSize[0] = width;
			sceneSize[1] = height;
			return scene;
		});
	}

	@Test
	void defaultsCurrentViewToWizardAndRejectsShowingBeforeInit() {
		assertEquals(View.WIZARD, router.currentView());
		assertThrows(IllegalStateException.class, () -> router.show(View.SHELL));
		assertThrows(IllegalStateException.class, () -> router.reload());
		assertThrows(IllegalStateException.class, () -> router.showStartView());
	}

	@Test
	void showStartViewRoutesToWizardWhenOnboardingIncompleteAndShellWhenComplete() {
		router.init(stage);
		when(settings.isOnboardingComplete()).thenReturn(false);

		router.showStartView();
		assertEquals(View.WIZARD, router.currentView());
		verify(viewLoader).loadWithController(View.WIZARD.fxmlPath());

		when(settings.isOnboardingComplete()).thenReturn(true);
		router.showStartView();
		assertEquals(View.SHELL, router.currentView());
		verify(viewLoader).loadWithController(View.SHELL.fxmlPath());
	}

	@Test
	void showUsesDefaultDimensionsWhenStageSizeIsUnsetOrZero() {
		when(stage.getWidth()).thenReturn(Double.NaN);
		when(stage.getHeight()).thenReturn(0.0);
		router.init(stage);

		router.show(View.SHELL);

		verify(stage).setScene(scene);
		verify(stage).setTitle("BotDealer");
		assertEquals(980.0, sceneSize[0]);
		assertEquals(640.0, sceneSize[1]);
		assertThat(scene.getStylesheets()).hasSize(4);
	}

	@Test
	void showPreservesPositiveStageDimensionsAndReloadReRendersCurrentView() {
		when(stage.getWidth()).thenReturn(1280.0);
		when(stage.getHeight()).thenReturn(800.0);
		router.init(stage);

		router.show(View.SHELL);
		router.reload();

		verify(stage, times(2)).setScene(scene);
		verify(viewLoader, times(2)).loadWithController(View.SHELL.fxmlPath());
		assertEquals(1280.0, sceneSize[0]);
		assertEquals(800.0, sceneSize[1]);
		assertEquals(View.SHELL, router.currentView());
	}

	@Test
	void disposesThePreviousControllerWhenNavigating() {
		UiLifecycle first = mock(UiLifecycle.class);
		UiLifecycle second = mock(UiLifecycle.class);
		when(viewLoader.loadWithController(View.WIZARD.fxmlPath()))
			.thenReturn(new FxViewLoader.LoadedView(new VBox(), first));
		when(viewLoader.loadWithController(View.SHELL.fxmlPath()))
			.thenReturn(new FxViewLoader.LoadedView(new VBox(), second));

		router.init(stage);
		router.show(View.WIZARD);
		router.show(View.SHELL);

		verify(first).dispose();
		verify(second, never()).dispose();
	}

	@Test
	void showNullRejectsInvalidViewWithoutCorruptingCurrentView() {
		router.init(stage);
		router.show(View.SHELL);

		assertThrows(RuntimeException.class, () -> router.show(null));
		assertEquals(View.SHELL, router.currentView(),
			"a null view must not overwrite currentView and break subsequent reload()");
	}

	@Test
	void showLeavesCurrentViewUnchangedWhenFxmlLoadFails() {
		router.init(stage);
		router.show(View.SHELL);
		when(viewLoader.loadWithController(View.WIZARD.fxmlPath()))
			.thenThrow(new UncheckedIOException("Cannot load FXML", new IOException("disk error")));

		assertThrows(UncheckedIOException.class, () -> router.show(View.WIZARD));
		assertEquals(View.SHELL, router.currentView(),
			"a failed FXML load must not leave currentView pointing at the unloaded screen");
	}
}
