/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.settings.AppSettingsService;

/**
 * Owns the primary stage and swaps root views.
 *
 * <p>Changing the language reloads the whole root scene: it is the only way to
 * guarantee that every FXML {@code %key} and every controller string is refreshed,
 * and desktop apps do it in milliseconds. Shell content resets to the dashboard,
 * which is acceptable and predictable.</p>
 */
@Component
public class UiRouter {

	private static final Logger log = LoggerFactory.getLogger(UiRouter.class);

	/** Creates the scene for a loaded root. A seam so tests can run without a toolkit. */
	@FunctionalInterface
	public interface SceneFactory {
		Scene create(Parent root, double width, double height);
	}

	private final FxViewLoader viewLoader;
	private final I18nService i18n;
	private final AppSettingsService settings;
	private final SceneFactory sceneFactory;

	private Stage stage;
	private View currentView = View.WIZARD;
	private UiLifecycle currentController;

	@Autowired
	public UiRouter(FxViewLoader viewLoader, I18nService i18n, AppSettingsService settings) {
		this(viewLoader, i18n, settings, Scene::new);
	}

	UiRouter(FxViewLoader viewLoader, I18nService i18n, AppSettingsService settings,
			SceneFactory sceneFactory) {
		this.viewLoader = viewLoader;
		this.i18n = i18n;
		this.settings = settings;
		this.sceneFactory = sceneFactory;
	}

	public void init(Stage stage) {
		this.stage = stage;
	}

	/** Shows the first screen: wizard on a fresh install, shell afterwards. */
	public void showStartView() {
		show(settings.isOnboardingComplete() ? View.SHELL : View.WIZARD);
	}

	public void show(View view) {
		if (view == null) {
			throw new IllegalArgumentException("view must not be null");
		}
		if (stage == null) {
			throw new IllegalStateException("UiRouter.init(stage) must be called before showing a view");
		}
		FxViewLoader.LoadedView loaded = viewLoader.loadWithController(view.fxmlPath());
		double width = stage.getWidth() > 0 ? stage.getWidth() : 980;
		double height = stage.getHeight() > 0 ? stage.getHeight() : 640;
		Scene scene = sceneFactory.create(loaded.root(), width, height);
		UiStyles.apply(scene);
		Responsive.apply(scene);
		stage.setScene(scene);
		stage.setTitle(i18n.get("app.title"));
		// Only commit the navigation once the new screen actually exists, so a failed
		// FXML load cannot leave reload() pointing at a view that was never shown.
		UiLifecycle previous = currentController;
		currentController = loaded.controller() instanceof UiLifecycle lifecycle ? lifecycle : null;
		currentView = view;
		if (previous != null) {
			previous.dispose();
		}
		log.debug("Showing view {}", view);
	}

	/** Re-renders the current root, used after a language change. */
	public void reload() {
		show(currentView);
	}

	public View currentView() {
		return currentView;
	}
}
