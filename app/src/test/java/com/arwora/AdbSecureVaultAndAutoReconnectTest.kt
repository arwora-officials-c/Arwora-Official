package com.arwora

import android.content.Context
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.arwora.ui.components.AdbPairingSheetContent
import com.arwora.ui.components.AdbPairingSheetTab
import com.arwora.ui.screens.ShizukuDebuggingTogglesCard
import com.arwora.ui.theme.NameGenProTheme
import com.arwora.utils.AdbConnectionManager
import com.arwora.utils.AdbSecureVault
import com.arwora.utils.EncryptedAdbCredentialStore
import com.arwora.utils.NativeAdbManager
import com.arwora.utils.NativeShellResult
import com.arwora.utils.PrivilegedShellExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPairGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w380dp-h800dp")
class AdbSecureVaultAndAutoReconnectTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AdbConnectionManager.stopObserving(context)
        AdbConnectionManager.resetTestOverrides()
        PrivilegedShellExecutor.resetTestOverrides()
        AdbSecureVault.resetCacheForTesting()
        AdbSecureVault.clearAll(context)
        EncryptedAdbCredentialStore.resetCacheForTesting()
        EncryptedAdbCredentialStore.clearSession(context)
        NativeAdbManager.disconnect(userInitiated = false)
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 0)
        Settings.Global.putInt(context.contentResolver, "adb_wifi_server_port", -1)
    }

    @After
    fun tearDown() {
        AdbConnectionManager.stopObserving(context)
        AdbConnectionManager.resetTestOverrides()
        PrivilegedShellExecutor.resetTestOverrides()
        NativeAdbManager.disconnect(userInitiated = false)
        AdbSecureVault.clearAll(context)
        AdbSecureVault.resetCacheForTesting()
        EncryptedAdbCredentialStore.clearSession(context)
        EncryptedAdbCredentialStore.resetCacheForTesting()
    }

    @Test
    fun vaultEncryptsAndRestoresPortLoopbackHostRsaKeysAndTrustState() {
        val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keyPair = generator.generateKeyPair()

        AdbSecureVault.saveConnectionSnapshot(
            context = context,
            host = "localhost",
            port = 39412,
            isPaired = true,
            pairingPort = 37111,
            keyPair = keyPair
        )

        // Force fresh read from encrypted persistence rather than memory cache
        AdbSecureVault.resetCacheForTesting()
        val snapshot = AdbSecureVault.loadSnapshot(context)
        val restoredKey = AdbSecureVault.loadKeyPair(context)

        assertTrue(snapshot.isPaired)
        assertEquals(AdbSecureVault.LOOPBACK_HOST, snapshot.host)
        assertEquals(39412, snapshot.port)
        assertEquals(37111, snapshot.pairingPort)
        assertTrue(snapshot.hasRsaKeyPair)
        assertNotNull(restoredKey)
        assertArrayEquals(keyPair.public.encoded, restoredKey!!.public.encoded)
        assertArrayEquals(keyPair.private.encoded, restoredKey.private.encoded)
        assertTrue(AdbConnectionManager.shouldSuppressPairingPrompt(context))

        val rawFallbackPrefs = context.getSharedPreferences(
            "arwora_adb_secure_vault_aes_fallback",
            Context.MODE_PRIVATE
        ).all
        val rawPriv = rawFallbackPrefs["rsa_private_key"] as? String
        if (rawPriv != null) {
            val plainPriv = android.util.Base64.encodeToString(keyPair.private.encoded, android.util.Base64.NO_WRAP)
            assertFalse("Private RSA key must not be persisted as plaintext Base64", rawPriv == plainPriv)
        }
    }

    @Test
    fun smartPortScanDetectsRotatedPortWithinPlusMinus5AndReconnectsOverLoopback() = runBlocking {
        val keyPair = AdbSecureVault.loadOrCreateKeyPair(context)
        AdbSecureVault.saveConnectionSnapshot(
            context = context,
            host = "127.0.0.1",
            port = 41200,
            isPaired = true,
            keyPair = keyPair
        )
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)

        val shizukuCommands = mutableListOf<String>()
        PrivilegedShellExecutor.shizukuBinderProbeOverride = { true }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { true }
        PrivilegedShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            shizukuCommands.add(cmd)
            NativeShellResult(true, "connected to 127.0.0.1:41203", 0)
        }

        // Simulate port rotation in Wireless Debugging from 41200 -> 41203
        AdbConnectionManager.tcpPortProbeOverride = { host, port ->
            host == "127.0.0.1" && port == 41203
        }
        AdbConnectionManager.verifiedHandshakeOverride = { host, port, kp ->
            if (host == "127.0.0.1" && port == 41203 &&
                kp.public.encoded.contentEquals(keyPair.public.encoded)
            ) {
                Pair(true, "Active / Connected ($host:$port)")
            } else {
                Pair(false, "Connection refused on $host:$port")
            }
        }

        val (ok, msg) = AdbConnectionManager.reconnectImmediately(
            context = context,
            force = true,
            reason = "test_port_rotation"
        )

        assertTrue("Expected smart port±5 reconnect to succeed, got: $msg", ok)
        assertTrue(NativeAdbManager.isAdbReady())
        assertEquals("127.0.0.1", NativeAdbManager.connectedHost.value)
        assertEquals(41203, NativeAdbManager.connectedPort.value)
        assertEquals(41203, AdbSecureVault.loadSnapshot(context).port)
        assertEquals(AdbConnectionManager.STATUS_SECURELY_PAIRED_CONNECTED, AdbConnectionManager.statusBadgeText.value)
        assertTrue(shizukuCommands.contains("adb connect 127.0.0.1:41203"))
    }

    @Test
    fun toggleOffThenOnObserverAutoReconnectsWithoutPairingPrompt() = runBlocking {
        val keyPair = AdbSecureVault.loadOrCreateKeyPair(context)
        AdbSecureVault.saveConnectionSnapshot(
            context = context,
            host = "127.0.0.1",
            port = 42510,
            isPaired = true,
            keyPair = keyPair
        )
        AdbConnectionManager.tcpPortProbeOverride = { host, port ->
            host == "127.0.0.1" && port == 42512
        }
        AdbConnectionManager.verifiedHandshakeOverride = { host, port, _ ->
            if (host == "127.0.0.1" && port == 42512) {
                Pair(true, "Active / Connected ($host:$port)")
            } else {
                Pair(false, "Refused")
            }
        }

        AdbConnectionManager.startObserving(context)

        // User turns Wireless Debugging OFF
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 0)
        AdbConnectionManager.notifyLocalStateChanged(context, "test_toggle_off")
        assertEquals(AdbConnectionManager.STATUS_TOGGLED_OFF, AdbConnectionManager.statusBadgeText.value)
        assertFalse(NativeAdbManager.isAdbReady())

        // User turns Wireless Debugging back ON (port rotated +2 to 42512)
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
        AdbConnectionManager.notifyLocalStateChanged(context, "test_toggle_on")

        var connected = false
        repeat(20) {
            if (NativeAdbManager.isAdbReady() &&
                AdbConnectionManager.statusBadgeText.value == AdbConnectionManager.STATUS_SECURELY_PAIRED_CONNECTED
            ) {
                connected = true
                return@repeat
            }
            delay(50)
        }

        assertTrue("Expected auto-reconnect on toggle ON", connected)
        assertEquals(42512, AdbSecureVault.loadSnapshot(context).port)
        assertTrue(AdbConnectionManager.shouldSuppressPairingPrompt(context))
    }

    @Test
    fun statusBadgesAndVaultReconnectBannerRenderForConnectedAndToggledOffStates() {
        val keyPair = AdbSecureVault.loadOrCreateKeyPair(context)
        AdbSecureVault.saveConnectionSnapshot(
            context = context,
            host = "127.0.0.1",
            port = 40100,
            isPaired = true,
            keyPair = keyPair
        )

        composeTestRule.setContent {
            NameGenProTheme(darkTheme = true) {
                ShizukuDebuggingTogglesCard(
                    isUsbDebuggingEnabled = false,
                    isWirelessDebuggingEnabled = false,
                    isSessionForgotten = false,
                    isPaired = true,
                    adbStatusBadge = AdbConnectionManager.STATUS_TOGGLED_OFF,
                    onOpenDeveloperOptions = {},
                    onToggleUsbDebugging = {},
                    onToggleWirelessDebugging = {},
                    onOpenPairDialog = {},
                    onResetAndPairNewDevice = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("adb_vault_status_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText(AdbConnectionManager.STATUS_TOGGLED_OFF).assertIsDisplayed()
    }

    @Test
    fun pairingSheetDisplaysSecurelyPairedConnectedBannerWithoutRequiringNewCode() {
        val keyPair = AdbSecureVault.loadOrCreateKeyPair(context)
        AdbSecureVault.saveConnectionSnapshot(
            context = context,
            host = "127.0.0.1",
            port = 40100,
            isPaired = true,
            keyPair = keyPair
        )
        Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1)
        AdbConnectionManager.tcpPortProbeOverride = { _, port -> port == 40100 }
        AdbConnectionManager.verifiedHandshakeOverride = { host, port, _ ->
            Pair(true, "Active / Connected ($host:$port)")
        }

        composeTestRule.setContent {
            NameGenProTheme(darkTheme = true) {
                AdbPairingSheetContent(
                    initialTab = AdbPairingSheetTab.AUTOMATIC,
                    onDismissRequest = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("adb_vault_reconnect_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("adb_vault_instant_reconnect_button").assertIsDisplayed()
    }
}
