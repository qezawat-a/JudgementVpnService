package com.judgementray.app.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * In-memory ring buffer of sing-box log lines (fed by the service's
 * PlatformInterface.writeLog). The Logs screen observes [version] and takes a
 * [snapshot] when it changes, so heavy debug logging never copies the list per line.
 */
object LogBuffer {
    private const val MAX_LINES = 2000
    private val lines = ArrayDeque<String>(MAX_LINES)
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    private val ansi = Regex("\u001B\\[[;\\d]*m")

    fun append(message: String) {
        val clean = message.replace(ansi, "").trimEnd()
        if (clean.isEmpty()) return
        synchronized(lines) {
            clean.lineSequence().forEach { l ->
                if (lines.size >= MAX_LINES) lines.removeFirst()
                lines.addLast(l)
            }
        }
        _version.value = _version.value + 1
    }

    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }

    fun clear() {
        synchronized(lines) { lines.clear() }
        _version.value = _version.value + 1
    }
}
