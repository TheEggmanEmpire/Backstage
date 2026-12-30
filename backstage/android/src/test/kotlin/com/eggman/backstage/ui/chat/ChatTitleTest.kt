package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.PendingQuestion
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.Fixtures.snapshot
import com.eggman.backstage.ui.StatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTitleTest {
    private fun of(task: TaskSnapshot?, thread: String = "chat") = ChatTitle.status(AgentState(current = task), thread)

    private fun TaskSnapshot.inThread(id: String) = copy(request = request.copy(attachments = mapOf(AgentControllerImpl.THREAD_KEY to id)))

    @Test fun onlyAnActiveTaskHasAStatus() {
        assertNull(of(null))
        for (status in listOf(TaskStatus.FAILED, TaskStatus.SUCCEEDED, TaskStatus.CANCELLED)) assertNull(status.name, of(snapshot(status = status)))
        val running = snapshot(step = 3, lastAction = "Tap Send")
        for (task in listOf(running, running.copy(paused = true), snapshot(status = TaskStatus.QUEUED),
            snapshot(status = TaskStatus.WAITING_FOR_USER, question = PendingQuestion("Which one?", confirm = false))))
            assertEquals(StatusText.line(AgentState(current = task)), of(task))
    }

    @Test fun aTaskOfAnotherChatIsNotInThisTitle() {
        val task = snapshot(step = 3, lastAction = "Tap Send")
        assertNull(of(task.inThread("other")))
        assertEquals(of(task), of(task.inThread("chat")))
    }

    @Test fun theLiveScreensStandBesideTheChatOnlyInAWideWindow() {
        assertFalse(stageBeside(412f, 915f))
        assertFalse(stageBeside(860f, 950f))
        assertFalse(stageBeside(580f, 950f))
        assertTrue(stageBeside(1000f, 700f))
    }
}
