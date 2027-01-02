package org.openstrap.app.ui.root

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.openstrap.app.ui.components.FixedList
import org.openstrap.app.AppContainer
import org.openstrap.app.R
import org.openstrap.app.integrations.Parcel
import org.openstrap.app.integrations.SendProblem
import org.openstrap.app.integrations.Sending
import org.openstrap.app.ui.glow.SendTarget

/**
 * Where the workout [start] can go: each platform signed in to, and any it was sent to before. Empty until the app
 * has read what was sent, so a workout already there never offers to go again.
 */
@Composable
internal fun sendTargets(container: AppContainer, start: Long): FixedList<SendTarget> {
    val context = LocalContext.current
    val connected by container.integrations.connected.collectAsStateWithLifecycle(emptyList())
    val sending by container.outbox.sending.collectAsStateWithLifecycle()
    return remember(container, start, connected, sending) {
        val known = sending ?: return@remember FixedList()
        val targets = container.integrations.all.mapNotNull { platform ->
            val parcel = Parcel(platform.id, start)
            // Signed in again since it failed for that, it can simply be sent.
            val state = known[parcel].takeUnless { it == Sending.Failed(SendProblem.SignedOut) && platform in connected }
            if (state == null && platform !in connected) return@mapNotNull null
            SendTarget(platform.title, state, onSend = { container.outbox.send(parcel) }, onView = { openPage(context, it) })
        }
        FixedList(targets)
    }
}

private fun openPage(context: Context, page: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
        .onFailure { Toast.makeText(context, R.string.send_no_browser, Toast.LENGTH_LONG).show() }
}
