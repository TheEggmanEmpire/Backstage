package com.eggman.backstage.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class SpeechPcmTest {
    private fun shorts(bytes: ByteArray) = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    private fun tone(hz: Double, rate: Int, seconds: Double, channels: Int = 1) = ShortArray((rate * seconds).toInt() * channels) {
        (sin(2 * PI * hz * (it / channels) / rate) * 10_000).toInt().toShort()
    }
    private fun loudness(s: ShortArray) = sqrt(s.sumOf { it.toDouble() * it } / s.size)
    private fun crossings(s: ShortArray) = s.toList().zipWithNext().count { (a, b) -> a < 0 && b >= 0 }

    @Test fun soundAtTheRightRateIsUnchanged() {
        val s = shortArrayOf(1, -2, 300, Short.MAX_VALUE, Short.MIN_VALUE)
        assertArrayEquals(s, shorts(SpeechPcm(16_000, 1).convert(s)))
    }

    @Test fun channelsAreMixed() {
        assertArrayEquals(shortArrayOf(150, 0), shorts(SpeechPcm(16_000, 2).convert(shortArrayOf(100, 200, -5, 5))))
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE), shorts(SpeechPcm(16_000, 2).convert(shortArrayOf(Short.MIN_VALUE, Short.MIN_VALUE))))
    }

    @Test fun lengthPitchAndLoudnessStayTheSameAtEveryRate() {
        for (rate in listOf(8_000, 11_025, 22_050, 24_000, 44_100, 48_000, 96_000)) for (channels in 1..2) {
            val out = shorts(SpeechPcm(rate, channels).convert(tone(440.0, rate, 1.0, channels)))
            assertTrue("$rate: ${out.size}", abs(out.size - 16_000) <= 2)
            assertTrue("$rate: ${crossings(out)}", abs(crossings(out) - 440) <= 1)
            assertEquals("$rate", 7_071.0, loudness(out), 500.0)
        }
    }

    @Test fun tonesAboveTheHearingOfTheModelGetQuiet() {
        assertTrue(loudness(shorts(SpeechPcm(48_000, 1).convert(tone(15_900.0, 48_000, 1.0)))) < 2_000)
    }

    @Test fun chunksMayEndAnywhere() {
        val s = tone(300.0, 44_100, 0.5, 2)
        val whole = SpeechPcm(44_100, 2).convert(s)
        val pcm = SpeechPcm(44_100, 2)
        var parts = ByteArray(0)
        var at = 0
        var n = 1
        while (at < s.size) { val c = minOf(n, s.size - at); parts += pcm.convert(s.copyOfRange(at, at + c)); at += c; n = n * 3 % 1_001 + 1 }
        assertArrayEquals(whole, parts)
    }

    @Test fun impossibleFormatsAreRefused() {
        listOf(0 to 1, 16_000 to 0, 1_000_000 to 1).forEach { (r, c) -> assertThrows(IllegalArgumentException::class.java) { SpeechPcm(r, c) } }
    }

    @Test fun transcriptMarksTimesAndIsCutAtALine() {
        val t = Transcript()
        t.add(0, " hello there "); t.add(5_000, "  "); t.add(65_000, "again"); t.add(3_725_000, "late")
        assertEquals("[0:00] hello there\n[1:05] again\n[1:02:05] late", t.toString())
        assertEquals("[0:00] hello there", Transcript.cut(t.toString(), 25))
        assertEquals("abc", Transcript.cut("abc", 3))
    }
}
