package com.eggman.backstage.tools

/** Shell and files of the phone's Linux container. */
object LinuxTools {
    fun all(): List<Tool> = all(LinuxAccess())

    internal fun all(linux: LinuxAccess): List<Tool> {
        val files = LinuxFileMemory()
        return listOf(
            LinuxShellTool(linux), LinuxJobTool(linux), LinuxStatusTool(linux), LinuxListFilesTool(linux), LinuxReadFileTool(linux, files),
            LinuxWriteFileTool(linux, files), LinuxEditFileTool(linux, files), LinuxViewImageTool(linux),
        )
    }
}
