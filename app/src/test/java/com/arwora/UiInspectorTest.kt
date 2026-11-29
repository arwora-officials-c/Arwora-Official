package com.arwora

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.arwora.service.ArworaCoreAccessibilityService
import com.arwora.service.UiInspectorService
import com.arwora.ui.screens.SystemDashboardScreen
import com.arwora.ui.theme.NameGenProTheme
import com.arwora.utils.AdbShellExecutor
import com.arwora.utils.NativeShellResult
import com.arwora.utils.PrivilegeEngine
import com.arwora.utils.UiInspectionEventKind
import com.arwora.utils.UiInspectorManager
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h900dp")
class UiInspectorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AdbShellExecutor.resetTestOverrides()
        ShadowSettings.setCanDrawOverlays(false)
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        UiInspectorManager.setServiceActive(false)
        UiInspectorManager.clearInspections()
        UiInspectorManager.setHistorySheetVisible(false)
    }

    @After
    fun tearDown() {
        UiInspectorManager.setHistorySheetVisible(false)
        UiInspectorManager.setServiceActive(false)
        UiInspectorManager.clearInspections()
        ShadowSettings.setCanDrawOverlays(false)
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        AdbShellExecutor.resetTestOverrides()
    }

    @Test
    fun managerTracksActivityTransitionsFiltersNoiseAndRecordsTimeline() {
        UiInspectorManager.onWindowStateChanged(context, "com.example.app", ".MainActivity")
        assertEquals("Waiting for window...", UiInspectorManager.currentActivity.value)

        UiInspectorManager.setServiceActive(true)
        UiInspectorManager.onWindowStateChanged(context, "com.example.app", ".MainActivity")
        assertEquals("com.example.app", UiInspectorManager.currentPackage.value)
        assertEquals("com.example.app.MainActivity", UiInspectorManager.currentActivity.value)
        assertEquals(1, UiInspectorManager.recentHistory.value.size)
        assertEquals(UiInspectionEventKind.ACTIVITY, UiInspectorManager.recentHistory.value.first().kind)

        // Widget noise within same package should not overwrite real Activity
        UiInspectorManager.onWindowStateChanged(context, "com.example.app", "android.widget.FrameLayout")
        assertEquals("com.example.app.MainActivity", UiInspectorManager.currentActivity.value)

        // SystemUI transient packages should be ignored
        UiInspectorManager.onWindowStateChanged(context, "com.android.systemui", "com.android.systemui.shade.ShadeWindow")
        assertEquals("com.example.app.MainActivity", UiInspectorManager.currentActivity.value)

        // Switching package with generic widget class falls back to package name instead of FrameLayout
        UiInspectorManager.onWindowStateChanged(context, "com.other.settings", "android.widget.FrameLayout")
        assertEquals("com.other.settings", UiInspectorManager.currentPackage.value)
        assertEquals("com.other.settings", UiInspectorManager.currentActivity.value)

        // Deactivating resets active inspection labels cleanly
        UiInspectorManager.setServiceActive(false)
        assertEquals("Waiting for window...", UiInspectorManager.currentActivity.value)
        assertEquals("", UiInspectorManager.currentPackage.value)
    }

    @Test
    fun managerExtractsRichNodeDetailsBoundsCoordinatesAndFlags() {
        val node = AccessibilityNodeInfo.obtain().apply {
            className = "com.google.android.material.button.MaterialButton"
            viewIdResourceName = "com.whatsapp:id/send"
            text = "Send"
            isClickable = true
            isEnabled = true
            isFocused = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(800, 1700, 1000, 1820))
        }
        val inspected = UiInspectorManager.extractElementDetails(node, density = 2.0f)
        assertEquals("MaterialButton", inspected.widgetType)
        assertEquals("com.whatsapp:id/send", inspected.viewId)
        assertEquals("send", inspected.shortViewId)
        assertEquals("Send", inspected.text)
        assertEquals("900, 1760", inspected.coordinatesLabel)
        assertEquals("200x120px (100x60dp)", inspected.dimensionsLabel)
        assertTrue(inspected.flagsSummary.contains("Clickable"))
        assertTrue(inspected.flagsSummary.contains("Enabled"))
        assertTrue(inspected.flagsSummary.contains("Focused"))
        assertTrue(inspected.flagsSummary.contains("Visible"))
        assertEquals("[MaterialButton / ID: send / Text: \"Send\"]", inspected.formattedSummary)

        UiInspectorManager.setServiceActive(true)
        val clickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
            packageName = "com.whatsapp"
            className = "android.widget.ImageButton"
            contentDescription = "Attach media"
        }
        UiInspectorManager.onViewClicked(clickEvent, density = 2.0f)
        assertEquals("[ImageButton / Desc: \"Attach media\"]", UiInspectorManager.clickedElementSummary.value)
        assertEquals(UiInspectionEventKind.CLICK, UiInspectorManager.recentHistory.value.first().kind)
    }

    @Test
    fun crosshairInspectPointSelectsDeepestEnclosingChildAndLayoutBoundsCollectsBoxes() {
        UiInspectorManager.setServiceActive(true)
        UiInspectorManager.setCrosshairMode(true)
        UiInspectorManager.setLayoutBoundsEnabled(true)

        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.demo.shop"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 1080, 1920))
        }
        val container = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.demo.shop"
            className = "android.widget.LinearLayout"
            isVisibleToUser = true
            setBoundsInScreen(Rect(40, 200, 1040, 600))
        }
        val buyBtn = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.demo.shop"
            className = "android.widget.Button"
            viewIdResourceName = "com.demo.shop:id/btn_checkout"
            text = "Checkout"
            isClickable = true
            isEnabled = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(100, 280, 500, 400))
        }
        shadowOf(root).addChild(container)
        shadowOf(container).addChild(buyBtn)

        // Crosshair inside nested button picks buyBtn (smallest enclosing box)
        val picked = UiInspectorManager.inspectPointInTree(root, screenX = 250, screenY = 340, density = 2.0f)
        assertNotNull(picked)
        assertEquals("Button", picked!!.widgetType)
        assertEquals("com.demo.shop:id/btn_checkout", picked.viewId)
        assertEquals("Checkout", picked.text)
        assertEquals("300, 340", picked.coordinatesLabel)
        assertNotNull(UiInspectorManager.hoveredBounds.value)
        assertEquals(100, UiInspectorManager.hoveredBounds.value!!.left)
        assertEquals(UiInspectionEventKind.CROSSHAIR, UiInspectorManager.recentHistory.value.first().kind)

        // Layout bounds wireframe captures all 3 visible boxes
        val boxes = UiInspectorManager.updateLayoutBoundsFromTree(root)
        assertEquals(3, boxes.size)
        assertTrue(boxes.any { it.isClickable && it.className == "Button" })

        UiInspectorManager.setLayoutBoundsEnabled(false)
        assertTrue(UiInspectorManager.layoutBoundsList.value.isEmpty())
    }

    @Test
    fun activityLauncherSanitizesCommandsExecutesViaShizukuAndExportsSessionLogs() {
        assertEquals(
            "am start -n com.example.app/.MainActivity",
            UiInspectorManager.buildLaunchActivityCommand("com.example.app", ".MainActivity")
        )
        assertEquals(
            "am start -n com.example.app/com.example.app.DebugActivity",
            UiInspectorManager.buildLaunchActivityCommand("com.example.app", "com.example.app.DebugActivity")
        )
        assertNull(UiInspectorManager.buildLaunchActivityCommand("com.example;rm -rf /", ".MainActivity"))
        assertNull(UiInspectorManager.buildLaunchActivityCommand("com.example.app", "MainActivity && echo pwn"))

        var executedCmd: String? = null
        AdbShellExecutor.shizukuBinderProbeOverride = { true }
        AdbShellExecutor.shizukuPermissionProbeOverride = { true }
        AdbShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            executedCmd = cmd
            NativeShellResult(success = true, output = "Starting: Intent { cmp=com.example.app/.HiddenActivity }", exitCode = 0)
        }

        val launchResult = runBlocking {
            UiInspectorManager.launchActivityViaPrivilegedShell(
                context = context,
                packageName = "com.example.app",
                activityName = "com.example.app.HiddenActivity"
            )
        }
        assertTrue(launchResult.success)
        assertEquals(PrivilegeEngine.SHIZUKU, launchResult.engine)
        assertEquals("am start -n com.example.app/com.example.app.HiddenActivity", executedCmd)

        UiInspectorManager.setServiceActive(true)
        UiInspectorManager.onWindowStateChanged(context, "com.example.app", "com.example.app.HiddenActivity")
        val json = UiInspectorManager.exportSessionLogAsJson()
        val parsed = JSONObject(json)
        assertEquals(1, parsed.getInt("totalEvents"))
        assertEquals("com.example.app", parsed.getJSONArray("events").getJSONObject(0).getString("packageName"))

        val txt = UiInspectorManager.exportSessionLogAsText()
        assertTrue(txt.contains("com.example.app.HiddenActivity"))
        assertTrue(txt.contains("[ACTIVITY]"))
    }

    @Test
    fun overlayUxControlsAlphaPinLockCopyAndAppInfoWork() {
        UiInspectorManager.setServiceActive(true)
        UiInspectorManager.setOverlayAlpha(0.20f)
        assertEquals(0.50f, UiInspectorManager.overlayAlpha.value, 0.001f)
        UiInspectorManager.setOverlayAlpha(0.78f)
        assertEquals(0.78f, UiInspectorManager.overlayAlpha.value, 0.001f)

        assertFalse(UiInspectorManager.isPositionLocked.value)
        UiInspectorManager.togglePositionLocked()
        assertTrue(UiInspectorManager.isPositionLocked.value)

        UiInspectorManager.toggleOpacityControls()
        assertTrue(UiInspectorManager.showOpacityControls.value)

        assertTrue(UiInspectorManager.copyToClipboard(context, "View ID", "com.whatsapp:id/send"))
        assertTrue(UiInspectorManager.openInspectedAppInfo(context, "com.whatsapp"))
        val launchedAppInfo = shadowOf(context as Application).nextStartedActivity
        assertNotNull(launchedAppInfo)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launchedAppInfo.action)
        assertEquals("package:com.whatsapp", launchedAppInfo.dataString)
    }

    @Test
    fun coreAccessibilityServiceForwardsWindowAndClickEventsOnlyWhenInspectorActive() {
        val controller = Robolectric.buildService(ArworaCoreAccessibilityService::class.java)
        val service = controller.create().get()
        try {
            val windowEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
                packageName = "com.demo.notes"
                className = "com.demo.notes.EditorActivity"
            }
            val clickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                packageName = "com.demo.notes"
                className = "android.widget.Button"
                text.add("Save Note")
            }

            service.onAccessibilityEvent(windowEvent)
            service.onAccessibilityEvent(clickEvent)
            assertEquals("Waiting for window...", UiInspectorManager.currentActivity.value)
            assertEquals("Tap any button or view to inspect", UiInspectorManager.clickedElementSummary.value)

            UiInspectorManager.setServiceActive(true)
            service.onAccessibilityEvent(windowEvent)
            service.onAccessibilityEvent(clickEvent)
            assertEquals("com.demo.notes.EditorActivity", UiInspectorManager.currentActivity.value)
            assertEquals("[Button / Text: \"Save Note\"]", UiInspectorManager.clickedElementSummary.value)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun uiInspectorServiceLifecycleHandlesMinimizeAndStopActions() {
        val controller = Robolectric.buildService(UiInspectorService::class.java)
        val service = controller.create().get()
        try {
            assertTrue(UiInspectorService.isRunning)
            assertTrue(UiInspectorManager.isServiceActive.value)
            assertFalse(UiInspectorManager.isMinimized.value)

            service.onStartCommand(
                Intent(context, UiInspectorService::class.java).apply {
                    action = UiInspectorService.ACTION_TOGGLE_MINIMIZE
                },
                0,
                1
            )
            assertTrue(UiInspectorManager.isMinimized.value)

            service.onStartCommand(
                Intent(context, UiInspectorService::class.java).apply {
                    action = UiInspectorService.ACTION_STOP_INSPECTOR
                },
                0,
                2
            )
            assertFalse(UiInspectorManager.isServiceActive.value)
        } finally {
            controller.destroy()
            assertFalse(UiInspectorService.isRunning)
        }
    }

    @Test
    fun systemDashboardCardGuidesPermissionsLaunchesServiceAndOpensSearchableHistorySheet() {
        val app = ApplicationProvider.getApplicationContext<NameGenApplication>()
        UiInspectorManager.setServiceActive(true)
        UiInspectorManager.onWindowStateChanged(context, "com.demo.mail", "com.demo.mail.InboxActivity")
        UiInspectorManager.onWindowStateChanged(context, "com.demo.notes", "com.demo.notes.SettingsActivity")
        UiInspectorManager.setServiceActive(false)

        AdbShellExecutor.shizukuBinderProbeOverride = { true }
        AdbShellExecutor.shizukuPermissionProbeOverride = { true }
        var launchedCmd: String? = null
        AdbShellExecutor.shizukuCommandRunnerOverride = { cmd, _ ->
            launchedCmd = cmd
            NativeShellResult(success = true, output = "Starting: Intent", exitCode = 0)
        }

        composeTestRule.setContent {
            val navController = rememberNavController()
            NameGenProTheme(darkTheme = true) {
                SystemDashboardScreen(
                    navController = navController,
                    appManagerViewModel = app.appManagerViewModel,
                    isVisible = true
                )
            }
        }
        composeTestRule.waitForIdle()

        val list = composeTestRule.onNodeWithTag("system_dashboard_lazy_column")
        list.performScrollToNode(hasTestTag("system_ui_inspector_card"))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("UI & Activity Inspector").assertIsDisplayed()
        composeTestRule.onNodeWithText("Setup", useUnmergedTree = true).assertIsDisplayed()

        // 1. Missing overlay permission -> shows OverlayPermissionGuidanceDialog
        composeTestRule.onNodeWithTag("ui_inspector_dashboard_switch").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("overlay_dialog_status_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()

        // 2. Grant overlay, missing accessibility -> shows AccessibilityGuidanceDialog
        ShadowSettings.setCanDrawOverlays(true)
        composeTestRule.onNodeWithTag("ui_inspector_dashboard_switch").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("accessibility_dialog_status_pill").assertIsDisplayed()
        composeTestRule.onNodeWithText("Arwora Core Service").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()

        // 3. Grant both -> starts UiInspectorService
        val coreComponent = ComponentName(context.packageName, ArworaCoreAccessibilityService::class.java.name)
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            coreComponent.flattenToString()
        )
        shadowOf(app).clearStartedServices()

        composeTestRule.onNodeWithTag("ui_inspector_dashboard_switch").performClick()
        composeTestRule.waitForIdle()

        val startedIntent = shadowOf(app).nextStartedService
        assertNotNull("Expected UiInspectorService to be started", startedIntent)
        assertEquals(UiInspectorService.ACTION_START_INSPECTOR, startedIntent.action)
        assertEquals(UiInspectorService::class.java.name, startedIntent.component?.className)

        // 4. Open Session History Sheet, search, and launch an Activity via Shizuku/ADB
        composeTestRule.onNodeWithTag("ui_inspector_history_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ui_inspector_history_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithText("com.demo.notes.SettingsActivity").assertIsDisplayed()
        composeTestRule.onNodeWithTag("inspector_history_search_input").performTextInput("Inbox")
        composeTestRule.waitForIdle()

        assertEquals(0, composeTestRule.onAllNodesWithText("com.demo.notes.SettingsActivity").fetchSemanticsNodes().size)
        composeTestRule.onNodeWithText("com.demo.mail.InboxActivity").assertIsDisplayed()

        val inboxEntryId = UiInspectorManager.recentHistory.value.first { it.packageName == "com.demo.mail" }.id
        composeTestRule.onNodeWithTag("inspector_launch_activity_$inboxEntryId").performClick()
        composeTestRule.waitForIdle()

        assertEquals("am start -n com.demo.mail/com.demo.mail.InboxActivity", launchedCmd)
    }
}
