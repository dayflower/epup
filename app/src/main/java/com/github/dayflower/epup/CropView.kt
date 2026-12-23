package com.github.dayflower.epup

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// The crop editor creates this view in code with the photo and initial crop.
@SuppressLint("ViewConstructor")
internal class CropView(
    context: Context,
    private val photo: Bitmap,
    initialCrop: CropRegion,
    private val onChange: (CropRegion) -> Unit,
) : View(context) {
    private var crop = initialCrop
    private val frame = RectF()
    private val imageBounds = RectF()
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val minSide = CropRegion.minSide(photo.width, photo.height)
    private val maxSide = CropRegion.maxSide(photo.width, photo.height)
    var onZoomChanged: ((Int) -> Unit)? = null
    val zoomPercent get() = (100 * ln(crop.side / maxSide) / ln(minSide / maxSide)).roundToInt()
    private var lastX = 0f
    private var lastY = 0f
    private val panActions =
        listOf(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN,
        )
    private val pinch =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    lastX = detector.focusX
                    lastY = detector.focusY
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val factor = detector.scaleFactor.toDouble()
                    if (factor <= 0 || !factor.isFinite()) return false
                    val scaled = crop.zoom(factor, fractionX(lastX), fractionY(lastY), photo.width, photo.height)
                    pan(scaled, detector.focusX - lastX, detector.focusY - lastY)
                    lastX = detector.focusX
                    lastY = detector.focusY
                    return true
                }
            },
        ).apply {
            isQuickScaleEnabled = false
            isStylusScaleEnabled = false
        }

    init {
        contentDescription = "Photo position in the square display"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun fractionX(x: Float) = (x - frame.left).toDouble() / frame.width()

    private fun fractionY(y: Float) = (y - frame.top).toDouble() / frame.height()

    fun zoomTo(position: Double) {
        val side = maxSide * (minSide / maxSide).pow(position)
        update(crop.zoom(crop.side / side, 0.5, 0.5, photo.width, photo.height))
    }

    fun reset() = update(CropRegion.fit(photo.width, photo.height))

    private fun update(next: CropRegion) {
        if (crop == next) return
        crop = next
        onChange(crop)
        onZoomChanged?.invoke(zoomPercent)
        invalidate()
    }

    private fun pan(
        region: CropRegion,
        dx: Float,
        dy: Float,
    ) {
        val pixelsPerPoint = region.side / frame.width()
        update(region.move(-dx * pixelsPerPoint, -dy * pixelsPerPoint, photo.width, photo.height))
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        val halfSide = minOf(w, h) * 0.42f
        frame.set(w / 2f - halfSide, h / 2f - halfSide, w / 2f + halfSide, h / 2f + halfSide)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(35, 38, 37))
        if (frame.isEmpty) return

        val scale = frame.width() / crop.side
        val x = frame.left - crop.left * scale
        val y = frame.top - crop.top * scale
        imageBounds.set(
            x.toFloat(),
            y.toFloat(),
            (x + photo.width * scale).toFloat(),
            (y + photo.height * scale).toFloat(),
        )
        canvas.save()
        canvas.clipRect(frame)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(photo, null, imageBounds, imagePaint)
        canvas.restore()
    }

    // Panning also has accessibility actions, and zoom has a separate slider.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (frame.isEmpty) return false
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
            MotionEvent.ACTION_MOVE ->
                if (event.pointerCount == 1) {
                    pan(crop, event.x - lastX, event.y - lastY)
                    lastX = event.x
                    lastY = event.y
                }
            MotionEvent.ACTION_POINTER_UP ->
                if (event.pointerCount == 2) {
                    val remaining = 1 - event.actionIndex
                    lastX = event.getX(remaining)
                    lastY = event.getY(remaining)
                }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        panActions.forEach(info::addAction)
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        if (frame.isEmpty) return super.performAccessibilityAction(action, arguments)
        val step = frame.width() / 8
        when (action) {
            panActions[0].id -> pan(crop, step, 0f)
            panActions[1].id -> pan(crop, -step, 0f)
            panActions[2].id -> pan(crop, 0f, step)
            panActions[3].id -> pan(crop, 0f, -step)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}
