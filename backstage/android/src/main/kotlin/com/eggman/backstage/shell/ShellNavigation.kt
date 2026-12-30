package com.eggman.backstage.shell

/** What the app's Flutter side opens; its Dart side accepts the same names only. The start screen is the agent's chat. */
enum class ShellPage(val wireName: String) {
    /** The launcher, workspaces, orientation and repair of the desktop. */
    DESKTOP("desktop"),
    /** [DESKTOP], and starts Dextop's own full-screen desktop there. */
    START_DEXTOP("start"),
    LINUX("linux"), SETTINGS("settings");
    companion object {
        const val EXTRA = "com.eggman.backstage.extra.SHELL_PAGE"
        /** With [SETTINGS]: the id of the Dextop settings category to show ([ShellMenu.Entry.id]). */
        const val EXTRA_SECTION = "com.eggman.backstage.extra.SHELL_SECTION"
        fun parse(value: String?): ShellPage? = entries.firstOrNull { it.wireName == value }
    }
}
