package org.openstrap.app.ui.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.openstrap.app.R
import org.openstrap.app.integrations.AutoRule
import org.openstrap.app.integrations.AutoSend
import org.openstrap.app.integrations.Link
import org.openstrap.app.integrations.LinkProblem
import org.openstrap.app.integrations.WorkoutSource
import org.openstrap.app.integrations.strava.StravaIntegration
import org.openstrap.app.ui.glow.ActionRow
import org.openstrap.app.ui.glow.BannerKind
import org.openstrap.app.ui.glow.HaloBanner
import org.openstrap.app.ui.glow.HaloButton
import org.openstrap.app.ui.glow.HaloButtonVariant
import org.openstrap.app.ui.glow.HaloCard
import org.openstrap.app.ui.glow.HaloConfirmSheet
import org.openstrap.app.ui.glow.HaloNote
import org.openstrap.app.ui.glow.HaloPageHeader
import org.openstrap.app.ui.glow.HaloPageList
import org.openstrap.app.ui.glow.HaloTitle
import org.openstrap.app.ui.glow.InfoRow
import org.openstrap.app.ui.glow.ItemRow
import org.openstrap.app.ui.glow.NoteVariant
import org.openstrap.app.ui.glow.PageField
import org.openstrap.app.ui.glow.PageGroup
import org.openstrap.app.ui.glow.PageVariant
import org.openstrap.app.ui.glow.SwitchRow
import org.openstrap.app.ui.glow.TitleVariant
import org.openstrap.app.ui.theme.AppIcons
import org.openstrap.app.ui.theme.Space

/** The page of Strava's website where a person makes an app of their own and reads its keys. */
private const val STRAVA_APPS = "https://www.strava.com/settings/api"

/** What Strava's form asks for that has to be right, or is easiest copied. */
private const val FORM_WEBSITE = "https://github.com/sayed0am/unstrap"
private const val FORM_DOMAIN = "localhost"

/** The custom tabs protocol (androidx.browser's CustomTabsIntent), of which this needs no more. */
private const val TAB_SESSION = "android.support.customtabs.extra.SESSION"
private const val TAB_COLORS = "androidx.browser.customtabs.extra.COLOR_SCHEME"
private const val TAB_DARK = 2

/** The Strava row's line on the You page. */
@Composable
@ReadOnlyComposable
internal fun stravaLine(link: Link): String =
    if (link == Link.Loading) "" else stringResource(if (link == Link.On) R.string.strava_connected else R.string.strava_not_connected)

/**
 * The Strava page over [strava]. Strava's website opens in the browser, so what the person fills in there stays while they
 * come back to copy the next value. Its sign-in opens over the app ([openPage]).
 */
@Composable
internal fun StravaPageHost(strava: StravaIntegration, autoSend: AutoSend, contentPadding: PaddingValues, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link by strava.link.collectAsStateWithLifecycle()
    val rules by autoSend.rules.collectAsStateWithLifecycle()
    StravaPage(
        link, contentPadding,
        autoOn = { AutoRule(strava.id, it) in rules.orEmpty() },
        onAuto = { source, on -> autoSend.set(AutoRule(strava.id, source), on) },
        onOpenStrava = { openPage(context, STRAVA_APPS) },
        onCopy = { label, text ->
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        },
        onConnect = { id, secret -> scope.launch { strava.begin(id, secret)?.let { openPage(context, it, inApp = true) } } },
        onDisconnect = strava::disconnect,
        onBack = onBack,
    )
}

/**
 * Opens [url] in the browser. [inApp] has the browser show it in a tab over the app, which closes when the sign-in comes
 * back, unless Strava's own app is there to ask. Not in a web view: Google doesn't sign in there, and the app could read
 * the password.
 */
private fun openPage(context: Context, url: String, inApp: Boolean = false) {
    val open = Intent(Intent.ACTION_VIEW, url.toUri())
    // What makes it a custom tab, even without a session. A browser that has none opens the page as usual.
    if (inApp) open.putExtras(Bundle().apply { putBinder(TAB_SESSION, null) }).putExtra(TAB_COLORS, TAB_DARK)
    runCatching { context.startActivity(open) }
        .onFailure { Toast.makeText(context, R.string.strava_no_browser, Toast.LENGTH_LONG).show() }
}

/**
 * Connecting Strava, from the You page. Signed out, it is a guide in two steps: make your own app on Strava's website
 * with the values to copy, then bring its keys here. Signed in, it has the switches for sending by itself and the way out.
 */
// A whole page, placed by the page host like the You page's others, so there's nothing for a caller to modify.
@Suppress("ModifierMissing")
@Composable
fun StravaPage(
    link: Link,
    contentPadding: PaddingValues,
    /** Whether new workouts from a source go by themselves. */
    autoOn: (WorkoutSource) -> Boolean,
    onAuto: (WorkoutSource, Boolean) -> Unit,
    onOpenStrava: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onConnect: (clientId: String, secret: String) -> Unit,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var clientId by rememberSaveable { mutableStateOf("") }
    // The secret is never written to the page's saved state, so it is typed again if Android closes the app meanwhile.
    var secret by remember { mutableStateOf("") }
    HaloPageList(contentPadding, variant = PageVariant.Settings) {
        item { HaloPageHeader(stringResource(R.string.strava_title), onBack) }
        when (link) {
            Link.Loading -> Unit
            Link.On -> {
                item { HaloNote(stringResource(R.string.strava_send_note)) }
                item { Automatic(autoOn, onAuto) }
                item { Connected(onDisconnect) }
            }
            Link.Leaving -> item {
                PageGroup {
                    InfoRow(stringResource(R.string.strava_account), stringResource(R.string.strava_disconnecting), divider = false)
                }
            }
            Link.Working, is Link.Off -> {
                val problem = (link as? Link.Off)?.problem
                if (problem != null) item {
                    HaloBanner(BannerKind.Warn, stringResource(problem.title), note = stringResource(problem.note))
                }
                item { HaloNote(stringResource(R.string.strava_intro)) }
                item { MakeApp(onOpenStrava, onCopy) }
                item {
                    BringKeys(
                        clientId, { v -> clientId = v.filter(Char::isDigit) }, secret, { v -> secret = v.filterNot(Char::isWhitespace) },
                        busy = link == Link.Working, onConnect = { onConnect(clientId, secret) },
                    )
                }
            }
        }
    }
}

/** Step 1: Strava's form, and what to put in it. The field names are Strava's own, as its English page has them. */
@Composable
private fun MakeApp(onOpenStrava: () -> Unit, onCopy: (String, String) -> Unit) {
    PageGroup(heading = stringResource(R.string.strava_step_app), footnote = stringResource(R.string.strava_step_app_note)) {
        ActionRow(stringResource(R.string.strava_open), onOpenStrava, icon = AppIcons.Plus, divider = false)
        val copy = stringResource(R.string.strava_copy)
        listOf(
            stringResource(R.string.strava_form_name) to stringResource(R.string.strava_form_name_value),
            stringResource(R.string.strava_form_website) to FORM_WEBSITE,
            stringResource(R.string.strava_form_domain) to FORM_DOMAIN,
        ).forEach { (field, value) -> ItemRow(field, value, action = copy, onAction = { onCopy(field, value) }) }
    }
}

/** Step 2: the two keys, and the button that opens Strava to allow it. */
@Composable
private fun BringKeys(
    clientId: String, onClientId: (String) -> Unit, secret: String, onSecret: (String) -> Unit, busy: Boolean, onConnect: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.S8)) {
        HaloTitle(stringResource(R.string.strava_step_keys), variant = TitleVariant.Group)
        HaloCard {
            PageField(
                clientId, onClientId, stringResource(R.string.strava_client_id), Modifier.fillMaxWidth(), enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            PageField(
                secret, onSecret, stringResource(R.string.strava_client_secret), Modifier.fillMaxWidth(), enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
            HaloButton(
                stringResource(if (busy) R.string.strava_connecting else R.string.strava_connect), onConnect, Modifier.fillMaxWidth(),
                variant = HaloButtonVariant.Primary, enabled = !busy && clientId.isNotEmpty() && secret.isNotEmpty(),
            )
        }
        HaloNote(stringResource(R.string.strava_step_keys_note), variant = NoteVariant.Footnote)
    }
}

@Composable
private fun Automatic(autoOn: (WorkoutSource) -> Boolean, onAuto: (WorkoutSource, Boolean) -> Unit) {
    PageGroup(heading = stringResource(R.string.strava_auto), footnote = stringResource(R.string.strava_auto_note)) {
        listOf(
            WorkoutSource.Phone to R.string.strava_auto_phone, WorkoutSource.Strap to R.string.strava_auto_strap,
        ).forEachIndexed { i, (source, title) ->
            SwitchRow(stringResource(title), null, autoOn(source), { onAuto(source, it) }, divider = i > 0)
        }
    }
}

@Composable
private fun Connected(onDisconnect: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    PageGroup(footnote = stringResource(R.string.strava_connected_note)) {
        InfoRow(stringResource(R.string.strava_account), stringResource(R.string.strava_connected), divider = false)
        ActionRow(stringResource(R.string.strava_disconnect), { asking = true }, icon = AppIcons.LinkBreak, destructive = true)
    }
    if (asking) HaloConfirmSheet(
        stringResource(R.string.strava_disconnect_title), stringResource(R.string.strava_disconnect_text),
        confirm = stringResource(R.string.strava_disconnect), onConfirm = { asking = false; onDisconnect() },
        onDismiss = { asking = false }, destructive = true,
    )
}

private val LinkProblem.title: Int
    get() = when (this) {
        LinkProblem.Denied -> R.string.strava_denied
        LinkProblem.NoUpload -> R.string.strava_no_upload
        LinkProblem.WrongKeys -> R.string.strava_wrong_keys
        LinkProblem.Refused -> R.string.strava_refused
        LinkProblem.Offline -> R.string.strava_offline
        LinkProblem.Failed -> R.string.strava_failed
        LinkProblem.StillAllowed -> R.string.strava_still_allowed
    }

private val LinkProblem.note: Int
    get() = when (this) {
        LinkProblem.Denied -> R.string.strava_denied_note
        LinkProblem.NoUpload -> R.string.strava_no_upload_note
        LinkProblem.WrongKeys -> R.string.strava_wrong_keys_note
        LinkProblem.Refused -> R.string.strava_refused_note
        LinkProblem.Offline -> R.string.strava_offline_note
        LinkProblem.Failed -> R.string.strava_failed_note
        LinkProblem.StillAllowed -> R.string.strava_still_allowed_note
    }
