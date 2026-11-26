/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.discord.commands;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import souris.botdealer.domain.Bet;
import souris.botdealer.domain.BetEvent;
import souris.botdealer.domain.BetStatus;
import souris.botdealer.domain.EventStatus;
import souris.botdealer.domain.PayoutMode;
import souris.botdealer.i18n.I18nService;
import souris.botdealer.service.betting.EventQueryService;
import souris.botdealer.service.music.RepeatMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmbedLimitsTest {

	private I18nService i18n;

	@BeforeEach
	void setUp() {
		i18n = new I18nService();
	}

	private static void assertWithinDiscordLimits(MessageEmbed embed) {
		assertThat(embed.isSendable()).isTrue();
		if (embed.getTitle() != null) {
			assertThat(embed.getTitle().length()).isLessThanOrEqualTo(MessageEmbed.TITLE_MAX_LENGTH);
		}
		if (embed.getDescription() != null) {
			assertThat(embed.getDescription().length()).isLessThanOrEqualTo(MessageEmbed.DESCRIPTION_MAX_LENGTH);
		}
		if (embed.getFooter() != null && embed.getFooter().getText() != null) {
			assertThat(embed.getFooter().getText().length()).isLessThanOrEqualTo(MessageEmbed.TEXT_MAX_LENGTH);
		}
		assertThat(embed.getFields().size()).isLessThanOrEqualTo(MessageEmbed.MAX_FIELD_AMOUNT);
		for (MessageEmbed.Field field : embed.getFields()) {
			assertThat(field.getName().length()).isLessThanOrEqualTo(MessageEmbed.TITLE_MAX_LENGTH);
			assertThat(field.getValue().length()).isLessThanOrEqualTo(MessageEmbed.VALUE_MAX_LENGTH);
		}
		assertThat(embed.getLength()).isLessThanOrEqualTo(MessageEmbed.EMBED_MAX_LENGTH_BOT);
	}

	private static AudioTrack track(String title, String author, long lengthMs, long positionMs,
			boolean stream, String artworkUrl) {
		AudioTrack track = mock(AudioTrack.class);
		when(track.getInfo()).thenReturn(new AudioTrackInfo(title, author, lengthMs, "id", stream,
			"https://youtu.be/id", artworkUrl, null));
		when(track.getDuration()).thenReturn(lengthMs);
		when(track.getPosition()).thenReturn(positionMs);
		return track;
	}

	@Test
	void helpEmbedRespectsDiscordLimitsInEnglishAndSpanish() {
		for (Locale locale : List.of(I18nService.ENGLISH, I18nService.SPANISH)) {
			MessageEmbed embed = HelpEmbed.build(i18n, locale);
			assertWithinDiscordLimits(embed);
			assertThat(embed.getFields()).hasSize(6);
		}
	}

	@Test
	void eventEmbedsRenderStatusesDescriptionsAndFormattingHelpers() {
		var opts = List.of(
			new EventQueryService.OptionView(1L, "Red", new BigDecimal("2.00"), new BigDecimal("40.00"), 2,
				new BigDecimal("2.00")),
			new EventQueryService.OptionView(2L, "Blue", new BigDecimal("3.00"), new BigDecimal("10.00"), 1,
				new BigDecimal("3.00")));

		var openView = new EventQueryService.EventView(1L, 100L, "Derby", "Details", PayoutMode.FIXED_ODDS,
			EventStatus.OPEN, Instant.now().plusSeconds(3600), BigDecimal.ZERO, new BigDecimal("50.00"), 3,
			opts, null);
		MessageEmbed openEmbed = EventEmbeds.build(i18n, I18nService.ENGLISH, openView, "chorizos", "$");
		assertWithinDiscordLimits(openEmbed);
		assertThat(openEmbed.getColorRaw()).isEqualTo(0x38A3A5);
		assertThat(openEmbed.getDescription()).isEqualTo("Details");

		var closedView = new EventQueryService.EventView(2L, 100L, "Derby", "", PayoutMode.PARIMUTUEL,
			EventStatus.CLOSED, null, BigDecimal.ZERO, BigDecimal.ZERO, 0, List.of(), null);
		MessageEmbed closedEmbed = EventEmbeds.build(i18n, I18nService.SPANISH, closedView, "chorizos", "$");
		assertWithinDiscordLimits(closedEmbed);
		assertThat(closedEmbed.getColorRaw()).isEqualTo(0xF0A500);

		var settledView = new EventQueryService.EventView(3L, 100L, "Derby", null, PayoutMode.FIXED_ODDS,
			EventStatus.SETTLED, null, BigDecimal.ZERO, new BigDecimal("50.00"), 3, opts, 1L);
		MessageEmbed settledEmbed = EventEmbeds.build(i18n, I18nService.ENGLISH, settledView, "chorizos", "$");
		assertWithinDiscordLimits(settledEmbed);
		assertThat(settledEmbed.getColorRaw()).isEqualTo(0x80ED99);
		assertThat(settledEmbed.getFields()).anyMatch(f -> f.getValue().equals("Red"));

		var cancelledView = new EventQueryService.EventView(4L, 100L, "Derby", "", PayoutMode.PARIMUTUEL,
			EventStatus.CANCELLED, null, BigDecimal.ZERO, BigDecimal.ZERO, 0, opts, null);
		assertThat(EventEmbeds.build(i18n, I18nService.ENGLISH, cancelledView, "chorizos", "$").getColorRaw())
			.isEqualTo(0xC0392B);

		BetEvent event = new BetEvent();
		event.setId(3L);
		event.setTitle("Derby");
		Bet won = new Bet(1L, 3L, 1L, 100L, 1L, new BigDecimal("10.00"), null, BetStatus.WON,
			new BigDecimal("25.00"), Instant.now(), Instant.now());
		Bet refundedNullPayout = new Bet(2L, 3L, 1L, 100L, 1L, new BigDecimal("10.00"), null,
			BetStatus.REFUNDED, null, Instant.now(), Instant.now());
		Bet placed = new Bet(3L, 3L, 1L, 100L, 1L, new BigDecimal("10.00"), null, BetStatus.PLACED,
			null, Instant.now(), null);

		assertThat(EventEmbeds.describeBet(i18n, I18nService.ENGLISH, event, won, "Red", "$")).contains("$ 25.00");
		assertThat(EventEmbeds.describeBet(i18n, I18nService.ENGLISH, event, refundedNullPayout, "Red", "$"))
			.contains("$ 0.00");
		assertThat(EventEmbeds.describeBet(i18n, I18nService.ENGLISH, event, placed, "Red", "$"))
			.doesNotContain("→");
		assertThat(EventEmbeds.describeEvent(i18n, I18nService.ENGLISH, openView, "chorizos"))
			.contains("#1 Derby").contains("50.00 chorizos").contains("2x");
		assertThat(EventEmbeds.isLive(EventStatus.OPEN)).isTrue();
		assertThat(EventEmbeds.isLive(EventStatus.CLOSED)).isTrue();
		assertThat(EventEmbeds.isLive(EventStatus.SETTLED)).isFalse();
		assertThat(EventEmbeds.isLive(EventStatus.CANCELLED)).isFalse();
		assertThat(EventEmbeds.modeLabel(i18n, I18nService.ENGLISH, PayoutMode.PARIMUTUEL)).isNotBlank();
		assertThat(EventEmbeds.amount("$", new BigDecimal("1.235"))).isEqualTo("$ 1.24");
	}

	@Test
	void eventEmbedsSurviveTenMaxLengthOptionsWithin1024CharFieldLimit() {
		List<EventQueryService.OptionView> tenLongOptions = new ArrayList<>();
		for (int i = 1; i <= 10; i++) {
			tenLongOptions.add(new EventQueryService.OptionView(i, ("Option-" + i + "-").concat("A".repeat(110)),
				new BigDecimal("2.50"), new BigDecimal("1000.00"), 5, new BigDecimal("2.50")));
		}
		var view = new EventQueryService.EventView(99L, 100L, "Long Options Event", "Desc",
			PayoutMode.FIXED_ODDS, EventStatus.OPEN, null, BigDecimal.ZERO, new BigDecimal("10000.00"),
			50, tenLongOptions, null);

		MessageEmbed embed = EventEmbeds.build(i18n, I18nService.ENGLISH, view, "chorizos", "$");
		assertWithinDiscordLimits(embed);
	}

	@Test
	void eventEmbedsClampExtremeTitleDescriptionWinnerAndTotalLengthWithinDiscordLimits() {
		var longWinner = new EventQueryService.OptionView(1L, "W".repeat(1500), null,
			new BigDecimal("50.00"), 1, new BigDecimal("2.00"));
		var view = new EventQueryService.EventView(123456L, 100L, "T".repeat(300), "D".repeat(5000),
			PayoutMode.PARIMUTUEL, EventStatus.SETTLED, null, BigDecimal.ZERO, new BigDecimal("50.00"), 1,
			List.of(longWinner), 1L);

		MessageEmbed embed = EventEmbeds.build(i18n, I18nService.ENGLISH, view, "C".repeat(60), "S".repeat(16));
		assertWithinDiscordLimits(embed);
	}

	@Test
	void musicEmbedsRenderNowPlayingDurationAndQueueList() {
		AudioTrack playing = track("Song", "Artist", 3_723_000L, 1_861_500L, false, "https://img/a.png");
		MessageEmbed playingEmbed = MusicEmbeds.nowPlaying(i18n, I18nService.ENGLISH, playing, false, 80,
			RepeatMode.TRACK, 4);
		assertWithinDiscordLimits(playingEmbed);
		assertThat(playingEmbed.getThumbnail()).isNotNull();
		assertThat(playingEmbed.getDescription()).contains("Song").contains("Artist");

		AudioTrack live = track("Stream", "Radio", 0L, 0L, true, "  ");
		MessageEmbed pausedLive = MusicEmbeds.nowPlaying(i18n, I18nService.SPANISH, live, true, 100,
			RepeatMode.OFF, 0);
		assertWithinDiscordLimits(pausedLive);
		assertThat(pausedLive.getThumbnail()).isNull();

		assertThat(MusicEmbeds.formatDuration(-100)).isEqualTo("0:00");
		assertThat(MusicEmbeds.formatDuration(0)).isEqualTo("0:00");
		assertThat(MusicEmbeds.formatDuration(65_000L)).isEqualTo("1:05");
		assertThat(MusicEmbeds.formatDuration(3_723_000L)).isEqualTo("1:02:03");

		assertThat(MusicEmbeds.queueList(i18n, I18nService.ENGLISH, List.of(), 15))
			.isEqualTo(i18n.get(I18nService.ENGLISH, "music.reply.queueEmpty"));

		String truncated = MusicEmbeds.queueList(i18n, I18nService.ENGLISH, List.of(playing, live, playing), 2);
		assertThat(truncated).contains("1. **Song**").contains("2. **Stream**").contains("...and 1 more.");
	}

	@Test
	void musicEmbedsRespectDiscordDescriptionThumbnailAndQueueMessageLimits() {
		AudioTrack hugeTrack = track("T".repeat(3000), "A".repeat(2000), 120_000L, 10_000L, false,
			"https://example.com/" + "x".repeat(2100));
		MessageEmbed hugeEmbed = MusicEmbeds.nowPlaying(i18n, I18nService.ENGLISH, hugeTrack, false, 100,
			RepeatMode.OFF, 1);
		assertWithinDiscordLimits(hugeEmbed);

		AudioTrack badUrlTrack = track("Song", "Artist", 120_000L, 0L, false, "not-a-valid-url");
		MessageEmbed badUrlEmbed = MusicEmbeds.nowPlaying(i18n, I18nService.ENGLISH, badUrlTrack, false, 100,
			RepeatMode.OFF, 0);
		assertWithinDiscordLimits(badUrlEmbed);

		List<AudioTrack> fifteenLongTracks = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			fifteenLongTracks.add(track("LongTrack-" + i + "-" + "X".repeat(180), "Artist", 60_000L, 0L,
				false, null));
		}
		String queueText = MusicEmbeds.queueList(i18n, I18nService.ENGLISH, fifteenLongTracks, 15);
		assertThat(queueText.length()).isLessThanOrEqualTo(Message.MAX_CONTENT_LENGTH);
	}
}
