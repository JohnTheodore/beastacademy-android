package com.example.beast_academy_apk

enum class SessionMode { RUNNING, PAUSED, SCREEN_OFF, COVERED, CLOSED }

/** Lifecycle and screen reasons to suspend a session. The case cover is owned by [CoverGuard]. */
internal class SessionVisibility(private var screenInteractive: Boolean = true) {
    private var resumed = false
    private var destroyed = false
    val canRun: Boolean get() = resumed && screenInteractive && !destroyed

    fun mode(covered: Boolean) = when {
        destroyed -> SessionMode.CLOSED
        covered -> SessionMode.COVERED
        !screenInteractive -> SessionMode.SCREEN_OFF
        !resumed -> SessionMode.PAUSED
        else -> SessionMode.RUNNING
    }

    fun resume() { if (!destroyed) resumed = true }
    fun pause() { resumed = false }
    fun screenOff() { screenInteractive = false }
    fun screenOn() { if (!destroyed) screenInteractive = true }
    fun destroy() { destroyed = true; resumed = false }
    override fun toString() = "resumed=$resumed screen=$screenInteractive destroyed=$destroyed"
}
