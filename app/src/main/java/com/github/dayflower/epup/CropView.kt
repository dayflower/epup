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
    private val guides = Paint(Paint.ANTI_ALIAS_FLAG)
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
        contentDescription = "Photo and square crop area"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun fractionX(x: Float) = (x - frame.left).toDouble() / frame.width()

    private fun fractionY(y: Float) = (y - frame.top).toDouble() / frame.height()

    fun zoom(factor: Double) = update(crop.zoom(factor, 0.5, 0.5, photo.width, photo.height))

    fun reset() = update(CropRegion.centered(photo.width, photo.height))

    private fun update(next: CropRegion) {
        if (crop == next) return
        crop = next
        onChange(crop)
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
        guides.style = Paint.Style.FILL
        guides.color = Color.WHITE
        canvas.drawRect(frame, guides)
        canvas.drawRect(imageBounds, guides)
        canvas.drawBitmap(photo, null, imageBounds, imagePaint)

        canvas.save()
        canvas.clipOutRect(frame)
        canvas.drawColor(0x99000000.toInt())
        canvas.restore()

        guides.color = 0x88ffffff.toInt()
        guides.strokeWidth = resources.displayMetrics.density
        for (i in 1..2) {
            val offset = frame.width() * i / 3
            canvas.drawLine(frame.left + offset, frame.top, frame.left + offset, frame.bottom, guides)
            canvas.drawLine(frame.left, frame.top + offset, frame.right, frame.top + offset, guides)
        }
        guides.color = Color.WHITE
        guides.style = Paint.Style.STROKE
        guides.strokeWidth *= 2
        canvas.drawRect(frame, guides)
    }

    // Panning also has accessibility actions, and zoom has separate buttons.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (frame.isEmpty) return false
        pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
            }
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
