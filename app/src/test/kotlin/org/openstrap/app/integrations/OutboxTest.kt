package org.openstrap.app.integrations

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.openstrap.app.R
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Workouts on their way to a platform: kept, tried again, and never lost or sent unasked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OutboxTest {
    @get:Rule val folder = TemporaryFolder()

    private class Platform : Integration {
        var result: () -> SendResult = { SendResult.Sent("https://example.com/1") }
        var before: suspend () -> Unit = {}
        val got = mutableListOf<Long>()
        override val id = "test"
        override val title = R.string.strava_title
        override val link = MutableStateFlow<Link>(Link.On)
        override fun returned(uri: Uri) = Unit
        override fun disconnect() = Unit
        override suspend fun send(workout: FinishedWorkout): SendResult {
            got += workout.id
            before()
            return result()
        }
    }

    private val platform = Platform()
    private val queued = mutableListOf<Parcel>()
    private val started = mutableListOf<Parcel>()
    private var read: (Long) -> FinishedWorkout? = { saved[it] }
    private val saved = mutableMapOf(5L to FinishedWorkout(5, 5, 65, 3, "Walk"))
    private val parcel = Parcel("test", 5)

    private fun TestScope.outbox() = Outbox(
        File(folder.root, "deep/sent"), Integrations(listOf(platform)), { read(it) }, { p, anew -> if (anew) started += p else queued += p }, backgroundScope,
        StandardTestDispatcher(testScheduler),
    )

    private fun TestScope.sent() = outbox().also {
        it.send(parcel)
        runCurrent()
    }

    @Test fun `a workout waits, goes once, and is remembered`() = runTest {
        val outbox = sent()
        assertEquals(mapOf(parcel to Sending.Waiting()), outbox.sending.value)
        assertEquals("in place of any earlier try", listOf(parcel), started)
        assertTrue("nothing goes before the queue says so", platform.got.isEmpty())
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertEquals(listOf(5L), platform.got)
        val again = outbox()
        assertNull(again.sending.value)
        again.start()
        runCurrent()
        assertEquals(mapOf(parcel to Sending.Sent("https://example.com/1")), again.sending.value)
        assertTrue("what was sent isn't queued again", queued.isEmpty())
    }

    @Test fun `one left waiting is queued again on the next start`() = runTest {
        sent()
        outbox().start()
        runCurrent()
        assertEquals(listOf(parcel), queued)
    }

    @Test fun `it's tried again until the last try, and can then be sent anew`() = runTest {
        val outbox = sent()
        platform.result = { SendResult.Later }
        assertTrue(outbox.deliver(parcel, lastTry = false))
        platform.result = { error("a bug") }
        assertTrue(outbox.deliver(parcel, lastTry = false))
        assertEquals(Sending.Waiting(), outbox.sending.value?.get(parcel))
        assertFalse(outbox.deliver(parcel, lastTry = true))
        assertEquals(Sending.Failed(SendProblem.Unavailable), outbox.sending.value?.get(parcel))
        platform.result = { SendResult.No(SendProblem.Rejected) }
        outbox.send(parcel)
        runCurrent()
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertEquals(Sending.Failed(SendProblem.Rejected), outbox.sending.value?.get(parcel))
    }

    @Test fun `a workout deleted while it waited doesn't go`() = runTest {
        val outbox = sent()
        saved.clear()
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertTrue(platform.got.isEmpty())
        assertEquals(emptyMap<Parcel, Sending>(), outbox.sending.value)
    }

    @Test fun `a file that can't be read starts empty`() = runTest {
        File(folder.root, "deep").mkdirs()
        File(folder.root, "deep/sent").writeText("[{")
        val outbox = outbox()
        outbox.start()
        runCurrent()
        assertEquals(emptyMap<Parcel, Sending>(), outbox.sending.value)
    }

    @Test fun `a workout that can't be read just then is tried again`() = runTest {
        val outbox = sent()
        read = { error("the disk") }
        assertTrue(outbox.deliver(parcel, lastTry = false))
        read = { saved[it] }
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertEquals(Sending.Sent("https://example.com/1"), outbox.sending.value?.get(parcel))
    }

    @Test fun `signing out stops what waits, so it never goes to the next account`() = runTest {
        val outbox = outbox().also { it.start() }
        outbox.send(parcel)
        outbox.sendNew(listOf(Parcel("test", 6), Parcel("other", 6)), WorkoutSource.Strap)
        runCurrent()
        platform.link.value = Link.Off(LinkProblem.Failed)
        runCurrent()
        assertEquals("the keys may only not be readable just now", Sending.Waiting(), outbox.sending.value?.get(parcel))
        platform.link.value = Link.Off()
        runCurrent()
        platform.link.value = Link.On
        runCurrent()
        assertEquals(
            listOf(Sending.Failed(SendProblem.SignedOut), Sending.Failed(SendProblem.SignedOut), Sending.Waiting(WorkoutSource.Strap)),
            listOf(parcel, Parcel("test", 6), Parcel("other", 6)).map { outbox.sending.value?.get(it) },
        )
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertTrue(platform.got.isEmpty())
    }

    @Test fun `one stopped while it was on its way isn't queued again, but one that got there is known`() = runTest {
        val outbox = outbox()
        val rule = AutoRule("test", WorkoutSource.Phone)
        outbox.sendNew(listOf(parcel), WorkoutSource.Phone)
        platform.before = { outbox.cancel(rule) }
        platform.result = { SendResult.Later }
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertEquals(emptyMap<Parcel, Sending>(), outbox.sending.value)
        outbox.sendNew(listOf(parcel), WorkoutSource.Phone)
        platform.result = { SendResult.Sent("https://example.com/2") }
        assertFalse(outbox.deliver(parcel, lastTry = false))
        assertEquals(Sending.Sent("https://example.com/2"), outbox.sending.value?.get(parcel))
    }

    @Test fun `who sent one is kept, and only those sent by themselves are stopped`() = runTest {
        outbox().sendNew(listOf(parcel, Parcel("test", 6)), WorkoutSource.Phone)
        val again = outbox()
        again.send(Parcel("test", 6))
        runCurrent()
        again.cancel(AutoRule("test", WorkoutSource.Strap))
        assertEquals(2, again.all().size)
        again.cancel(AutoRule("test", WorkoutSource.Phone))
        assertEquals(mapOf(Parcel("test", 6) to Sending.Waiting()), again.all())
    }
}
