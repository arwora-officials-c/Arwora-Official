package com.arwora.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.arwora.service.ArworaCoreAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

enum class UiInspectionEventKind {
    ACTIVITY,
    CLICK,
    CROSSHAIR
}

data class NodeBoundsBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val className: String,
    val isClickable: Boolean,
    val hasText: Boolean
) {
    val widthPx: Int get() = (right - left).coerceAtLeast(0)
    val heightPx: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class UiElementInspection(
    val widgetType: String,
    val fullClassName: String,
    val viewId: String?,
    val shortViewId: String?,
    val text: String?,
    val contentDescription: String?,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
    val centerX: Int,
    val centerY: Int,
    val widthPx: Int,
    val heightPx: Int,
    val widthDp: Int,
    val heightDp: Int,
    val isClickable: Boolean,
    val isEnabled: Boolean,
    val isFocused: Boolean,
    val isVisibleToUser: Boolean,
    val formattedSummary: String
) {
    val coordinatesLabel: String
        get() = "$centerX, $centerY"

    val dimensionsLabel: String
        get() = if (widthPx > 0 || heightPx > 0) {
            "${widthPx}x${heightPx}px (${widthDp}x${heightDp}dp)"
        } else {
            "—"
        }

    val flagsSummary: String
        get() = buildList {
            if (isClickable) add("Clickable")
            if (isEnabled) add("Enabled")
            if (isFocused) add("Focused")
            if (isVisibleToUser) add("Visible")
        }.ifEmpty { listOf("Inactive") }.joinToString(" • ")
}

data class UiInspectionSnapshot(
    val id: Long,
    val kind: UiInspectionEventKind,
    val packageName: String,
    val activityName: String,
    val elementSummary: String,
    val viewClass: String? = null,
    val viewId: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val tapX: Int? = null,
    val tapY: Int? = null,
    val dimensionsLabel: String? = null,
    val stateFlagsLabel: String? = null,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class ActivityLaunchResult(
    val success: Boolean,
    val message: String,
    val engine: PrivilegeEngine
)

object UiInspectorManager {

    private const val MAX_HISTORY_ITEMS = 120
    private const val MAX_BOUNDS_NODES = 120
    private const val MAX_BOUNDS_DEPTH = 16
    private const val DEFAULT_ACTIVITY_LABEL = "Waiting for window..."
    private const val DEFAULT_ELEMENT_LABEL = "Tap any button or view to inspect"
    private const val MIN_ALPHA = 0.50f
    private const val MAX_ALPHA = 1.00f
    private const val DEFAULT_ALPHA = 0.94f

    private val SAFE_PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    private val SAFE_COMPONENT_REGEX = Regex("^[a-zA-Z0-9_.$]+$")
    private val snapshotIdGenerator = AtomicLong(1L)

    private val _isServiceActive = MutableStateFlow(false)
    val isServiceActive: StateFlow<Boolean> = _isServiceActive.asStateFlow()

    private val _isMinimized = MutableStateFlow(false)
    val isMinimized: StateFlow<Boolean> = _isMinimized.asStateFlow()

    private val _isCrosshairMode = MutableStateFlow(false)
    val isCrosshairMode: StateFlow<Boolean> = _isCrosshairMode.asStateFlow()

    private val _isLayoutBoundsEnabled = MutableStateFlow(false)
    val isLayoutBoundsEnabled: StateFlow<Boolean> = _isLayoutBoundsEnabled.asStateFlow()

    private val _isPositionLocked = MutableStateFlow(false)
    val isPositionLocked: StateFlow<Boolean> = _isPositionLocked.asStateFlow()

    private val _showOpacityControls = MutableStateFlow(false)
    val showOpacityControls: StateFlow<Boolean> = _showOpacityControls.asStateFlow()

    private val _overlayAlpha = MutableStateFlow(DEFAULT_ALPHA)
    val overlayAlpha: StateFlow<Float> = _overlayAlpha.asStateFlow()

    private val _currentPackage = MutableStateFlow("")
    val currentPackage: StateFlow<String> = _currentPackage.asStateFlow()

    private val _currentActivity = MutableStateFlow(DEFAULT_ACTIVITY_LABEL)
    val currentActivity: StateFlow<String> = _currentActivity.asStateFlow()

    private val _clickedElementSummary = MutableStateFlow(DEFAULT_ELEMENT_LABEL)
    val clickedElementSummary: StateFlow<String> = _clickedElementSummary.asStateFlow()

    private val _lastInspection = MutableStateFlow<UiElementInspection?>(null)
    val lastInspection: StateFlow<UiElementInspection?> = _lastInspection.asStateFlow()

    private val _hoveredBounds = MutableStateFlow<NodeBoundsBox?>(null)
    val hoveredBounds: StateFlow<NodeBoundsBox?> = _hoveredBounds.asStateFlow()

    private val _layoutBoundsList = MutableStateFlow<List<NodeBoundsBox>>(emptyList())
    val layoutBoundsList: StateFlow<List<NodeBoundsBox>> = _layoutBoundsList.asStateFlow()

    private val _recentHistory = MutableStateFlow<List<UiInspectionSnapshot>>(emptyList())
    val recentHistory: StateFlow<List<UiInspectionSnapshot>> = _recentHistory.asStateFlow()

    private val _isHistorySheetVisible = MutableStateFlow(false)
    val isHistorySheetVisible: StateFlow<Boolean> = _isHistorySheetVisible.asStateFlow()

    private val _openHistorySheetRequestCount = MutableStateFlow(0)
    val openHistorySheetRequestCount: StateFlow<Int> = _openHistorySheetRequestCount.asStateFlow()

    @Volatile
    private var lastCrosshairSignature: String? = null

    @Volatile
    private var lastCrosshairRecordMs: Long = 0L

    fun setServiceActive(active: Boolean) {
        _isServiceActive.value = active
        if (!active) {
            _isMinimized.value = false
            _isCrosshairMode.value = false
            _isLayoutBoundsEnabled.value = false
            _isPositionLocked.value = false
            _showOpacityControls.value = false
            _overlayAlpha.value = DEFAULT_ALPHA
            _currentPackage.value = ""
            _currentActivity.value = DEFAULT_ACTIVITY_LABEL
            _clickedElementSummary.value = DEFAULT_ELEMENT_LABEL
            _lastInspection.value = null
            _hoveredBounds.value = null
            _layoutBoundsList.value = emptyList()
            lastCrosshairSignature = null
        }
    }

    fun setMinimized(minimized: Boolean) {
        _isMinimized.value = minimized
    }

    fun toggleMinimized() {
        _isMinimized.value = !_isMinimized.value
    }

    fun setCrosshairMode(enabled: Boolean) {
        _isCrosshairMode.value = enabled
        if (!enabled) {
            _hoveredBounds.value = null
            lastCrosshairSignature = null
        }
    }

    fun toggleCrosshairMode() {
        setCrosshairMode(!_isCrosshairMode.value)
    }

    fun setLayoutBoundsEnabled(enabled: Boolean) {
        _isLayoutBoundsEnabled.value = enabled
        if (!enabled) {
            _layoutBoundsList.value = emptyList()
        }
    }

    fun toggleLayoutBounds() {
        setLayoutBoundsEnabled(!_isLayoutBoundsEnabled.value)
    }

    fun setPositionLocked(locked: Boolean) {
        _isPositionLocked.value = locked
    }

    fun togglePositionLocked() {
        _isPositionLocked.value = !_isPositionLocked.value
    }

    fun toggleOpacityControls() {
        _showOpacityControls.value = !_showOpacityControls.value
    }

    fun setOverlayAlpha(alpha: Float) {
        _overlayAlpha.value = alpha.coerceIn(MIN_ALPHA, MAX_ALPHA)
    }

    fun setHistorySheetVisible(visible: Boolean) {
        _isHistorySheetVisible.value = visible
    }

    fun requestOpenHistorySheet() {
        _isHistorySheetVisible.value = true
        _openHistorySheetRequestCount.value = _openHistorySheetRequestCount.value + 1
    }

    fun clearInspections() {
        _clickedElementSummary.value = DEFAULT_ELEMENT_LABEL
        _lastInspection.value = null
        _hoveredBounds.value = null
        _recentHistory.value = emptyList()
        lastCrosshairSignature = null
    }

    fun canDrawOverlays(context: Context): Boolean {
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        return ArworaCoreAccessibilityService.isAccessibilityEnabled(context)
    }

    fun copyToClipboard(context: Context, label: String, value: String): Boolean {
        if (value.isBlank()) return false
        return runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(label, value))
            clipboard != null
        }.getOrDefault(false)
    }

    fun openInspectedAppInfo(context: Context, packageName: String = _currentPackage.value): Boolean {
        val targetPkg = packageName.trim()
        if (targetPkg.isEmpty()) return false
        return runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$targetPkg")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun onWindowStateChanged(
        context: Context,
        packageName: String?,
        className: String?
    ) {
        if (!_isServiceActive.value) return
        val cleanPkg = packageName?.trim().orEmpty()
        if (cleanPkg.isEmpty()) return
        if (isIgnoredTransientPackage(cleanPkg)) return

        val resolvedClass = resolveFullClassName(cleanPkg, className)
        val packageChanged = _currentPackage.value != cleanPkg

        val isVerifiedActivity = resolvedClass != null &&
            isRegisteredActivity(context, cleanPkg, resolvedClass)
        val isLikelyWindowOrActivity = resolvedClass != null && isLikelyActivityClassName(resolvedClass)

        val previousPkg = _currentPackage.value
        val previousAct = _currentActivity.value

        if (isVerifiedActivity || isLikelyWindowOrActivity) {
            _currentPackage.value = cleanPkg
            _currentActivity.value = resolvedClass!!
        } else if (packageChanged) {
            _currentPackage.value = cleanPkg
            _currentActivity.value = cleanPkg
        }

        val updatedPkg = _currentPackage.value
        val updatedAct = _currentActivity.value
        if ((updatedPkg != previousPkg || updatedAct != previousAct) &&
            updatedPkg.isNotEmpty() &&
            updatedAct != DEFAULT_ACTIVITY_LABEL
        ) {
            appendHistorySnapshot(
                UiInspectionSnapshot(
                    id = snapshotIdGenerator.getAndIncrement(),
                    kind = UiInspectionEventKind.ACTIVITY,
                    packageName = updatedPkg,
                    activityName = updatedAct,
                    elementSummary = "Window entered: $updatedAct"
                )
            )
        }
    }

    fun onViewClicked(event: AccessibilityEvent?, density: Float = 2.0f) {
        if (!_isServiceActive.value || event == null) return
        val eventPkg = event.packageName?.toString()?.trim().orEmpty()
        if (eventPkg.isNotEmpty() && isIgnoredTransientPackage(eventPkg)) return

        val source = runCatching { event.source }.getOrNull()
        val inspection = try {
            extractElementDetails(
                source = source,
                fallbackClassName = event.className?.toString(),
                fallbackTexts = event.text,
                fallbackDescription = event.contentDescription,
                density = density
            )
        } finally {
            if (source != null) {
                recycleNodeSafely(source)
            }
        }

        if (eventPkg.isNotEmpty() && _currentPackage.value.isEmpty()) {
            _currentPackage.value = eventPkg
        }
        _lastInspection.value = inspection
        _clickedElementSummary.value = inspection.formattedSummary
        if (inspection.widthPx > 0 && inspection.heightPx > 0) {
            _hoveredBounds.value = NodeBoundsBox(
                left = inspection.boundsLeft,
                top = inspection.boundsTop,
                right = inspection.boundsRight,
                bottom = inspection.boundsBottom,
                className = inspection.widgetType,
                isClickable = inspection.isClickable,
                hasText = !inspection.text.isNullOrBlank() || !inspection.contentDescription.isNullOrBlank()
            )
        }

        appendHistorySnapshot(
            UiInspectionSnapshot(
                id = snapshotIdGenerator.getAndIncrement(),
                kind = UiInspectionEventKind.CLICK,
                packageName = eventPkg.ifEmpty { _currentPackage.value },
                activityName = _currentActivity.value,
                elementSummary = inspection.formattedSummary,
                viewClass = inspection.widgetType,
                viewId = inspection.viewId,
                text = inspection.text,
                contentDescription = inspection.contentDescription,
                tapX = inspection.centerX.takeIf { it > 0 || inspection.widthPx > 0 },
                tapY = inspection.centerY.takeIf { it > 0 || inspection.heightPx > 0 },
                dimensionsLabel = inspection.dimensionsLabel.takeIf { it != "—" },
                stateFlagsLabel = inspection.flagsSummary
            )
        )
    }

    fun inspectPointInTree(
        root: AccessibilityNodeInfo?,
        screenX: Int,
        screenY: Int,
        density: Float = 2.0f
    ): UiElementInspection? {
        if (!_isServiceActive.value || root == null) {
            _hoveredBounds.value = null
            return null
        }

        val candidates = mutableListOf<Triple<AccessibilityNodeInfo, Rect, Int>>()
        val toRecycle = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)

        var visited = 0
        while (queue.isNotEmpty() && visited < 180) {
            val (node, depth) = queue.removeFirst()
            visited++
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 0 && rect.height() > 0
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
            if (visible && validBounds && rect.contains(screenX, screenY)) {
                candidates.add(Triple(node, rect, depth))
            }

            if (depth < MAX_BOUNDS_DEPTH) {
                val count = node.childCount.coerceAtMost(24)
                for (i in 0 until count) {
                    val child = node.getChild(i) ?: continue
                    toRecycle.add(child)
                    queue.add(child to depth + 1)
                }
            }
        }

        val bestMatch = candidates.minWithOrNull(
            compareBy<Triple<AccessibilityNodeInfo, Rect, Int>>(
                { (_, rect, _) -> rect.width().toLong() * rect.height().toLong() },
                { (_, _, depth) -> -depth },
                { (node, _, _) ->
                    val hasRichSignal = !node.viewIdResourceName.isNullOrBlank() ||
                        !node.text.isNullOrBlank() ||
                        !node.contentDescription.isNullOrBlank() ||
                        node.isClickable
                    if (hasRichSignal) 0 else 1
                }
            )
        )

        val inspection = bestMatch?.let { (node, rect, _) ->
            val pkg = node.packageName?.toString()?.trim().orEmpty()
            if (pkg.isNotEmpty() && !isIgnoredTransientPackage(pkg) && _currentPackage.value.isEmpty()) {
                _currentPackage.value = pkg
            }
            val details = extractElementDetails(
                source = node,
                fallbackClassName = node.className?.toString(),
                density = density,
                overrideBounds = rect,
                pointFallbackX = screenX,
                pointFallbackY = screenY
            )
            _hoveredBounds.value = NodeBoundsBox(
                left = rect.left,
                top = rect.top,
                right = rect.right,
                bottom = rect.bottom,
                className = details.widgetType,
                isClickable = details.isClickable,
                hasText = !details.text.isNullOrBlank() || !details.contentDescription.isNullOrBlank()
            )
            _lastInspection.value = details
            _clickedElementSummary.value = details.formattedSummary

            val signature = "${details.widgetType}|${details.viewId}|${rect.left},${rect.top},${rect.right},${rect.bottom}"
            val now = System.currentTimeMillis()
            if (signature != lastCrosshairSignature && (now - lastCrosshairRecordMs) >= 650L) {
                lastCrosshairSignature = signature
                lastCrosshairRecordMs = now
                appendHistorySnapshot(
                    UiInspectionSnapshot(
                        id = snapshotIdGenerator.getAndIncrement(),
                        kind = UiInspectionEventKind.CROSSHAIR,
                        packageName = pkg.ifEmpty { _currentPackage.value },
                        activityName = _currentActivity.value,
                        elementSummary = details.formattedSummary,
                        viewClass = details.widgetType,
                        viewId = details.viewId,
                        text = details.text,
                        contentDescription = details.contentDescription,
                        tapX = details.centerX,
                        tapY = details.centerY,
                        dimensionsLabel = details.dimensionsLabel,
                        stateFlagsLabel = details.flagsSummary
                    )
                )
            }
            details
        }

        toRecycle.forEach { child ->
            if (child !== root) recycleNodeSafely(child)
        }
        if (bestMatch == null) {
            _hoveredBounds.value = null
        }
        return inspection
    }

    fun updateLayoutBoundsFromTree(
        root: AccessibilityNodeInfo?,
        maxNodes: Int = MAX_BOUNDS_NODES
    ): List<NodeBoundsBox> {
        if (!_isServiceActive.value || !_isLayoutBoundsEnabled.value || root == null) {
            _layoutBoundsList.value = emptyList()
            return emptyList()
        }

        val collected = ArrayList<NodeBoundsBox>(maxNodes.coerceAtMost(64))
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < maxNodes) {
            val (node, depth) = queue.removeFirst()
            visited++

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
            if (visible && rect.width() > 2 && rect.height() > 2) {
                val simpleClass = node.className?.toString()?.substringAfterLast('.')?.ifBlank { "View" } ?: "View"
                val hasText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
                collected.add(
                    NodeBoundsBox(
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        className = simpleClass,
                        isClickable = node.isClickable,
                        hasText = hasText
                    )
                )
            }

            if (depth < MAX_BOUNDS_DEPTH && visited < maxNodes) {
                val count = node.childCount.coerceAtMost(20)
                for (i in 0 until count) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child to depth + 1)
                }
            }

            if (node !== root) {
                recycleNodeSafely(node)
            }
        }

        while (queue.isNotEmpty()) {
            val leftover = queue.removeFirst().first
            if (leftover !== root) recycleNodeSafely(leftover)
        }

        _layoutBoundsList.value = collected
        return collected
    }

    fun extractElementDetails(
        source: AccessibilityNodeInfo?,
        fallbackClassName: String? = null,
        fallbackTexts: List<CharSequence>? = null,
        fallbackDescription: CharSequence? = null,
        density: Float = 2.0f,
        overrideBounds: Rect? = null,
        pointFallbackX: Int? = null,
        pointFallbackY: Int? = null
    ): UiElementInspection {
        val fullClassName = source?.className?.toString()?.takeIf { it.isNotBlank() }
            ?: fallbackClassName?.takeIf { it.isNotBlank() }
            ?: "android.view.View"
        val widgetType = fullClassName.substringAfterLast('.').ifBlank { "View" }

        val rawViewId = source?.viewIdResourceName?.trim()?.takeIf { it.isNotEmpty() }
        val shortViewId = rawViewId?.substringAfterLast(":id/")?.ifBlank { rawViewId }

        var extractedText = source?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        var extractedDesc = source?.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        if (source != null && extractedText == null && extractedDesc == null) {
            val childMatch = findFirstReadableChildLabel(source, maxNodes = 20)
            extractedText = childMatch.first
            extractedDesc = childMatch.second
        }

        if (extractedText == null) {
            extractedText = fallbackTexts
                ?.firstOrNull { !it.isNullOrBlank() }
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
        if (extractedDesc == null) {
            extractedDesc = fallbackDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }

        val rect = overrideBounds ?: Rect().also { r ->
            source?.getBoundsInScreen(r)
        }
        val hasBounds = rect.width() > 0 && rect.height() > 0
        val safeDensity = density.coerceAtLeast(0.75f)
        val widthPx = rect.width().coerceAtLeast(0)
        val heightPx = rect.height().coerceAtLeast(0)
        val widthDp = if (hasBounds) (widthPx / safeDensity).roundToInt() else 0
        val heightDp = if (hasBounds) (heightPx / safeDensity).roundToInt() else 0
        val centerX = if (hasBounds) rect.centerX() else (pointFallbackX ?: 0)
        val centerY = if (hasBounds) rect.centerY() else (pointFallbackY ?: 0)

        val isClickable = source?.isClickable ?: false
        val isEnabled = source?.isEnabled ?: true
        val isFocused = source?.isFocused ?: false
        val isVisible = source?.let { runCatching { it.isVisibleToUser }.getOrDefault(true) } ?: true

        val parts = mutableListOf(widgetType)
        if (!rawViewId.isNullOrEmpty()) {
            parts.add("ID: ${shortViewId ?: rawViewId}")
        }
        if (!extractedText.isNullOrEmpty()) {
            parts.add("Text: \"${clipLabel(extractedText)}\"")
        } else if (!extractedDesc.isNullOrEmpty()) {
            parts.add("Desc: \"${clipLabel(extractedDesc)}\"")
        }

        val summary = "[${parts.joinToString(" / ")}]"
        return UiElementInspection(
            widgetType = widgetType,
            fullClassName = fullClassName,
            viewId = rawViewId,
            shortViewId = shortViewId,
            text = extractedText,
            contentDescription = extractedDesc,
            boundsLeft = rect.left,
            boundsTop = rect.top,
            boundsRight = rect.right,
            boundsBottom = rect.bottom,
            centerX = centerX,
            centerY = centerY,
            widthPx = widthPx,
            heightPx = heightPx,
            widthDp = widthDp,
            heightDp = heightDp,
            isClickable = isClickable,
            isEnabled = isEnabled,
            isFocused = isFocused,
            isVisibleToUser = isVisible,
            formattedSummary = summary
        )
    }

    fun buildLaunchActivityCommand(packageName: String, activityName: String): String? {
        val cleanPkg = packageName.trim()
        val rawActivity = activityName.trim()
        if (!SAFE_PACKAGE_REGEX.matches(cleanPkg)) return null
        if (rawActivity.isEmpty() || !SAFE_COMPONENT_REGEX.matches(rawActivity)) return null

        val componentActivity = when {
            rawActivity.startsWith('.') -> rawActivity
            rawActivity == cleanPkg -> return null
            rawActivity.contains('.') -> rawActivity
            else -> "$cleanPkg.$rawActivity"
        }
        return "am start -n $cleanPkg/$componentActivity"
    }

    suspend fun launchActivityViaPrivilegedShell(
        context: Context,
        packageName: String,
        activityName: String
    ): ActivityLaunchResult {
        val command = buildLaunchActivityCommand(packageName, activityName)
            ?: return ActivityLaunchResult(
                success = false,
                message = "Invalid component name for activity launch",
                engine = PrivilegedShellExecutor.resolveActiveEngine(context)
            )

        val result = PrivilegedShellExecutor.executeWithEngine(command = command, context = context)
        val hasShellError = result.output.contains("Error", ignoreCase = true) ||
            result.output.contains("Exception", ignoreCase = true)
        val succeeded = result.success && !hasShellError
        val message = when {
            succeeded -> "Launched $activityName (${result.engineUsed.connectedStatusLabel})"
            result.engineUsed == PrivilegeEngine.NONE || result.engineUsed == PrivilegeEngine.STANDARD_SHELL ->
                "Connect Shizuku or Wireless ADB to launch activities directly"
            else -> result.output.ifBlank { "Unable to launch $activityName" }
        }
        return ActivityLaunchResult(
            success = succeeded,
            message = message,
            engine = result.engineUsed
        )
    }

    fun exportSessionLogAsJson(items: List<UiInspectionSnapshot> = _recentHistory.value): String {
        val root = JSONObject().apply {
            put("exportedAtMillis", System.currentTimeMillis())
            put("totalEvents", items.size)
            val arr = JSONArray()
            items.forEach { entry ->
                arr.put(
                    JSONObject().apply {
                        put("id", entry.id)
                        put("kind", entry.kind.name)
                        put("timestampMillis", entry.timestampMillis)
                        put("packageName", entry.packageName)
                        put("activityName", entry.activityName)
                        if (entry.viewClass != null) put("viewClass", entry.viewClass)
                        if (entry.viewId != null) put("viewId", entry.viewId)
                        if (entry.text != null) put("text", entry.text)
                        if (entry.contentDescription != null) put("contentDescription", entry.contentDescription)
                        if (entry.tapX != null) put("tapX", entry.tapX)
                        if (entry.tapY != null) put("tapY", entry.tapY)
                        if (entry.dimensionsLabel != null) put("dimensions", entry.dimensionsLabel)
                        if (entry.stateFlagsLabel != null) put("stateFlags", entry.stateFlagsLabel)
                        put("summary", entry.elementSummary)
                    }
                )
            }
            put("events", arr)
        }
        return root.toString(2)
    }

    fun exportSessionLogAsText(items: List<UiInspectionSnapshot> = _recentHistory.value): String {
        if (items.isEmpty()) return "Arwora UI & Activity Inspector Log — No recorded events."
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("=== Arwora UI & Activity Inspector Session Log ===")
            appendLine("Total Events: ${items.size}")
            appendLine()
            items.forEach { entry ->
                val ts = formatter.format(Date(entry.timestampMillis))
                appendLine("[$ts] [${entry.kind.name}] ${entry.packageName} / ${entry.activityName}")
                if (!entry.viewId.isNullOrBlank()) {
                    appendLine("  ID: ${entry.viewId}")
                }
                if (entry.tapX != null && entry.tapY != null) {
                    appendLine("  Coords: (${entry.tapX}, ${entry.tapY})  Size: ${entry.dimensionsLabel ?: "-"}")
                }
                if (!entry.stateFlagsLabel.isNullOrBlank()) {
                    appendLine("  Flags: ${entry.stateFlagsLabel}")
                }
                appendLine("  Summary: ${entry.elementSummary}")
                appendLine()
            }
        }.trimEnd()
    }

    private fun appendHistorySnapshot(snapshot: UiInspectionSnapshot) {
        _recentHistory.value = (listOf(snapshot) + _recentHistory.value).take(MAX_HISTORY_ITEMS)
    }

    internal fun resolveFullClassName(packageName: String, rawClassName: String?): String? {
        val trimmed = rawClassName?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith('.')) {
            "$packageName$trimmed"
        } else {
            trimmed
        }
    }

    internal fun isLikelyActivityClassName(fullClassName: String): Boolean {
        if (fullClassName.startsWith("android.widget.") ||
            fullClassName.startsWith("android.view.") ||
            fullClassName.startsWith("android.inputmethodservice.") ||
            fullClassName.startsWith("androidx.compose.") ||
            fullClassName.startsWith("androidx.recyclerview.")
        ) {
            return false
        }
        if (fullClassName.contains("Toast", ignoreCase = true) ||
            fullClassName.contains("PopupWindow", ignoreCase = true)
        ) {
            return false
        }
        return fullClassName.contains('.')
    }

    private fun isIgnoredTransientPackage(packageName: String): Boolean {
        return packageName.contains("inputmethod", ignoreCase = true) ||
            packageName == "com.android.systemui"
    }

    private fun isRegisteredActivity(context: Context, packageName: String, className: String): Boolean {
        return runCatching {
            val cn = ComponentName(packageName, className)
            @Suppress("DEPRECATION")
            context.packageManager.getActivityInfo(cn, 0)
            true
        }.getOrDefault(false)
    }

    private fun findFirstReadableChildLabel(
        root: AccessibilityNodeInfo,
        maxNodes: Int
    ): Pair<String?, String?> {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val initialCount = root.childCount.coerceAtMost(10)
        for (i in 0 until initialCount) {
            root.getChild(i)?.let { queue.add(it) }
        }

        var foundText: String? = null
        var foundDesc: String? = null
        var visited = 0

        while (queue.isNotEmpty() && visited < maxNodes) {
            val node = queue.removeFirst()
            visited++
            val t = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val d = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (t != null) {
                foundText = t
                recycleNodeSafely(node)
                break
            }
            if (foundDesc == null && d != null) {
                foundDesc = d
            }
            val childCount = node.childCount.coerceAtMost(8)
            for (i in 0 until childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
            recycleNodeSafely(node)
        }

        while (queue.isNotEmpty()) {
            recycleNodeSafely(queue.removeFirst())
        }
        return foundText to foundDesc
    }

    private fun clipLabel(value: String, maxChars: Int = 48): String {
        val singleLine = value.replace('\n', ' ').replace('\r', ' ').trim()
        return if (singleLine.length > maxChars) {
            singleLine.take(maxChars - 1) + "…"
        } else {
            singleLine
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleNodeSafely(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { node.recycle() }
        }
    }
}
