package com.arwora.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.arwora.MainActivity
import com.arwora.R
import com.arwora.ui.motion.applySpringTouchFeedback
import com.arwora.utils.UiInspectorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Foreground floating developer suite overlay for real-time UI & Activity inspection,
 * draggable target crosshair node picking, layout wireframe bounds, 1-tap copy,
 * collapsible bubble pill mode, opacity slider, and position pin lock.
 */
class UiInspectorService : Service() {

    companion object {
        const val ACTION_START_INSPECTOR = "com.arwora.action.START_UI_INSPECTOR"
        const val ACTION_STOP_INSPECTOR = "com.arwora.action.STOP_UI_INSPECTOR"
        const val ACTION_TOGGLE_MINIMIZE = "com.arwora.action.TOGGLE_UI_INSPECTOR_MINIMIZE"
        const val EXTRA_OPEN_INSPECTOR_HISTORY = "extra_open_inspector_history"
        const val CHANNEL_ID = "ui_inspector_overlay_channel"
        const val NOTIFICATION_ID = 2077
        private const val CROSSHAIR_THROTTLE_MS = 45L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, UiInspectorService::class.java).apply {
                action = ACTION_START_INSPECTOR
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, UiInspectorService::class.java).apply {
                action = ACTION_STOP_INSPECTOR
            }
            context.stopService(intent)
        }
    }

    private lateinit var windowManager: WindowManager
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var rootView: View? = null
    private var rootContainer: LinearLayout? = null
    private var actionStrip: LinearLayout? = null
    private var opacityBar: LinearLayout? = null
    private var opacitySeekBar: SeekBar? = null
    private var opacityValueText: TextView? = null
    private var bodyContainer: LinearLayout? = null
    private var titleTextView: TextView? = null
    private var packageTextView: TextView? = null
    private var activityTextView: TextView? = null
    private var classLabelView: TextView? = null
    private var viewIdTextView: TextView? = null
    private var coordsTextView: TextView? = null
    private var elementTextView: TextView? = null
    private var flagsTextView: TextView? = null

    private var crosshairButton: ImageButton? = null
    private var boundsButton: ImageButton? = null
    private var pinButton: ImageButton? = null
    private var opacityButton: ImageButton? = null
    private var minimizeButton: ImageButton? = null

    private var canvasOverlayView: InspectorOverlayCanvasView? = null
    private var crosshairView: CrosshairReticleView? = null
    private var lastCrosshairSampleMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        val notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (!UiInspectorManager.canDrawOverlays(this)) {
            isRunning = false
            UiInspectorManager.setServiceActive(false)
            stopSelf()
            return
        }
        isRunning = true
        UiInspectorManager.setServiceActive(true)
        createFloatingOverlay()
        observeInspectionState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_INSPECTOR -> {
                UiInspectorManager.setServiceActive(false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MINIMIZE -> {
                UiInspectorManager.toggleMinimized()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        UiInspectorManager.setServiceActive(false)
        serviceScope.cancel()
        removeCrosshairReticle()
        removeCanvasOverlay()
        removeFloatingOverlay()
        super.onDestroy()
    }

    private fun observeInspectionState() {
        serviceScope.launch {
            combine(
                UiInspectorManager.currentPackage,
                UiInspectorManager.currentActivity,
                UiInspectorManager.lastInspection,
                UiInspectorManager.clickedElementSummary
            ) { pkg, activity, details, fallbackSummary ->
                QuadState(pkg, activity, details, fallbackSummary)
            }.collectLatest { (pkg, activity, details, fallbackSummary) ->
                packageTextView?.text = pkg.ifBlank { "Waiting for app..." }
                activityTextView?.text = activity
                if (details != null) {
                    classLabelView?.text = "VIEW • ${details.widgetType}"
                    viewIdTextView?.text = details.viewId ?: "No resource ID"
                    coordsTextView?.text = "X: ${details.centerX}, Y: ${details.centerY} • ${details.dimensionsLabel}"
                    val labelPart = when {
                        !details.text.isNullOrBlank() -> "Text: \"${details.text}\""
                        !details.contentDescription.isNullOrBlank() -> "Desc: \"${details.contentDescription}\""
                        else -> details.formattedSummary
                    }
                    elementTextView?.text = labelPart
                    flagsTextView?.text = details.flagsSummary
                } else {
                    classLabelView?.text = "VIEW CLASS • ID"
                    viewIdTextView?.text = "Tap or drag crosshair to inspect"
                    coordsTextView?.text = "X: —, Y: — • —"
                    elementTextView?.text = fallbackSummary
                    flagsTextView?.text = "Standby"
                }
            }
        }

        serviceScope.launch {
            combine(
                UiInspectorManager.isMinimized,
                UiInspectorManager.isCrosshairMode,
                UiInspectorManager.isLayoutBoundsEnabled,
                UiInspectorManager.isPositionLocked,
                UiInspectorManager.showOpacityControls,
                UiInspectorManager.overlayAlpha
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                UiControlsSnapshot(
                    minimized = values[0] as Boolean,
                    crosshair = values[1] as Boolean,
                    bounds = values[2] as Boolean,
                    pinned = values[3] as Boolean,
                    showOpacity = values[4] as Boolean,
                    alpha = values[5] as Float
                )
            }.collectLatest { state ->
                applyControlsUi(state)
            }
        }

        serviceScope.launch {
            combine(
                UiInspectorManager.layoutBoundsList,
                UiInspectorManager.hoveredBounds,
                UiInspectorManager.isLayoutBoundsEnabled,
                UiInspectorManager.isCrosshairMode
            ) { boundsList, hovered, boundsOn, crosshairOn ->
                OverlayDrawState(boundsList, hovered, boundsOn, crosshairOn)
            }.collectLatest { state ->
                val needCanvas = state.boundsOn || state.crosshairOn
                if (needCanvas) {
                    ensureCanvasOverlay()
                    canvasOverlayView?.updateOverlayData(
                        bounds = state.boundsList,
                        hovered = state.hovered,
                        layoutBoundsEnabled = state.boundsOn,
                        crosshairEnabled = state.crosshairOn
                    )
                } else {
                    removeCanvasOverlay()
                }
            }
        }
    }

    private fun applyControlsUi(state: UiControlsSnapshot) {
        val activeColor = Color.parseColor("#00E5FF")
        val emeraldColor = Color.parseColor("#10B981")
        val amberColor = Color.parseColor("#F59E0B")
        val mutedColor = Color.parseColor("#CBD5E1")

        crosshairButton?.setColorFilter(if (state.crosshair) activeColor else mutedColor)
        boundsButton?.setColorFilter(if (state.bounds) emeraldColor else mutedColor)
        pinButton?.setColorFilter(if (state.pinned) amberColor else mutedColor)
        opacityButton?.setColorFilter(if (state.showOpacity) activeColor else mutedColor)

        val percent = (state.alpha * 100f).roundToInt().coerceIn(50, 100)
        opacityValueText?.text = "$percent%"
        val targetProgress = (percent - 50).coerceIn(0, 50)
        if (opacitySeekBar?.progress != targetProgress) {
            opacitySeekBar?.progress = targetProgress
        }

        rootView?.alpha = if (state.minimized) {
            (state.alpha * 0.85f).coerceAtLeast(0.45f)
        } else {
            state.alpha
        }

        if (state.minimized) {
            bodyContainer?.visibility = View.GONE
            actionStrip?.visibility = View.GONE
            opacityBar?.visibility = View.GONE
            titleTextView?.text = "UI"
            rootContainer?.setPadding(dpToPx(10), dpToPx(6), dpToPx(10), dpToPx(6))
            minimizeButton?.setImageResource(R.drawable.ic_inspector_bounds)
        } else {
            bodyContainer?.visibility = View.VISIBLE
            actionStrip?.visibility = View.VISIBLE
            opacityBar?.visibility = if (state.showOpacity) View.VISIBLE else View.GONE
            titleTextView?.text = "UI Inspector"
            rootContainer?.setPadding(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(12))
            minimizeButton?.setImageResource(R.drawable.ic_inspector_minimize)
        }

        if (state.crosshair) {
            ensureCrosshairReticle()
        } else {
            removeCrosshairReticle()
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createFloatingOverlay() {
        if (rootView != null) return

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dpToPx(14)
            y = dpToPx(120)
        }

        val inflated = LayoutInflater.from(this).inflate(R.layout.layout_floating_inspector, null)
        inflated.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val container = inflated.findViewById<LinearLayout>(R.id.inspector_root_container)
        val liveDot = inflated.findViewById<View>(R.id.inspector_live_dot)
        val detailsChip = inflated.findViewById<LinearLayout>(R.id.inspector_details_chip)

        rootContainer = container
        actionStrip = inflated.findViewById(R.id.inspector_action_strip)
        opacityBar = inflated.findViewById(R.id.inspector_opacity_bar)
        opacitySeekBar = inflated.findViewById(R.id.inspector_opacity_seekbar)
        opacityValueText = inflated.findViewById(R.id.inspector_opacity_value)
        bodyContainer = inflated.findViewById(R.id.inspector_body_container)
        titleTextView = inflated.findViewById(R.id.inspector_title_text)
        packageTextView = inflated.findViewById(R.id.inspector_package_value)
        activityTextView = inflated.findViewById(R.id.inspector_activity_value)
        classLabelView = inflated.findViewById(R.id.inspector_class_label)
        viewIdTextView = inflated.findViewById(R.id.inspector_view_id_value)
        coordsTextView = inflated.findViewById(R.id.inspector_coords_value)
        elementTextView = inflated.findViewById(R.id.inspector_element_value)
        flagsTextView = inflated.findViewById(R.id.inspector_flags_value)

        val crosshairBtn = inflated.findViewById<ImageButton>(R.id.inspector_crosshair_btn)
        val boundsBtn = inflated.findViewById<ImageButton>(R.id.inspector_bounds_btn)
        val appInfoBtn = inflated.findViewById<ImageButton>(R.id.inspector_app_info_btn)
        val historyBtn = inflated.findViewById<ImageButton>(R.id.inspector_history_btn)
        val pinBtn = inflated.findViewById<ImageButton>(R.id.inspector_pin_btn)
        val opacityBtn = inflated.findViewById<ImageButton>(R.id.inspector_opacity_btn)
        val minBtn = inflated.findViewById<ImageButton>(R.id.inspector_minimize_btn)
        val closeBtn = inflated.findViewById<ImageButton>(R.id.inspector_close_btn)

        val copyPkgBtn = inflated.findViewById<ImageButton>(R.id.inspector_copy_pkg_btn)
        val launchActivityBtn = inflated.findViewById<ImageButton>(R.id.inspector_launch_activity_btn)
        val copyActivityBtn = inflated.findViewById<ImageButton>(R.id.inspector_copy_activity_btn)
        val copyIdBtn = inflated.findViewById<ImageButton>(R.id.inspector_copy_id_btn)
        val copyCoordsBtn = inflated.findViewById<ImageButton>(R.id.inspector_copy_coords_btn)

        crosshairButton = crosshairBtn
        boundsButton = boundsBtn
        pinButton = pinBtn
        opacityButton = opacityBtn
        minimizeButton = minBtn

        // M3 Expressive Dark surface (#141218) + tonal chips
        container.background = GradientDrawable().apply {
            setColor(Color.parseColor("#141218"))
            cornerRadius = dpToPx(20).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#353046"))
        }

        opacityBar?.background = GradientDrawable().apply {
            setColor(Color.parseColor("#1E1B29"))
            cornerRadius = dpToPx(12).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#2E2A3B"))
        }

        detailsChip.background = GradientDrawable().apply {
            setColor(Color.parseColor("#1E1B29"))
            cornerRadius = dpToPx(12).toFloat()
            setStroke(dpToPx(1), Color.parseColor("#2E2A3B"))
        }

        liveDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#10B981"))
        }

        val softTint = Color.parseColor("#CBD5E1")
        appInfoBtn.setColorFilter(softTint)
        historyBtn.setColorFilter(softTint)
        minBtn.setColorFilter(softTint)
        closeBtn.setColorFilter(Color.parseColor("#F87171"))
        copyPkgBtn.setColorFilter(Color.parseColor("#A78BFA"))
        launchActivityBtn?.setColorFilter(Color.parseColor("#10B981"))
        copyActivityBtn.setColorFilter(Color.parseColor("#60A5FA"))
        copyIdBtn.setColorFilter(Color.parseColor("#34D399"))
        copyCoordsBtn.setColorFilter(Color.parseColor("#38BDF8"))

        listOfNotNull(
            crosshairBtn, boundsBtn, appInfoBtn, historyBtn, pinBtn, opacityBtn,
            minBtn, closeBtn, copyPkgBtn, launchActivityBtn, copyActivityBtn, copyIdBtn, copyCoordsBtn
        ).forEach { btn ->
            btn.applySpringTouchFeedback(pressedScale = 0.90f, enableHaptic = true)
        }

        crosshairBtn.setOnClickListener {
            UiInspectorManager.toggleCrosshairMode()
            if (UiInspectorManager.isCrosshairMode.value) {
                val dm = resources.displayMetrics
                ArworaCoreAccessibilityService.instance?.inspectNodeAtPoint(
                    dm.widthPixels / 2,
                    dm.heightPixels / 2
                )
            }
        }

        boundsBtn.setOnClickListener {
            UiInspectorManager.toggleLayoutBounds()
            if (UiInspectorManager.isLayoutBoundsEnabled.value) {
                ArworaCoreAccessibilityService.instance?.refreshLayoutBoundsNow()
            }
        }

        appInfoBtn.setOnClickListener {
            val pkg = UiInspectorManager.currentPackage.value
            if (!UiInspectorManager.openInspectedAppInfo(this, pkg)) {
                Toast.makeText(this, "Inspect an app window first", Toast.LENGTH_SHORT).show()
            }
        }

        historyBtn.setOnClickListener {
            UiInspectorManager.setMinimized(true)
            UiInspectorManager.requestOpenHistorySheet()
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("skip_splash", true)
                putExtra(EXTRA_OPEN_INSPECTOR_HISTORY, true)
            }
            runCatching { startActivity(openIntent) }
        }

        pinBtn.setOnClickListener {
            UiInspectorManager.togglePositionLocked()
            val msg = if (UiInspectorManager.isPositionLocked.value) {
                "Overlay position locked"
            } else {
                "Overlay position unlocked"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        opacityBtn.setOnClickListener {
            UiInspectorManager.toggleOpacityControls()
        }

        opacitySeekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val alpha = (50 + progress) / 100f
                    UiInspectorManager.setOverlayAlpha(alpha)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        copyPkgBtn.setOnClickListener {
            val pkg = UiInspectorManager.currentPackage.value
            copyField("Package Name", pkg)
        }

        launchActivityBtn?.setOnClickListener {
            val pkg = UiInspectorManager.currentPackage.value
            val activity = UiInspectorManager.currentActivity.value
            if (UiInspectorManager.buildLaunchActivityCommand(pkg, activity) == null) {
                Toast.makeText(this, "Inspect an active app window first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            serviceScope.launch {
                val res = withContext(Dispatchers.IO) {
                    UiInspectorManager.launchActivityViaPrivilegedShell(
                        context = this@UiInspectorService,
                        packageName = pkg,
                        activityName = activity
                    )
                }
                Toast.makeText(this@UiInspectorService, res.message, Toast.LENGTH_SHORT).show()
            }
        }

        copyActivityBtn.setOnClickListener {
            val activity = UiInspectorManager.currentActivity.value
            copyField("Activity Name", activity)
        }

        copyIdBtn.setOnClickListener {
            val details = UiInspectorManager.lastInspection.value
            val idOrSummary = details?.viewId ?: details?.formattedSummary ?: ""
            copyField("View ID", idOrSummary)
        }

        copyCoordsBtn.setOnClickListener {
            val details = UiInspectorManager.lastInspection.value
            val coords = details?.coordinatesLabel ?: ""
            copyField("Tap Coordinates", coords)
        }

        minBtn.setOnClickListener {
            UiInspectorManager.toggleMinimized()
        }

        closeBtn.setOnClickListener {
            UiInspectorManager.setServiceActive(false)
            stopSelf()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        inflated.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (UiInspectorManager.isPositionLocked.value && !UiInspectorManager.isMinimized.value) {
                        return@setOnTouchListener true
                    }
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = (initialX + dx).coerceAtLeast(0)
                        params.y = (initialY + dy).coerceAtLeast(0)
                        runCatching { windowManager.updateViewLayout(inflated, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging && UiInspectorManager.isMinimized.value) {
                        UiInspectorManager.setMinimized(false)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching { windowManager.addView(inflated, params) }
            .onSuccess { rootView = inflated }
            .onFailure { removeFloatingOverlay() }
    }

    private fun copyField(label: String, value: String) {
        if (value.isBlank() || value.startsWith("Waiting")) {
            Toast.makeText(this, "Nothing to copy for $label yet", Toast.LENGTH_SHORT).show()
            return
        }
        if (UiInspectorManager.copyToClipboard(this, label, value)) {
            Toast.makeText(this, "Copied $label: $value", Toast.LENGTH_SHORT).show()
        }
    }

    private fun ensureCanvasOverlay() {
        if (canvasOverlayView != null) return
        val canvasView = InspectorOverlayCanvasView(this)
        canvasView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching { windowManager.addView(canvasView, params) }
            .onSuccess { canvasOverlayView = canvasView }
    }

    private fun removeCanvasOverlay() {
        canvasOverlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
            canvasOverlayView = null
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureCrosshairReticle() {
        if (crosshairView != null) return
        val sizePx = dpToPx(56)
        val dm = resources.displayMetrics
        val reticle = CrosshairReticleView(this)
        reticle.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - sizePx) / 2
            y = (dm.heightPixels - sizePx) / 2
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        reticle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    sampleCrosshairTarget(params.x + sizePx / 2, params.y + sizePx / 2, force = true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    params.x = (initialX + dx).coerceIn(0, (dm.widthPixels - sizePx).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (dm.heightPixels - sizePx).coerceAtLeast(0))
                    runCatching { windowManager.updateViewLayout(reticle, params) }
                    sampleCrosshairTarget(params.x + sizePx / 2, params.y + sizePx / 2, force = false)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    sampleCrosshairTarget(params.x + sizePx / 2, params.y + sizePx / 2, force = true)
                    true
                }
                else -> false
            }
        }

        runCatching { windowManager.addView(reticle, params) }
            .onSuccess { crosshairView = reticle }
    }

    private fun sampleCrosshairTarget(screenX: Int, screenY: Int, force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && (now - lastCrosshairSampleMs) < CROSSHAIR_THROTTLE_MS) return
        lastCrosshairSampleMs = now
        ArworaCoreAccessibilityService.instance?.inspectNodeAtPoint(screenX, screenY)
    }

    private fun removeCrosshairReticle() {
        crosshairView?.let { view ->
            runCatching { windowManager.removeView(view) }
            crosshairView = null
        }
    }

    private fun removeFloatingOverlay() {
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
            rootView = null
        }
        rootContainer = null
        actionStrip = null
        opacityBar = null
        opacitySeekBar = null
        opacityValueText = null
        bodyContainer = null
        titleTextView = null
        packageTextView = null
        activityTextView = null
        classLabelView = null
        viewIdTextView = null
        coordsTextView = null
        elementTextView = null
        flagsTextView = null
        crosshairButton = null
        boundsButton = null
        pinButton = null
        opacityButton = null
        minimizeButton = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "UI & Activity Inspector",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Floating developer overlay inspecting foreground activities and tapped UI nodes"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleMinIntent = Intent(this, UiInspectorService::class.java).apply {
            action = ACTION_TOGGLE_MINIMIZE
        }
        val toggleMinPending = PendingIntent.getService(
            this,
            1,
            toggleMinIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, UiInspectorService::class.java).apply {
            action = ACTION_STOP_INSPECTOR
        }
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("UI & Activity Inspector Active")
            .setContentText("Crosshair, layout bounds & activity logger running")
            .setSmallIcon(R.drawable.ic_inspector_crosshair)
            .setContentIntent(openPendingIntent)
            .addAction(R.drawable.ic_inspector_minimize, "Minimize", toggleMinPending)
            .addAction(R.drawable.ic_inspector_close, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    private data class QuadState<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private data class UiControlsSnapshot(
        val minimized: Boolean,
        val crosshair: Boolean,
        val bounds: Boolean,
        val pinned: Boolean,
        val showOpacity: Boolean,
        val alpha: Float
    )

    private data class OverlayDrawState(
        val boundsList: List<com.arwora.utils.NodeBoundsBox>,
        val hovered: com.arwora.utils.NodeBoundsBox?,
        val boundsOn: Boolean,
        val crosshairOn: Boolean
    )
}
