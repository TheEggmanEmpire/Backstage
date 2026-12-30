package com.eggman.backstage.robolectric

import android.graphics.Bitmap
import com.eggman.backstage.tools.LinuxImages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinuxImagesRobolectricTest {
    private fun picture(w: Int, h: Int, format: Bitmap.CompressFormat): ByteArray =
        ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(format, 90, it) }.toByteArray()

    @Test fun smallPicturesStayAsTheyAre() {
        val png = picture(40, 30, Bitmap.CompressFormat.PNG)
        val image = LinuxImages.encode(png)!!
        assertEquals("image/png", image.mediaType)
        assertArrayEquals(png, Base64.getDecoder().decode(image.base64))
        assertEquals(40 to 30, image.width to image.height)
    }

    @Test fun largePicturesAreScaledDown() {
        val image = LinuxImages.encode(picture(4_000, 1_000, Bitmap.CompressFormat.PNG))!!
        assertEquals("image/jpeg", image.mediaType)
        assertTrue("${image.width} x ${image.height}", image.width in 1_000..1_280 && image.height in 250..320)
        assertEquals(4_000 to 1_000, image.displayWidth to image.displayHeight)
    }

    @Test fun webpBecomesAFormatEveryModelReads() {
        val webp = picture(40, 30, Bitmap.CompressFormat.WEBP_LOSSLESS)
        assertEquals("WebP", LinuxImages.type(webp))
        assertEquals("image/jpeg", LinuxImages.encode(webp)!!.mediaType)
    }

    @Test fun damagedPicturesAreRefused() = assertNull(LinuxImages.encode(byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10, 1, 2)))
}
