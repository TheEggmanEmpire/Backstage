package com.eggman.backstage.robolectric

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import com.eggman.backstage.tools.DeviceAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Which media and contact permissions this build declares and offers in the setup checklist. */
@RunWith(RobolectricTestRunner::class)
class MediaPermissionsRobolectricTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val declared get() = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toSet()

    @Test fun photosAndContactChangesAreNeitherDeclaredNorOffered() {
        val kinds = setOf(DeviceAccess.Kind.PHOTOS, DeviceAccess.Kind.DELETE_CONTACTS)
        assertEquals(emptySet<DeviceAccess.Kind>(), DeviceAccess.supported(app) intersect kinds)
        assertEquals(emptySet<String>(), kinds.flatMap { it.permissions }.toSet() - Manifest.permission.READ_CONTACTS intersect declared)
        assertTrue(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK in declared)
    }
}
