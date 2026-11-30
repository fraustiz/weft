package fr.frohub.weft.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.frohub.weft.SendResult
import fr.frohub.weft.protocol.Identity
import fr.frohub.weft.protocol.PeerKeys
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Disconnecting this phone from its group without leaving it (WeftCore.setOffline). */
@RunWith(AndroidJUnit4::class)
class OfflineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.cacheDir, "offline-test-${System.nanoTime()}").apply { mkdirs() }
    private val relay = FakeRelay()
    private val laptop = Identity.generate()

    private fun core() = WeftCore(context, dir, KEY_ALIAS, relayFactory = { _, _, _ -> relay })

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun disconnectingClosesTheRelayKeepsTheGroupAndLastsAcrossRestarts() = runBlocking {
        val core = core()
        core.repository.update { it.copy(relayUrl = RELAY_URL).trust(PeerKeys(laptop.signPublicKey, laptop.kxPublicKey)) to Unit }
        core.keepConnected(true)
        assertEquals(RELAY_URL, relay.urls.last())

        core.setOffline(true)
        relay.status.value = ConnectionStatus.Disconnected
        assertTrue(core.offline.value)
        assertNull(relay.urls.last())
        assertEquals(1, core.repository.load().devices.size)
        // A send fails at once instead of waiting for a connection that will not come.
        val result = withTimeout(2.seconds) { core.sender.send("hello") }
        assertEquals(SendResult.NotConnected, result)
        assertTrue(relay.frames.isEmpty())

        // Still disconnected after a restart of the app.
        val again = core()
        assertTrue(again.offline.value)
        again.keepConnected(true)
        assertNull(relay.urls.last())

        again.setOffline(false)
        assertFalse(again.offline.value)
        assertEquals(RELAY_URL, relay.urls.last())
        assertFalse(core().offline.value)
    }

    private companion object {
        const val KEY_ALIAS = "weft.test.offline"
        const val RELAY_URL = "ws://127.0.0.1:1/v1"
    }
}
