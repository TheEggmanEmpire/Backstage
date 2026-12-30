package com.eggman.backstage.files

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Reads text files in parts, without holding the whole file. Offsets are bytes, so any part is reached at once. */
object TextFiles {
    /** [text] starts at byte [from] and the next part at [next]; [next] == [size] at the end. */
    data class Part(val text: String, val from: Long, val next: Long, val size: Long)

    fun read(file: File, offset: Long, maxChars: Int): Part = RandomAccessFile(file, "r").use { input ->
        val size = input.length()
        val head = ByteArray(minOf(size, SNIFF).toInt()).also { input.readFully(it) }
        val (charset, mark) = charset(head) ?: throw IOException("${file.name} is not a text file")
        val unit = if (charset == Charsets.UTF_8 || charset == LATIN) 1 else 2
        var from = maxOf(offset, mark.toLong()).coerceAtMost(size)
        if (unit == 2 && (from - mark) % 2 != 0L) from--
        input.seek(from)
        val bytes = ByteArray(minOf(size - from, maxChars.toLong() * if (unit == 2) 2 else 4).toInt()).also { input.readFully(it) }
        // A part may begin inside a character when the offset was not one this function returned.
        var skip = 0
        if (charset == Charsets.UTF_8) while (skip < minOf(3, bytes.size) && bytes[skip].toInt() and 0xC0 == 0x80) skip++
        val decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
        val source = ByteBuffer.wrap(bytes, skip, bytes.size - skip)
        val out = java.nio.CharBuffer.allocate(maxChars)
        // Without "end of input" an incomplete character at the end is left for the next part.
        decoder.decode(source, out, from + bytes.size >= size)
        out.flip()
        Part(out.toString(), from + skip, from + source.position(), size)
    }

    /** The encoding of a file that begins with [head], and the length of its byte order mark; null for binary data. */
    private fun charset(head: ByteArray): Pair<Charset, Int>? {
        fun starts(vararg b: Int) = head.size >= b.size && b.indices.all { head[it].toInt() and 255 == b[it] }
        if (starts(0xEF, 0xBB, 0xBF)) return Charsets.UTF_8 to 3
        if (starts(0xFF, 0xFE)) return Charsets.UTF_16LE to 2
        if (starts(0xFE, 0xFF)) return Charsets.UTF_16BE to 2
        if (starts('%'.code, 'P'.code, 'D'.code, 'F'.code) || head.any { it.toInt() == 0 }) return null
        // The sample may end inside a character: its last bytes do not decide.
        val whole = head.copyOf(maxOf(0, if (head.size < SNIFF) head.size else head.size - 4))
        val utf8 = runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(whole)) }.isSuccess
        if (utf8 || cutOnly(whole)) return Charsets.UTF_8 to 0
        val control = head.count { val c = it.toInt() and 255; c < 32 && c != 9 && c != 10 && c != 13 && c != 12 && c != 27 }
        return if (control * 100 > head.size) null else LATIN to 0
    }

    /** Whether [bytes] is UTF-8 except for a character cut off at its end. */
    private fun cutOnly(bytes: ByteArray): Boolean = (1..3).any { n ->
        bytes.size > n && bytes[bytes.size - n].toInt() and 0xC0 == 0xC0 && bytes.size >= SNIFF - 4 &&
            runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, 0, bytes.size - n)) }.isSuccess
    }

    private const val SNIFF = 65_536L
    private val LATIN: Charset = Charset.forName("windows-1252")
}
