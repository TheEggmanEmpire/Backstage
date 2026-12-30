package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.ui.StatusText

/** What the chat's title row says next to the app's name (pure, unit-tested). */
object ChatTitle {
    /**
     * What the task of this chat is doing while it is active (queued, running, paused, waiting for the user), or null. A
     * finished task has its result in the transcript and in Task history, never in the title of the chat that follows.
     */
    fun status(state: AgentState, threadId: String): String? {
        return if (StatusText.isActive(ChatTasks.shown(state, threadId))) StatusText.line(state) else null
    }
}
