package com.kushal.speechtranslator

import java.util.concurrent.CopyOnWriteArrayList

/** Carries log lines and running state from the service to the screen. */
object Bus {
    @Volatile var listener: ((String) -> Unit)? = null
    @Volatile var statusListener: ((Boolean) -> Unit)? = null
    @Volatile var running: Boolean = false
    val history = CopyOnWriteArrayList<String>()

    fun post(line: String) {
        history.add(line)
        while (history.size > 200) history.removeAt(0)
        listener?.invoke(line)
    }

    fun changeRunning(value: Boolean) {
        running = value
        statusListener?.invoke(value)
    }
}
