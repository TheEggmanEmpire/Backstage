package com.eggman.backstage.ui.components

import com.eggman.backstage.privileged.PrivilegeProviders
import com.eggman.backstage.privileged.ShizukuSetup
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivilegeManagerButtonTest {
    @Test fun linksToShizukuNextWithItsOwnIcon() {
        assertEquals("Shizuku Next", PrivilegeProviders.SHIZUKU_NEXT)
        assertEquals("https://github.com/rushiranpise/Shizuku-Next", PrivilegeProviders.SHIZUKU_NEXT_DOWNLOAD)
        assertEquals(PrivilegeProviders.SHIZUKU_NEXT_DOWNLOAD, ShizukuSetup.DOWNLOAD_URL)
        assertEquals("https://raw.githubusercontent.com/rushiranpise/Shizuku-Next/", PrivilegeManagerIcon.URL.substringBefore("HEAD"))
    }
}
