package com.arwora

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.AnimationUtils
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.arwora.feature.system.location.LocationTrackerManager
import com.arwora.feature.system.optimizer.service.ScreenOffOptimizerManager
import com.arwora.ui.AppItemAdapter
import com.arwora.ui.motion.ActivityTransitionHelper
import com.arwora.ui.motion.applySpringTouchFeedback
import com.arwora.utils.AppHistoryReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DynamicAnimationSuiteTest {

    @Test
    fun allCustomMotionAndLayoutXmlAnimationsLoadCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val animIds = listOf(
            R.anim.slide_in_right,
            R.anim.slide_out_left,
            R.anim.slide_in_left,
            R.anim.slide_out_right,
            R.anim.fade_in,
            R.anim.fade_out,
            R.anim.item_animation_fall_down
        )
        animIds.forEach { animId ->
            val animation = AnimationUtils.loadAnimation(context, animId)
            assertNotNull("Expected animation resource $animId to load", animation)
            assertTrue(animation.duration > 0L)
        }

        val layoutController = AnimationUtils.loadLayoutAnimation(context, R.anim.layout_fall_down)
        assertNotNull(layoutController)
        assertNotNull(layoutController.animation)
    }

    @Test
    fun manifestEnablesLargeHeapAndBuildVersionMatchesReleaseTarget() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val flags = context.applicationInfo.flags
        assertTrue(
            "Expected android:largeHeap=\"true\" in AndroidManifest.xml",
            (flags and ApplicationInfo.FLAG_LARGE_HEAP) != 0
        )
        assertEquals(262, BuildConfig.VERSION_CODE)
        assertEquals("1.76.0", BuildConfig.VERSION_NAME)

        val animController = Robolectric.buildActivity(AnimationSettingsActivity::class.java).create()
        val activity = animController.get()
        ActivityTransitionHelper.enableHighRefreshRateAndHardwareAcceleration(activity.window)
        assertTrue(
            (activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED) != 0
        )
        animController.destroy()
    }

    @Test
    fun appItemAdapterAppliesSharedPoolAndFallDownLayoutAnimation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sharedPool = RecyclerView.RecycledViewPool()
        val recyclerView = RecyclerView(context)

        AppItemAdapter.applySmoothDefaults(
            recyclerView = recyclerView,
            sharedPool = sharedPool,
            enableFallDownAnimation = true
        )

        assertTrue(recyclerView.hasFixedSize())
        assertFalse(recyclerView.isNestedScrollingEnabled)
        assertSame(sharedPool, recyclerView.recycledViewPool)
        assertNotNull(recyclerView.layoutAnimation)
    }

    @Test
    fun viewSpringTouchFeedbackHandlesDownAndUpEventsWithoutCrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = View(context)
        view.applySpringTouchFeedback(pressedScale = 0.95f, enableHaptic = true)

        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val up = MotionEvent.obtain(now, now + 50L, MotionEvent.ACTION_UP, 10f, 10f, 0)
        try {
            view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
        }
        assertTrue(view.scaleX > 0f)
    }

    @Test
    fun activityTransitionHelperAndSecondaryActivitiesFinishCleanly() {
        val dnsController = Robolectric.buildActivity(DnsChangerActivity::class.java).create()
        val dnsActivity = dnsController.get()
        ActivityTransitionHelper.applyOpenTransition(dnsActivity)
        dnsActivity.finish()
        assertTrue(dnsActivity.isFinishing)
        dnsController.destroy()

        val animController = Robolectric.buildActivity(AnimationSettingsActivity::class.java).create()
        val animActivity = animController.get()
        ActivityTransitionHelper.startActivityWithTransition(
            animActivity,
            Intent(animActivity, QrScannerActivity::class.java),
            useFade = true
        )
        animActivity.finish()
        assertTrue(animActivity.isFinishing)
        animController.destroy()

        val splashController = Robolectric.buildActivity(SplashActivity::class.java).create()
        assertFalse(splashController.get().isFinishing)
        splashController.destroy()
    }

    @Test
    fun lifecycleManagersAndHistoryReceiverHandleSafeInvocation() {
        LocationTrackerManager.stopTracking()
        assertFalse(ScreenOffOptimizerManager.isServiceActive.value)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val receiver = AppHistoryReceiver()
        // Missing data URI should return cleanly
        receiver.onReceive(context, Intent(Intent.ACTION_PACKAGE_ADDED))
        // Replaced package with no prior action or valid package URI should not crash
        val removedIntent = Intent(Intent.ACTION_PACKAGE_REMOVED).apply {
            data = Uri.parse("package:com.example.nonexistent")
            putExtra(Intent.EXTRA_REPLACING, true)
        }
        receiver.onReceive(context, removedIntent)
    }
}
