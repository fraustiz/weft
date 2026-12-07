package fr.frohub.weft.features

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process

/** Whether Android shows Weft the notifications it judges sensitive (one-time codes). */
enum class SensitiveAccess {
    /** Below Android 15: nothing is hidden from listeners. */
    NOT_NEEDED,
    ALLOWED,

    /** Android replaces their text with "Sensitive notification content hidden" for Weft. */
    HIDDEN,
}

/**
 * Android 15 hides sensitive notifications from listeners that hold neither the
 * `RECEIVE_SENSITIVE_NOTIFICATIONS` permission (kept for system apps) nor its app op, which for an
 * ordinary app only `adb` (the shell user) can set. An op this Android does not know reads as hidden.
 */
fun sensitiveAccess(context: Context): SensitiveAccess {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return SensitiveAccess.NOT_NEEDED
    if (context.checkSelfPermission(RECEIVE_SENSITIVE_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return SensitiveAccess.ALLOWED
    val mode = try {
        @Suppress("DEPRECATION") // Its replacement (checkOpNoThrow with a tag) is Android 16 only.
        context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(OPSTR_RECEIVE_SENSITIVE_NOTIFICATIONS, Process.myUid(), context.packageName)
    } catch (_: IllegalArgumentException) {
        AppOpsManager.MODE_ERRORED
    } catch (_: SecurityException) {
        AppOpsManager.MODE_ERRORED
    }
    return if (mode == AppOpsManager.MODE_ALLOWED) SensitiveAccess.ALLOWED else SensitiveAccess.HIDDEN
}

/** Neither is in the public SDK. */
private const val RECEIVE_SENSITIVE_NOTIFICATIONS = "android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS"
private const val OPSTR_RECEIVE_SENSITIVE_NOTIFICATIONS = "android:receive_sensitive_notifications"

/**
 * Where Weft stands in letting itself see sensitive notifications through Wireless debugging
 * (the `adb` source set; the Google Play build has none of it).
 */
sealed interface UnlockState {
    data object Idle : UnlockState

    /** Waiting for the user to open "Pair device with pairing code". [wrongCode]: after a wrong one. */
    data class Searching(val wrongCode: Boolean = false) : UnlockState

    /** The pairing screen is open; Weft's notification asks for its code. */
    data object WaitingForCode : UnlockState

    /** Pairing, connecting and running the command. */
    data object Working : UnlockState

    data object Done : UnlockState

    data class Failed(val reason: UnlockFailure) : UnlockState
}

enum class UnlockFailure {
    /** Wireless debugging works only on Wi-Fi. */
    NO_WIFI,

    /** "Pair device with pairing code" never showed up. */
    PAIRING_NOT_FOUND,

    /** Paired, but Wireless debugging was off by the time Weft connected. */
    DEBUGGING_OFF,

    /** No pairing code typed in time. */
    NO_CODE,

    /** The phone stopped answering. */
    TIMEOUT,

    /** The command ran, and Android still hides the content. */
    REFUSED,

    /** Anything else, with no clearer action than trying again. */
    ERROR,
}
