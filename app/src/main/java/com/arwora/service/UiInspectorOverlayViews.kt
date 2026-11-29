package com.arwora.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.arwora.utils.NodeBoundsBox

/**
 * Full-screen touch-passthrough Canvas overlay that draws real-time
 * developer layout wireframes and the hovered Crosshair bounding box.
 */
internal class InspectorOverlayCanvasView(context: Context) : View(context) {

    private var boundsBoxes: List<NodeBoundsBox> = emptyList()
    private var hoveredBox: NodeBoundsBox? = null
    private var showLayoutBounds: Boolean = false
    private var showCrosshairHighlight: Boolean = false

    private val density = resources.displayMetrics.density
    private val locationOnScreen = IntArray(2)
    private val reusableRect = RectF()
    private val badgeRect = RectF()

    private val containerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(145, 148, 163, 184)
    }

    private val contentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        color = Color.argb(190, 56, 189, 248)
    }

    private val clickablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(215, 52, 211, 153)
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }

    private val highlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(42, 0, 229, 255)
    }

    private val highlightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#00E5FF")
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 20, 18, 24)
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#00E5FF")
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F2FE")
        textSize = 10f * density
        isFakeBoldText = true
    }

    fun updateOverlayData(
        bounds: List<NodeBoundsBox>,
        hovered: NodeBoundsBox?,
        layoutBoundsEnabled: Boolean,
        crosshairEnabled: Boolean
    ) {
        this.boundsBoxes = bounds
        this.hoveredBox = hovered
        this.showLayoutBounds = layoutBoundsEnabled
        this.showCrosshairHighlight = crosshairEnabled
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        getLocationOnScreen(locationOnScreen)
        val offsetX = locationOnScreen[0].toFloat()
        val offsetY = locationOnScreen[1].toFloat()

        if (showLayoutBounds) {
            for (box in boundsBoxes) {
                reusableRect.set(
                    box.left - offsetX,
                    box.top - offsetY,
                    box.right - offsetX,
                    box.bottom - offsetY
                )
                if (reusableRect.width() <= 1f || reusableRect.height() <= 1f) continue
                val paint = when {
                    box.isClickable -> clickablePaint
                    box.hasText -> contentPaint
                    else -> containerPaint
                }
                canvas.drawRect(reusableRect, paint)
            }
        }

        val activeHovered = hoveredBox
        if (showCrosshairHighlight && activeHovered != null) {
            reusableRect.set(
                activeHovered.left - offsetX,
                activeHovered.top - offsetY,
                activeHovered.right - offsetX,
                activeHovered.bottom - offsetY
            )
            if (reusableRect.width() > 0f && reusableRect.height() > 0f) {
                canvas.drawRect(reusableRect, highlightFillPaint)
                canvas.drawRect(reusableRect, highlightStrokePaint)

                val dpW = (activeHovered.widthPx / density).toInt()
                val dpH = (activeHovered.heightPx / density).toInt()
                val pillText = "${activeHovered.className} • ${dpW}x${dpH}dp"
                val textWidth = labelTextPaint.measureText(pillText)
                val padH = 6f * density
                val pillH = 18f * density
                val pillLeft = reusableRect.left.coerceIn(4f * density, (width - textWidth - padH * 2).coerceAtLeast(4f * density))
                val pillTop = if (reusableRect.top - pillH - 4f * density >= 0f) {
                    reusableRect.top - pillH - 4f * density
                } else {
                    (reusableRect.bottom + 4f * density).coerceAtMost((height - pillH).coerceAtLeast(0f))
                }
                badgeRect.set(pillLeft, pillTop, pillLeft + textWidth + padH * 2, pillTop + pillH)
                val radius = 6f * density
                canvas.drawRoundRect(badgeRect, radius, radius, labelBgPaint)
                canvas.drawRoundRect(badgeRect, radius, radius, labelBorderPaint)
                canvas.drawText(
                    pillText,
                    badgeRect.left + padH,
                    badgeRect.bottom - 5f * density,
                    labelTextPaint
                )
            }
        }
    }
}

/**
 * Movable target crosshair reticle dragged by the developer to inspect
 * any screen node without dispatching clicks to the underlying app.
 */
internal class CrosshairReticleView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(65, 0, 229, 255)
    }

    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#00E5FF")
    }

    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.parseColor("#34D399")
    }

    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F59E0B")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - 4f * density
        if (radius <= 0f) return

        canvas.drawCircle(cx, cy, radius, haloPaint)
        canvas.drawCircle(cx, cy, radius, outerRingPaint)
        canvas.drawCircle(cx, cy, radius * 0.56f, innerRingPaint)

        // Precision reticle ticks
        val tickGap = radius * 0.25f
        canvas.drawLine(cx - radius - 2f * density, cy, cx - tickGap, cy, outerRingPaint)
        canvas.drawLine(cx + tickGap, cy, cx + radius + 2f * density, cy, outerRingPaint)
        canvas.drawLine(cx, cy - radius - 2f * density, cx, cy - tickGap, outerRingPaint)
        canvas.drawLine(cx, cy + tickGap, cx, cy + radius + 2f * density, outerRingPaint)

        canvas.drawCircle(cx, cy, 3f * density, centerDotPaint)
    }
}
