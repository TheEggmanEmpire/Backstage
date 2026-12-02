package com.eggman.backstage.agent

import com.eggman.backstage.a11y.DistributionAccessibility
import com.eggman.backstage.exec.TargetDecision
import com.eggman.backstage.testutil.FakeServices
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.ui.settings.ProviderOptions
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Play build's agent is an assistant: it never reads or operates screens, apps or the desktop. */
class PlayBoundaryTest {
    private val registry = ToolRegistry.default()

    @Test fun readinessNeedsOnlyAnAiProvider() {
        val inputs = ReadinessInputs(
            providerProblem = null, accessibilityEnabled = false, privilegedAvailable = false,
            hostPresent = false, desktopActive = false, directDisplay = true, screenOn = true,
            unlocked = true, sdkInt = 36, accessibilityHost = false, screenlessReason = DistributionAccessibility.status,
        )
        val readiness = ReadinessCheck.compute(inputs)
        assertTrue(readiness.providerConfigured)
        assertTrue(readiness.problems.isEmpty())
        assertNull(ReadinessCheck.unattendedProblem(TargetDecision(null, false, "No screen"), inputs))
        // A desktop host without privilege, the screen off or the phone locked are no problem for a screenless agent.
        val withHost = inputs.copy(hostPresent = true, desktopActive = false, screenOn = false, unlocked = false)
        assertTrue(ReadinessCheck.compute(withHost).problems.isEmpty())
        assertTrue(ReadinessCheck.compute(withHost.copy(desktopActive = true, directDisplay = false)).problems.isEmpty())
    }

    @Test fun thePlayChatAdvertisesNoAppOrScreenOperation() {
        assertFalse(com.eggman.backstage.ui.chat.CHAT_INTRO.contains("desktop"))
        assertTrue(com.eggman.backstage.ui.settings.McpToolChoices.recommended.none { it.first == "get_screen_state" })
        assertTrue(com.eggman.backstage.ui.settings.McpToolChoices.lowLevel.none { it == "tap" || it.startsWith("desktop_") || it == "tap_screen" })
    }

    @Test fun theProductionAvailabilityOffersNoToolThatOperatesTheDevice() {
        val availability = ToolRegistry.Availability.of(FakeServices(), desktop = true, vision = true, planMode = true)
            .copy(phone = true, skills = true, subAgents = true)
        assertFalse(availability.operatesDevice)
        for (listed in listOf(registry.forAgent(availability), registry.forMcp(availability))) {
            val names = listed.map { it.name }.toSet()
            assertTrue(listed.none(ToolRegistry::operatesDevice))
            assertTrue(names.none { it.startsWith("desktop_") })
            assertFalse("launch_app" in names || "open_url" in names || "act_sequence" in names || "tap" in names)
            assertFalse(names.any { it == "adb_command" || it.startsWith("omp_subagent") || it == "run_skill_script" })
        }
        val names = registry.forAgent(availability).map { it.name }.toSet()
        assertTrue(names.containsAll(listOf("web_search", "fetch_url", "create_calendar_event", "set_alarm", "finish")))
        assertTrue(ProviderOptions.all.any { it.id == "CUSTOM" })
        assertTrue(ProviderOptions.all.any { it.id == "CHATGPT" })
    }

    @Test fun thePlayManifestRemovesAllFilesAccessAndHasNoAgentCompanion() {
        val repo = listOf(".", "..", "../..").map { File(it).absoluteFile.normalize() }
            .first { File(it, "backstage/overlay-play/AndroidManifest.play.xml").isFile }
        val manifest = File(repo, "backstage/overlay-play/AndroidManifest.play.xml").readText()
        assertTrue(Regex("""android\.permission\.MANAGE_EXTERNAL_STORAGE"\s+tools:node="remove"""").containsMatchIn(manifest))
        assertFalse("com.eggman.backstage.agent" in manifest)
        val library = File(repo, "backstage/android/src/play/AndroidManifest.xml").readText()
        val subtype = library.substringAfter("PROPERTY_SPECIAL_USE_FGS_SUBTYPE").substringBefore("/>")
        assertTrue(subtype, "On-device AI assistant" in subtype && "tools:replace" in subtype)
        assertFalse(subtype, "automation" in subtype)
    }
}
