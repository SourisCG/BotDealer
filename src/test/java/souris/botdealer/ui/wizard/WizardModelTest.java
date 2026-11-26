/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui.wizard;

import java.math.BigDecimal;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import souris.botdealer.TestTokens;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.security.BotIdentity;
import souris.botdealer.security.SecretService;
import souris.botdealer.security.TokenValidation;
import souris.botdealer.security.TokenValidator;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.settings.MusicEngine;
import souris.botdealer.ui.UiRouter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class WizardModelTest {

	@Test
	void startsWithExpectedDefaults() {
		WizardModel model = new WizardModel();

		assertEquals(0, model.getStep());
		assertNull(model.getLanguage());
		assertEquals("", model.getToken());
		assertNull(model.getTokenValidation());
		assertFalse(model.isSkipToken());
		assertFalse(model.hasValidatedToken());

		assertEquals("chorizo", model.getCurrencySingular());
		assertEquals("chorizos", model.getCurrencyPlural());
		assertEquals("\uD83C\uDF2D", model.getCurrencySymbol());
		assertEquals(new BigDecimal("100"), model.getStartingBalance());
		assertEquals(25, model.getDailyAmount());
		assertEquals(24, model.getDailyCooldownHours());

		assertEquals(MusicEngine.AUTO, model.getMusicEngine());

		assertTrue(model.isTtsEnabled());
		assertEquals("", model.getTtsVoice());
		assertEquals(1.0, model.getTtsSpeed());
	}

	@Test
	void tokenStateTransitionsOnlyConsiderValidDiscordResponsesAsUsable() {
		WizardModel model = new WizardModel();
		model.setToken(null);
		assertEquals("", model.getToken());
		assertFalse(model.hasValidatedToken());

		model.setTokenValidation(TokenValidation.malformed());
		assertFalse(model.hasValidatedToken());

		model.setTokenValidation(TokenValidation.invalid());
		assertFalse(model.hasValidatedToken());

		model.setTokenValidation(TokenValidation.rateLimited());
		assertFalse(model.hasValidatedToken());

		model.setTokenValidation(TokenValidation.networkError("ConnectException"));
		assertFalse(model.hasValidatedToken());

		model.setTokenValidation(TokenValidation.httpError(502));
		assertFalse(model.hasValidatedToken());

		BotIdentity identity = new BotIdentity("123", "botdealer", "BotDealer", "", true);
		model.setToken(TestTokens.FAKE);
		model.setTokenValidation(TokenValidation.valid(identity));
		model.setSkipToken(false);

		assertTrue(model.hasValidatedToken());
		assertEquals(TestTokens.FAKE, model.getToken());
		assertFalse(model.isSkipToken());

		model.setSkipToken(true);
		model.setToken("");
		model.setTokenValidation(null);
		assertTrue(model.isSkipToken());
		assertFalse(model.hasValidatedToken());
	}

	@Test
	void tracksAllSixStepsEconomyMusicAndTtsAndResetsCleanly() {
		WizardModel model = new WizardModel();

		model.setStep(5);
		model.setLanguage(Locale.of("es"));
		model.setToken(TestTokens.FAKE_ALTERNATE);
		model.setTokenValidation(TokenValidation.valid(new BotIdentity("1", "u", "g", "", true)));
		model.setSkipToken(true);
		model.setCurrencySingular("ficha");
		model.setCurrencyPlural("fichas");
		model.setCurrencySymbol("$");
		model.setStartingBalance(new BigDecimal("100000000"));
		model.setDailyAmount(0);
		model.setDailyCooldownHours(168);
		model.setMusicEngine(MusicEngine.YTDLP);
		model.setTtsEnabled(false);
		model.setTtsVoice("es_MX-claude-high");
		model.setTtsSpeed(2.0);

		assertEquals(5, model.getStep());
		assertEquals("es", model.getLanguage().getLanguage());
		assertEquals("ficha", model.getCurrencySingular());
		assertEquals("fichas", model.getCurrencyPlural());
		assertEquals("$", model.getCurrencySymbol());
		assertEquals(new BigDecimal("100000000"), model.getStartingBalance());
		assertEquals(0, model.getDailyAmount());
		assertEquals(168, model.getDailyCooldownHours());
		assertEquals(MusicEngine.YTDLP, model.getMusicEngine());
		assertFalse(model.isTtsEnabled());
		assertEquals("es_MX-claude-high", model.getTtsVoice());
		assertEquals(2.0, model.getTtsSpeed());

		model.setTtsVoice(null);
		assertEquals("", model.getTtsVoice());

		model.reset();

		assertEquals(0, model.getStep());
		assertNull(model.getLanguage());
		assertEquals("", model.getToken());
		assertNull(model.getTokenValidation());
		assertFalse(model.isSkipToken());
		assertFalse(model.hasValidatedToken());
		assertEquals("chorizo", model.getCurrencySingular());
		assertEquals("chorizos", model.getCurrencyPlural());
		assertEquals("\uD83C\uDF2D", model.getCurrencySymbol());
		assertEquals(new BigDecimal("100"), model.getStartingBalance());
		assertEquals(25, model.getDailyAmount());
		assertEquals(24, model.getDailyCooldownHours());
		assertEquals(MusicEngine.AUTO, model.getMusicEngine());
		assertTrue(model.isTtsEnabled());
		assertEquals("", model.getTtsVoice());
		assertEquals(1.0, model.getTtsSpeed());
	}

	@Test
	void wizardModelIsSingletonAndWizardControllerConstructsHeadlessAsPrototype() {
		assertTrue(WizardModel.class.isAnnotationPresent(Component.class));
		assertNull(WizardModel.class.getAnnotation(Scope.class));

		assertTrue(WizardController.class.isAnnotationPresent(Component.class));
		Scope controllerScope = WizardController.class.getAnnotation(Scope.class);
		assertNotNull(controllerScope);
		assertEquals(ConfigurableBeanFactory.SCOPE_PROTOTYPE, controllerScope.value());

		WizardController controller = new WizardController(
			new WizardModel(),
			mock(I18nService.class),
			mock(AppSettingsService.class),
			mock(SecretService.class),
			mock(TokenValidator.class),
			mock(UiRouter.class)
		);
		assertNotNull(controller);
	}
}
