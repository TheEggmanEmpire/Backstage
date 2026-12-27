package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.HiddenScreenHost.Companion.MAIN_OWNER
import com.eggman.backstage.mcp.MCP_SCREEN_OWNER
import com.eggman.backstage.shell.ShellPresence

/**
 * Which per-app screen each agent works on. An agent has a screen of its own, opened when it needs one, but an app the
 * user already has open is used where it is: the agent then works on the user's screen, which stays the user's.
 * Agents are named by the [HiddenScreen.owner] of their own screen.
 */
class AgentScreens(private val appOn: (HiddenScreen) -> String? = { null }) {
    /** Screens of the user that agents work on. */
    private val borrowed = HashMap<String, HiddenScreen>()
    /** Where each agent was before its last launch chose a screen (null: on its own). */
    private val before = HashMap<String, HiddenScreen?>()
    /** The screen every agent used last: screen owner to agent. */
    private val used = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * The user's screen [agent] works on, or null for its own. Without a choice so far the main agent takes the only
     * one there is; several leave it open which is meant, so nothing is guessed. Throws [IllegalStateException] with
     * what to do then, and when the user closed the screen.
     */
    fun forWork(agent: String, open: List<HiddenScreen>): HiddenScreen? {
        val choices = synchronized(this) {
            // Working on a screen settles the launch that chose it.
            before.remove(agent)
            borrowed[agent]?.let { screen ->
                if (screen.open) return screen
                forget(agent)
                error("The per-app screen you worked on was closed. If the task still needs its app, open it again with launch_app.")
            }
            if (agent != MAIN_OWNER || open.any { it.owner == agent && it.open }) return null
            users(agent, open).also { if (it.size == 1) borrowed[agent] = it.single() }
        }
        // Naming the apps asks the system, so it happens without the lock.
        if (choices.size > 1) error("Several per-app screens are open: ${names(choices)}. Choose the one to work on with launch_app " +
            "(its app's name) or app_screens action use.")
        return choices.firstOrNull()
    }

    /**
     * The user's screen where [agent] opens [packageName], or null for its own: the screen that has the app already.
     * Another app, or a link no installed app is known for (null), never covers the app the user opened there.
     */
    fun forLaunch(agent: String, packageName: String?, open: List<HiddenScreen>): HiddenScreen? {
        // Asks the system, so it happens without the lock.
        val there = open.firstOrNull { screen ->
            packageName != null && HiddenScreenHost.isUsers(screen.owner) && screen.open &&
                screen.tasks()?.any { it.packageName == packageName } == true
        }
        return synchronized(this) {
            before[agent] = borrowed[agent]
            if (there != null && there in users(agent, open)) there.also { borrowed[agent] = it }
            else null.also { borrowed.remove(agent) }
        }
    }

    /** The launch before is settled: one that fails before it chose a screen has nothing to undo. */
    @Synchronized
    fun settleLaunch(agent: String) { before.remove(agent) }

    /** The last launch failed: [agent] stays where it was. True when that is another screen than the launch chose. */
    @Synchronized
    fun undoLaunch(agent: String): Boolean {
        if (agent !in before) return false
        val was = before.remove(agent)?.takeIf { it.open }
        if (was === borrowed[agent]) return false
        if (was == null) borrowed.remove(agent) else borrowed[agent] = was
        used.values.removeAll { it == agent }
        return true
    }

    /** Puts [agent] on the user's screen [name]; false when there is none it may use. */
    @Synchronized
    fun use(agent: String, name: String, open: List<HiddenScreen>): Boolean {
        val screen = users(agent, open).firstOrNull { it.owner.equals(name.trim(), true) } ?: return false
        before.remove(agent)
        borrowed[agent] = screen
        return true
    }

    @Synchronized
    fun worksOn(agent: String, screenOwner: String) {
        used.values.removeAll { it == agent }
        used[screenOwner] = agent
    }

    @Synchronized
    fun forget(agent: String) {
        borrowed.remove(agent)
        before.remove(agent)
        used.values.removeAll { it == agent }
    }

    /** The agent at work on [screenOwner]'s screen right now, or null. Views ask often: it never waits. */
    fun agentAt(screenOwner: String, state: AgentState): String? = used[screenOwner]?.takeIf { agent ->
        when (agent) {
            MCP_SCREEN_OWNER -> true
            // A finished task keeps its screen for a while, also when others wait in the queue.
            MAIN_OWNER -> ShellPresence.runningTarget(state.current) == Target.HIDDEN
            else -> ShellPresence.runningTarget(state.current) != null
        }
    }

    private fun users(agent: String, open: List<HiddenScreen>) = open.filter { screen ->
        HiddenScreenHost.isUsers(screen.owner) && screen.open && borrowed.none { it.key != agent && it.value === screen }
    }

    private fun names(screens: List<HiddenScreen>) = screens.joinToString { "${it.owner} (${appOn(it) ?: "no app"})" }

    companion object {
        /** The device's agents; the screens' views read it to mark where an agent works. */
        val shared = AgentScreens { com.eggman.backstage.tools.HiddenScreensTool.appOn(it) }

        /** Whether an agent works on [screenOwner]'s screen right now. */
        fun working(screenOwner: String): Boolean = agentAt(screenOwner) != null

        fun agentAt(screenOwner: String): String? =
            com.eggman.backstage.entry.AgentAccess.controller()?.state?.value?.let { shared.agentAt(screenOwner, it) }
    }
}
