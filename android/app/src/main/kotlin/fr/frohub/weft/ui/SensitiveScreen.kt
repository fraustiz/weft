package fr.frohub.weft.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.frohub.weft.R
import fr.frohub.weft.adb.SensitiveUnlock
import fr.frohub.weft.features.SensitiveAccess
import fr.frohub.weft.features.UnlockFailure
import fr.frohub.weft.features.UnlockState
import fr.frohub.weft.features.sensitiveAccess

/** What the phone says now, read again each time Weft comes back to the front. */
class SensitivePhone(
    val access: SensitiveAccess,
    val developerOptions: Boolean,
    val notificationsAllowed: Boolean,
)

/**
 * [sensitivePhone] as state: read again on resume (the user comes back from the system settings)
 * and when an unlock attempt changes state.
 */
@Composable
fun rememberSensitivePhone(): SensitivePhone {
    val context = LocalContext.current
    val unlock by SensitiveUnlock.state.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose {}
    }
    return remember(resumes, unlock) { sensitivePhone(context) }
}

fun sensitivePhone(context: Context) = SensitivePhone(
    access = sensitiveAccess(context),
    developerOptions = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0,
    notificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled(),
)

/** The Sensitive content screen, wired to the system and to [SensitiveUnlock]. */
@Composable
fun SensitiveRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val unlock by SensitiveUnlock.state.collectAsStateWithLifecycle()
    SensitiveScreen(
        phone = rememberSensitivePhone(),
        unlock = unlock,
        canUnlock = SensitiveUnlock.supported,
        onOpenAboutPhone = { context.startFirst(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) },
        onOpenWirelessDebugging = {
            SensitiveUnlock.start(context)
            context.startFirst(wirelessDebuggingIntent(), Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        },
        onAllowNotifications = {
            context.startFirst(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        },
        onCancel = { SensitiveUnlock.cancel(context) },
        onBack = onBack,
    )
}

/**
 * Developer options, scrolled to Wireless debugging and highlighting it. Android has no public
 * way to open Wireless debugging itself; Settings reads these extras for its search results.
 */
fun wirelessDebuggingIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
    .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") })

/** Starts the first of [intents] this phone has a screen for. */
private fun Context.startFirst(vararg intents: Intent) {
    for (intent in listOf(*intents, Intent(Settings.ACTION_SETTINGS))) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        }
    }
}

/**
 * Whether Android hides sensitive notifications from Weft and, while it does (in the GitHub and
 * F-Droid builds, [canUnlock]), the steps to let Weft see them through Wireless debugging.
 */
@Composable
fun SensitiveScreen(
    phone: SensitivePhone,
    unlock: UnlockState,
    canUnlock: Boolean,
    onOpenAboutPhone: () -> Unit,
    onOpenWirelessDebugging: () -> Unit,
    onAllowNotifications: () -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(topBar = { BackTopBar(stringResource(R.string.sensitive_title), onBack = onBack) }) { innerPadding ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Body(stringResource(R.string.sensitive_body))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPixel(if (phone.access == SensitiveAccess.HIDDEN) StatusTone.OFF else StatusTone.GOOD)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(phone.access.label),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag(SENSITIVE_STATUS),
                )
            }
            when {
                phone.access == SensitiveAccess.ALLOWED && unlock == UnlockState.Done -> {
                    Body(stringResource(R.string.unlock_done_body))
                    TextButton(onClick = onOpenWirelessDebugging, colors = quietTextButtonColors()) {
                        Text(stringResource(R.string.action_open_wireless_debugging))
                    }
                }
                phone.access != SensitiveAccess.HIDDEN -> Unit
                !canUnlock -> Body(stringResource(R.string.sensitive_play_body))
                else -> UnlockSteps(phone, unlock, onOpenAboutPhone, onOpenWirelessDebugging, onAllowNotifications, onCancel)
            }
        }
    }
}

@Composable
private fun UnlockSteps(
    phone: SensitivePhone,
    unlock: UnlockState,
    onOpenAboutPhone: () -> Unit,
    onOpenWirelessDebugging: () -> Unit,
    onAllowNotifications: () -> Unit,
    onCancel: () -> Unit,
) {
    Body(stringResource(R.string.sensitive_unlock_body))
    if (phone.developerOptions) {
        Text(stringResource(R.string.sensitive_step_developer_on), style = MaterialTheme.typography.bodyMedium)
    } else {
        Text(stringResource(R.string.sensitive_step_developer_off), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onOpenAboutPhone, colors = quietTextButtonColors()) {
            Text(stringResource(R.string.action_open_about_phone))
        }
    }
    Text(stringResource(R.string.sensitive_step_pair), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.sensitive_step_code), style = MaterialTheme.typography.bodyMedium)
    if (!phone.notificationsAllowed) {
        Body(stringResource(R.string.sensitive_notifications_off))
        TextButton(onClick = onAllowNotifications, colors = quietTextButtonColors()) {
            Text(stringResource(R.string.action_allow))
        }
        return
    }
    val running = unlock is UnlockState.Searching || unlock == UnlockState.WaitingForCode || unlock == UnlockState.Working
    unlockText(unlock)?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodyMedium,
            color = if (unlock is UnlockState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(UNLOCK_STATUS),
        )
    }
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Opening it again is how the user gets back to the pairing dialog, so it stays while running.
        Button(onClick = onOpenWirelessDebugging, modifier = Modifier.testTag(UNLOCK_BUTTON)) {
            Text(stringResource(R.string.action_open_wireless_debugging))
        }
        if (running) {
            TextButton(onClick = onCancel, colors = quietTextButtonColors()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@get:StringRes
val SensitiveAccess.label: Int
    get() = when (this) {
        SensitiveAccess.ALLOWED -> R.string.sensitive_allowed
        SensitiveAccess.HIDDEN -> R.string.sensitive_hidden
        SensitiveAccess.NOT_NEEDED -> R.string.sensitive_not_needed
    }

@StringRes
private fun unlockText(state: UnlockState): Int? = when (state) {
    UnlockState.Idle, UnlockState.Done -> null
    is UnlockState.Searching -> if (state.wrongCode) R.string.unlock_wrong_code else R.string.unlock_searching
    UnlockState.WaitingForCode -> R.string.unlock_waiting_code
    UnlockState.Working -> R.string.unlock_working
    is UnlockState.Failed -> failureText(state.reason)
}

/** What went wrong, and what to do: on screen and in the notification. */
@StringRes
fun failureText(reason: UnlockFailure): Int = when (reason) {
    UnlockFailure.NO_WIFI -> R.string.unlock_failed_no_wifi
    UnlockFailure.PAIRING_NOT_FOUND -> R.string.unlock_failed_not_found
    UnlockFailure.DEBUGGING_OFF -> R.string.unlock_failed_debugging_off
    UnlockFailure.NO_CODE -> R.string.unlock_failed_no_code
    UnlockFailure.TIMEOUT -> R.string.unlock_failed_timeout
    UnlockFailure.REFUSED -> R.string.unlock_failed_refused
    UnlockFailure.ERROR -> R.string.unlock_failed_error
}

/** Test tags. */
const val SENSITIVE_STATUS = "sensitive_status"
const val UNLOCK_STATUS = "unlock_status"
const val UNLOCK_BUTTON = "unlock_button"

@Preview
@Composable
private fun SensitivePreview() {
    WeftTheme(darkTheme = false) {
        SensitiveScreen(
            phone = SensitivePhone(SensitiveAccess.HIDDEN, developerOptions = false, notificationsAllowed = true),
            unlock = UnlockState.Searching(),
            canUnlock = true,
            onOpenAboutPhone = {},
            onOpenWirelessDebugging = {},
            onAllowNotifications = {},
            onCancel = {},
            onBack = {},
        )
    }
}
