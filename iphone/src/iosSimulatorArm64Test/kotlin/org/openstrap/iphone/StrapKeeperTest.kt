package org.openstrap.iphone

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.openstrap.protocol.helio.HelioKind
import org.openstrap.straps.pretendhelio.PretendHelio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The whole path with a pretend strap: pair, stay connected, sync when it is time, and come back. */
@OptIn(ExperimentalCoroutinesApi::class)
class StrapKeeperTest {
    private class Memory(val all: MutableMap<String, String> = mutableMapOf()) : Saved {
        override fun get(name: String) = all[name]
        override fun set(name: String, value: String?) { if (value == null) all.remove(name) else all[name] = value }
    }

    /** One start of the app. The strap and what is [saved] outlive it. */
    private class App(test: TestScope, val saved: Memory = Memory(), start: Long = START) {
        private val scope = test.backgroundScope

        /** Ends at the real time, as the sync itself looks at the phone's clock. */
        val now = { start + test.currentTime / 1000 }
        val lines = mutableListOf<String>()
        val bluetooth = PretendBluetooth(scope, { lines += it }, now)
        var holding = 0
        val keeper = StrapKeeper(
            scope, HelioKind,
            PhoneParts(bluetooth, saved, { holding++; var held = true; Awake.Hold { if (held) holding--; held = false } }, { lines += it }, now),
        )
        val state get() = keeper.state.value
        fun pair(key: String = PretendHelio.KEY, onLogin: () -> Unit = {}) = keeper.start(key.hexToByteArray(), onLogin)
    }

    private fun TestScope.wait(time: kotlin.time.Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun pairsSyncsAndShowsHeartRate() = runTest {
        val app = App(this)
        var logins = 0
        app.keeper.setVisible(true)
        app.pair { logins++ }
        runCurrent()
        assertEquals(Stage.LOOKING, app.state.stage)
        wait(10.seconds)
        assertEquals(Stage.CONNECTED, app.state.stage)
        assertEquals(1, logins)
        assertEquals(77, app.state.battery)
        assertEquals("3.27.0.1", app.state.firmware)
        assertNotNull(app.state.bpm)
        val sync = app.state.syncs.single()
        assertEquals(SyncReason.CONNECTED, sync.why)
        assertNull(sync.problem)
        assertFalse(sync.background)
        assertEquals(1440, app.state.dayMinutes)
        assertEquals(0, app.holding, "extra time from iOS never given back")
    }

    @Test
    fun stopsTheHeartRateWithTheAppInTheBackground() = runTest {
        val app = App(this)
        app.keeper.setVisible(true)
        app.pair()
        wait(10.seconds)
        app.keeper.setVisible(false)
        wait(5.seconds)
        assertNull(app.state.bpm)
        app.keeper.setVisible(true)
        wait(5.seconds)
        assertNotNull(app.state.bpm)
        // Opened again a moment after a sync, so there is no second one.
        assertEquals(1, app.state.syncs.size)
    }

    /** The night: nobody touches the phone, and only the strap's sign of life brings the minutes. */
    @Test
    fun aPingSyncsInTheBackground() = runTest {
        val app = App(this)
        app.pair()
        wait(10.seconds)
        assertEquals(SyncReason.CATCH_UP, app.state.syncs.single().why)
        wait(6.hours)
        assertEquals(1, app.state.syncs.size)
        app.bluetooth.ping()
        wait(10.seconds)
        val night = app.state.syncs.first()
        assertEquals(SyncReason.STRAP_PING, night.why)
        assertTrue(night.background)
        assertNull(night.problem)
        assertEquals(1440, app.state.dayMinutes)
        assertEquals(0, app.holding)
    }

    /** Whichever second of a minute the syncs fall on. */
    @Test
    fun aSecondPingRightAfterSyncsNothing() = runTest {
        for (second in 0..55 step 5) {
            val app = App(this, start = START / 60 * 60 - 60 + second)
            app.pair()
            wait(10.seconds)
            assertEquals(1, app.state.syncs.size)
            app.bluetooth.ping()
            wait(10.seconds)
            assertEquals(1, app.state.syncs.size, "at second $second")
            wait(3.minutes)
            app.bluetooth.ping()
            wait(10.seconds)
            assertEquals(2, app.state.syncs.size, "at second $second")
            app.keeper.forget()
        }
    }

    @Test
    fun comesBackAfterHoursOutOfReach() = runTest {
        val app = App(this)
        app.pair()
        wait(5.minutes)
        app.bluetooth.move(near = false)
        wait(7.hours)
        assertEquals(Stage.WAITING, app.state.stage)
        assertNull(app.state.battery)
        app.bluetooth.move(near = true)
        wait(10.seconds)
        assertEquals(Stage.CONNECTED, app.state.stage)
        assertEquals(listOf(SyncReason.CATCH_UP, SyncReason.CATCH_UP), app.state.syncs.map { it.why })
        assertEquals(1440, app.state.dayMinutes)
        // The wish for the strap went to iOS at once, with no wait.
        assertEquals(listOf(0, 0), app.bluetooth.waits)
    }

    @Test
    fun goesOnWhereItWasAfterARestart() = runTest {
        val saved = Memory()
        val first = App(this, saved)
        first.pair()
        wait(10.seconds)
        val minutes = first.state.received.first { it.name == "Minutes" }.records
        // iOS ended the app, and the strap comes back to a new one.
        val second = App(this, saved)
        assertTrue(second.keeper.paired)
        assertEquals(first.state.syncs, second.state.syncs)
        assertEquals(first.state.dayMinutes, second.state.dayMinutes)
        second.keeper.setVisible(true)
        second.pair()
        wait(20.minutes)
        second.keeper.setVisible(false)
        second.keeper.setVisible(true)
        wait(10.seconds)
        assertEquals(Stage.CONNECTED, second.state.stage)
        assertEquals(SyncReason.OPENED, second.state.syncs.first().why)
        assertTrue(second.state.received.first { it.name == "Minutes" }.records in minutes + 15..minutes + 40)
    }

    @Test
    fun aWrongKeyIsNotTriedAgain() = runTest {
        val app = App(this)
        var logins = 0
        app.pair("0".repeat(32)) { logins++ }
        wait(1.hours)
        assertEquals(Stage.REFUSED, app.state.stage)
        assertEquals(0, logins)
        assertEquals(1, app.bluetooth.waits.size)
        assertFalse(app.keeper.paired, "tied to a strap it can't use")
        // The right one afterwards works.
        app.pair { logins++ }
        wait(10.seconds)
        assertEquals(Stage.CONNECTED, app.state.stage)
        assertEquals(1, logins)
    }

    /** A strap that lets go each time must not cost the phone's battery, nor the strap's. */
    @Test
    fun waitsLongerAfterEachConnectionThatEndsAtOnce() = runTest {
        val app = App(this)
        app.pair()
        repeat(7) {
            while (app.state.stage != Stage.CONNECTED) wait(1.seconds)
            app.bluetooth.move(near = false)
            app.bluetooth.move(near = true)
            runCurrent()
        }
        assertEquals(listOf(0, 5, 15, 60, 300, 300, 300), app.bluetooth.waits.take(7))
        while (app.state.stage != Stage.CONNECTED) wait(1.seconds)
        wait(2.minutes)
        app.bluetooth.move(near = false)
        wait(1.seconds)
        assertEquals(0, app.bluetooth.waits.last(), "a connection that held is wanted back at once")
    }

    /** What came before the drop stays, the sync is written down as cut off, and the next connection goes on with it. */
    @Test
    fun aSyncThatIsCutOffIsTriedAgain() = runTest {
        val app = App(this)
        app.keeper.setVisible(true)
        app.pair()
        while (app.state.syncProgress == null) runNext()
        app.bluetooth.move(near = false)
        wait(1.seconds)
        assertEquals("The connection ended", app.state.syncs.single().problem)
        assertEquals(Stage.WAITING, app.state.stage)
        assertNull(app.state.syncProgress)
        assertEquals(0, app.holding)
        app.bluetooth.move(near = true)
        wait(20.seconds)
        assertNull(app.state.syncs.first().problem)
        assertEquals(1440, app.state.dayMinutes)
    }

    private fun TestScope.runNext() = advanceTimeBy(1)

    @Test
    fun waitsForBluetoothAndSaysSo() = runTest {
        val app = App(this)
        app.pair()
        wait(5.minutes)
        app.bluetooth.state.value = BluetoothState.OFF
        app.bluetooth.move(near = false)
        wait(1.minutes)
        assertEquals(Stage.NO_BLUETOOTH, app.state.stage)
        assertEquals(BluetoothState.OFF, app.state.bluetooth)
        app.bluetooth.state.value = BluetoothState.ON
        app.bluetooth.move(near = true)
        wait(10.seconds)
        assertEquals(Stage.CONNECTED, app.state.stage)
    }

    @Test
    fun forgettingLeavesNothing() = runTest {
        val app = App(this)
        app.pair()
        wait(10.seconds)
        app.keeper.forget()
        wait(1.hours)
        assertEquals(Stage.NO_STRAP, app.state.stage)
        assertTrue(app.state.received.isEmpty() && app.state.syncs.isEmpty())
        assertFalse(app.keeper.paired)
        assertEquals(emptyMap(), app.saved.all)
        assertEquals(1, app.bluetooth.waits.size, "it connected again")
    }

    private companion object {
        val START = Clock.System.now().epochSeconds
    }
}
