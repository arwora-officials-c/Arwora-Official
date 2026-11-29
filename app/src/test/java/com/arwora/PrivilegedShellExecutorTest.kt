package com.arwora

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.arwora.feature.system.shell.ShellExecutor
import com.arwora.feature.system.wifi.password.WifiPasswordRepository
import com.arwora.ui.screens.PrivilegeEngineBridgeCard
import com.arwora.ui.theme.NameGenProTheme
import com.arwora.utils.AnimationTweakManager
import com.arwora.utils.AppHiderManager
import com.arwora.utils.DnsSecureSettingsHelper
import com.arwora.utils.HiderPrivilegeMode
import com.arwora.utils.NativeShellResult
import com.arwora.utils.PrivilegeEngine
import com.arwora.utils.PrivilegedShellExecutor
import com.arwora.utils.RefreshRateManager
import com.arwora.utils.ShizukuBridge
import com.arwora.utils.UiInspectorManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w380dp-h800dp")
class PrivilegedShellExecutorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PrivilegedShellExecutor.resetTestOverrides()
        AppHiderManager.resetForTests(context)
    }

    @After
    fun tearDown() {
        PrivilegedShellExecutor.resetTestOverrides()
        AppHiderManager.resetForTests(context)
        PrivilegedShellExecutor.refreshEngineStatus(null)
    }

    @Test
    fun permissionCallbackImmediatelyUpdatesConnectedViaShizukuStateAndUi() {
        PrivilegedShellExecutor.shizukuBinderProbeOverride = { true }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { false }
        PrivilegedShellExecutor.adbReadyProbeOverride = { false }
        assertEquals(PrivilegeEngine.NONE, PrivilegedShellExecutor.resolveActiveEngine(context))

        // Simulate Shizuku.addRequestPermissionResultListener grant callback
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { true }
        ShizukuBridge.onPermissionResult(ShizukuBridge.REQUEST_CODE, PackageManager.PERMISSION_GRANTED)

        assertEquals(PrivilegeEngine.SHIZUKU, PrivilegedShellExecutor.activeEngine.value)
        assertEquals("Connected via Shizuku", PrivilegedShellExecutor.connectedStatusText.value)
        assertTrue(PrivilegedShellExecutor.isShizukuPermissionGranted.value)
        assertTrue(PrivilegedShellExecutor.isAnyEngineReady.value)

        composeTestRule.setContent {
            NameGenProTheme(darkTheme = true) {
                PrivilegeEngineBridgeCard(
                    engine = PrivilegedShellExecutor.activeEngine.value,
                    onClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Priority 1: Connected via Shizuku • Full shell parity active")
            .assertIsDisplayed()
    }

    @Test
    fun fallsBackToStandardShellOnlyWhenAllowed() = runTest {
        PrivilegedShellExecutor.shizukuBinderProbeOverride = { false }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { false }
        PrivilegedShellExecutor.adbReadyProbeOverride = { false }
        val executed = mutableListOf<String>()
        PrivilegedShellExecutor.standardShellRunnerOverride = { cmd, _ ->
            executed.add(cmd)
            NativeShellResult(success = true, output = "--------- beginning of main\nLog line", exitCode = 0)
        }

        // Privileged call must NOT use standard shell fallback
        val privilegedAttempt = PrivilegedShellExecutor.executeWithEngine(
            command = "pm hide com.example.target",
            context = context,
            allowStandardShellFallback = false
        )
        assertFalse(privilegedAttempt.success)
        assertEquals(PrivilegeEngine.NONE, privilegedAttempt.engineUsed)
        assertTrue(executed.isEmpty())

        // Logcat inspection allows unprivileged Standard Shell fallback
        val logcatRes = ShellExecutor.readLogcat(tailLines = 50, filterTag = "ArworaTag", context = context)
        assertEquals(0, logcatRes.exitCode)
        assertTrue(logcatRes.stdout.contains("Log line"))
        assertEquals(listOf("logcat -d -t 50 -s ArworaTag"), executed)
    }

    @Test
    fun fullCommandParityExecutesIdenticallyViaShizuku() = runTest {
        val shizukuCommands = mutableListOf<String>()
        PrivilegedShellExecutor.shizukuBinderProbeOverride = { true }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { true }
        PrivilegedShellExecutor.adbReadyProbeOverride = { false }
        PrivilegedShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            shizukuCommands.add(cmd)
            when {
                cmd.contains("WifiConfigStore.xml") -> NativeShellResult(
                    success = true,
                    output = """
                        <WifiConfigStoreData>
                          <NetworkList>
                            <Network>
                              <WifiConfiguration>
                                <string name="SSID">"ArworaLab5G"</string>
                                <string name="PreSharedKey">"HyperSecretPass2026"</string>
                                <string name="ConfigKey">"ArworaLab5G"WPA_PSK</string>
                              </WifiConfiguration>
                            </Network>
                          </NetworkList>
                        </WifiConfigStoreData>
                    """.trimIndent(),
                    exitCode = 0
                )
                cmd.startsWith("am start") -> NativeShellResult(true, "Starting: Intent { cmp=pkg/.MainActivity }", 0)
                else -> NativeShellResult(true, "ok", 0)
            }
        }

        // 1. Wi-Fi password extraction parity
        val wifiRepo = WifiPasswordRepository(context)
        wifiRepo.refreshSavedNetworks()
        val parsedNet = wifiRepo.networks.value.firstOrNull { it.ssid == "ArworaLab5G" }
        assertEquals("HyperSecretPass2026", parsedNet?.password)

        // 2. UI Inspector activity launching parity
        val launchRes = UiInspectorManager.launchActivityViaPrivilegedShell(
            context = context,
            packageName = "com.example.demo",
            activityName = ".MainActivity"
        )
        assertTrue(launchRes.success)
        assertEquals(PrivilegeEngine.SHIZUKU, launchRes.engine)
        assertTrue(launchRes.message.contains("Connected via Shizuku"))
        assertTrue(shizukuCommands.any { it == "am start -n com.example.demo/.MainActivity" })

        // 3. App Hider hide / unhide parity
        val hideRes = AppHiderManager.hideApp(context, "com.example.hiddenapp")
        assertTrue(hideRes.success)
        assertTrue(hideRes.systemLevelHidden)
        assertEquals(HiderPrivilegeMode.SHIZUKU, hideRes.privilegeMode)
        assertTrue(shizukuCommands.any { it == "pm hide com.example.hiddenapp" })

        val unhideRes = AppHiderManager.unhideApp(context, "com.example.hiddenapp")
        assertTrue(unhideRes.success)
        assertTrue(shizukuCommands.any { it == "pm unhide com.example.hiddenapp" })
        assertTrue(shizukuCommands.any { it == "pm enable com.example.hiddenapp" })

        // 4. Refresh rate, animation scales, private DNS tweaks parity
        assertTrue(RefreshRateManager.setRefreshRates(context, peak = 120f, min = 60f))
        assertTrue(shizukuCommands.contains("settings put system peak_refresh_rate 120.0"))
        assertTrue(shizukuCommands.contains("settings put system min_refresh_rate 60.0"))

        assertTrue(AnimationTweakManager.setAnimationScales(context, 0.5f))
        assertTrue(shizukuCommands.contains("settings put global window_animation_scale 0.5"))
        assertTrue(shizukuCommands.contains("settings put global transition_animation_scale 0.5"))
        assertTrue(shizukuCommands.contains("settings put global animator_duration_scale 0.5"))

        assertTrue(DnsSecureSettingsHelper.setPrivateDns(context, "hostname", "dns.adguard-dns.com"))
        assertTrue(shizukuCommands.contains("settings put global private_dns_mode hostname"))
        assertTrue(shizukuCommands.contains("settings put global private_dns_specifier dns.adguard-dns.com"))
    }
}
