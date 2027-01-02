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

/** A platform a workout can go to, by its name [title], and how far the workout has got ([sending], null for not sent). */
@Immutable
class SendTarget(
    @get:StringRes val title: Int,
    val sending: Sending?,
    val onSend: () -> Unit,
    /** Opens the workout's page there. */
    val onView: (page: String) -> Unit,
)

/**
 * A workout's ways out to other platforms, a button each: send it, then see it there. Under the button, what it is
 * waiting for or why it didn't go. Nothing without [targets].
 */
@Composable
internal fun SendWorkout(targets: FixedList<SendTarget>, modifier: Modifier = Modifier) {
    if (targets.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.S12)) {
        targets.forEach { Target(it) }
    }
}

@Composable
private fun Target(target: SendTarget) {
    val name = stringResource(target.title)
    val sending = target.sending
    val note = when (sending) {
        is Sending.Waiting -> R.string.send_waiting_note
        is Sending.Failed -> when (sending.problem) {
            SendProblem.SignedOut -> R.string.send_signed_out
            SendProblem.Rejected -> R.string.send_rejected
            SendProblem.Unavailable -> R.string.send_unavailable
        }
        is Sending.Sent, null -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(Space.S8)) {
        when (sending) {
            is Sending.Sent ->
                HaloButton(stringResource(R.string.send_view, name), { target.onView(sending.page) }, Modifier.fillMaxWidth())
            is Sending.Waiting -> HaloButton(
                stringResource(R.string.send_waiting, name), {}, Modifier.fillMaxWidth(), icon = AppIcons.UploadSimple, enabled = false,
            )
            is Sending.Failed, null -> HaloButton(
                stringResource(R.string.send_to, name), target.onSend, Modifier.fillMaxWidth(), icon = AppIcons.UploadSimple,
            )
        }
        if (note != null) HaloNote(stringResource(note, name), Modifier.padding(horizontal = Space.S4), variant = NoteVariant.Footnote)
    }
}
