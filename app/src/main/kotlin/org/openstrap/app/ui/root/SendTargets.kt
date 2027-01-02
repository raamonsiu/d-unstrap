package org.openstrap.app.ui.root

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.openstrap.app.AppContainer
import org.openstrap.app.R
import org.openstrap.app.integrations.Integration
import org.openstrap.app.integrations.Parcel
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.Sending
import org.openstrap.app.ui.components.FixedList
import org.openstrap.app.ui.glow.SendTarget

/**
 * Where the workout [start] can still go: each platform signed in to that it isn't on, and any it couldn't get to. Empty
 * until the app has read what was sent, so a workout already there never offers to go again. One the person sends says so
 * once it is there.
 */
@Composable
internal fun sendTargets(container: AppContainer, start: Long): FixedList<SendTarget> {
    val context = LocalContext.current
    val connected by container.integrations.connected.collectAsStateWithLifecycle(emptyList())
    val sending by container.outbox.sending.collectAsStateWithLifecycle()
    val sent = remember(container, start) { mutableSetOf<String>() }
    SideEffect {
        container.integrations.all.forEach { platform ->
            when (sending?.get(Parcel(platform.id, start))) {
                Sending.Waiting() -> sent += platform.id
                is Sending.Sent -> if (sent.remove(platform.id)) say(context, platform)
                else -> sent -= platform.id
            }
        }
    }
    return remember(container, start, connected, sending) {
        val known = sending ?: return@remember FixedList()
        FixedList(
            container.integrations.all.mapNotNull { platform ->
                val parcel = Parcel(platform.id, start)
                sendTarget(platform, known[parcel], platform in connected) { container.outbox.send(parcel) }
            },
        )
    }
}

/** [platform] as somewhere to send a workout that got as far as [sending] there, or null when there is nothing to do. */
internal fun sendTarget(platform: Integration, sending: Sending?, connected: Boolean, onSend: () -> Unit): SendTarget? = when {
    sending is Sending.Sent || sending is Sending.Waiting && sending.auto != null -> null
    sending == null -> if (connected) SendTarget(platform.title, null, onSend) else null
    // Signed in again since it failed for that, it can simply be sent.
    sending == Sending.Failed(SendProblem.SignedOut) && connected -> SendTarget(platform.title, null, onSend)
    else -> SendTarget(platform.title, sending, onSend)
}

private fun say(context: Context, platform: Integration) =
    Toast.makeText(context, context.getString(R.string.send_done, context.getString(platform.title)), Toast.LENGTH_SHORT).show()
