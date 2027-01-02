package org.openstrap.app.integrations

import android.net.Uri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.openstrap.app.R
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What goes by itself: nothing until it's turned on, never the history, each workout once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoSendTest {
    @get:Rule val folder = TemporaryFolder()

    private val link = MutableStateFlow<Link>(Link.On)
    private val platform = object : Integration {
        override val id = "test"
        override val title = R.string.strava_title
        override val link = this@AutoSendTest.link
        override fun returned(uri: Uri) = Unit
        override fun disconnect() = Unit
        override suspend fun send(workout: FinishedWorkout): SendResult = SendResult.Later
    }

    private var now = 100_000L
    private var synced: Long? = null
    private val ended = mutableListOf<EndedWorkout>()
    private val queued = mutableListOf<Long>()
    private val wakes = mutableListOf<Long>()
    private val syncs = MutableSharedFlow<Unit>()
    private val phone = AutoRule("test", WorkoutSource.Phone)
    private val strap = AutoRule("test", WorkoutSource.Strap)
    private lateinit var outbox: Outbox

    private fun TestScope.autoSend(): AutoSend {
        val io = StandardTestDispatcher(testScheduler)
        val integrations = Integrations(listOf(platform))
        outbox = Outbox(File(folder.root, "sent"), integrations, { FinishedWorkout(it, it, it + 60, 3, "Walk") }, { p, _ -> queued += p.workout }, backgroundScope, io).also { it.start() }
        return AutoSend(
            folder.root, integrations, outbox, { from -> ended.filter { it.end >= from } }, { synced }, { wakes += it },
            backgroundScope, io,
        ) { now }.also {
            it.start(syncs)
            runCurrent()
        }
    }

    private fun TestScope.turnOn(vararg rules: AutoRule) = autoSend().also { auto ->
        rules.forEach { auto.set(it, true) }
        runCurrent()
    }

    private fun phone(id: Long, end: Long) = EndedWorkout(id, end, WorkoutSource.Phone).also { ended += it }
    private fun strap(id: Long, end: Long) = EndedWorkout(id, end, WorkoutSource.Strap).also { ended += it }

    @Test fun `nothing goes until it's turned on, and then only what ends after`() = runTest {
        phone(1, 99_000)
        val auto = autoSend()
        assertEquals(emptyMap<AutoRule, Long>(), auto.rules.value)
        auto.set(phone, true)
        runCurrent()
        phone(2, 100_500)
        strap(3, 100_600)
        now = 200_000
        auto.check()
        assertEquals("not the earlier one, nor the strap's", listOf(2L), queued)
        auto.set(phone, true)
        auto.set(strap, true)
        runCurrent()
        assertEquals("turned on again, it's on since the first time", 100_000L, auto.rules.value?.get(phone))
        strap(4, 200_100)
        now = 300_000
        auto.check()
        assertEquals(listOf(2L, 4L), queued)
    }

    @Test fun `it waits to be trimmed, and wakes for it`() = runTest {
        val auto = turnOn(phone)
        phone(1, 101_000)
        synced = 101_060
        now = 101_100
        auto.saved(1)
        runCurrent()
        assertTrue(queued.isEmpty())
        assertEquals("from when it was saved", listOf(102_000L), wakes)
        now = 101_999
        auto.check()
        assertTrue(queued.isEmpty())
        now = 102_000
        auto.check()
        auto.check()
        assertEquals("once", listOf(1L), queued)
        assertEquals("nothing left to wake for", setOf(102_000L), wakes.toSet())
    }

    @Test fun `it waits for a sync, but not forever`() = runTest {
        val auto = turnOn(phone)
        synced = 100_900
        phone(1, 101_000)
        phone(2, 102_000)
        now = 103_500
        auto.check()
        assertTrue(queued.isEmpty())
        assertEquals("three hours after the first", listOf(111_800L), wakes)
        synced = 101_500
        syncs.emit(Unit)
        runCurrent()
        assertEquals(listOf(1L), queued)
        now = 112_800
        auto.check()
        assertEquals(listOf(1L, 2L), queued)
    }

    @Test fun `a trim or a new name starts the wait over, also after a restart`() = runTest {
        turnOn(phone).also { auto ->
            // Stopped at 103,000 and synced, then trimmed to end long before.
            ended += EndedWorkout(1, 101_000, WorkoutSource.Phone, recordedEnd = 103_000)
            synced = 103_100
            now = 103_800
            auto.saved(1)
            runCurrent()
        }
        val again = autoSend()
        now = 104_699
        again.check()
        assertTrue(queued.isEmpty())
        now = 104_700
        again.check()
        assertEquals(listOf(1L), queued)
    }

    @Test fun `a sync during the workout isn't the one it waits for`() = runTest {
        val auto = turnOn(phone)
        ended += EndedWorkout(1, 101_000, WorkoutSource.Phone, recordedEnd = 103_000)
        synced = 102_000
        now = 104_000
        auto.check()
        assertTrue(queued.isEmpty())
        assertEquals(listOf(103_000L + 3 * 3600), wakes)
    }

    @Test fun `one the person sent already, or that failed, is left alone`() = runTest {
        val auto = turnOn(phone)
        phone(1, 101_000)
        phone(2, 101_000)
        listOf(1L, 2L).forEach { outbox.send(Parcel("test", it)) }
        runCurrent()
        outbox.deliver(Parcel("test", 1), lastTry = true)
        assertEquals(Sending.Failed(SendProblem.Unavailable), outbox.sending.value?.get(Parcel("test", 1)))
        queued.clear()
        now = 200_000
        auto.check()
        assertTrue(queued.isEmpty())
        assertEquals(Sending.Waiting(), outbox.sending.value?.get(Parcel("test", 2)))
    }

    @Test fun `one added over what the strap found and sent isn't sent again`() = runTest {
        val auto = turnOn(phone, strap)
        strap(1, 101_000)
        now = 200_000
        auto.check()
        ended.clear()
        ended += EndedWorkout(2, 101_060, WorkoutSource.Phone, twins = listOf(1))
        auto.check()
        assertEquals(listOf(1L), queued)
    }

    @Test fun `turning it off stops what still waits, but not what the person sent`() = runTest {
        val auto = turnOn(phone)
        phone(1, 101_000)
        now = 200_000
        auto.check()
        outbox.send(Parcel("test", 2))
        auto.set(phone, false)
        runCurrent()
        assertEquals(mapOf(Parcel("test", 2) to Sending.Waiting()), outbox.sending.value)
    }

    @Test fun `workouts a backup brings back don't go`() = runTest {
        val auto = turnOn(phone)
        now = 200_000
        phone(1, 150_000)
        auto.restored()
        auto.check()
        assertTrue(queued.isEmpty())
        phone(2, 200_100)
        now = 300_000
        auto.check()
        assertEquals(listOf(2L), queued)
    }

    @Test fun `keys that can't be read just then leave the switches on`() = runTest {
        val auto = turnOn(phone)
        link.value = Link.Off(LinkProblem.Failed)
        runCurrent()
        assertEquals(setOf(phone), auto.rules.value?.keys)
    }

    @Test fun `the switches are kept, and signing out turns them off`() = runTest {
        turnOn(phone, strap)
        link.value = Link.Loading
        val again = autoSend()
        assertEquals("kept while the sign-in is still being read", setOf(phone, strap), again.rules.value?.keys)
        phone(1, 101_000)
        now = 200_000
        link.value = Link.Off()
        runCurrent()
        link.value = Link.On
        runCurrent()
        again.check()
        assertEquals(emptyMap<AutoRule, Long>(), again.rules.value)
        assertTrue("nothing from before goes after signing in again", queued.isEmpty())
    }

    @Test fun `switches that can't be read are off`() = runTest {
        File(folder.root, "auto").writeText("""[{"to":"test","source":"Watch","since":1}]""")
        assertEquals(emptyMap<AutoRule, Long>(), autoSend().rules.value)
    }
}
