/*
 * BotDealer - Copyright (C) 2026 Sebastián García - GPL-3.0 (see LICENSE).
 */
package souris.botdealer.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WavWriterTest {

	@TempDir
	Path tempDir;

	@Test
	void writesComplete44BytePcmHeaderAndLittleEndianSamples() throws Exception {
		Path file = tempDir.resolve("nested/dir/tone.wav");
		short[] samples = {Short.MIN_VALUE, -1, 0, 1, 0x1234, Short.MAX_VALUE};
		int sampleRate = 48_000;

		WavWriter.writeMono16(file, samples, sampleRate);

		byte[] bytes = Files.readAllBytes(file);
		assertEquals(44 + samples.length * 2, bytes.length);

		ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		assertEquals("RIFF", new String(bytes, 0, 4, StandardCharsets.US_ASCII));
		assertEquals(36 + samples.length * 2, buf.getInt(4));
		assertEquals("WAVE", new String(bytes, 8, 4, StandardCharsets.US_ASCII));
		assertEquals("fmt ", new String(bytes, 12, 4, StandardCharsets.US_ASCII));
		assertEquals(16, buf.getInt(16));
		assertEquals((short) 1, buf.getShort(20));
		assertEquals((short) 1, buf.getShort(22));
		assertEquals(sampleRate, buf.getInt(24));
		assertEquals(sampleRate * 2, buf.getInt(28));
		assertEquals((short) 2, buf.getShort(32));
		assertEquals((short) 16, buf.getShort(34));
		assertEquals("data", new String(bytes, 36, 4, StandardCharsets.US_ASCII));
		assertEquals(samples.length * 2, buf.getInt(40));

		for (int i = 0; i < samples.length; i++) {
			assertEquals(samples[i], buf.getShort(44 + i * 2), "sample mismatch at index " + i);
		}
	}

	@Test
	void rejectsNullEmptyAndNonPositiveSampleRates() {
		Path out = tempDir.resolve("invalid.wav");
		assertThrows(IOException.class, () -> WavWriter.writeMono16(out, null, 22050));
		assertThrows(IOException.class, () -> WavWriter.writeMono16(out, new short[0], 22050));
		assertThrows(IOException.class, () -> WavWriter.writeMono16(out, new short[] {1}, 0));
		assertThrows(IOException.class, () -> WavWriter.writeMono16(out, new short[] {1}, -22050));
		assertThrows(IOException.class, () -> WavWriter.writeMono16(out, new short[] {1}, Integer.MIN_VALUE));
	}

	@Test
	void avoidsIntegerOverflowWhenComputingByteRateForHighSampleRates() throws Exception {
		Path out = tempDir.resolve("high-rate.wav");
		int sampleRate = 150_000_000;

		WavWriter.writeMono16(out, new short[] {100}, sampleRate);

		ByteBuffer buf = ByteBuffer.wrap(Files.readAllBytes(out)).order(ByteOrder.LITTLE_ENDIAN);
		assertEquals(300_000_000, buf.getInt(28),
			"byteRate must not overflow 32-bit int when multiplying sampleRate by 16 before dividing by 8");
	}

	@Test
	void durationMillisHandlesBoundariesWithoutOverflow() {
		assertEquals(0, WavWriter.durationMillis(1000, 0));
		assertEquals(0, WavWriter.durationMillis(1000, -100));
		assertEquals(0, WavWriter.durationMillis(0, 22050));
		assertEquals(1000, WavWriter.durationMillis(22050, 22050));
		assertEquals(((long) Integer.MAX_VALUE * 1000L) / 16_000L,
			WavWriter.durationMillis(Integer.MAX_VALUE, 16_000));
	}
}
