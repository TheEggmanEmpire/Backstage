package com.eggman.backstage.host

import android.content.Context
import android.view.View

/** What the buttons of a popped-out per-app screen do. Main thread. */
interface AppPopupActions {
    /** Whether an agent works on the screen right now; closing it stops the agent too. */
    val agentWorking: Boolean
    /** Whether that is the main agent, whose progress the caption shows. */
    val mainAgentWorking: Boolean
    /** The window goes, the app keeps running on its screen. */
    fun background()
    fun fullScreen()
    fun openApp()
    fun close()
}

/** One floating window. Main thread. */
interface AppPopup {
    fun remove()
}

/** Draws the floating windows with the same controls as the desktop's popup. The Dextop glue sets it. */
fun interface AppPopupFactory {
    /** Shows [content], the live picture of [screen], in a window over other apps. [index] windows are open already. */
    fun open(context: Context, screen: HiddenScreen, content: View, actions: AppPopupActions, index: Int): AppPopup

    companion object {
        @Volatile var current: AppPopupFactory? = null
    }
}
