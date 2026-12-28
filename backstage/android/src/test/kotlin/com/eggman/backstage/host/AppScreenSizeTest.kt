package com.eggman.backstage.host

import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppScreenSizeTest {
    @Test fun aScreenKeepsItsSizeInDpWhenItsPixelsAreLimited() {
        for (size in AppScreenSize.entries.filter { it.widthDp > 0 }) for (dpi in listOf(320, 420, 640)) {
            val g = HiddenScreenPolicy.geometryOf(3, size.widthDp, size.heightDp, dpi)
            assertTrue(minOf(g.width, g.height) <= 1080 && maxOf(g.width, g.height) <= 2560)
            assertEquals("${size.name} at $dpi", size.widthDp.toFloat(), g.width * 160f / g.densityDpi, 5f)
            assertEquals("${size.name} at $dpi", size.heightDp.toFloat(), g.height * 160f / g.densityDpi, 8f)
        }
        val landscape = HiddenScreenPolicy.geometryOf(3, 1280, 800, 420)
        assertTrue(landscape.width > landscape.height)
    }

    @Test fun settingsKeepTheChoiceAndLimitCustomSizes() {
        val settings = Settings(MemoryStore())
        assertEquals(AppScreenSize.PHONE, settings.appScreenSize)
        assertEquals(AppPopupSize.LAST, settings.appPopupSize)
        settings.appScreenSize = AppScreenSize.CUSTOM
        settings.appPopupSize = AppPopupSize.LARGE
        settings.appScreenWidthDp = 10
        settings.appScreenHeightDp = 9000
        assertEquals(AppScreenSize.CUSTOM, settings.appScreenSize)
        assertEquals(AppPopupSize.LARGE, settings.appPopupSize)
        assertEquals(240 to 1920, settings.appScreenWidthDp to settings.appScreenHeightDp)
    }

    @Test fun aTallPopupFollowsSidewaysAndUpwardDrags() {
        assertEquals(300, AppPopupResize.width(200, 400, 100f, 0f))
        assertEquals(300, AppPopupResize.width(200, 400, 0f, 200f))
        assertEquals(150, AppPopupResize.width(200, 400, -50f, 0f))
        assertEquals(150, AppPopupResize.width(200, 400, 0f, -100f))
        assertEquals(200, AppPopupResize.width(200, 400, 0f, 0f))
        // No jump where one direction overtakes the other.
        assertEquals(301, AppPopupResize.width(300, 300, 30f, -29f))
        assertEquals(299, AppPopupResize.width(300, 300, 30f, -31f))
    }

    private val inner = DeviceScreen(1968, 2184, 420)
    private val outer = DeviceScreen(1080, 2520, 480)

    @Test fun aFoldableOffersItsScreensByName() {
        assertTrue(DeviceScreens.named(listOf(outer)).isEmpty())
        assertEquals(mapOf(AppScreenSize.INNER_SCREEN to inner, AppScreenSize.OUTER_SCREEN to outer), DeviceScreens.named(listOf(outer, inner)))
        val half = DeviceScreen(1500, 2200, 420)
        assertEquals(half, DeviceScreens.named(listOf(half, outer, inner))[AppScreenSize.MIDDLE_SCREEN])
    }

    @Test fun aScreenAtAnotherResolutionReplacesItself() {
        val known = DeviceScreens.merge(DeviceScreens.merge(emptyList(), listOf(outer)), listOf(inner))
        assertEquals(listOf(outer, inner), known)
        assertEquals(known, DeviceScreens.merge(known, listOf(outer)))
        val sharper = DeviceScreen(1440, 3360, 640)
        assertEquals(listOf(inner, sharper), DeviceScreens.merge(known, listOf(sharper)))
        assertEquals(known, DeviceScreens.decode(known.joinToString(",")))
        assertEquals(listOf(inner), DeviceScreens.decode("junk,$inner,0x5@1"))
    }

    @Test fun theInnerScreenKeepsItsShapeAndSizeInDp() {
        val g = HiddenScreenPolicy.geometryOf(3, inner)
        assertEquals(1080, g.width)
        assertEquals(inner.width * 160f / inner.densityDpi, g.width * 160f / g.densityDpi, 5f)
        assertEquals(inner.height * 160f / inner.densityDpi, g.height * 160f / g.densityDpi, 5f)
    }
}
