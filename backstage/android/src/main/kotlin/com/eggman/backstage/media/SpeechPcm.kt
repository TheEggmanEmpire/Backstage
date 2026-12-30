package com.eggman.backstage.media

/**
 * Turns decoded 16-bit sound of any rate and channel count into what the speech model hears: one channel at [RATE] Hz.
 * Keeps its place between chunks, so a chunk may end anywhere, even inside a frame. The sound is averaged over the span of
 * each new sample when the rate goes down, which keeps high tones from turning into noise.
 */
class SpeechPcm(private val inputRate: Int, private val channels: Int) {
    init {
        require(inputRate in 4_000..384_000 && channels in 1..32) { "Unsupported sound format: $inputRate Hz, $channels channels" }
    }

    private var rest = ShortArray(0)
    /** Position of the current output sample in input samples, times [RATE]. */
    private var filled = 0L
    private var sum = 0L
    private var last = 0

    /** Takes [count] samples of [samples] and returns 16-bit little-endian mono sound. */
    fun convert(samples: ShortArray, count: Int = samples.size): ByteArray {
        val all = rest + samples.copyOf(count)
        val frames = all.size / channels
        rest = all.copyOfRange(frames * channels, all.size)
        val out = java.io.ByteArrayOutputStream((frames.toLong() * RATE / inputRate * 2 + 4).toInt())
        for (f in 0 until frames) {
            var mono = 0
            for (c in 0 until channels) mono += all[f * channels + c]
            mono /= channels
            // One input sample covers RATE units; one output sample needs inputRate of them.
            var left = RATE.toLong()
            while (filled + left >= inputRate) {
                val used = inputRate - filled
                // Going up, the value moves in a straight line from the last sample to this one.
                val at = if (inputRate < RATE) last + ((mono - last) * (RATE - left + used) / RATE).toInt() else mono
                emit(out, ((sum + at * used) / inputRate).toInt())
                left -= used
                filled = 0
                sum = 0
            }
            sum += mono * left
            filled += left
            last = mono
        }
        return out.toByteArray()
    }

    private fun emit(out: java.io.ByteArrayOutputStream, value: Int) {
        val v = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        out.write(v and 0xff)
        out.write(v shr 8 and 0xff)
    }

    companion object {
        const val RATE = 16_000
    }
}

/** Collects recognised passages with the time each one starts. */
class Transcript {
    private val lines = ArrayList<String>()
    val empty: Boolean get() = lines.isEmpty()

    fun add(startMs: Long, text: String) {
        if (text.isNotBlank()) lines += "[${time(startMs)}] ${text.trim()}"
    }

    override fun toString(): String = lines.joinToString("\n")

    companion object {
        fun time(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
            else "%d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
        }

        /** At most [max] characters, ending at a line. */
        fun cut(text: String, max: Int): String = if (text.length <= max) text else text.take(max).substringBeforeLast('\n')
    }
}
