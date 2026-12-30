package com.eggman.backstage.tools

import com.eggman.backstage.privileged.ShellResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemToolsTest {
    private val ran = mutableListOf<String>()
    private var answer = ShellResult(0, "", "")
    private val change = SystemChangeTool({ ran += it; answer }, { true }, { false }, { setOf("com.eggman.backstage") })
    private fun args(vararg pairs: Pair<String, Any>) = Args(JSONObject(pairs.toMap()))

    @Test fun packageLinesWithEqualsSignsInThePathAreRead() {
        val list = SystemReports.packages("package:/data/app/~~aB==/com.foo-x_Q==/base.apk=com.foo versionCode:42 uid:10123\nnoise\npackage:/system/app/B.apk=com.bar versionCode:1 uid:1000,1001000\n")
        assertEquals(listOf("com.foo", "com.bar"), list.map { it.getString("package") })
        assertEquals("/data/app/~~aB==/com.foo-x_Q==/base.apk", list[0].getString("apk"))
        assertEquals(42L, list[0].getLong("version_code"))
        assertEquals(1000, list[1].getInt("uid"))
    }

    @Test fun packageDetailsBelongToTheAskedPackageAndUser() {
        val dump = """
            |Packages:
            |  Package [com.foo.bar] (1a2b):
            |    versionName=9.9
            |  Package [com.foo] (3c4d):
            |    userId=10123
            |    versionCode=42 minSdk=26 targetSdk=35
            |    versionName=1.2.3
            |    flags=[ SYSTEM HAS_CODE ]
            |    installerPackageName=com.android.vending
            |    lastUpdateTime=2026-12-01 10:00:00
            |    install permissions:
            |      android.permission.INTERNET: granted=true
            |    User 0: ceDataInode=1 installed=true hidden=false suspended=false stopped=true enabled=3 instant=false
            |      runtime permissions:
            |        android.permission.CAMERA: granted=true, flags=[ USER_SET ]
            |        android.permission.READ_CONTACTS: granted=false
            |    User 10: ceDataInode=0 installed=false enabled=0
            |      runtime permissions:
            |        android.permission.CAMERA: granted=false
            |Queries:
            |""".trimMargin()
        val d = SystemReports.packageDetails(dump, "com.foo", 0)!!
        assertEquals("1.2.3", d.getString("version_name"))
        assertEquals(42L, d.getLong("version_code"))
        assertEquals("2026-12-01 10:00:00", d.getString("last_updated"))
        assertFalse(d.getBoolean("enabled"))
        assertTrue(d.getBoolean("stopped") && d.getBoolean("system_app"))
        assertEquals("[\"android.permission.CAMERA\"]", d.getJSONArray("granted_permissions").toString())
        assertEquals("[\"android.permission.READ_CONTACTS\"]", d.getJSONArray("denied_permissions").toString())
        val second = SystemReports.packageDetails(dump, "com.foo", 10)!!
        assertFalse(second.getBoolean("installed"))
        assertEquals(0, second.getJSONArray("granted_permissions").length())
        assertEquals(null, SystemReports.packageDetails(dump, "com.fo", 0))
    }

    @Test fun otherReportsAreParsed() {
        assertEquals("""{"op":"CAMERA","mode":"allow","last_used":"1h2m ago"}""".let(::JSONObject).toString(),
            SystemReports.appOps("Uid mode: COARSE_LOCATION: foreground\nCAMERA: allow; time=+1h2m ago; duration=+3s\nNo operations.")[1].toString())
        assertEquals(listOf("Owner: me", "Work"), SystemReports.users("Users:\n\tUserInfo{0:Owner: me:c13} running\n\tUserInfo{10:Work:1030}").map { it.getString("name") })
        assertEquals(1, SystemReports.addresses("1: lo    inet 127.0.0.1/8 scope host lo\n22: wlan0    inet 192.168.1.5/24 brd x").size)
        assertEquals(85L, SystemReports.fields("Current Battery Service state:\n  AC powered: false\n  level: 85").getLong("level"))
        assertEquals("b=c", SystemReports.settings("a=b=c\nother=1", "a").getString("a"))
        assertEquals(listOf(2, 1), SystemReports.processes("  PID USER RSS NAME\n 1 root 1024 init\n 2 u0_a1 4096 com.foo", null).map { it.getInt("pid") })
    }

    @Test fun everyChangeIsAskedForAndRunsItsFixedCommand() = runBlocking {
        val hooks = RecordingHooks()
        hooks.approve = true
        change.run(TestToolContext(hooks = hooks), args("action" to "grant_permission", "package" to "com.foo", "permission" to "android.permission.CAMERA"))
        assertEquals(listOf("pm grant --user 0 com.foo android.permission.CAMERA"), ran)
        hooks.approve = false
        assertTrue(change.run(TestToolContext(hooks = hooks), args("action" to "wifi", "state" to "off")).isError)
        assertEquals(1, ran.size)
        assertTrue(change.run(TestToolContext(hooks = null), args("action" to "wifi", "state" to "off")).isError)
    }

    @Test fun autoNeverCoversClearingDataOrTasksOfOthers() = runBlocking {
        val auto = SystemChangeTool({ ran += it; answer }, { true }, { true }, { emptySet() })
        val refusing = RecordingHooks().apply { approve = false }
        assertFalse(auto.run(TestToolContext(hooks = refusing), args("action" to "wifi", "state" to "on")).isError)
        assertTrue(auto.run(TestToolContext(hooks = refusing), args("action" to "clear_app_data", "package" to "com.foo")).isError)
        assertEquals(listOf("svc wifi enable"), ran)
    }

    @Test fun argumentsCannotAddCommandsOrTouchProtectedThings() {
        for (bad in listOf(
            args("action" to "force_stop_app", "package" to "com.foo; reboot"), args("action" to "force_stop_app", "package" to "-x"),
            args("action" to "disable_app", "package" to "com.eggman.backstage"), args("action" to "wifi", "state" to "maybe"),
            args("action" to "put_setting", "namespace" to "secure", "key" to "enabled_accessibility_services", "value" to "x"),
            args("action" to "delete_setting", "namespace" to "secure", "key" to "accessibility_enabled"),
            args("action" to "put_setting", "namespace" to "global", "key" to "a b", "value" to "x"),
            args("action" to "put_setting", "namespace" to "global", "key" to "a", "value" to "x\ny"),
            args("action" to "set_app_op", "package" to "com.foo", "op" to "CAMERA", "mode" to "allow; id"),
        )) assertThrows(ToolArgumentException::class.java) { change.change(bad) }
        assertEquals("settings --user 0 put global note 'it'\\''s \$(id)'",
            change.change(args("action" to "put_setting", "namespace" to "global", "key" to "note", "value" to "it's \$(id)")).command)
    }

    @Test fun failuresReportedOnlyInTextAreFailures() = runBlocking {
        answer = ShellResult(0, "Failed\n", "")
        val hooks = RecordingHooks().apply { approve = true }
        assertTrue(change.run(TestToolContext(hooks = hooks), args("action" to "clear_app_data", "package" to "com.foo")).isError)
    }

    @Test fun theQuestionNamesEveryUserButTheMainOne() {
        val changes = listOf(
            arrayOf("action" to "grant_permission", "package" to "com.foo", "permission" to "android.permission.CAMERA"),
            arrayOf("action" to "revoke_permission", "package" to "com.foo", "permission" to "android.permission.CAMERA"),
            arrayOf("action" to "set_app_op", "package" to "com.foo", "op" to "CAMERA", "mode" to "deny"),
            arrayOf("action" to "enable_app", "package" to "com.foo"), arrayOf("action" to "disable_app", "package" to "com.foo"),
            arrayOf("action" to "force_stop_app", "package" to "com.foo"), arrayOf("action" to "clear_app_data", "package" to "com.foo"),
            arrayOf("action" to "put_setting", "namespace" to "secure", "key" to "a", "value" to "1"), arrayOf("action" to "delete_setting", "namespace" to "secure", "key" to "a"),
        )
        for (c in changes) {
            val other = change.change(args(*c, "user" to 10))
            assertTrue(other.question, "Android user 10" in other.question && "--user 10 " in other.command)
            assertFalse("Android user" in change.change(args(*c)).question)
        }
    }
}
