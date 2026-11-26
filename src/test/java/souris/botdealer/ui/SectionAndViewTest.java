/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SectionAndViewTest {

	@Test
	void sectionValuesHaveUniqueIdsFxmlPathsAndNavLabelKeys() {
		Section[] sections = Section.values();
		assertThat(sections).containsExactly(
			Section.DASHBOARD,
			Section.EVENTS,
			Section.WALLETS,
			Section.MUSIC,
			Section.TTS,
			Section.GUILDS,
			Section.SETTINGS,
			Section.ABOUT
		);

		Set<String> ids = new HashSet<>();
		Set<String> fxmlPaths = new HashSet<>();
		Set<String> labelKeys = new HashSet<>();
		for (Section section : sections) {
			assertThat(section.id()).isNotBlank();
			assertThat(section.fxmlPath()).startsWith("/fxml/sections/").endsWith(".fxml");
			assertThat(section.labelKey()).isEqualTo("nav." + section.id());
			assertThat(Section.class.getResource(section.fxmlPath()))
				.as("FXML resource for %s", section)
				.isNotNull();

			assertThat(ids.add(section.id())).isTrue();
			assertThat(fxmlPaths.add(section.fxmlPath())).isTrue();
			assertThat(labelKeys.add(section.labelKey())).isTrue();
		}
	}

	@Test
	void viewValuesPointToDistinctExistingFxmlResources() {
		assertThat(List.of(View.values())).containsExactly(View.WIZARD, View.SHELL);
		assertThat(View.WIZARD.fxmlPath()).isEqualTo("/fxml/wizard/wizard.fxml");
		assertThat(View.SHELL.fxmlPath()).isEqualTo("/fxml/main-shell.fxml");

		Set<String> paths = new HashSet<>();
		for (View view : View.values()) {
			assertThat(View.class.getResource(view.fxmlPath()))
				.as("FXML resource for %s", view)
				.isNotNull();
			assertThat(paths.add(view.fxmlPath())).isTrue();
		}
	}
}
