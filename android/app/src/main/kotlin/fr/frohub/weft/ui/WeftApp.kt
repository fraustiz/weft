package fr.frohub.weft.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.frohub.weft.R
import fr.frohub.weft.core.GroupChangeResult
import fr.frohub.weft.core.JoinResult
import fr.frohub.weft.core.JoinState
import fr.frohub.weft.features.Feature
import fr.frohub.weft.features.Packet

/**
 * The app's screens: main, pairing, device details, settings and the notification apps. A
 * handful of screens with no deep links, so the current one is a saved string rather than a
 * navigation library: `main`, `pair`, `settings`, `apps`, `sensitive`, `device:<id>`, and below a device
 * `remote:<id>` and `presenter:<id>`.
 *
 * [onPaired] runs once a join succeeds, back on the main screen (the moment to ask for the
 * notification permission). [onSendFile] opens the file picker for a device; [onFeatureToggled]
 * runs after a switch changes (the moment to ask for the permission a feature needs);
 * [onAllowPhoneAccess] is non-null while the phone permission is missing,
 * [onAllowNotificationAccess] while Weft may not read notifications, [onAllowCallAccess] while
 * a call permission is missing, [onAllowSmsAccess] and [onAllowContactsAccess] while those
 * permissions are, [onEnableKeyboard] while the Weft keyboard is off in Android's settings.
 * [updates] drives the Updates section of the settings; [showUpdates] opens the settings (from
 * the "update available" notification), then [onUpdatesShown] runs. [showDevice] opens that
 * device's page (from a computer's media notification), then [onDeviceShown] runs.
 */
@Composable
fun WeftApp(
    model: WeftModel,
    onSendClipboard: () -> Unit,
    onAddTile: (() -> Unit)?,
    onPaired: () -> Unit,
    scanner: Scanner = DefaultScanner,
    onSendFile: ((String) -> Unit)? = null,
    onFeatureToggled: (Feature, Boolean) -> Unit = { _, _ -> },
    onAllowPhoneAccess: (() -> Unit)? = null,
    onAllowNotificationAccess: (() -> Unit)? = null,
    onAllowCallAccess: (() -> Unit)? = null,
    onAllowSmsAccess: (() -> Unit)? = null,
    onAllowContactsAccess: (() -> Unit)? = null,
    onEnableKeyboard: (() -> Unit)? = null,
    updates: UpdateControls? = null,
    showUpdates: Boolean = false,
    onUpdatesShown: () -> Unit = {},
    showDevice: String? = null,
    onDeviceShown: () -> Unit = {},
) {
    var route by rememberSaveable { mutableStateOf(Route.MAIN) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val status by model.status.collectAsStateWithLifecycle()
    val devices by model.devices.collectAsStateWithLifecycle()
    val lastSent by model.lastSent.collectAsStateWithLifecycle()
    val joinState by model.joinState.collectAsStateWithLifecycle()
    val inviteState by model.inviteState.collectAsStateWithLifecycle()
    val name by model.name.collectAsStateWithLifecycle()
    val offline by model.offline.collectAsStateWithLifecycle()
    val peers by model.peers.collectAsStateWithLifecycle()
    val features by model.features.collectAsStateWithLifecycle()
    val excludedApps by model.excludedApps.collectAsStateWithLifecycle()
    val mediaControls by model.mediaControls.collectAsStateWithLifecycle()

    LaunchedEffect(joinState) {
        val done = joinState as? JoinState.Done ?: return@LaunchedEffect
        if (done.result is JoinResult.Joined) {
            model.clearJoin()
            route = Route.MAIN
            onPaired()
        }
    }

    // Settings scrolled down to Updates, once.
    var jumpToUpdates by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showUpdates) {
        if (showUpdates) {
            route = Route.SETTINGS
            jumpToUpdates = true
            onUpdatesShown()
        }
    }

    LaunchedEffect(showDevice) {
        if (showDevice != null) {
            route = Route.DEVICE + showDevice
            onDeviceShown()
        }
    }

    val goMain = { route = Route.MAIN }
    val goSettings = { route = Route.SETTINGS }
    BackHandler(enabled = route != Route.MAIN, onBack = {
        when {
            route == Route.APPS || route == Route.SENSITIVE -> goSettings()
            route.startsWith(Route.REMOTE) -> route = Route.DEVICE + route.removePrefix(Route.REMOTE)
            route.startsWith(Route.PRESENTER) -> route = Route.DEVICE + route.removePrefix(Route.PRESENTER)
            else -> goMain()
        }
    })
    Crossfade(targetState = route, animationSpec = tween(MotionMedium), label = "route") { current ->
        when {
            current == Route.PAIR -> PairScreen(
                joinState = joinState,
                onJoin = model::startJoin,
                onRetry = {
                    model.clearJoin()
                    model.clearInvite()
                },
                onBack = {
                    model.clearJoin()
                    model.clearInvite()
                    goMain()
                },
                scanner = scanner,
                deviceCount = devices?.size ?: 0,
                inviteState = inviteState,
                onInvite = model::startInvite,
            )
            current == Route.SETTINGS -> SettingsScreen(
                enabled = features,
                onToggle = { feature, on ->
                    model.setFeature(feature, on)
                    onFeatureToggled(feature, on)
                },
                onAllowPhoneAccess = onAllowPhoneAccess,
                onBack = goMain,
                onAllowNotificationAccess = onAllowNotificationAccess,
                onAllowCallAccess = onAllowCallAccess,
                excludedApps = excludedApps.size,
                onExcludedApps = { route = Route.APPS },
                sensitive = rememberSensitivePhone().access,
                onSensitive = { route = Route.SENSITIVE },
                onAllowSmsAccess = onAllowSmsAccess,
                onAllowContactsAccess = onAllowContactsAccess,
                onEnableKeyboard = onEnableKeyboard,
                mediaControls = mediaControls,
                onMediaControls = model::setMediaControls,
                updates = updates,
                scrollToUpdates = jumpToUpdates,
                onScrolledToUpdates = { jumpToUpdates = false },
            )
            current == Route.APPS -> {
                val apps by model.notificationApps.collectAsStateWithLifecycle()
                AppsScreen(
                    apps = apps,
                    excluded = excludedApps,
                    onToggle = { app, sent -> model.setAppExcluded(app, !sent) },
                    onBack = goSettings,
                )
            }
            current == Route.SENSITIVE -> SensitiveRoute(onBack = goSettings)
            current.startsWith(Route.REMOTE) || current.startsWith(Route.PRESENTER) -> {
                val remote = current.startsWith(Route.REMOTE)
                val id = current.removePrefix(if (remote) Route.REMOTE else Route.PRESENTER)
                val device = devices?.firstOrNull { it.id == id }
                val back = { route = Route.DEVICE + id }
                when {
                    device == null -> LaunchedEffect(Unit) { goMain() }
                    remote -> {
                        val speed by model.pointerSpeed.collectAsStateWithLifecycle()
                        RemoteScreen(
                            title = stringResource(R.string.remote_title, device.label),
                            speed = speed,
                            onSpeed = model::setPointerSpeed,
                            send = { model.send(id, it) },
                            onBack = back,
                        )
                    }
                    else -> PresenterScreen(stringResource(R.string.presenter_title, device.label), send = { model.send(id, it) }, onBack = back)
                }
            }
            current.startsWith(Route.DEVICE) -> {
                val id = current.removePrefix(Route.DEVICE)
                val device = devices?.firstOrNull { it.id == id }
                if (device == null) {
                    // Removed, here or by another device.
                    LaunchedEffect(Unit) { goMain() }
                } else {
                    val peer = peers[id]
                    // Only what both sides have switched on and the other side handles.
                    fun offers(feature: Feature, type: String) = feature in features && peer?.handles(type) == true
                    val actions = DeviceActions(
                        ring = if (offers(Feature.RING, Packet.RING)) ({ model.ring(id) }) else null,
                        stopRing = if (offers(Feature.RING, Packet.RING_STOP)) ({ model.stopRing(id) }) else null,
                        ping = if (offers(Feature.PING, Packet.PING)) ({ model.ping(id) }) else null,
                        sendFile = if (onSendFile != null && offers(Feature.FILES, Packet.FILE_OFFER)) ({ onSendFile(id) }) else null,
                        remote = if (offers(Feature.REMOTE, Packet.INPUT_POINTER)) ({ route = Route.REMOTE + id }) else null,
                        presenter = if (offers(Feature.REMOTE, Packet.PRESENTER)) ({ route = Route.PRESENTER + id }) else null,
                        commands = peer?.commands.orEmpty(),
                        runCommand = if (offers(Feature.COMMANDS, Packet.COMMAND_RUN)) ({ model.send(id, Packet.CommandRun(it)) }) else null,
                        // A computer (it types on phones) that does not take the pointer from this one yet.
                        askControl = name.takeIf {
                            Feature.REMOTE in features &&
                                peer?.capabilities?.outgoing?.contains(Packet.INPUT_KEY) == true &&
                                !peer.handles(Packet.INPUT_POINTER)
                        },
                    )
                    val media = DeviceMedia(
                        media = peer?.media,
                        mediaAt = peer?.mediaAt ?: 0,
                        covers = peer?.covers.orEmpty(),
                        volume = peer?.volume,
                        command = if (offers(Feature.MEDIA, Packet.MEDIA_COMMAND)) ({ model.mediaCommand(id, it) }) else null,
                        setVolume = if (offers(Feature.VOLUME, Packet.VOLUME_SET)) ({ model.setVolume(id, it) }) else null,
                    )
                    DeviceScreen(device, onRemove = { model.remove(id) }, onBack = goMain, peer = peer, actions = actions, media = media)
                }
            }
            else -> MainScreen(
                status = status,
                devices = devices,
                lastSent = lastSent,
                onPair = {
                    model.clearJoin()
                    model.clearInvite()
                    route = Route.PAIR
                },
                onSendClipboard = onSendClipboard,
                onOpenDevice = { route = Route.DEVICE + it.id },
                onLeave = { leaving = true },
                onAddTile = onAddTile,
                onRename = { renaming = true },
                onSettings = { route = Route.SETTINGS },
                offline = offline,
                onSetOffline = model::setOffline,
            )
        }
    }

    if (renaming) {
        RenameDialog(current = name, onRename = model::rename, onDismiss = { renaming = false })
    }

    if (leaving) {
        val change = rememberGroupChange(onDone = { leaving = false })
        val offline = change.outcome == GroupChangeResult.NotConnected
        val count = devices?.size ?: 0
        ConfirmDialog(
            title = stringResource(R.string.leave_title),
            body = when (change.outcome) {
                GroupChangeResult.NotConnected -> stringResource(R.string.leave_offline_body)
                GroupChangeResult.Busy -> stringResource(R.string.group_change_busy)
                else -> pluralStringResource(R.plurals.leave_body, count, count)
            },
            confirmLabel = stringResource(if (offline) R.string.leave_confirm_offline else R.string.leave_confirm),
            working = change.working,
            onConfirm = { change.run { model.leave(evenIfOffline = offline) } },
            onDismiss = { leaving = false },
        )
    }
}

private object Route {
    const val MAIN = "main"
    const val PAIR = "pair"
    const val SETTINGS = "settings"
    const val APPS = "apps"
    const val SENSITIVE = "sensitive"
    const val DEVICE = "device:"
    const val REMOTE = "remote:"
    const val PRESENTER = "presenter:"
}
