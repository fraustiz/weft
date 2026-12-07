package fr.frohub.weft.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import fr.frohub.weft.MainActivity
import fr.frohub.weft.R
import fr.frohub.weft.features.SensitiveAccess
import fr.frohub.weft.features.UnlockFailure
import fr.frohub.weft.features.UnlockState
import fr.frohub.weft.features.sensitiveAccess
import fr.frohub.weft.ui.failureText
import fr.frohub.weft.ui.wirelessDebuggingIntent
import fr.frohub.weft.weft
import java.io.IOException
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets Weft see the notifications Android 15 hides from it, without a computer: Weft pairs with
 * this phone's own adbd through Wireless debugging, runs
 * `cmd appops set … RECEIVE_SENSITIVE_NOTIFICATIONS allow` once, and hangs up (like Shizuku or
 * LADB). The user opens "Pair device with pairing code" in the system settings; that dialog
 * closes if they leave it, so Weft asks for its code in a notification with an inline reply.
 *
 * Runs in Weft's process, kept alive by the bound notification listener (the screen offers this
 * only once Weft reads notifications). Not in the Google Play build: see the `play` source set.
 */
object SensitiveUnlock {
    /** False in the Google Play build. */
    val supported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    private val _state = MutableStateFlow<UnlockState>(UnlockState.Idle)
    val state: StateFlow<UnlockState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val codes = Channel<String>(Channel.CONFLATED)

    /** Starts waiting for the pairing screen; does nothing while a run is going or once Weft sees them. Main thread. */
    fun start(context: Context) {
        if (!supported || job?.isActive == true || sensitiveAccess(context) == SensitiveAccess.ALLOWED) return
        val app = context.applicationContext
        job = scope.launch { attempt(app) }
    }

    /** Main thread. */
    fun cancel(context: Context) {
        job?.cancel()
        job = null
        _state.value = UnlockState.Idle
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun attempt(context: Context) {
        val notifications = Notifications(context)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.let { codes.trySend(it.toString().trim()) }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_CODE), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val end = try {
                unlock(context, notifications)
            } catch (e: SocketTimeoutException) {
                Log.w(TAG, "timed out", e)
                UnlockState.Failed(UnlockFailure.TIMEOUT)
            } catch (e: IOException) {
                Log.w(TAG, "could not unlock", e)
                UnlockState.Failed(if (onWifi(context)) UnlockFailure.ERROR else UnlockFailure.NO_WIFI)
            } catch (e: GeneralSecurityException) {
                Log.w(TAG, "could not unlock", e)
                UnlockState.Failed(UnlockFailure.ERROR)
            }
            // Cancelled while blocked in a socket: the user has moved on.
            currentCoroutineContext().ensureActive()
            _state.value = end
            if (end is UnlockState.Failed) notifications.failed(end.reason)
            if (end == UnlockState.Done) {
                notifications.done()
                withContext(Dispatchers.Main) { context.weft.features.rebindListener() }
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private suspend fun unlock(context: Context, notifications: Notifications): UnlockState {
        if (!onWifi(context)) return UnlockState.Failed(UnlockFailure.NO_WIFI)
        val key = AdbKey()
        var wrongCode = false
        while (true) {
            _state.value = UnlockState.Searching(wrongCode)
            val pairingPort = withTimeoutOrNull(SEARCH_MILLIS) { discover(context, PAIRING_SERVICE) }
                ?: return notFound(context, UnlockFailure.PAIRING_NOT_FOUND)
            while (codes.tryReceive().isSuccess) {
                // A code typed for an earlier pairing screen.
            }
            _state.value = UnlockState.WaitingForCode
            notifications.askCode(wrongCode)
            val code = withTimeoutOrNull(CODE_MILLIS) { codes.receive() } ?: return UnlockState.Failed(UnlockFailure.NO_CODE)
            _state.value = UnlockState.Working
            notifications.working()
            try {
                pair(LOCALHOST, pairingPort, code, key)
                break
            } catch (_: WrongCodeException) {
                Log.i(TAG, "wrong pairing code")
                wrongCode = true
                notifications.wrongCode()
            }
        }
        val connectPort = withTimeoutOrNull(CONNECT_SEARCH_MILLIS) { discover(context, CONNECT_SERVICE) }
            ?: return notFound(context, UnlockFailure.DEBUGGING_OFF)
        val user = Process.myUid() / PER_USER_RANGE
        val printed = runShell(LOCALHOST, connectPort, key, "cmd appops set --user $user ${context.packageName} RECEIVE_SENSITIVE_NOTIFICATIONS allow")
        if (sensitiveAccess(context) == SensitiveAccess.ALLOWED) return UnlockState.Done
        Log.w(TAG, "appops did not take: $printed")
        return UnlockState.Failed(UnlockFailure.REFUSED)
    }

    /** A service that never showed up: often because Wi-Fi went off, which turns Wireless debugging off. */
    private fun notFound(context: Context, reason: UnlockFailure) =
        UnlockState.Failed(if (onWifi(context)) reason else UnlockFailure.NO_WIFI)

    /**
     * The port of the first [type] service adbd announces on this phone. Other phones on the
     * Wi-Fi announce theirs too: only one at an address of this phone counts.
     */
    @Suppress("DEPRECATION") // resolveService: its replacement needs more code for the same answer.
    private suspend fun discover(context: Context, type: String): Int {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = Channel<Int>(Channel.UNLIMITED)
        val resolve = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceResolved(info: NsdServiceInfo) {
                if (info.host?.let { it in localAddresses() } == true) found.trySend(info.port)
            }
        }
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = nsd.resolveService(info, resolve)
            override fun onStartDiscoveryFailed(serviceType: String, error: Int) {
                found.close(IOException("discovery failed: $error"))
            }
            override fun onStopDiscoveryFailed(serviceType: String, error: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery)
        try {
            return found.receive()
        } finally {
            try {
                nsd.stopServiceDiscovery(discovery)
            } catch (_: IllegalArgumentException) {
                // Discovery never started.
            }
        }
    }

    private fun localAddresses() = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.toSet()

    /** Wireless debugging needs Wi-Fi. */
    @Suppress("DEPRECATION") // allNetworks: the active network may be mobile data while Wi-Fi is up.
    private fun onWifi(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return connectivity.allNetworks.any { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /** One notification, replaced at each step. Skipped quietly while notifications are not allowed. */
    private class Notifications(private val context: Context) {
        private val manager = context.getSystemService(NotificationManager::class.java)

        init {
            // High: it must show over the system's pairing dialog.
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_unlock), NotificationManager.IMPORTANCE_HIGH),
            )
        }

        /** After a wrong code the pairing dialog may still be open: the same one is asked for again. */
        fun askCode(wrongCode: Boolean) {
            val reply = PendingIntent.getBroadcast(
                context,
                0,
                Intent(ACTION_CODE).setPackage(context.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val input = RemoteInput.Builder(KEY_CODE).setLabel(context.getString(R.string.unlock_code_label)).build()
            val action = Notification.Action.Builder(null, context.getString(R.string.unlock_code_action), reply)
                .addRemoteInput(input)
                .build()
            post(
                builder(if (wrongCode) R.string.unlock_wrong_code_title else R.string.unlock_code_title, R.string.unlock_code_body)
                    .addAction(action),
            )
        }

        fun wrongCode() = post(builder(R.string.unlock_wrong_code_title, R.string.unlock_wrong_code))

        fun working() = post(builder(R.string.unlock_working, null).setProgress(0, 0, true).setOngoing(true))

        fun done() = post(
            builder(R.string.unlock_done_title, R.string.unlock_done_body)
                .setContentIntent(activity(wirelessDebuggingIntent()))
                .setAutoCancel(true),
        )

        fun failed(reason: UnlockFailure) = post(
            builder(R.string.unlock_failed_title, failureText(reason))
                .setContentIntent(activity(Intent(context, MainActivity::class.java)))
                .setAutoCancel(true),
        )

        private fun builder(@StringRes title: Int, @StringRes text: Int?) = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(title))
            .apply { text?.let { setContentText(context.getString(it)).setStyle(Notification.BigTextStyle().bigText(context.getString(it))) } }

        private fun activity(intent: Intent) = PendingIntent.getActivity(
            context,
            0,
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun post(builder: Notification.Builder) {
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, builder.build())
        }
    }

    private const val TAG = "WeftUnlock"
    private const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    private const val CONNECT_SERVICE = "_adb-tls-connect._tcp"
    private const val LOCALHOST = "127.0.0.1"
    private const val CHANNEL = "unlock"
    /** After Notifier's own ids, below its messages. */
    private const val NOTIFICATION_ID = 4
    private const val ACTION_CODE = "fr.frohub.weft.action.UNLOCK_CODE"
    private const val KEY_CODE = "code"
    private const val PER_USER_RANGE = 100_000
    private const val SEARCH_MILLIS = 5 * 60_000L
    private const val CODE_MILLIS = 5 * 60_000L
    private const val CONNECT_SEARCH_MILLIS = 30_000L
}
