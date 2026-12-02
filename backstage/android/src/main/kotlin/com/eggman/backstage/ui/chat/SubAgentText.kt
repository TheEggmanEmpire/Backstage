package com.eggman.backstage.ui.chat

import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.agent.api.SubAgentView

object SubAgentText {
    private val whitespace = Regex("[\\s\\p{Z}\u0085]+")

    fun statusLabel(status: SubAgentStatus, screen: Boolean): String = when (status) {
        SubAgentStatus.RUNNING -> "Working"
        SubAgentStatus.WAITING -> if (screen) "Waiting for the screen" else "Waiting"
        SubAgentStatus.ASKING -> "Needs you"
        SubAgentStatus.SUCCEEDED -> "Done"
        SubAgentStatus.FAILED -> "Failed"
        SubAgentStatus.STOPPED -> "Stopped"
    }

    fun headline(subAgents: List<SubAgentView>): String {
        val counts = subAgents.groupingBy { it.status }.eachCount()
        val groups = SubAgentStatus.entries.mapNotNull { status ->
            counts[status]?.let { "$it ${statusLabel(status, screen = false).lowercase()}" }
        }
        return if (groups.isEmpty()) "Subagents" else "Subagents · ${groups.joinToString(", ")}"
    }

    fun notificationLine(subAgents: List<SubAgentView>): String? = when (val count = subAgents.count { !it.status.finished }) {
        0 -> null
        1 -> "1 subagent working"
        else -> "$count subagents working"
    }

    fun detailLine(view: SubAgentView): String {
        val detail = view.result?.takeIf { view.status.finished && it.isNotBlank() }
            ?: view.lastAction?.takeIf { it.isNotBlank() }
            ?: view.task
        return detail.replace(whitespace, " ").trim()
    }
}
