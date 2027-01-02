package org.openstrap.app.ui.glow

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.R
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.Sending
import org.openstrap.app.testing.ComposeRules
import org.openstrap.app.ui.components.FixedList
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The button that sends a workout, through all it can say. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SendWorkoutTest {
    @get:Rule val rules = ComposeRules()
    private val ui get() = rules.compose
    private var sending by mutableStateOf<Sending?>(null)
    private var sends = 0
    private val viewed = mutableListOf<String>()

    private fun show() = ui.setContent {
        val target = SendTarget(R.string.strava_title, sending, onSend = { sends++ }, onView = { viewed += it })
        SendWorkout(FixedList(listOf(target)))
    }

    @Test fun `it sends once, then opens the workout there`() {
        show()
        ui.onNodeWithText("Send to Strava").performClick()
        assertEquals(1, sends)
        sending = Sending.Waiting()
        ui.onNodeWithText("Sending to Strava").assertIsNotEnabled()
        ui.onNodeWithText("The workout goes to Strava as soon as it can be reached.").assertIsDisplayed()
        sending = Sending.Sent("https://example.com/1")
        ui.onNodeWithText("View on Strava").performClick()
        assertEquals(listOf("https://example.com/1"), viewed)
        assertEquals(1, sends)
    }

    @Test fun `each failure says why, and can be sent again`() {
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
}
