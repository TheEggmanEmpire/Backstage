package com.eggman.backstage.tools

/** The Play build has no shell, OMP or skill-script tools. */
internal object DistributionTools {
    val privileged: Array<Tool> get() = emptyArray()
}
