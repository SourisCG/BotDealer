/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.List;
import java.util.OptionalLong;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.springframework.stereotype.Component;
import souris.botdealer.service.discord.DiscordBotService;
import souris.botdealer.service.discord.UiEventBus;
import souris.botdealer.service.discord.UiEvents;

/**
 * Guilds the bot is in, and which one the UI is currently looking at.
 *
 * <p>Shared so that switching from Events to Wallets keeps the same server selected, and
 * refreshed automatically when the bot connects or disconnects.</p>
 */
@Component
public class UiSelectionModel {

	/** One entry of the guild picker. */
	public record GuildChoice(long id, String name) {
		@Override
		public String toString() {
			return name;
		}
	}

	private final ObjectProperty<GuildChoice> selected = new SimpleObjectProperty<>();
	private final ObservableList<GuildChoice> guilds = FXCollections.observableArrayList();
	private final DiscordBotService bot;

	public UiSelectionModel(DiscordBotService bot, UiEventBus uiEvents) {
		this.bot = bot;
		uiEvents.subscribe(event -> {
			if (event instanceof UiEvents.BotStatusChanged) {
				refresh();
			}
		});
		refresh();
	}

	/** Rebuilds the list from the live session, keeping the current selection if possible. */
	public void refresh() {
		List<GuildChoice> choices = bot.guilds().stream()
			.map(guild -> new GuildChoice(guild.getIdLong(), guild.getName()))
			.sorted(java.util.Comparator.comparing(choice -> choice.name()))
			.toList();
		Runnable update = () -> applyChoices(choices);
		if (Platform.isFxApplicationThread()) {
			update.run();
		} else {
			try {
				Platform.runLater(update);
			} catch (IllegalStateException e) {
				// Headless tests and --self-test have no toolkit; still update safely.
				update.run();
			}
		}
	}

	private synchronized void applyChoices(List<GuildChoice> choices) {
		GuildChoice previous = selected.get();
		guilds.setAll(choices);
		GuildChoice stillThere = previous == null ? null : choices.stream()
			.filter(choice -> choice.id() == previous.id())
			.findFirst()
			.orElse(null);
		if (stillThere != null) {
			// The guild is still present but may have been renamed; keep the selection
			// pointing at the fresh record so the picker shows the current name.
			selected.set(stillThere);
		} else {
			selected.set(choices.isEmpty() ? null : choices.get(0));
		}
	}

	public ObservableList<GuildChoice> guilds() {
		return guilds;
	}

	public ObjectProperty<GuildChoice> selectedProperty() {
		return selected;
	}

	public OptionalLong selectedGuildId() {
		GuildChoice choice = selected.get();
		return choice == null ? OptionalLong.empty() : OptionalLong.of(choice.id());
	}

	public boolean hasGuild() {
		return selected.get() != null;
	}
}
