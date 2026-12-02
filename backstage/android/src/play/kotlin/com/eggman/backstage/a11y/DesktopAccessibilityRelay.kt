package com.eggman.backstage.a11y

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import com.eggman.backstage.companion.IDesktopInputCallback
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

object DesktopAccessibilityRelay {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicReference<Session?>()
    private val registrationLock = Any()

    /**
     * Callbacks run on a Binder thread. Key decisions expire at an absolute uptime deadline.
     * The motion consumer owns the event copy and recycles it after use.
     */
    fun attach(
        context: Context,
        onKey: (KeyEvent, Long) -> Boolean,
        onMotion: (MotionEvent) -> Unit,
        onWindowsChanged: (Int) -> Unit,
    ): AutoCloseable {
        CompanionConnection.connect(context)
        val session = Session(onKey, onMotion, onWindowsChanged)
        active.getAndSet(session)?.close()
        session.start()
        return session
    }

    fun setMouseEnabled(enabled: Boolean) {
        active.get()?.mouseEnabled?.value = enabled
    }

    fun windows(displayId: Int): List<Pair<Int, Rect>> = active.get()?.currentRegistration()?.let {
        runCatching {
            it.endpoint.remote.desktopInputWindows(it.callback, displayId).orEmpty().mapNotNull { window ->
                window.bounds?.let { bounds -> window.type to bounds }
            }
        }.getOrNull()
    }.orEmpty()

    fun globalAction(action: Int): Boolean = active.get()?.currentRegistration()?.let {
        runCatching { it.endpoint.remote.desktopInputGlobalAction(it.callback, action) }.getOrDefault(false)
    } ?: false

    private class Session(
        private val onKey: (KeyEvent, Long) -> Boolean,
        private val onMotion: (MotionEvent) -> Unit,
        private val onWindowsChanged: (Int) -> Unit,
    ) : AutoCloseable {
        val mouseEnabled = MutableStateFlow(false)
        @Volatile private var registration: Registration? = null
        private val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                combine(CompanionConnection.state, CompanionConnection.capabilities, mouseEnabled) { _, _, enabled ->
                    enabled
                }.collect { enabled ->
                    synchronized(registrationLock) { reconcile(enabled) }
                }
            } finally {
                synchronized(registrationLock) {
                    val previous = registration
                    registration = null
                    previous?.stop()
                }
            }
        }

        private fun reconcile(mouse: Boolean) {
            if (active.get() !== this) return
            val endpoint = CompanionConnection.desktopEndpoint()
            val previous = registration
            if (endpoint?.remote !== previous?.endpoint?.remote) {
                registration = null
                previous?.stop()
                if (endpoint != null && active.get() === this) {
                    val next = Registration(endpoint)
                    registration = next
                    next.started = runCatching { endpoint.remote.startDesktopInput(next.callback) }.getOrDefault(false)
                    if (!next.started) registration = null
                }
            }
            registration?.syncMouse(mouse)
        }

        fun start() { job.start() }

        fun currentRegistration(): Registration? = registration?.takeIf { it.isActive() }

        override fun close() {
            active.compareAndSet(this, null)
            job.cancel()
        }

        inner class Registration(val endpoint: DesktopCompanionEndpoint) {
            @Volatile var started = false
            private var appliedMouse = false

            fun isActive() = started && active.get() === this@Session && registration === this && endpoint.isCurrent()

            private fun trusted() = isActive() && endpoint.trustedCallback()

            val callback = object : IDesktopInputCallback.Stub() {
                override fun onKey(event: KeyEvent?, deadlineUptimeMs: Long): Boolean {
                    if (event == null || !trusted() || SystemClock.uptimeMillis() >= deadlineUptimeMs) return false
                    return runCatching { this@Session.onKey(event, deadlineUptimeMs) }.getOrDefault(false) &&
                        SystemClock.uptimeMillis() < deadlineUptimeMs && isActive()
                }

                override fun onMotion(event: MotionEvent?) {
                    if (event == null) return
                    try {
                        if (trusted() && mouseEnabled.value) this@Session.onMotion(MotionEvent.obtain(event))
                    } finally {
                        event.recycle()
                    }
                }

                override fun onWindowsChanged(displayId: Int) {
                    if (displayId >= 0 && trusted()) this@Session.onWindowsChanged(displayId)
                }
            }

            fun syncMouse(enabled: Boolean) {
                if (appliedMouse == enabled || !isActive()) return
                if (runCatching { endpoint.remote.setDesktopMouseEnabled(callback, enabled) }.isSuccess) {
                    appliedMouse = enabled
                }
            }

            fun stop() {
                if (started) runCatching { endpoint.remote.stopDesktopInput(callback) }
            }
        }
    }
}
