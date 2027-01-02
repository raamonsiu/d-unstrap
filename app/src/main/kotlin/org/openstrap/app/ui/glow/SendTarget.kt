package org.openstrap.app.ui.glow

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.openstrap.app.ui.components.FixedList
import org.openstrap.app.R
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.Sending
import org.openstrap.app.ui.theme.AppIcons
import org.openstrap.app.ui.theme.Space

/**
 * A platform, by its name [title], that a workout isn't on yet: [sending] is null for not sent, and otherwise what came
 * of sending it. One that is there, or goes by itself, needs nothing from the person and is no target.
 */
@Immutable
class SendTarget(
    @get:StringRes val title: Int,
    val sending: Sending?,
    val onSend: () -> Unit,
)

/** Those a workout's page says something about. The others are only in its menu ([WorkoutMenu]), however many they are. */
internal fun FixedList<SendTarget>.underway() = filter { it.sending != null }

/** What the person sent and is still on its way, or what didn't get there and why, with a button to send it again. */
@Composable
internal fun SendWorkout(targets: FixedList<SendTarget>, modifier: Modifier = Modifier) {
    val shown = targets.underway()
    if (shown.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.S12)) {
        shown.forEach { Target(it) }
    }
}

@Composable
private fun Target(target: SendTarget) {
    val name = stringResource(target.title)
    val problem = (target.sending as? Sending.Failed)?.problem
    val note = when (problem) {
        null -> R.string.send_waiting_note
        SendProblem.SignedOut -> R.string.send_signed_out
        SendProblem.Rejected -> R.string.send_rejected
        SendProblem.Unavailable -> R.string.send_unavailable
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.S8)) {
        HaloButton(
            stringResource(if (problem == null) R.string.send_waiting else R.string.send_to, name), target.onSend,
            Modifier.fillMaxWidth(), icon = AppIcons.UploadSimple, enabled = problem != null,
        )
        HaloNote(stringResource(note, name), Modifier.padding(horizontal = Space.S4), variant = NoteVariant.Footnote)
    }
}
