/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.service.tts;

/** One validator for voice identifiers, because they become file and folder names. */
final class VoiceIds {

	private VoiceIds() {
	}

	static boolean isSafe(String id) {
		return id != null
			&& id.matches("[A-Za-z0-9][A-Za-z0-9._-]*")
			&& !id.equals(".")
			&& !id.equals("..");
	}
}
