package org.openstrap.app.ui.glow

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.R
import org.openstrap.app.integrations.FinishedWorkout
import org.openstrap.app.integrations.Integration
import org.openstrap.app.integrations.Link
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.SendResult
import org.openstrap.app.integrations.Sending
import org.openstrap.app.integrations.WorkoutSource
import org.openstrap.app.testing.ComposeRules
import org.openstrap.app.ui.components.FixedList
import org.openstrap.app.ui.root.sendTarget
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sending a workout from its page: the menu's row, then what the page says until it is there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SendWorkoutTest {
    @get:Rule val rules = ComposeRules()
    private val ui get() = rules.compose
    private val platform = object : Integration {
        override val id = "test"
        override val title = R.string.strava_title
        override val link = MutableStateFlow<Link>(Link.On)
        override fun returned(uri: Uri) = Unit
        override fun disconnect() = Unit
        override suspend fun send(workout: FinishedWorkout) = SendResult.Later
    }
    private var sending by mutableStateOf<Sending?>(null)
    private var connected by mutableStateOf(true)
    private var sends = 0

    private fun show() = ui.setContent {
        val targets = FixedList(listOfNotNull(sendTarget(platform, sending, connected) { sends++ }))
        Column {
            WorkoutMenu("", {}, sendTo = targets)
            SendWorkout(targets)
        }
    }

    private fun says(text: String) = ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Whether the menu offers to send it; closes it again. */
    private fun offered(): Boolean {
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Delete workout").assertIsDisplayed()
        return ui.onAllNodes(hasText("Send to Strava") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty()
            .also { Espresso.pressBack() }
    }

    @Test fun `it is sent from the menu, and the page says so only until it is there`() {
        show()
        assertFalse("nothing on the page before it's asked for", says("Strava"))
        ui.onNodeWithContentDescription("More options").performClick()
        ui.onNodeWithText("Send to Strava").performClick()
        assertEquals(1, sends)
        sending = Sending.Waiting()
        ui.onNodeWithText("Sending to Strava").assertIsNotEnabled()
        ui.onNodeWithText("The workout goes to Strava as soon as it can be reached.").assertIsDisplayed()
        assertFalse(offered())
        sending = Sending.Sent("https://example.com/1")
        ui.waitForIdle()
        assertFalse(says("Strava"))
        assertFalse(offered())
    }

    @Test fun `one that goes by itself shows nothing unless it fails`() {
        sending = Sending.Waiting(WorkoutSource.Phone)
        show()
        assertFalse(says("Strava"))
        assertFalse(offered())
        sending = Sending.Failed(SendProblem.Unavailable)
        ui.onNodeWithText("Send to Strava").performClick()
        assertEquals(1, sends)
    }

    @Test fun `each failure says why, and can be sent again`() {
        connected = false
        show()
        for ((problem, why) in mapOf(
            SendProblem.Rejected to "Strava didn't accept this workout.",
            SendProblem.Unavailable to "The workout couldn't be sent to Strava. Try again later.",
            SendProblem.SignedOut to "unstrap isn't connected to Strava. Connect it again on the You page.",
        )) {
            sending = Sending.Failed(problem)
            ui.onNodeWithText(why).assertIsDisplayed()
            ui.onNodeWithText("Send to Strava").performClick()
        }
        assertEquals(3, sends)
    }

    @Test fun `signed out it isn't offered, and signed in again a stopped one is as new`() {
        connected = false
        show()
        assertFalse(offered())
        sending = Sending.Failed(SendProblem.SignedOut)
        connected = true
        ui.waitForIdle()
        assertFalse(says("Strava"))
        assertTrue(offered())
    }
}
