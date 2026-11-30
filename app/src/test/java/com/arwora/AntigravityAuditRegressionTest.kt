package com.arwora

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.arwora.feature.home.weather.DailyWeatherPoint
import com.arwora.feature.home.weather.HourlyWeatherPoint
import com.arwora.feature.home.weather.WeatherAdvisoryEngine
import com.arwora.feature.home.weather.WeatherConditionType
import com.arwora.feature.home.weather.WeatherLocationSource
import com.arwora.feature.home.weather.WeatherSnapshot
import com.arwora.service.AutoClickerOverlayService
import com.arwora.service.AutoScrollOverlayService
import com.arwora.service.FloatingWindowService
import com.arwora.service.MockLocationService
import com.arwora.service.UiInspectorService
import com.arwora.utils.AdbShellExecutor
import com.arwora.utils.AppPermissionsHelper
import com.arwora.utils.AutoClickerManager
import com.arwora.utils.AutoVideoScrollManager
import com.arwora.utils.NativeShellResult
import com.arwora.utils.PrivilegeEngine
import com.arwora.utils.PrivilegedShellExecutor
import com.arwora.utils.UiInspectorManager
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AntigravityAuditRegressionTest {

    private lateinit var context: Context
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        originalLocale = Locale.getDefault()
        PrivilegedShellExecutor.resetTestOverrides()
    }

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
        PrivilegedShellExecutor.resetTestOverrides()
        UiInspectorManager.setServiceActive(false)
        AutoVideoScrollManager.setServiceActive(false)
        AutoClickerManager.setOverlayActive(false)
        com.arwora.utils.FakeGpsManager.stopMockLocation(context)
    }

    @Test
    fun versionMetadataMatchesBump262And1760() {
        assertEquals(262, BuildConfig.VERSION_CODE)
        assertEquals("1.76.0", BuildConfig.VERSION_NAME)
    }

    @Test
    fun stopPermissionDependentServicesDeactivatesAllOverlayAndScrollManagers() {
        UiInspectorManager.setServiceActive(true)
        AutoVideoScrollManager.setServiceActive(true)

        AppPermissionsHelper.stopPermissionDependentServices(context)

        assertFalse(UiInspectorManager.isServiceActive.value)
        assertFalse(AutoVideoScrollManager.isServiceActive.value)
    }

    @Test
    fun overlayServicesStopSafelyWithoutDrawOverlaysPermission() {
        UiInspectorManager.setServiceActive(true)
        val inspectorController = Robolectric.buildService(UiInspectorService::class.java).create()
        val inspectorService = inspectorController.get()
        assertFalse(UiInspectorService.isRunning)
        assertFalse(UiInspectorManager.isServiceActive.value)
        assertTrue(Shadows.shadowOf(inspectorService).isStoppedBySelf)
        inspectorController.destroy()

        AutoClickerManager.setOverlayActive(true)
        val clickerController = Robolectric.buildService(AutoClickerOverlayService::class.java).create()
        val clickerService = clickerController.get()
        assertFalse(AutoClickerOverlayService.isRunning)
        assertFalse(AutoClickerManager.isOverlayActive.value)
        assertTrue(Shadows.shadowOf(clickerService).isStoppedBySelf)
        clickerController.destroy()

        AutoVideoScrollManager.setServiceActive(true)
        val scrollController = Robolectric.buildService(AutoScrollOverlayService::class.java).create()
        val scrollService = scrollController.get()
        assertFalse(AutoScrollOverlayService.isRunning)
        assertFalse(AutoVideoScrollManager.isServiceActive.value)
        assertTrue(Shadows.shadowOf(scrollService).isStoppedBySelf)
        scrollController.destroy()

        val floatingController = Robolectric.buildService(FloatingWindowService::class.java).create()
        val floatingService = floatingController.get()
        assertFalse(FloatingWindowService.isRunning)
        assertTrue(Shadows.shadowOf(floatingService).isStoppedBySelf)
        floatingController.destroy()
    }

    @Test
    fun mockLocationServiceHandlesMissingMockPermissionWithoutCrashing() {
        com.arwora.utils.FakeGpsManager.stopMockLocation(context)
        val intent = Intent(context, MockLocationService::class.java).apply {
            action = MockLocationService.ACTION_START
            putExtra(MockLocationService.EXTRA_LAT, 23.8103)
            putExtra(MockLocationService.EXTRA_LNG, 90.4125)
            putExtra(MockLocationService.EXTRA_NAME, "Dhaka")
        }
        val controller = Robolectric.buildService(MockLocationService::class.java, intent)
            .create()
            .startCommand(0, 1)
        val service = controller.get()
        if (com.arwora.utils.FakeGpsManager.isMockingActive.value) {
            // Robolectric ShadowLocationManager permitted test providers; verify ACTION_STOP stops cleanly
            service.onStartCommand(
                Intent(context, MockLocationService::class.java).apply {
                    action = MockLocationService.ACTION_STOP
                },
                0,
                2
            )
            assertFalse(com.arwora.utils.FakeGpsManager.isMockingActive.value)
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        } else {
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        }
        controller.destroy()

        // Also verify failed startMockLocation (e.g. out-of-range coordinates) calls stopSelf without crashing
        val invalidController = Robolectric.buildService(
            MockLocationService::class.java,
            Intent(context, MockLocationService::class.java).apply {
                action = MockLocationService.ACTION_START
                putExtra(MockLocationService.EXTRA_LAT, 999.0)
                putExtra(MockLocationService.EXTRA_LNG, 90.4125)
                putExtra(MockLocationService.EXTRA_NAME, "Invalid")
            }
        ).create().startCommand(0, 3)
        assertTrue(Shadows.shadowOf(invalidController.get()).isStoppedBySelf)
        invalidController.destroy()
    }

    @Test
    fun weatherAdvisoryEngineUsesLocaleUsForNumericDecimals() {
        Locale.setDefault(Locale.FRANCE)
        val snapshot = WeatherSnapshot(
            temperatureCelsius = 30,
            highTempCelsius = 33,
            lowTempCelsius = 26,
            humidityPercent = 78,
            windSpeedKmh = 14,
            weatherCode = 63,
            conditionLabel = "Rain",
            conditionType = WeatherConditionType.RAIN,
            isDay = true,
            localityName = "Dhaka",
            locationSource = WeatherLocationSource.DEFAULT_CITY,
            latitude = 23.8103,
            longitude = 90.4125,
            fetchedAtMillis = 1_700_000_000_000L,
            visibilityKm = 8.4
        )
        val daily = listOf(
            DailyWeatherPoint(
                isoDate = "2026-11-30",
                dayLabel = "Today",
                highTempCelsius = 33,
                lowTempCelsius = 26,
                precipitationProbabilityMax = 80,
                precipitationSumMm = 18.5,
                windSpeedMaxKmh = 18,
                uvIndexMax = 4.0,
                weatherCode = 63,
                conditionLabel = "Rain",
                conditionType = WeatherConditionType.RAIN
            )
        )
        val hourly = listOf(
            HourlyWeatherPoint(
                isoTime = "2026-11-30T12:00",
                hourLabel = "12 PM",
                hourOfDay = 12,
                temperatureCelsius = 30,
                feelsLikeCelsius = 34,
                precipitationProbabilityPercent = 80,
                precipitationMm = 3.2,
                windSpeedKmh = 14,
                humidityPercent = 78,
                uvIndex = 4.0,
                weatherCode = 63,
                conditionLabel = "Rain",
                conditionType = WeatherConditionType.RAIN,
                isDay = true
            )
        )

        val farming = WeatherAdvisoryEngine.computeFarmingAdvice(snapshot, hourly, daily)
        assertTrue("Expected dot decimal in farming summary: ${farming.summary}", farming.summary.contains("18.5 mm"))
    }

    @Test
    fun adbShellExecutorDelegatesShizukuAndWirelessAdbParityToPrivilegedShellExecutor() = runTest {
        PrivilegedShellExecutor.shizukuBinderProbeOverride = { true }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { true }
        PrivilegedShellExecutor.adbReadyProbeOverride = { false }
        PrivilegedShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            NativeShellResult(success = true, output = "shizuku:$cmd", exitCode = 0)
        }

        val shizukuRes = AdbShellExecutor.execute("pm list packages", context = context)
        assertTrue(shizukuRes.success)
        assertEquals("shizuku:pm list packages", shizukuRes.output)
        assertEquals(PrivilegeEngine.SHIZUKU, AdbShellExecutor.resolveActiveEngine(context))

        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { false }
        PrivilegedShellExecutor.adbReadyProbeOverride = { true }
        PrivilegedShellExecutor.adbCommandRunnerOverride = { cmd, _ ->
            NativeShellResult(success = true, output = "adb:$cmd", exitCode = 0)
        }

        val adbRes = AdbShellExecutor.execute("pm list packages", context = context)
        assertTrue(adbRes.success)
        assertEquals("adb:pm list packages", adbRes.output)
        assertEquals(PrivilegeEngine.WIRELESS_ADB, AdbShellExecutor.resolveActiveEngine(context))
    }

    @Test
    fun appLockActivitySetsFlagSecureAndMaintainsBlackPrivacyBackdrop() {
        com.arwora.utils.AppLockerManager.init(context)
        com.arwora.utils.AppLockerManager.setPin(context, "1234")
        com.arwora.utils.AppLockerManager.setLockerEnabled(context, true)
        val lockedPkg = "com.example.lockedapp"
        if (!com.arwora.utils.AppLockerManager.isAppLocked(lockedPkg)) {
            com.arwora.utils.AppLockerManager.toggleAppLock(context, lockedPkg)
        }

        val controller = Robolectric.buildActivity(
            AppLockActivity::class.java,
            Intent(context, AppLockActivity::class.java).apply {
                putExtra(AppLockActivity.EXTRA_LOCK_MODE, AppLockActivity.MODE_APP_LOCK)
                putExtra(AppLockActivity.EXTRA_PACKAGE_NAME, lockedPkg)
            }
        )
        try {
            val activity = controller.create().get()
            assertFalse(activity.isFinishing)
            assertTrue(
                "AppLockActivity must enforce FLAG_SECURE to prevent preview leaks",
                (activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
            )
            controller.destroy()
        } finally {
            if (com.arwora.utils.AppLockerManager.isAppLocked(lockedPkg)) {
                com.arwora.utils.AppLockerManager.toggleAppLock(context, lockedPkg)
            }
            com.arwora.utils.AppLockerManager.setLockerEnabled(context, false)
            com.arwora.utils.AppLockerManager.clearUnlockSessions()
        }
    }

    @Test
    fun floatingInspectorLayoutIncludesLaunchActivityButtonAndLaunchesViaPrivilegedShell() = runTest {
        val themedCtx = android.view.ContextThemeWrapper(context, R.style.Theme_ArworaHyperToolkit)
        val inflated = android.view.LayoutInflater.from(themedCtx)
            .inflate(R.layout.layout_floating_inspector, null)
        val launchBtn = inflated.findViewById<android.widget.ImageButton>(R.id.inspector_launch_activity_btn)
        org.junit.Assert.assertNotNull("Expected inspector_launch_activity_btn in layout", launchBtn)

        PrivilegedShellExecutor.shizukuBinderProbeOverride = { true }
        PrivilegedShellExecutor.shizukuPermissionProbeOverride = { true }
        var capturedCmd: String? = null
        PrivilegedShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            capturedCmd = cmd
            NativeShellResult(success = true, output = "Starting: Intent { cmp=com.demo.app/.MainActivity }", exitCode = 0)
        }

        val launchRes = UiInspectorManager.launchActivityViaPrivilegedShell(
            context = context,
            packageName = "com.demo.app",
            activityName = ".MainActivity"
        )
        assertTrue(launchRes.success)
        assertEquals("am start -n com.demo.app/.MainActivity", capturedCmd)
    }
}
