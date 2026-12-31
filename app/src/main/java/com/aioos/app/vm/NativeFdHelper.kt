package com.aioos.app.vm

object NativeFdHelper {
    init {
        System.loadLibrary("aioos_native")
    }

    external fun clearCloExec(fd: Int): Boolean

    /**
     * Spawns argv[0] preserving keepFds across execv and setting LD_PRELOAD.
     * Returns IntArray(2): [pid, stdoutPipeReadFd].
     */
    external fun spawnWithFds(
        argv: Array<String>,
        ldLibraryPath: String?,
        ldPreload: String?,
        keepFds: IntArray
    ): IntArray

    external fun waitForPid(pid: Int): Int

    external fun killPid(pid: Int)
}
