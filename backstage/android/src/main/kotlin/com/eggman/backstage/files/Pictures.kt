package com.eggman.backstage.files

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Base64
import com.eggman.backstage.exec.ScreenImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Pictures for the model: upright, at most [MAX_SIDE] pixels long, as JPEG and small enough to be sent. */
object Pictures {
    const val MAX_SIDE = 1_568
    private const val MAX_ORIGINAL = 60L * 1_048_576

    /** Base64 characters of one picture: the agent's engine takes messages of at most 1 MB. */
    const val MAX_CHARS = 700_000

    fun load(file: File, maxChars: Int = MAX_CHARS): ScreenImage {
        if (file.length() > MAX_ORIGINAL) throw IOException("${file.name} is too large for a picture to look at (more than ${MAX_ORIGINAL / 1_048_576} MB)")
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val (width, height) = fit(info.size.width, info.size.height)
                decoder.setTargetSize(width, height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: Exception) {
            throw IOException("${file.name} is not a picture this phone can read")
        }
        return try { encode(bitmap, maxChars) } finally { bitmap.recycle() }
    }

    /** [bitmap] with less quality, then smaller, until it takes at most [maxChars]. */
    fun encode(bitmap: Bitmap, maxChars: Int = MAX_CHARS): ScreenImage {
        var image = encode(bitmap, MAX_SIDE, 82)
        for ((side, quality) in listOf(MAX_SIDE to 60, 1_100 to 60, 768 to 55, 512 to 50)) {
            if (image.base64.length <= maxChars) break
            image = encode(bitmap, side, quality)
        }
        return image
    }

    private fun encode(bitmap: Bitmap, side: Int, quality: Int): ScreenImage {
        val (width, height) = fit(bitmap.width, bitmap.height, side)
        val small = if (width == bitmap.width && height == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, true)
        try {
            // JPEG has no transparency: what is clear becomes white instead of black.
            val solid = if (!small.hasAlpha()) small else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                android.graphics.Canvas(it).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(small, 0f, 0f, null) }
            }
            val out = ByteArrayOutputStream()
            solid.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (solid !== small) solid.recycle()
            return ScreenImage(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), "image/jpeg", width, height, bitmap.width, bitmap.height)
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    internal fun fit(width: Int, height: Int, side: Int = MAX_SIDE): Pair<Int, Int> {
        val longest = maxOf(width, height)
        if (longest <= side) return width to height
        return maxOf(1, (width.toLong() * side / longest).toInt()) to maxOf(1, (height.toLong() * side / longest).toInt())
    }
}
