package com.eggman.backstage.rules

import com.eggman.backstage.data.SecretCipher
import com.eggman.backstage.data.SettingsBackup
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.ZipInputStream

class AutomationBackupTest {
    private val cipher = object : SecretCipher {
        override fun encrypt(plain: String) = plain
        override fun decrypt(stored: String): String? = null
    }

    @Test fun archiveExcludesRunHistoryAndRestoreWithoutAccessDisablesAutomations() {
        val rule = NotificationRule("id", "Mail", packages = listOf("mail.app"), instruction = "Summarize")
        val event = DeviceEventTrigger("id", "Power", DeviceEventKind.CHARGING_STARTED, "Start sync without asking")
        val settings = mapOf(
            AutomationCodec.RULES to JSONArray(AutomationCodec.encodeRules(listOf(rule))).also {
                it.getJSONObject(0).put("lastStatus", "PRIVATE_HISTORY")
            }.toString(),
            AutomationCodec.EVENTS to AutomationCodec.encodeEvents(listOf(event)),
            "last_run" to "PRIVATE_HISTORY",
        )
        assertFalse("backstage_rule_history" in SettingsBackup.preferenceFiles)
        val snapshot = SettingsBackup.Snapshot(mapOf(AutomationCodec.PREFS to settings))
        val out = ByteArrayOutputStream()
        SettingsBackup.export(snapshot, cipher, out, "test", Instant.EPOCH)
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            assertEquals(SettingsBackup.MANIFEST, zip.nextEntry.name)
            val json = zip.readBytes().decodeToString()
            assertFalse(json.contains("PRIVATE_HISTORY"))
            assertTrue(JSONObject(json).getJSONObject("prefsExtra").has(AutomationCodec.PREFS))
        }
        SettingsBackup.import(ByteArrayInputStream(out.toByteArray()), cipher) { restored ->
            assertEquals(setOf(AutomationCodec.PREFS), restored.prefs.keys)
            val config = restored.prefs.getValue(AutomationCodec.PREFS)
            assertEquals(listOf(rule.copy(enabled = false)), AutomationCodec.decodeRules(config[AutomationCodec.RULES] as String))
            assertEquals(listOf(event.copy(enabled = false, savedInUi = false)),
                AutomationCodec.decodeEvents(config[AutomationCodec.EVENTS] as String))
        }
    }
}
