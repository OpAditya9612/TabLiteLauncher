package com.tablite.launcher

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.*
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

class LiquidGlassDrawable(
    private val radiusPx: Float,
    private var tintLevel: Int,
    private val strokePx: Float
) : Drawable() {

    private val outerRect = RectF()
    private val innerRect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokePx }
    private val outerEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokePx * 1.15f; color = Color.argb(120, 0, 0, 0) }

    fun setTintLevel(newTint: Int) {
        tintLevel = newTint.coerceIn(0, 100)
        updateShaders(bounds)
        invalidateSelf()
    }

    override fun onBoundsChange(b: Rect) {
        super.onBoundsChange(b)
        outerRect.set(b.left + strokePx, b.top + strokePx, b.right - strokePx, b.bottom - strokePx)
        innerRect.set(b.left + strokePx * 1.8f, b.top + strokePx * 1.8f, b.right - strokePx * 1.8f, b.bottom - strokePx * 1.8f)
        updateShaders(b)
    }

    private fun updateShaders(b: Rect) {
        if (b.width() <= 0 || b.height() <= 0) return
        val top = b.top.toFloat(); val bot = b.bottom.toFloat(); val t = tintLevel / 100f
        fillPaint.shader = LinearGradient(
            0f, top, 0f, bot,
            intArrayOf(
                Color.argb(lerp(94, 212, t), lerp(235, 34, t), lerp(244, 42, t), lerp(255, 58, t)),
                Color.argb(lerp(48, 206, t), lerp(75, 20, t), lerp(95, 26, t), lerp(135, 42, t)),
                Color.argb(lerp(62, 228, t), lerp(24, 10, t), lerp(34, 14, t), lerp(56, 24, t))
            ),
            floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
        )
        rimPaint.shader = LinearGradient(
            0f, top, 0f, bot,
            intArrayOf(
                Color.argb(lerp(215, 135, t), 255, 255, 255),
                Color.argb(lerp(42, 26, t), 205, 225, 255),
                Color.argb(lerp(135, 78, t), 255, 255, 255)
            ),
            floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRoundRect(outerRect, radiusPx, radiusPx, outerEdgePaint)
        val innerR = (radiusPx - strokePx).coerceAtLeast(0f)
        canvas.drawRoundRect(innerRect, innerR, innerR, fillPaint)
        canvas.drawRoundRect(innerRect, innerR, innerR, rimPaint)
    }

    override fun setAlpha(alpha: Int) { fillPaint.alpha = alpha; rimPaint.alpha = alpha; outerEdgePaint.alpha = (alpha * 120) / 255; invalidateSelf() }
    override fun setColorFilter(cf: ColorFilter?) { fillPaint.colorFilter = cf; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    private fun lerp(a: Int, b: Int, t: Float) = (a + (b - a) * t).toInt().coerceIn(0, 255)
}

class IconRenderer(private val density: Float) {
    private var srcBmp: Bitmap? = null
    private var srcCanvas: Canvas? = null
    private val rect = RectF()
    private val clipPath = Path()
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * density; color = Color.argb(115, 0, 0, 0) }
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.1f * density }
    private val darkFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0.82f, 0f, 0f, 0f, -10f, 0f, 0.82f, 0f, 0f, -10f, 0f, 0f, 0.86f, 0f, -6f, 0f, 0f, 0f, 1f, 0f
    )))
    private val clearFilter = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(0f)
        postConcat(ColorMatrix(floatArrayOf(
            0.95f, 0f, 0f, 0f, 75f, 0f, 0.98f, 0f, 0f, 80f, 0f, 0f, 1.05f, 0f, 88f, 0f, 0f, 0f, 0.86f, 0f
        )))
    })
    private var cachedHue = -1
    private var cachedTintFilter: ColorMatrixColorFilter? = null

    @Synchronized
    fun clearScratch() { srcBmp = null; srcCanvas = null }

    @Synchronized
    fun render(drawable: Drawable, sizePx: Int, mode: Int, hue: Int): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        var src = srcBmp
        if (src == null || src.width != sizePx || src.height != sizePx) {
            src = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            srcBmp = src; srcCanvas = Canvas(src)
        } else {
            src.eraseColor(Color.TRANSPARENT)
        }

        val pad = 1.1f * density
        rect.set(pad, pad, sizePx - pad, sizePx - pad)
        val radius = sizePx * 0.245f

        clipPath.reset(); clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.drawRoundRect(rect, radius, radius, edgePaint)
        canvas.save(); canvas.clipPath(clipPath)

        platePaint.shader = null
        when (mode) {
            0 -> platePaint.color = Color.argb(150, 20, 26, 40)
            1 -> platePaint.shader = LinearGradient(0f, 0f, 0f, sizePx.toFloat(), Color.argb(235, 34, 40, 54), Color.argb(245, 14, 18, 26), Shader.TileMode.CLAMP)
            2 -> platePaint.shader = LinearGradient(0f, 0f, 0f, sizePx.toFloat(), Color.argb(95, 240, 248, 255), Color.argb(48, 130, 165, 215), Shader.TileMode.CLAMP)
            3 -> {
                val base = Color.HSVToColor(220, floatArrayOf(hue.toFloat(), 0.55f, 0.24f))
                val deep = Color.HSVToColor(235, floatArrayOf(hue.toFloat(), 0.65f, 0.11f))
                platePaint.shader = LinearGradient(0f, 0f, 0f, sizePx.toFloat(), base, deep, Shader.TileMode.CLAMP)
            }
        }
        canvas.drawRoundRect(rect, radius, radius, platePaint)

        val inset = if (mode == 2 || mode == 3) (sizePx * 0.11f).toInt() else 0
        drawable.setBounds(inset, inset, sizePx - inset, sizePx - inset)
        drawable.draw(srcCanvas!!)

        iconPaint.colorFilter = when (mode) { 1 -> darkFilter; 2 -> clearFilter; 3 -> getTintFilter(hue); else -> null }
        canvas.drawBitmap(src, 0f, 0f, iconPaint)

        sheenPaint.shader = LinearGradient(0f, 0f, 0f, sizePx * 0.42f, Color.argb(if (mode == 2) 85 else 46, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx * 0.42f, sheenPaint)
        canvas.restore()

        rimPaint.shader = LinearGradient(0f, 0f, 0f, sizePx.toFloat(), intArrayOf(Color.argb(200, 255, 255, 255), Color.argb(35, 215, 235, 255), Color.argb(120, 255, 255, 255)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
        return out
    }

    private fun getTintFilter(hue: Int): ColorMatrixColorFilter {
        if (cachedHue == hue && cachedTintFilter != null) return cachedTintFilter!!
        val c = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.62f, 1f))
        val r = Color.red(c) / 255f; val g = Color.green(c) / 255f; val b = Color.blue(c) / 255f
        val m = ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix(floatArrayOf(
                r * 1.15f, 0f, 0f, 0f, r * 45f, 0f, g * 1.15f, 0f, 0f, g * 45f,
                0f, 0f, b * 1.15f, 0f, b * 45f, 0f, 0f, 0f, 0.96f, 0f
            )))
        }
        cachedHue = hue; cachedTintFilter = ColorMatrixColorFilter(m)
        return cachedTintFilter!!
    }
}

class SpringEngine(private val density: Float) {
    private val active = HashMap<Int, Choreographer.FrameCallback>()

    fun attachPress(view: View, hopUp: Boolean = false) {
        val hop = -4.5f * density
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> springTo(v, scale = 0.89f, ty = if (hopUp) hop else null, stiffness = 430f, damping = 28f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> springTo(v, scale = 1.0f, ty = if (hopUp) 0f else null, stiffness = 310f, damping = 20f)
            }
            false
        }
    }

    fun shake(view: View) { view.translationX = 14f * density; springTo(view, tx = 0f, stiffness = 950f, damping = 14f) }

    fun cancel(key: Int) { active.remove(key)?.let { Choreographer.getInstance().removeFrameCallback(it) } }

    fun cancel(view: View) {
        cancel(System.identityHashCode(view))
        if (view.layerType == View.LAYER_TYPE_HARDWARE) view.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    fun cancelAll() {
        val c = Choreographer.getInstance()
        active.values.forEach { c.removeFrameCallback(it) }
        active.clear()
    }

    fun springValue(
        key: Int,
        start: Float,
        target: Float,
        initialVelocity: Float = 0f,
        stiffness: Float = 260f,
        damping: Float = 28f,
        onUpdate: (Float) -> Unit,
        onEnd: (() -> Unit)? = null
    ) {
        val choreo = Choreographer.getInstance()
        active.remove(key)?.let { choreo.removeFrameCallback(it) }
        var x = start; var v = initialVelocity; var last = 0L
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.004f, 0.025f)
                last = now
                v += (-stiffness * (x - target) - damping * v) * dt
                x += v * dt
                if (abs(x - target) <= 0.6f && abs(v) <= 4f) {
                    active.remove(key); onUpdate(target); onEnd?.invoke()
                } else {
                    onUpdate(x); choreo.postFrameCallback(this)
                }
            }
        }
        active[key] = cb
        choreo.postFrameCallback(cb)
    }

    fun springTo(
        view: View,
        scale: Float? = null,
        alpha: Float? = null,
        tx: Float? = null,
        ty: Float? = null,
        stiffness: Float = 300f,
        damping: Float = 24f,
        hwLayer: Boolean = false,
        delayMs: Long = 0L,
        onEnd: (() -> Unit)? = null
    ) {
        val key = System.identityHashCode(view)
        val choreo = Choreographer.getInstance()
        active.remove(key)?.let { choreo.removeFrameCallback(it) }
        if (hwLayer && view.layerType != View.LAYER_TYPE_HARDWARE) view.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        var s = view.scaleX; var vs = 0f; var a = view.alpha; var va = 0f
        var x = view.translationX; var vx = 0f; var y = view.translationY; var vy = 0f
        var last = 0L; var wait = delayMs / 1000f

        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (!view.isAttachedToWindow) {
                    active.remove(key)
                    if (hwLayer && view.layerType == View.LAYER_TYPE_HARDWARE) view.setLayerType(View.LAYER_TYPE_NONE, null)
                    return
                }
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.004f, 0.025f)
                last = now
                if (wait > 0f) { wait -= dt; choreo.postFrameCallback(this); return }

                var done = true
                if (scale != null) {
                    vs += (-stiffness * (s - scale) - damping * vs) * dt; s += vs * dt
                    if (abs(s - scale) > 0.002f || abs(vs) > 0.01f) done = false else s = scale
                    view.scaleX = s; view.scaleY = s
                }
                if (alpha != null) {
                    va += (-stiffness * (a - alpha) - damping * va) * dt; a += va * dt
                    if (abs(a - alpha) > 0.004f || abs(va) > 0.02f) done = false else a = alpha
                    view.alpha = a.coerceIn(0f, 1f)
                }
                if (tx != null) {
                    vx += (-stiffness * (x - tx) - damping * vx) * dt; x += vx * dt
                    if (abs(x - tx) > 0.5f || abs(vx) > 2f) done = false else x = tx
                    view.translationX = x
                }
                if (ty != null) {
                    vy += (-stiffness * (y - ty) - damping * vy) * dt; y += vy * dt
                    if (abs(y - ty) > 0.5f || abs(vy) > 2f) done = false else y = ty
                    view.translationY = y
                }

                if (done) {
                    active.remove(key)
                    if (hwLayer && view.layerType == View.LAYER_TYPE_HARDWARE) view.setLayerType(View.LAYER_TYPE_NONE, null)
                    onEnd?.invoke()
                } else choreo.postFrameCallback(this)
            }
        }
        active[key] = cb
        choreo.postFrameCallback(cb)
    }
}

// Zero-dependency 60 FPS iOS SpringBoard Horizontal Pager
class SpringPager(context: Context, private val springs: SpringEngine) : ViewGroup(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingThreshold = 550f * context.resources.displayMetrics.density
    private val springKey = System.identityHashCode(this)
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var dragging = false
    var currentPage = 0; private set
    var onPageChanged: ((Int) -> Unit)? = null

    fun setPage(index: Int, smooth: Boolean) {
        if (childCount == 0) { currentPage = 0; scrollTo(0, 0); return }
        val target = index.coerceIn(0, childCount - 1)
        val changed = target != currentPage
        currentPage = target
        val targetX = target * width
        if (smooth && width > 0) {
            springs.springValue(springKey, scrollX.toFloat(), targetX.toFloat(), stiffness = 270f, damping = 29f, onUpdate = { scrollTo(it.roundToInt(), 0); applyDepth() })
        } else {
            springs.cancel(springKey); scrollTo(targetX, 0); applyDepth()
        }
        if (changed) onPageChanged?.invoke(currentPage)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
        val cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l; val h = b - t
        for (i in 0 until childCount) getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        if (childCount > 0) {
            currentPage = currentPage.coerceIn(0, childCount - 1)
            if (!dragging) { scrollTo(currentPage * w, 0); applyDepth() }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (childCount <= 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                springs.cancel(springKey)
                downX = ev.x; downY = ev.y; lastX = ev.x; dragging = false
                velocityTracker?.recycle(); velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX; val dy = ev.y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.25f) {
                    dragging = true; lastX = ev.x; parent?.requestDisallowInterceptTouchEvent(true); return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { velocityTracker?.recycle(); velocityTracker = null }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (childCount <= 1 || width <= 0) return false
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = lastX - ev.x; lastX = ev.x
                val maxScroll = (childCount - 1) * width
                val damped = if ((scrollX < 0 && dx < 0) || (scrollX > maxScroll && dx > 0)) dx * 0.32f else dx
                scrollBy(damped.roundToInt(), 0); applyDepth()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle(); velocityTracker = null
                val target = when {
                    vx < -flingThreshold -> (currentPage + 1).coerceAtMost(childCount - 1)
                    vx > flingThreshold -> (currentPage - 1).coerceAtLeast(0)
                    else -> ((scrollX.toFloat() / width.toFloat()).roundToInt()).coerceIn(0, childCount - 1)
                }
                val changed = target != currentPage; currentPage = target
                springs.springValue(springKey, scrollX.toFloat(), (target * width).toFloat(), initialVelocity = -vx * 0.45f, stiffness = 270f, damping = 29f, onUpdate = { scrollTo(it.roundToInt(), 0); applyDepth() })
                if (changed) onPageChanged?.invoke(currentPage)
            }
        }
        return true
    }

    fun applyDepth() {
        val w = width.toFloat(); if (w <= 0f) return
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val dist = (abs(scrollX - i * w) / w).coerceIn(0f, 1f)
            val s = 1f - dist * 0.065f
            c.scaleX = s; c.scaleY = s; c.alpha = 1f - dist * 0.35f
        }
    }
}

class RingGaugeView(context: Context, accentColor: Int) : View(context) {
    private val d = context.resources.displayMetrics.density
    private var pct = 50; private var valText = "50%"; private var subText = ""
    private val oval = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(55, 255, 255, 255); strokeCap = Paint.Cap.ROUND }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accentColor; strokeCap = Paint.Cap.ROUND }
    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CBD5E1"); textAlign = Paint.Align.CENTER }

    fun setProgress(p: Int, value: String, label: String) { pct = p.coerceIn(0, 100); valText = value; subText = label; invalidate() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w <= 4f || h <= 4f) return
        val pad = 14f * d; val size = minOf(w, h - pad).coerceAtLeast(16f * d)
        val stroke = (size * 0.11f).coerceAtLeast(2f)
        trackPaint.strokeWidth = stroke; arcPaint.strokeWidth = stroke
        val cx = w * 0.5f; val cy = (h - pad * 0.85f) * 0.5f; val r = (size * 0.5f - stroke).coerceAtLeast(1f)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(oval, 0f, 360f, false, trackPaint); c.drawArc(oval, -90f, 360f * (pct / 100f), false, arcPaint)
        valPaint.textSize = size * 0.23f; c.drawText(valText, cx, cy + valPaint.textSize * 0.36f, valPaint)
        subPaint.textSize = size * 0.145f; c.drawText(subText, cx, h - 2f * d, subPaint)
    }
}

class VerticalGlassSlider(context: Context, private val caption: String) : View(context) {
    private val d = context.resources.displayMetrics.density
    private var fraction = 0.5f; private var hitEdge = false
    var onValueChanged: ((Float, Boolean) -> Unit)? = null
    private val rect = RectF(); private val path = Path()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 18, 24, 38) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 242, 247, 255) }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.4f * d; color = Color.argb(145, 255, 255, 255) }
    private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    fun setFraction(f: Float) { fraction = f.coerceIn(0f, 1f); invalidate() }
    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val f = (1f - (ev.y / height.coerceAtLeast(1))).coerceIn(0f, 1f)
                val edge = f <= 0.01f || f >= 0.99f
                if (edge && !hitEdge) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); hitEdge = true } else if (!edge) hitEdge = false
                if (abs(f - fraction) > 0.01f) { fraction = f; invalidate(); onValueChanged?.invoke(fraction, false) }
                return true
            }
            MotionEvent.ACTION_UP -> { performClick(); hitEdge = false; onValueChanged?.invoke(fraction, true); return true }
            MotionEvent.ACTION_CANCEL -> { hitEdge = false; return true }
        }
        return super.onTouchEvent(ev)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val inset = 1.5f * d; val r = w * 0.42f
        rect.set(inset, inset, w - inset, h - inset)
        path.reset(); path.addRoundRect(rect, r, r, Path.Direction.CW)
        c.save(); c.clipPath(path); c.drawRect(rect, trackPaint); c.drawRect(0f, h * (1f - fraction), w, h, fillPaint); c.restore()
        c.drawRoundRect(rect, r, r, rimPaint)
        txtPaint.textSize = w * 0.22f; txtPaint.color = if (fraction > 0.22f) Color.parseColor("#111827") else Color.WHITE
        c.drawText(caption, w * 0.5f, h - w * 0.24f, txtPaint)
    }
}

class AppLibraryIconView(context: Context) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(125, 220, 235, 255) }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d; color = Color.argb(190, 255, 255, 255) }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 255, 255, 255) }
    private val rect = RectF(); private val mini = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val inset = 1.5f * d; val r = w * 0.245f
        rect.set(inset, inset, w - inset, h - inset)
        c.drawRoundRect(rect, r, r, bgPaint); c.drawRoundRect(rect, r, r, rimPaint)
        val pad = w * 0.21f; val gap = w * 0.10f; val t = (w - pad * 2f - gap) * 0.5f; val mr = t * 0.28f
        for (row in 0..1) for (col in 0..1) {
            val l = pad + col * (t + gap); val top = pad + row * (t + gap)
            mini.set(l, top, l + t, top + t); c.drawRoundRect(mini, mr, mr, tilePaint)
        }
    }
}

class FolderIconDrawable(private val density: Float, private val bitmaps: List<Bitmap?>) : Drawable() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(105, 210, 228, 255) }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * density; color = Color.argb(185, 255, 255, 255) }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF(); private val dst = RectF()

    override fun draw(c: Canvas) {
        val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = 1.2f * density; val r = w * 0.245f
        rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        c.drawRoundRect(rect, r, r, bgPaint); c.drawRoundRect(rect, r, r, rimPaint)
        val pad = w * 0.14f; val gap = w * 0.08f; val cell = (w - pad * 2f - gap) * 0.5f
        for (i in 0 until minOf(4, bitmaps.size)) {
            val bmp = bitmaps[i] ?: continue
            val col = i % 2; val row = i / 2
            val l = b.left + pad + col * (cell + gap); val t = b.top + pad + row * (cell + gap)
            dst.set(l, t, l + cell, t + cell); c.drawBitmap(bmp, null, dst, bmpPaint)
        }
    }

    override fun setAlpha(alpha: Int) { bgPaint.alpha = alpha; rimPaint.alpha = alpha; bmpPaint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(cf: ColorFilter?) { bmpPaint.colorFilter = cf; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object QuickMath {
    fun evaluate(raw: String): String? {
        val s = raw.replace(" ", "").replace("×", "*").replace("÷", "/")
        if (s.length < 2 || s.length > 64) return null
        if (!s.any { it.isDigit() } || !s.any { it in "+-*/^%" }) return null
        if (s.any { !it.isDigit() && it !in "+-*/^%.()" }) return null
        return runCatching {
            val p = Parser(s); val v = p.parseExpr()
            if (p.pos != s.length || !v.isFinite()) return null
            if (v == v.toLong().toDouble() && abs(v) < 1e15) v.toLong().toString()
            else "%.6f".format(java.util.Locale.US, v).trimEnd('0').trimEnd('.')
        }.getOrNull()
    }

    private class Parser(private val s: String) {
        var pos = 0; private var depth = 0
        fun parseExpr(): Double {
            var x = parseTerm()
            while (pos < s.length && (s[pos] == '+' || s[pos] == '-')) {
                val op = s[pos++]; val y = parseTerm(); x = if (op == '+') x + y else x - y
            }
            return x
        }
        private fun parseTerm(): Double {
            var x = parsePow()
            while (pos < s.length && (s[pos] == '*' || s[pos] == '/')) {
                val op = s[pos++]; val y = parsePow(); x = if (op == '*') x * y else x / y
            }
            return x
        }
        private fun parsePow(): Double {
            val base = parseFactor()
            return if (pos < s.length && s[pos] == '^') { pos++; base.pow(parsePow()) } else base
        }
        private fun parseFactor(): Double {
            if (++depth > 32) error("depth")
            var res = when {
                pos < s.length && s[pos] == '+' -> { pos++; parseFactor() }
                pos < s.length && s[pos] == '-' -> { pos++; -parseFactor() }
                pos < s.length && s[pos] == '(' -> {
                    pos++; val x = parseExpr()
                    if (pos >= s.length || s[pos] != ')') error("paren"); pos++; x
                }
                else -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    if (start == pos) error("num")
                    s.substring(start, pos).toDouble()
                }
            }
            while (pos < s.length && s[pos] == '%') { pos++; res /= 100.0 }
            depth--; return res
        }
    }
}
