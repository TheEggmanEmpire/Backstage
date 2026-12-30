package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.StatusText

/** Which chat the agent's current task belongs to (pure, unit-tested). A chat shows, answers and steers only its own task. */
object ChatTasks {
    /** Sources whose tasks are part of a chat (as the controller's chat sources). */
    private val CHAT_SOURCES = setOf(Source.CHAT, Source.VOICE, Source.WAKE_WORD, Source.OVERLAY, Source.TILE, Source.WIDGET,
        Source.ASSIST, Source.NOTIFICATION, Source.POPUP_CHAT, Source.SHARE)

    fun thread(task: TaskSnapshot): String? = task.request.attachments[AgentControllerImpl.THREAD_KEY]

    /** Whether [task] is shown in the chat [threadId]: it names that chat, or it names none and comes from a chat or asks something. */
    fun belongs(task: TaskSnapshot, threadId: String): Boolean = thread(task)?.let { it == threadId }
        ?: (task.request.source in CHAT_SOURCES || task.status == TaskStatus.WAITING_FOR_USER)

    /** The current task when it belongs to the chat [threadId]. */
    fun shown(state: AgentState, threadId: String): TaskSnapshot? = state.current?.takeIf { belongs(it, threadId) }

    /** The current task when it is active in another chat than [threadId]. */
    fun elsewhere(state: AgentState, threadId: String): TaskSnapshot? =
        state.current?.takeIf { StatusText.isActive(it) && thread(it) != null && !belongs(it, threadId) }
}
