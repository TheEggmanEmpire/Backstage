package com.eggman.backstage.agent

import com.eggman.backstage.exec.TargetKind
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Without device control the system prompt describes an assistant and never teaches screen or app operation. */
class AssistantPromptTest {
    private fun context(target: TargetKind?, operatesDevice: Boolean) = PromptContext(
        target = target, targetDescription = null, desktopAvailable = true, planMode = true, confirmSensitive = true,
        interactive = true, vision = true, nowMs = 0L, zone = ZoneId.of("UTC"), locale = Locale.ENGLISH,
        customInstructions = "Call me Sam.", memoryDigest = "Likes tea.", operatesDevice = operatesDevice,
        globalInstructions = if (operatesDevice) com.eggman.backstage.data.Settings.DEVICE_GLOBAL_INSTRUCTIONS
            else com.eggman.backstage.data.Settings.ASSISTANT_GLOBAL_INSTRUCTIONS,
    )

    @Test fun theAssistantPromptHasNoScreenOrAppOperation() {
        for (target in listOf(TargetKind.PHONE, TargetKind.DESKTOP, null)) {
            val prompt = SystemPrompt.build(context(target, operatesDevice = false))
            assertTrue(prompt.contains("You cannot open, read or operate apps or the screen."))
            for (word in listOf("Where you act", "act_sequence", "tap", "launch_app", "Screens and windows", "screen_content",
                    "adb_command", "omp_subagent", "desktop_", "Default apps")) {
                assertFalse("$target: $word", prompt.contains(word))
            }
            assertTrue(prompt.contains("Call me Sam.") && prompt.contains("Likes tea.") && prompt.contains("## Plan mode"))
            assertTrue(prompt.contains("call finish(summary, success)"))
        }
    }

    @Test fun theDevicePromptKeepsItsScreenRules() {
        val prompt = SystemPrompt.build(context(TargetKind.PHONE, operatesDevice = true))
        assertTrue(prompt.contains("## Where you act") && prompt.contains("act_sequence"))
    }

    @Test fun theSubagentGuidanceWithoutDeviceControlHasNoScreenRules() {
        assertFalse(SubAgentPrompt.main(operatesDevice = false).contains("screen=true"))
        assertTrue(SubAgentPrompt.main(operatesDevice = true).contains("screen=true"))
        assertTrue(SubAgentPrompt.main(operatesDevice = false).contains("wait_subagents"))
    }
}
