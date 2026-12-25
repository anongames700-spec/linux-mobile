package org.linuxmobile.core.vnc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs

/**
 * Interactive desktop display view for the embedded RFB 3.8 client.
 * Supports direct touch mode, virtual trackpad mode, pinch-to-zoom, pan,
 * two-finger right-click, two-finger vertical scrolling, and physical mouse events.
 */
class VncDesktopView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var rfbClient: RfbClient? = null
    var trackpadMode: Boolean = false
    var sendInputEnabled: Boolean = true

    private var desktopBitmap: Bitmap? = null
    private val bitmapLock = Any()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val cursorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val drawMatrix = Matrix()
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var baseScale = 1f
    private var baseOffsetX = 0f
    private var baseOffsetY = 0f

    // Cursor position in remote desktop coordinates
    private var cursorX = 512f
    private var cursorY = 384f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isTwoFingerScrolling = false
    private var scrollAccumulator = 0f
    private var pointerDownSent = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prevScale = zoomScale
            zoomScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 5f)
            if (zoomScale <= 1.01f) {
                zoomScale = 1f
                panX = 0f
                panY = 0f
            } else {
                val factor = zoomScale / prevScale
                panX = detector.focusX - (detector.focusX - panX) * factor
                panY = detector.focusY - (detector.focusY - panY) * factor
            }
            clampPan()
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (!sendInputEnabled) return true
            if (!trackpadMode) {
                updateCursorFromView(e.x, e.y)
            }
            clickRemote(RfbClient.BUTTON_LEFT)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!sendInputEnabled) return true
            if (!trackpadMode) {
                updateCursorFromView(e.x, e.y)
            }
            clickRemote(RfbClient.BUTTON_LEFT)
            clickRemote(RfbClient.BUTTON_LEFT)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!sendInputEnabled) return
            if (!trackpadMode) {
                updateCursorFromView(e.x, e.y)
            }
            // Long press sends right click (context menu)
            clickRemote(RfbClient.BUTTON_RIGHT)
        }
    })

    fun updateFramebuffer(pixels: IntArray, w: Int, h: Int) {
        synchronized(bitmapLock) {
            var bmp = desktopBitmap
            if (bmp == null || bmp.width != w || bmp.height != h) {
                bmp?.recycle()
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                desktopBitmap = bmp
                cursorX = cursorX.coerceIn(0f, (w - 1).toFloat())
                cursorY = cursorY.coerceIn(0f, (h - 1).toFloat())
                post { computeBaseTransform(); invalidate() }
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        postInvalidateOnAnimation()
    }

    fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    fun clearDisplay() {
        synchronized(bitmapLock) {
            desktopBitmap?.recycle()
            desktopBitmap = null
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeBaseTransform()
    }

    private fun computeBaseTransform() {
        val bmp = desktopBitmap ?: return
        if (width <= 0 || height <= 0 || bmp.width <= 0 || bmp.height <= 0) return
        val sx = width.toFloat() / bmp.width.toFloat()
        val sy = height.toFloat() / bmp.height.toFloat()
        baseScale = minOf(sx, sy)
        baseOffsetX = (width - bmp.width * baseScale) / 2f
        baseOffsetY = (height - bmp.height * baseScale) / 2f
        clampPan()
    }

    private fun clampPan() {
        val bmp = desktopBitmap ?: return
        val contentW = bmp.width * baseScale * zoomScale
        val contentH = bmp.height * baseScale * zoomScale
        val maxPanX = ((contentW - width) / 2f).coerceAtLeast(0f)
        val maxPanY = ((contentH - height) / 2f).coerceAtLeast(0f)
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        synchronized(bitmapLock) {
            val bmp = desktopBitmap ?: return
            drawMatrix.reset()
            drawMatrix.postScale(baseScale, baseScale)
            drawMatrix.postTranslate(baseOffsetX, baseOffsetY)
            drawMatrix.postScale(zoomScale, zoomScale, width / 2f, height / 2f)
            drawMatrix.postTranslate(panX, panY)
            canvas.drawBitmap(bmp, drawMatrix, paint)

            if (trackpadMode) {
                val pts = floatArrayOf(cursorX, cursorY)
                drawMatrix.mapPoints(pts)
                canvas.drawCircle(pts[0], pts[1], 8f, cursorPaint)
                canvas.drawCircle(pts[0], pts[1], 8f, cursorStroke)
            }
        }
    }

    private fun updateCursorFromView(viewX: Float, viewY: Float) {
        val bmp = desktopBitmap ?: return
        val inv = Matrix()
        if (!drawMatrix.invert(inv)) return
        val pts = floatArrayOf(viewX, viewY)
        inv.mapPoints(pts)
        cursorX = pts[0].coerceIn(0f, (bmp.width - 1).toFloat())
        cursorY = pts[1].coerceIn(0f, (bmp.height - 1).toFloat())
    }

    private fun clickRemote(button: Int) {
        val client = rfbClient ?: return
        val cx = cursorX.toInt()
        val cy = cursorY.toInt()
        Thread {
            client.sendPointerEvent(button, cx, cy)
            Thread.sleep(25)
            client.sendPointerEvent(0, cx, cy)
        }.start()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        val client = rfbClient
        val bmp = desktopBitmap

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                isTwoFingerScrolling = false
                scrollAccumulator = 0f
                if (!trackpadMode && sendInputEnabled && bmp != null) {
                    updateCursorFromView(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    isTwoFingerScrolling = true
                    scrollAccumulator = 0f
                    lastTouchY = (event.getY(0) + event.getY(1)) / 2f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress) return true

                if (event.pointerCount == 2 && isTwoFingerScrolling) {
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val dy = midY - lastTouchY
                    lastTouchY = midY
                    scrollAccumulator += dy
                    if (abs(scrollAccumulator) >= 24f && sendInputEnabled && client != null) {
                        val wheelBtn = if (scrollAccumulator > 0) RfbClient.BUTTON_WHEEL_UP else RfbClient.BUTTON_WHEEL_DOWN
                        scrollAccumulator = 0f
                        clickRemote(wheelBtn)
                    }
                    return true
                }

                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                lastTouchX = event.x
                lastTouchY = event.y

                if (trackpadMode && bmp != null) {
                    cursorX = (cursorX + dx * 1.4f / (baseScale * zoomScale)).coerceIn(0f, (bmp.width - 1).toFloat())
                    cursorY = (cursorY + dy * 1.4f / (baseScale * zoomScale)).coerceIn(0f, (bmp.height - 1).toFloat())
                    if (sendInputEnabled) {
                        client?.sendPointerEvent(if (pointerDownSent) RfbClient.BUTTON_LEFT else 0, cursorX.toInt(), cursorY.toInt())
                    }
                    invalidate()
                } else if (zoomScale > 1f) {
                    panX += dx
                    panY += dy
                    clampPan()
                    invalidate()
                } else if (sendInputEnabled && bmp != null) {
                    updateCursorFromView(event.x, event.y)
                    client?.sendPointerEvent(RfbClient.BUTTON_LEFT, cursorX.toInt(), cursorY.toInt())
                    pointerDownSent = true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pointerDownSent && sendInputEnabled && client != null) {
                    client.sendPointerEvent(0, cursorX.toInt(), cursorY.toInt())
                }
                pointerDownSent = false
                isTwoFingerScrolling = false
            }
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (!sendInputEnabled) return super.onGenericMotionEvent(event)
        val client = rfbClient ?: return super.onGenericMotionEvent(event)
        if (event.action == MotionEvent.ACTION_SCROLL) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (vScroll > 0) clickRemote(RfbClient.BUTTON_WHEEL_UP)
            else if (vScroll < 0) clickRemote(RfbClient.BUTTON_WHEEL_DOWN)
            return true
        }
        if (event.action == MotionEvent.ACTION_HOVER_MOVE) {
            updateCursorFromView(event.x, event.y)
            client.sendPointerEvent(0, cursorX.toInt(), cursorY.toInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    fun getRemoteBounds(): RectF {
        val bmp = desktopBitmap ?: return RectF()
        return RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
    }
}
