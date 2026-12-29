package com.control.bt7.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Professional Auto-Resizing Circular D-Pad with X-shaped 4-Sector Touch Zones:
 * - Auto-scales cleanly to fit available space (never clips when keyboard opens!).
 * - Zero dead zones: entire outer ring is divided diagonally (45/135/225/315 deg) into UP/RIGHT/DOWN/LEFT.
 * - Full-wedge glow feedback + subtle X divider lines + proportional chevrons & center OK button.
 */
class ProDpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Zone {
        NONE, UP, RIGHT, DOWN, LEFT, CENTER
    }

    var maxDiameterDp: Float = 242f
        set(value) {
            field = value
            requestLayout()
        }

    var onDirectionDown: ((Zone) -> Unit)? = null
    var onDirectionUp: (() -> Unit)? = null
    var onCenterClick: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var pressedZone: Zone = Zone.NONE

    private val outerRect = RectF()
    private val innerRect = RectF()
    private val wedgePath = Path()
    private val chevronPath = Path()

    private val ringFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#0F1218")
    }

    private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#242B37")
        strokeWidth = 1.2f * density
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#1F2633")
        strokeWidth = 1.15f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val wedgeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#332563EB")
    }

    private val wedgeEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#9060A5FA")
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val centerGapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#080A0F")
    }

    private val centerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2563EB")
    }

    private val centerPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1D4ED8")
    }

    private val centerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#4D93C5FD")
        strokeWidth = 1.1f * density
    }

    private val chevronIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#D1D5DB")
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val chevronActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val okRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }

    private val okDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxDiamPx = (maxDiameterDp * density).toInt()
        val marginPx = (8f * density).toInt()

        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)

        val availW = if (wMode == MeasureSpec.UNSPECIFIED) maxDiamPx else (wSize - marginPx).coerceAtLeast(1)
        val availH = if (hMode == MeasureSpec.UNSPECIFIED) maxDiamPx else (hSize - marginPx).coerceAtLeast(1)

        val diameter = min(min(availW, availH), maxDiamPx).coerceAtLeast(1)
        setMeasuredDimension(diameter, diameter)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val pad = 1.8f * density
        val outerR = (min(w, h) * 0.5f) - pad
        if (outerR <= 4f) return

        val innerR = outerR * 0.365f
        val gapR = innerR + (2.6f * density).coerceAtMost(outerR * 0.045f)

        // 1. Base outer ring circle
        canvas.drawCircle(cx, cy, outerR, ringFillPaint)

        // 2. Active wedge highlight when a direction sector is pressed
        if (pressedZone == Zone.UP || pressedZone == Zone.RIGHT ||
            pressedZone == Zone.DOWN || pressedZone == Zone.LEFT
        ) {
            val startAngle = when (pressedZone) {
                Zone.UP -> -135f
                Zone.RIGHT -> -45f
                Zone.DOWN -> 45f
                Zone.LEFT -> 135f
                else -> 0f
            }
            outerRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            innerRect.set(cx - gapR, cy - gapR, cx + gapR, cy + gapR)

            wedgePath.reset()
            wedgePath.arcTo(outerRect, startAngle, 90f, true)
            wedgePath.arcTo(innerRect, startAngle + 90f, -90f, false)
            wedgePath.close()
            canvas.drawPath(wedgePath, wedgeHighlightPaint)

            // Crisp glowing outer arc accent on pressed sector
            canvas.drawArc(outerRect, startAngle + 3f, 84f, false, wedgeEdgePaint)
        }

        // 3. Subtle X diagonal dividers (45, 135, 225, 315 deg) showing the 4 spacious click zones
        val lineStartR = gapR + (outerR - gapR) * 0.14f
        val lineEndR = outerR - (outerR - gapR) * 0.12f
        val angles = doubleArrayOf(45.0, 135.0, 225.0, 315.0)
        for (deg in angles) {
            val rad = Math.toRadians(deg)
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            canvas.drawLine(
                cx + lineStartR * cosA,
                cy + lineStartR * sinA,
                cx + lineEndR * cosA,
                cy + lineEndR * sinA,
                dividerPaint
            )
        }

        // 4. Outer circle border
        canvas.drawCircle(cx, cy, outerR, ringStrokePaint)

        // 5. Proportional crisp chevrons centered in each sector
        val ringThickness = outerR - gapR
        val midR = gapR + ringThickness * 0.50f
        val arm = (ringThickness * 0.16f).coerceIn(4.5f * density, 9.5f * density)
        val strokeW = (ringThickness * 0.048f).coerceIn(1.8f * density, 2.7f * density)
        chevronIdlePaint.strokeWidth = strokeW
        chevronActivePaint.strokeWidth = strokeW

        drawChevron(canvas, cx, cy - midR, arm, 0f, if (pressedZone == Zone.UP) chevronActivePaint else chevronIdlePaint)
        drawChevron(canvas, cx + midR, cy, arm, 90f, if (pressedZone == Zone.RIGHT) chevronActivePaint else chevronIdlePaint)
        drawChevron(canvas, cx, cy + midR, arm, 180f, if (pressedZone == Zone.DOWN) chevronActivePaint else chevronIdlePaint)
        drawChevron(canvas, cx - midR, cy, arm, 270f, if (pressedZone == Zone.LEFT) chevronActivePaint else chevronIdlePaint)

        // 6. Center OK circle with clean dark moat separator + proportional target icon
        canvas.drawCircle(cx, cy, gapR, centerGapPaint)
        canvas.drawCircle(
            cx,
            cy,
            innerR,
            if (pressedZone == Zone.CENTER) centerPressedPaint else centerFillPaint
        )
        canvas.drawCircle(cx, cy, innerR, centerStrokePaint)

        val okRingR = innerR * 0.34f
        val okDotR = innerR * 0.135f
        okRingPaint.strokeWidth = (innerR * 0.085f).coerceIn(1.8f * density, 3.0f * density)
        canvas.drawCircle(cx, cy, okRingR, okRingPaint)
        canvas.drawCircle(cx, cy, okDotR, okDotPaint)
    }

    private fun drawChevron(
        canvas: Canvas,
        x: Float,
        y: Float,
        arm: Float,
        rotationDeg: Float,
        paint: Paint
    ) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(rotationDeg)
        val halfH = arm * 0.55f
        chevronPath.reset()
        chevronPath.moveTo(-arm, halfH)
        chevronPath.lineTo(0f, -halfH)
        chevronPath.lineTo(arm, halfH)
        canvas.drawPath(chevronPath, paint)
        canvas.restore()
    }

    private fun zoneForPoint(x: Float, y: Float): Zone {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = (min(width, height) * 0.5f) - (1.8f * density)
        if (outerR <= 4f) return Zone.NONE

        val innerR = outerR * 0.365f
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

        if (dist > outerR * 1.06f) return Zone.NONE
        if (dist <= innerR * 1.05f) return Zone.CENTER

        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            deg >= -135.0 && deg < -45.0 -> Zone.UP
            deg >= -45.0 && deg < 45.0 -> Zone.RIGHT
            deg >= 45.0 && deg < 135.0 -> Zone.DOWN
            else -> Zone.LEFT
        }
    }

    fun cancelActiveTouch() {
        if (pressedZone != Zone.NONE) {
            val wasDir = pressedZone != Zone.CENTER
            pressedZone = Zone.NONE
            if (wasDir) {
                onDirectionUp?.invoke()
            }
            invalidate()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) {
            cancelActiveTouch()
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val zone = zoneForPoint(event.x, event.y)
                if (zone == Zone.NONE) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                pressedZone = zone
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (zone != Zone.CENTER) {
                    onDirectionDown?.invoke(zone)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (pressedZone != Zone.NONE) {
                    val cx = width * 0.5f
                    val cy = height * 0.5f
                    val outerR = min(width, height) * 0.5f
                    val dist = hypot((event.x - cx).toDouble(), (event.y - cy).toDouble()).toFloat()
                    if (dist > outerR * 1.28f) {
                        cancelActiveTouch()
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val current = pressedZone
                pressedZone = Zone.NONE
                invalidate()
                if (current == Zone.CENTER) {
                    val cx = width * 0.5f
                    val cy = height * 0.5f
                    val innerR = min(width, height) * 0.5f * 0.365f
                    val dist = hypot((event.x - cx).toDouble(), (event.y - cy).toDouble()).toFloat()
                    if (dist <= innerR * 1.35f) {
                        onCenterClick?.invoke()
                    }
                } else if (current != Zone.NONE) {
                    onDirectionUp?.invoke()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveTouch()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
