/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.ui.dialogs;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import souris.botdealer.i18n.I18nService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class EventEditorControllerTest {

	@Test
	void constructsHeadlessAndDeclaresPrototypeSpringComponent() {
		assertTrue(EventEditorController.class.isAnnotationPresent(Component.class));
		Scope scope = EventEditorController.class.getAnnotation(Scope.class);
		assertNotNull(scope);
		assertEquals(ConfigurableBeanFactory.SCOPE_PROTOTYPE, scope.value());

		EventEditorController controller = new EventEditorController(mock(I18nService.class));
		assertNotNull(controller);
	}
}
