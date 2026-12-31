package com.aioos.app.vm

object NativeFdHelper {
    init {
        System.loadLibrary("aioos_native")
    }

    external fun clearCloExec(fd: Int): Boolean
}
