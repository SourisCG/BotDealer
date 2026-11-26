/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.audio.AudioModuleConfig;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.SelfUser;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.ObjectProvider;
import souris.botdealer.security.SecretKey;
import souris.botdealer.security.SecretService;
import souris.botdealer.settings.AppSettingKey;
import souris.botdealer.settings.AppSettingsService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DiscordBotServiceTest {

	private SecretService secrets;
	private AppSettingsService settings;
	private ObjectProvider<CommandDispatcher> dispatcherProvider;
	private ObjectProvider<ReadAloudListener> readAloudProvider;
	private UiEventBus uiEvents;
	private List<UiEvents.BotStatusChanged> statusHistory;
	private DiscordBotService service;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		secrets = mock(SecretService.class);
		settings = mock(AppSettingsService.class);
		dispatcherProvider = mock(ObjectProvider.class);
		readAloudProvider = mock(ObjectProvider.class);
		when(dispatcherProvider.getObject()).thenReturn(mock(CommandDispatcher.class));
		when(readAloudProvider.getObject()).thenReturn(mock(ReadAloudListener.class));
		uiEvents = UiEventBus.inlineForTests();
		statusHistory = new ArrayList<>();
		uiEvents.subscribe(event -> {
			if (event instanceof UiEvents.BotStatusChanged changed) {
				statusHistory.add(changed);
			}
		});
		service = new DiscordBotService(secrets, settings, dispatcherProvider, readAloudProvider, uiEvents);
	}

	private static JDABuilder mockBuilder(JDA jdaToReturn) {
		JDABuilder builder = mock(JDABuilder.class);
		when(builder.enableCache(any(CacheFlag.class), any(CacheFlag[].class))).thenReturn(builder);
		when(builder.setActivity(any(Activity.class))).thenReturn(builder);
		when(builder.addEventListeners(any(Object[].class))).thenReturn(builder);
		when(builder.setAudioModuleConfig(any(AudioModuleConfig.class))).thenReturn(builder);
		when(builder.build()).thenReturn(jdaToReturn);
		return builder;
	}

	private static JDA connectedJda() {
		JDA jda = mock(JDA.class);
		SelfUser self = mock(SelfUser.class);
		when(self.getName()).thenReturn("BotDealer");
		when(jda.getSelfUser()).thenReturn(self);
		when(jda.getGuilds()).thenReturn(List.of(mock(Guild.class)));
		when(jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
		return jda;
	}

	@Test
	void botStatusEnumAndBotStartExceptionExposeExpectedMetadata() {
		assertThat(BotStatus.STOPPED.labelKey()).isEqualTo(DiscordMessages.BOT_STATUS_STOPPED);
		assertThat(BotStatus.STARTING.labelKey()).isEqualTo(DiscordMessages.BOT_STATUS_STARTING);
		assertThat(BotStatus.CONNECTED.labelKey()).isEqualTo(DiscordMessages.BOT_STATUS_CONNECTED);
		assertThat(BotStatus.ERROR.labelKey()).isEqualTo(DiscordMessages.BOT_STATUS_ERROR);
		assertThat(BotStatus.CONNECTED.isConnected()).isTrue();
		assertThat(BotStatus.STOPPED.isConnected()).isFalse();
		assertThat(BotStatus.STARTING.isConnected()).isFalse();
		assertThat(BotStatus.ERROR.isConnected()).isFalse();

		Object[] args = new Object[] {"arg1"};
		BotStartException ex = new BotStartException("bot.error.noToken", args);
		args[0] = "mutated";
		assertThat(ex.messageKey()).isEqualTo("bot.error.noToken");
		assertThat(ex.arguments()).containsExactly("arg1");
		ex.arguments()[0] = "mutated2";
		assertThat(ex.arguments()).containsExactly("arg1");
	}

	@Test
	void initialStateIsStoppedAndEmpty() {
		assertThat(service.status()).isEqualTo(BotStatus.STOPPED);
		assertThat(service.lastErrorKey()).isEmpty();
		assertThat(service.isConnected()).isFalse();
		assertThat(service.isVoiceAvailable()).isFalse();
		assertThat(service.jda()).isEmpty();
		assertThat(service.selfUser()).isEmpty();
		assertThat(service.guilds()).isEmpty();
	}

	@Test
	void startWithoutTokenThrowsAndLeavesStatusStopped() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.start())
			.isInstanceOf(BotStartException.class)
			.extracting(e -> ((BotStartException) e).messageKey())
			.isEqualTo(DiscordMessages.BOT_ERROR_NO_TOKEN);

		assertThat(service.status()).isEqualTo(BotStatus.STOPPED);
		assertThat(statusHistory).isEmpty();
	}

	@Test
	@SuppressWarnings("unchecked")
	void startTransitionsStoppedToStartingToConnectedAndIncludesMessageContentOnlyWhenReadAloudEnabled() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		when(settings.getBoolean(AppSettingKey.TTS_READ_ALOUD)).thenReturn(false);
		JDA jda = connectedJda();
		JDABuilder builder = mockBuilder(jda);

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			ArgumentCaptor<Collection<GatewayIntent>> intentsCaptor = ArgumentCaptor.forClass(Collection.class);
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), intentsCaptor.capture()))
				.thenReturn(builder);

			service.start();

			assertThat(intentsCaptor.getValue())
				.contains(GatewayIntent.GUILD_MESSAGES, GatewayIntent.GUILD_VOICE_STATES)
				.doesNotContain(GatewayIntent.MESSAGE_CONTENT);
		}

		assertThat(service.status()).isEqualTo(BotStatus.CONNECTED);
		assertThat(service.lastErrorKey()).isEmpty();
		assertThat(service.isConnected()).isTrue();
		assertThat(service.jda()).contains(jda);
		assertThat(service.selfUser()).isPresent();
		assertThat(service.guilds()).hasSize(1);
		assertThat(statusHistory).containsExactly(
			new UiEvents.BotStatusChanged(BotStatus.STARTING, ""),
			new UiEvents.BotStatusChanged(BotStatus.CONNECTED, ""));

		service.stop();
		statusHistory.clear();
		when(settings.getBoolean(AppSettingKey.TTS_READ_ALOUD)).thenReturn(true);

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			ArgumentCaptor<Collection<GatewayIntent>> intentsCaptor = ArgumentCaptor.forClass(Collection.class);
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), intentsCaptor.capture()))
				.thenReturn(builder);

			service.start();

			assertThat(intentsCaptor.getValue()).contains(GatewayIntent.MESSAGE_CONTENT);
		}
	}

	@Test
	void startWhenAlreadyConnectedThrowsAlreadyRunning() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		JDA jda = connectedJda();
		JDABuilder builder = mockBuilder(jda);

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), anyCollection()))
				.thenReturn(builder);

			service.start();

			assertThatThrownBy(() -> service.start())
				.isInstanceOf(BotStartException.class)
				.extracting(e -> ((BotStartException) e).messageKey())
				.isEqualTo(DiscordMessages.BOT_ERROR_ALREADY_RUNNING);
		}

		assertThat(service.status()).isEqualTo(BotStatus.CONNECTED);
	}

	@Test
	void invalidTokenTransitionsToErrorAndClearsSession() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("bad.token.value"));
		JDABuilder builder = mockBuilder(null);
		when(builder.build()).thenThrow(new InvalidTokenException());

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("bad.token.value"), anyCollection()))
				.thenReturn(builder);

			assertThatThrownBy(() -> service.start())
				.isInstanceOf(BotStartException.class)
				.extracting(e -> ((BotStartException) e).messageKey())
				.isEqualTo(DiscordMessages.BOT_ERROR_INVALID_TOKEN);
		}

		assertThat(service.status()).isEqualTo(BotStatus.ERROR);
		assertThat(service.lastErrorKey()).isEqualTo(DiscordMessages.BOT_ERROR_INVALID_TOKEN);
		assertThat(service.jda()).isEmpty();
		assertThat(statusHistory).containsExactly(
			new UiEvents.BotStatusChanged(BotStatus.STARTING, ""),
			new UiEvents.BotStatusChanged(BotStatus.ERROR, DiscordMessages.BOT_ERROR_INVALID_TOKEN));
	}

	@Test
	void disallowedIntentFailureClassifiesAsIntentError() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		JDABuilder builder = mockBuilder(null);
		when(builder.build()).thenThrow(new IllegalStateException("Disallowed intent requested"));

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), anyCollection()))
				.thenReturn(builder);

			assertThatThrownBy(() -> service.start())
				.isInstanceOf(BotStartException.class)
				.extracting(e -> ((BotStartException) e).messageKey())
				.isEqualTo(DiscordMessages.BOT_ERROR_INTENT);
		}

		assertThat(service.status()).isEqualTo(BotStatus.ERROR);
		assertThat(service.lastErrorKey()).isEqualTo(DiscordMessages.BOT_ERROR_INTENT);
	}

	@Test
	void networkFailureClassifiesAsNetworkError() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		JDABuilder builder = mockBuilder(null);
		when(builder.build()).thenThrow(new RuntimeException(new IOException("Connection timed out")));

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), anyCollection()))
				.thenReturn(builder);

			assertThatThrownBy(() -> service.start())
				.isInstanceOf(BotStartException.class)
				.extracting(e -> ((BotStartException) e).messageKey())
				.isEqualTo(DiscordMessages.BOT_ERROR_NETWORK);
		}

		assertThat(service.status()).isEqualTo(BotStatus.ERROR);
		assertThat(service.lastErrorKey()).isEqualTo(DiscordMessages.BOT_ERROR_NETWORK);
	}

	@Test
	void stopShutsDownJdaAndRestartCyclesSession() {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		JDA first = connectedJda();
		JDA second = connectedJda();
		JDABuilder builder = mockBuilder(first);

		try (MockedStatic<JDABuilder> jdaBuilder = mockStatic(JDABuilder.class)) {
			jdaBuilder.when(() -> JDABuilder.createDefault(eq("fake.token.value"), anyCollection()))
				.thenReturn(builder);

			service.start();
			when(builder.build()).thenReturn(second);
			service.restart();

			verify(first).shutdown();
			assertThat(service.jda()).contains(second);
			assertThat(service.status()).isEqualTo(BotStatus.CONNECTED);

			service.stop();
			verify(second).shutdown();
			assertThat(service.status()).isEqualTo(BotStatus.STOPPED);
			assertThat(service.isVoiceAvailable()).isFalse();
			assertThat(service.jda()).isEmpty();
		}

		// Calling stop again when already stopped is safe and keeps STOPPED.
		service.stop();
		assertThat(service.status()).isEqualTo(BotStatus.STOPPED);
	}

	@Test
	void startAsyncRunsOnVirtualThreadAndHandlesFailureCleanly() throws Exception {
		when(secrets.get(SecretKey.DISCORD_TOKEN)).thenReturn(Optional.of("fake.token.value"));
		when(dispatcherProvider.getObject())
			.thenThrow(new IllegalStateException("Privileged intent is not enabled"));

		CountDownLatch errorReached = new CountDownLatch(1);
		uiEvents.subscribe(event -> {
			if (event instanceof UiEvents.BotStatusChanged changed && changed.status() == BotStatus.ERROR) {
				errorReached.countDown();
			}
		});

		service.startAsync();

		assertThat(errorReached.await(5, TimeUnit.SECONDS)).isTrue();
		assertThat(service.status()).isEqualTo(BotStatus.ERROR);
		assertThat(service.lastErrorKey()).isEqualTo(DiscordMessages.BOT_ERROR_INTENT);
	}
}
