package com.eggman.backstage.tools

import android.graphics.BitmapFactory
import com.eggman.backstage.exec.A11yExecutorBase
import com.eggman.backstage.exec.ScreenImage
import java.util.Base64

/** Makes a picture file ready for the model. */
internal object LinuxImages {
    private const val KEEP_BYTES = 1_500_000

    fun type(b: ByteArray): String? {
        fun at(i: Int, text: String) = b.size >= i + text.length && text.indices.all { b[i + it] == text[it].code.toByte() }
        return when {
            at(0, "\u0089PNG\r\n") -> "PNG"
            b.size > 3 && b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() && b[2] == 0xff.toByte() -> "JPEG"
            at(0, "RIFF") && at(8, "WEBP") -> "WebP"
            at(0, "GIF87a") || at(0, "GIF89a") -> "GIF"
            else -> null
        }
    }

    /** The picture as it is when it is small, else scaled down as a JPEG. Null when it cannot be decoded. */
    fun encode(bytes: ByteArray): ScreenImage? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        val w = size.outWidth
        val h = size.outHeight
        if (w <= 0 || h <= 0) return null
        val largest = A11yExecutorBase.MAX_IMAGE_SIDE
        val media = when (type(bytes)) { "PNG" -> "image/png"; "JPEG" -> "image/jpeg"; else -> null }
        if (media != null && maxOf(w, h) <= largest && bytes.size <= KEEP_BYTES) return ScreenImage(Base64.getEncoder().encodeToString(bytes), media, w, h, w, h)
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= largest) sample *= 2
        val bitmap = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) }
            catch (_: OutOfMemoryError) { null } ?: return null
        return try { A11yExecutorBase.encode(bitmap, w, h, quality = 85) } finally { bitmap.recycle() }
    }
}
