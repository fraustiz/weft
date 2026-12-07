package fr.frohub.weft.adb

import android.content.Context
import fr.frohub.weft.features.UnlockState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The Google Play build does not turn on Wireless debugging access for itself (the `adb` source
 * set of the GitHub and F-Droid builds does): the settings only show whether Android hides
 * sensitive notifications.
 */
object SensitiveUnlock {
    val supported: Boolean = false
    val state: StateFlow<UnlockState> = MutableStateFlow(UnlockState.Idle)

    fun start(context: Context) = Unit

    fun cancel(context: Context) = Unit
}
