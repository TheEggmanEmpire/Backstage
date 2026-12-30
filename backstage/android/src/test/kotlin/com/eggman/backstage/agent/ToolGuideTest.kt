package com.eggman.backstage.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolGuideTest {
    private val toolName = Regex("\\b(?:linux|computer|computers|file|files|browser|photo|photos|media|audio|notification|system|trash|omp|adb)_[a-z_]+")

    @Test fun nothingIsSaidWithoutSuchTools() = assertEquals("", ToolGuide.build(setOf("tap", "finish")))

    @Test fun onlyOfferedGroupsAreDescribed() {
        val text = ToolGuide.build(setOf("system_info", "system_change"))
        assertTrue("system_change" in text)
        for (absent in listOf("linux_shell", "adb_command", "omp_subagent", "browser_open", "photos_list", "computer_shell")) assertFalse(absent, absent in text)
    }

    @Test fun everyNamedToolExists() {
        val known = com.eggman.backstage.tools.ToolRegistry.default().tools.map { it.name }.toSet()
        val named = toolName.findAll(ToolGuide.build(known, "Ready")).map { it.value }.toSet()
        assertEquals(emptySet<String>(), named - known)
    }

    @Test fun toolsTheTaskLacksAreNotNamed() {
        val known = com.eggman.backstage.tools.ToolRegistry.default().tools.map { it.name }.toSet()
        for (missing in listOf("adb_command", "create_scheduled_task", "set_alarm", "linux_shell", "system_info", "photos_list", "audio_transcribe", "omp_subagent")) {
            assertTrue(missing, Regex("\\b$missing\\b") in ToolGuide.build(known))
            assertFalse(missing, Regex("\\b$missing\\b") in ToolGuide.build(known - missing - if (missing == "linux_shell") setOf("adb_device_shell") else emptySet()))
        }
    }

    @Test fun thePhoneCommandIsNamedOnlyWhenItWorks() {
        assertTrue("phone list" in ToolGuide.build(setOf("linux_shell"), phoneInLinux = true))
        assertFalse("phone list" in ToolGuide.build(setOf("linux_shell"), phoneInLinux = false))
    }
}
