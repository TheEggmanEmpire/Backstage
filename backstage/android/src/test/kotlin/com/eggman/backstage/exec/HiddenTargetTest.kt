package com.eggman.backstage.exec

import com.eggman.backstage.agent.TaskTools
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.CurrentTarget
import com.eggman.backstage.tools.ToolRegistry
import org.junit.Assert.*
import org.junit.Test

class HiddenTargetTest {
    private val available = TargetContext(
        Target.AUTO, Target.DESKTOP, Source.CHAT, "", true, true, true, true, hiddenAvailable = true,
    )

    @Test fun routesHiddenWordingAndDefaultsWhileKeepingBackgroundOnDesktop() {
        for (default in listOf(Target.DESKTOP, Target.AUTO, Target.HIDDEN)) {
            for (text in listOf("on a per-app screen", "in per app screens", "on a hidden screen", "on an invisible screen", "auf einem versteckten Bildschirm", "use hidden screens")) {
                val context = available.copy(defaultTarget = default, prompt = text)
                assertEquals(TargetKind.HIDDEN, TargetResolver.resolve(context).kind)
                assertFalse(TargetResolver.phoneAllowed(context))
                assertEquals(Target.HIDDEN, CurrentTarget.forMessage(default, text))
            }
        }
        assertEquals(Target.HIDDEN, CurrentTarget.forMessage(Target.AUTO, "Keep my phone screen free and use a hidden screen"))
        assertEquals(TargetKind.DESKTOP, TargetResolver.resolve(available.copy(prompt = "in the background")).kind)
        assertEquals(TargetKind.HIDDEN, TargetResolver.resolve(available.copy(defaultTarget = Target.HIDDEN)).kind)
    }

    @Test fun aMessageNamingThePhoneLeavesAHiddenConversation() {
        val local = available.copy(defaultTarget = Target.AUTO, conversationTarget = TargetKind.HIDDEN)
        assertTrue(TargetResolver.wantsHidden(local))
        assertTrue(TargetResolver.wantsHidden(local.copy(hiddenAvailable = false)))
        val moved = local.copy(prompt = "open it on my phone")
        assertFalse(TargetResolver.wantsHidden(moved))
        assertEquals(TargetKind.PHONE, TargetResolver.resolve(moved).kind)
        assertTrue(TargetResolver.phoneAllowed(moved))
        assertNull(TargetResolver.resolve(moved.copy(source = Source.MCP)).kind)
        assertFalse(TargetResolver.phoneAllowed(moved.copy(source = Source.MCP)))
    }

    @Test fun hiddenRefusalNeverFallsBackAndRemoteRequestsKeepPhoneGate() {
        for (source in listOf(Source.CHAT, Source.MCP, Source.BROADCAST)) {
            val request = available.copy(requested = Target.HIDDEN, source = source, externalPhoneAllowed = true)
            assertEquals(TargetKind.HIDDEN, TargetResolver.resolve(request).kind)
            assertFalse(TargetResolver.phoneAllowed(request))
            val failure = TargetResolver.resolve(request.copy(hiddenAvailable = false, hiddenProblem = "Unlock the phone."))
            assertNull(failure.kind)
            assertEquals("Unlock the phone.", failure.reason)
        }
    }

    @Test fun hiddenTasksExposeHiddenToolsWithoutDesktopToolsOrPhoneControl() {
        val availability = TaskTools.availability(ToolRegistry.Availability(desktop = true), true, TargetKind.HIDDEN,
            phoneAllowed = false, hiddenAvailable = true)
        assertTrue(availability.hidden)
        assertFalse(availability.desktop)
        assertFalse(availability.phone)
    }
}
