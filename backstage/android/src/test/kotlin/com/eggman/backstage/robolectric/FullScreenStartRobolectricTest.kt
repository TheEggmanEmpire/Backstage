package com.eggman.backstage.robolectric

import android.app.Application
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DesktopHost.Presentation
import com.eggman.backstage.shell.ShellLifecycle
import com.eggman.backstage.surfaces.FakeAgent
import com.eggman.backstage.surfaces.memorySettings
import com.eggman.backstage.testutil.FakeDesktopHost
import com.eggman.backstage.ui.settings.SettingsStores
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** With the Phone chip a new desktop goes to the background, except the full-screen one the user asks for. */
@RunWith(RobolectricTestRunner::class)
class FullScreenStartRobolectricTest {
    private class ListeningHost(val fake: FakeDesktopHost) : DesktopHost by fake {
        val listeners = mutableListOf<DesktopHost.Listener>()
        override fun addListener(listener: DesktopHost.Listener) { listeners += listener }
        override fun removeListener(listener: DesktopHost.Listener) { listeners -= listener }
        fun appears() {
            fake.active = true; fake.presentation = Presentation.FULL
            listeners.toList().forEach { it.onDesktopChanged(fake.geometry(), Presentation.FULL) }
        }
        fun ends() {
            fake.active = false
            listeners.toList().forEach { it.onDesktopChanged(null, Presentation.NONE) }
        }
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val host = ListeningHost(FakeDesktopHost(active = false))

    @Before fun setUp() {
        RoboSupport.resetProcess()
        AgentAccess.override = FakeAgent()
        AgentAccess.hostOverride = host
        SettingsStores.set(memorySettings().apply { onboardingDone = true; defaultTarget = Target.PHONE })
        ShellLifecycle.resetForTests()
        ShellLifecycle.start(app)
        ShellLifecycle.onTargetChosen(Target.PHONE)
    }

    @After fun tearDown() { ShellLifecycle.resetForTests(); RoboSupport.resetProcess() }

    @Test fun onlyTheAskedForDesktopStaysFullScreen() {
        assertTrue(ShellLifecycle.phoneMode.value)
        ShellLifecycle.expectFullScreen()
        host.appears()
        RoboSupport.waitFor(500) { false }
        assertFalse(host.fake.calls.toString(), "present HIDDEN" in host.fake.calls)
        // One start only: the next one follows the rule.
        host.ends()
        host.appears()
        assertTrue(host.fake.calls.toString(), RoboSupport.waitFor { "present HIDDEN" in host.fake.calls })
    }
}
