package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.PendingQuestion
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.Fixtures.snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatTasksTest {
    private fun TaskSnapshot.inThread(id: String) = copy(request = request.copy(attachments = mapOf("thread" to id)))

    @Test fun aTaskIsShownInItsOwnChatOnly() {
        val state = AgentState(current = snapshot(status = TaskStatus.RUNNING).inThread("a"))
        assertEquals(state.current, ChatTasks.shown(state, "a"))
        assertNull(ChatTasks.shown(state, "b"))
        assertEquals(state.current, ChatTasks.elsewhere(state, "b"))
        assertNull(ChatTasks.elsewhere(state, "a"))
    }

    @Test fun aFinishedTaskOfAnotherChatIsNowhere() {
        val state = AgentState(current = snapshot(status = TaskStatus.SUCCEEDED).inThread("a"))
        assertNull(ChatTasks.shown(state, "b"))
        assertNull(ChatTasks.elsewhere(state, "b"))
    }

    @Test fun aQuestionWithoutAChatIsShownEverywhere() {
        val asks = snapshot(status = TaskStatus.WAITING_FOR_USER, source = Source.MCP, question = PendingQuestion("Allow?", confirm = true))
        assertEquals(asks, ChatTasks.shown(AgentState(current = asks), "any"))
        val works = AgentState(current = snapshot(status = TaskStatus.RUNNING, source = Source.MCP))
        assertNull(ChatTasks.shown(works, "any"))
        assertNull(ChatTasks.elsewhere(works, "any"))
    }
}
