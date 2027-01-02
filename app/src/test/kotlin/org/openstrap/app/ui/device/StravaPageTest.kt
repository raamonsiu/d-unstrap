package org.openstrap.app.ui.device

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openstrap.app.integrations.Link
import org.openstrap.app.integrations.LinkProblem
import org.openstrap.app.integrations.WorkoutSource
import org.openstrap.app.testing.ComposeRules
import org.openstrap.app.ui.components.GlassHost
import org.openstrap.app.ui.components.LocalGlassHost
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Strava page: the guide while signed out, and the way out while signed in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2400dp")
class StravaPageTest {
    @get:Rule val rules = ComposeRules()
    private val compose get() = rules.compose

    private var link by mutableStateOf<Link>(Link.Off())
    private val copied = mutableListOf<Pair<String, String>>()
    private val connected = mutableListOf<Pair<String, String>>()
    private var disconnects = 0
    private var auto by mutableStateOf(emptySet<WorkoutSource>())

    private fun show() {
        val host = GlassHost()
        compose.setContent {
            CompositionLocalProvider(LocalGlassHost provides host) {
                StravaPage(
                    link, PaddingValues(), autoOn = { it in auto }, onAuto = { source, on -> auto = if (on) auto + source else auto - source },
                    onOpenStrava = {}, onCopy = { l, t -> copied += l to t },
                    onConnect = { id, secret -> connected += id to secret }, onDisconnect = { disconnects++ }, onBack = {},
                )
                host.layers.forEach { layer -> key(layer) { layer.content.value() } }
            }
        }
    }

    @Test fun `the callback domain is copied as Strava needs it`() {
        show()
        compose.onNodeWithText("Authorization Callback Domain").assertIsDisplayed()
        compose.onAllNodesWithText("Copy")[2].performClick()
        assertEquals(listOf("Authorization Callback Domain" to "localhost"), copied)
    }

    @Test fun `connecting waits for both keys, and takes them without the spaces a copy brings`() {
        show()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performTextInput(" 123 ")
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        fields[1].performTextInput(" abc\n")
        compose.onNodeWithText("Connect").performClick()
        assertEquals(listOf("123" to "abc"), connected)
        // The secret isn't readable on the screen.
        assertEquals("•••", fields[1].fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun `a problem says what to do, and goes once connected`() {
        link = Link.Off(LinkProblem.NoUpload)
        show()
        compose.onNodeWithText("Connect again and leave uploads on.").assertIsDisplayed()
        link = Link.On
        compose.onNodeWithText("Connected").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Client ID").fetchSemanticsNodes().isEmpty())
    }

    @Test fun `each source of workouts has a switch of its own, off at first`() {
        link = Link.On
        show()
        compose.onNodeWithText("Workouts you record").assertIsOff().performClick()
        assertEquals(setOf(WorkoutSource.Phone), auto)
        compose.onNodeWithText("Workouts you record").assertIsOn()
        compose.onNodeWithText("Workouts the strap finds").assertIsOff().performClick()
        compose.onNodeWithText("Workouts you record").performClick()
        assertEquals(setOf(WorkoutSource.Strap), auto)
    }

    @Test fun `signing out doesn't show the guide before it's done`() {
        link = Link.Leaving
        show()
        compose.onNodeWithText("Disconnecting").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Client ID").fetchSemanticsNodes().isEmpty())
    }

    @Test fun `disconnecting asks first`() {
        link = Link.On
        show()
        compose.onNodeWithText("Disconnect").performClick()
        compose.onNodeWithText("Disconnect Strava?").assertIsDisplayed()
        assertEquals(0, disconnects)
        compose.onAllNodesWithText("Disconnect")[1].performScrollTo().performClick()
        assertEquals(1, disconnects)
    }
}
