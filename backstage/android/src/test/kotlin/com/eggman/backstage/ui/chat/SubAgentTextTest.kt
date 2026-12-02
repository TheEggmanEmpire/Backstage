package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.agent.api.SubAgentStatus.FAILED
import com.eggman.backstage.agent.api.SubAgentStatus.RUNNING
import com.eggman.backstage.agent.api.SubAgentStatus.STOPPED
import com.eggman.backstage.agent.api.SubAgentStatus.SUCCEEDED
import com.eggman.backstage.agent.api.SubAgentStatus.WAITING
import com.eggman.backstage.agent.api.SubAgentView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubAgentTextTest {

    @Test fun labelsEveryStatus() {
        assertEquals("Working", SubAgentText.statusLabel(RUNNING, screen = true))
        assertEquals("Waiting", SubAgentText.statusLabel(WAITING, screen = false))
        assertEquals("Waiting for the screen", SubAgentText.statusLabel(WAITING, screen = true))
        assertEquals("Done", SubAgentText.statusLabel(SUCCEEDED, screen = false))
        assertEquals("Failed", SubAgentText.statusLabel(FAILED, screen = false))
        assertEquals("Stopped", SubAgentText.statusLabel(STOPPED, screen = false))
    }

    @Test fun headlineGroupsStatusesAndOmitsEmptyGroups() {
        assertEquals("Subagents · 2 working, 1 done", SubAgentText.headline(listOf(
            view(SUCCEEDED), view(RUNNING), view(RUNNING),
        )))
        assertEquals("Subagents · 1 waiting, 1 failed, 1 stopped", SubAgentText.headline(listOf(
            view(STOPPED), view(FAILED), view(WAITING),
        )))
    }

    @Test fun emptyHeadlineShowsOnlyTitle() {
        assertEquals("Subagents", SubAgentText.headline(emptyList()))
    }

    @Test fun notificationCountsRunningAndWaitingSubagents() {
        assertEquals("2 subagents working", SubAgentText.notificationLine(listOf(
            view(RUNNING), view(WAITING), view(SUCCEEDED),
        )))
        assertEquals("1 subagent working", SubAgentText.notificationLine(listOf(view(WAITING))))
    }

    @Test fun notificationIsAbsentWithoutActiveSubagents() {
        assertNull(SubAgentText.notificationLine(emptyList()))
        assertNull(SubAgentText.notificationLine(listOf(view(SUCCEEDED), view(FAILED), view(STOPPED))))
    }

    @Test fun finishedDetailPrefersResult() {
        assertEquals("Found 3 files", SubAgentText.detailLine(
            view(FAILED).copy(result = "  Found\n3\tfiles  ", lastAction = "Search"),
        ))
    }

    @Test fun activeDetailPrefersLastAction() {
        assertEquals("Search folders", SubAgentText.detailLine(
            view(RUNNING).copy(result = "Partial result", lastAction = " Search\r\n folders "),
        ))
    }

    @Test fun blankFinishedResultFallsBackToLastAction() {
        assertEquals("Open folder", SubAgentText.detailLine(
            view(STOPPED).copy(result = " \t ", lastAction = "Open\u00a0\u00a0folder"),
        ))
    }

    @Test fun missingOrBlankActionFallsBackToTask() {
        assertEquals("Find reports", SubAgentText.detailLine(view(RUNNING)))
        assertEquals("Find reports", SubAgentText.detailLine(view(WAITING).copy(lastAction = " \n ")))
    }

    private fun view(status: SubAgentStatus) = SubAgentView(
        id = "worker",
        name = "Finder",
        color = 0xFF176B9F.toInt(),
        task = "  Find\n  reports ",
        status = status,
        screen = false,
    )
}
