package com.eggman.backstage.tools

internal object DistributionTools {
    val privileged: Array<Tool>
        get() = arrayOf(AdbCommandTool(), OmpSubagentTool(), OmpSubagentStatusTool(), OmpSubagentCancelTool())
}
