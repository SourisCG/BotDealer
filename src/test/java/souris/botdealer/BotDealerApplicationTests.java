/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer;

import java.util.concurrent.ScheduledExecutorService;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import souris.botdealer.config.AssetSeeder;
import souris.botdealer.config.BundledAssets;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.net.HttpFetcher;
import souris.botdealer.security.SecretService;
import souris.botdealer.security.SecretStore;
import souris.botdealer.security.TokenValidator;
import souris.botdealer.settings.AppSettingsService;
import souris.botdealer.settings.ResetService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
class BotDealerApplicationTests {

	@Autowired
	private ApplicationContext context;

	@Test
	void contextLoads() {
		assertNotNull(context.getBean(ObjectMapper.class));
		assertNotNull(context.getBean(ScheduledExecutorService.class));
		assertNotNull(context.getBean(BundledAssets.class));
		assertNotNull(context.getBean(AssetSeeder.class));
		assertNotNull(context.getBean(SecretStore.class));
		assertEquals("encrypted-file", context.getBean(SecretStore.class).id());
		assertNotNull(context.getBean(SecretService.class));
		assertNotNull(context.getBean(TokenValidator.class));
		assertNotNull(context.getBean(HttpFetcher.class));
		assertNotNull(context.getBean(I18nService.class));
		assertNotNull(context.getBean(AppSettingsService.class));
		assertNotNull(context.getBean(ResetService.class));
	}
}
