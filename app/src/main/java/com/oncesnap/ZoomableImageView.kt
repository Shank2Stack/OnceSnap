package com.oncesnap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val matrixValues = FloatArray(9)
    private val currentMatrix = Matrix()
    private val lastTouch = PointF()
    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 4.5f
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val scaleFactor = detector.scaleFactor
                val targetScale = (currentScale * scaleFactor).coerceIn(minScale, maxScale)
                val appliedFactor = targetScale / currentScale
                currentScale = targetScale
                currentMatrix.postScale(appliedFactor, appliedFactor, detector.focusX, detector.focusY)
                fixTranslation()
                imageMatrix = currentMatrix
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    fitImageToView()
                } else {
                    val target = 2.5f
                    val factor = target / currentScale
                    currentScale = target
                    currentMatrix.postScale(factor, factor, e.x, e.y)
                    fixTranslation()
                    imageMatrix = currentMatrix
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
        imageMatrix = currentMatrix
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        post { fitImageToView() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitImageToView()
    }

    fun fitImageToView() {
        val d = drawable ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val imgW = d.intrinsicWidth.toFloat()
        val imgH = d.intrinsicHeight.toFloat()
        if (viewW <= 0f || viewH <= 0f || imgW <= 0f || imgH <= 0f) return

        currentMatrix.reset()
        val scale = minOf(viewW / imgW, viewH / imgH)
        val dx = (viewW - imgW * scale) / 2f
        val dy = (viewH - imgH * scale) / 2f
        currentMatrix.postScale(scale, scale)
        currentMatrix.postTranslate(dx, dy)
        currentScale = 1f
        imageMatrix = currentMatrix
    }

    private fun fixTranslation() {
        val d = drawable ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        currentMatrix.getValues(matrixValues)
        val transX = matrixValues[Matrix.MTRANS_X]
        val transY = matrixValues[Matrix.MTRANS_Y]
        val scaledW = d.intrinsicWidth * matrixValues[Matrix.MSCALE_X]
        val scaledH = d.intrinsicHeight * matrixValues[Matrix.MSCALE_Y]

        val fixX = if (scaledW <= viewW) {
            (viewW - scaledW) / 2f - transX
        } else {
            when {
                transX > 0f -> -transX
                transX + scaledW < viewW -> viewW - (transX + scaledW)
                else -> 0f
            }
        }

        val fixY = if (scaledH <= viewH) {
            (viewH - scaledH) / 2f - transY
        } else {
            when {
                transY > 0f -> -transY
                transY + scaledH < viewH -> viewH - (transY + scaledH)
                else -> 0f
            }
        }

        if (fixX != 0f || fixY != 0f) {
            currentMatrix.postTranslate(fixX, fixY)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                isDragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && currentScale > 1.02f) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    currentMatrix.postTranslate(dx, dy)
                    fixTranslation()
                    imageMatrix = currentMatrix
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return true
    }
}
