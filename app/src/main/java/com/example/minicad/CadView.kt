package com.example.minicad

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Model-space canvas.
 *  mouse : hover = crosshair, left click = pick, right click = Enter, middle drag = pan, wheel = zoom
 *  touch : drag to aim (crosshair follows finger), lift = pick, two fingers = pan/zoom
 */
/** Clipped pattern lines per hatch object (an edit replaces the object, so identity is the right key). */
private val hatchLineCache = java.util.IdentityHashMap<HatchS, List<SegC>?>()

class CadView(context: Context, val eng: Engine) : View(context) {

    private var scale = 4.0
    private var ox = 0.0
    private var oy = 0.0
    private var inited = false
    var panMode = false
        set(v) { field = v; onModeChanged() }
    var onModeChanged: () -> Unit = {}

    private var multi = false
    private var panning = false
    private var rightDown = false
    private var lastX = 0f
    private var lastY = 0f
    private var cursorVisible = false

    // touch aiming: crosshair floats above the finger so the snap point is never hidden
    private var useAim = false        // latched at ACTION_DOWN for the whole gesture
    private var fingerX = 0f
    private var fingerY = 0f
    private var lastSnapKey: Any? = null
    private val bgColor = 0xFF1B1B1F.toInt()
    private val loupePath = Path()

    private val dp = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tipP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * resources.displayMetrics.scaledDensity }
    private val path = Path()
    // monospace: its advance is 0.6 em, which is what textWidth() assumes, so the selection box matches the drawn text
    private val monoP = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.MONOSPACE }
    // object-snap-tracking dwell: acquire (or release) a snap point after holding on it
    private var pendingCand: PointD? = null   // dwell in progress
    private var firedCand: PointD? = null     // already acquired/released - ignore until the pointer leaves it
    private var dwellStart = 0L
    private val trackRunnable = Runnable {
        val cand = pendingCand
        pendingCand = null; dwellStart = 0L
        if (cand != null) {
            firedCand = cand
            eng.toggleTrack(cand)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        invalidate()
    }
    private fun cancelTrack() { removeCallbacks(trackRunnable); pendingCand = null; dwellStart = 0L }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoomAt(d.focusX, d.focusY, d.scaleFactor.toDouble())
                return true
            }
        })

    init {
        isFocusable = false
        eng.dp = dp.toDouble()
        eng.onChange = { syncEngine(); invalidate(); changeListener() }
    }

    var changeListener: () -> Unit = {}

    private fun syncEngine() { eng.viewScale = scale }

    // ------------------------------------------------------------ transforms
    private fun sx(x: Double) = (ox + x * scale).toFloat()
    private fun sy(y: Double) = (oy - y * scale).toFloat()
    private fun toWorld(x: Float, y: Float) = PointD((x - ox) / scale, (oy - y) / scale)

    private fun zoomAt(fx: Float, fy: Float, f: Double) {
        val wx = (fx - ox) / scale
        val wy = (oy - fy) / scale
        scale = (scale * f).coerceIn(0.02, 2000.0)
        ox = fx - wx * scale
        oy = fy + wy * scale
        syncEngine(); invalidate()
    }

    fun zoomExtents() {
        val b = eng.bounds()
        if (b == null || width == 0) { scale = 4.0; ox = width / 2.0; oy = height / 2.0 }
        else {
            val bw = max(b.x1 - b.x0, 1e-6)
            val bh = max(b.y1 - b.y0, 1e-6)
            scale = min((width - 80 * dp) / bw, (height - 80 * dp) / bh).coerceIn(0.02, 2000.0)
            ox = width / 2.0 - (b.x0 + b.x1) / 2 * scale
            oy = height / 2.0 + (b.y0 + b.y1) / 2 * scale
        }
        syncEngine(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (!inited) { ox = w / 2.0; oy = h / 2.0; inited = true; syncEngine() }
    }

    // ------------------------------------------------------------ input
    private fun scheduleTrack() {
        val cand = if (eng.otrackOn) eng.trackCandidate else null
        if (cand == null) { cancelTrack(); firedCand = null; return }
        if (firedCand?.let { it.dist(cand) < 1e-9 } == true) return      // already handled; leave the point to re-arm
        if (pendingCand?.let { it.dist(cand) < 1e-9 } == true) return    // dwell running: finger jitter must not restart it
        cancelTrack()
        pendingCand = cand; dwellStart = SystemClock.uptimeMillis()
        postDelayed(trackRunnable, DWELL_MS)
        postInvalidateOnAnimation()
    }

    /** Distance (px) the aim point floats above the finger; shrinks near the bottom edge so every pixel stays reachable. */
    private fun aimOffsetPx(fy: Float): Float =
        if (!useAim) 0f else min(AIM_DP * dp, max(0f, height - fy))

    private fun aimWorld(fx: Float, fy: Float): PointD =
        toWorld(fx, if (useAim) max(0f, fy - aimOffsetPx(fy)) else fy)

    private fun snapTick() {
        val s = eng.cur.snap
        val key: Any? = s?.let { Pair(it.type, it.p) }
        if (key != lastSnapKey) {
            lastSnapKey = key
            if (key != null && eng.touchMode) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val isMouse = e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        eng.touchMode = !isMouse
        if (e.pointerCount == 1) { fingerX = e.x; fingerY = e.y }
        if (e.pointerCount >= 2 || multi) scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multi = false
                lastX = e.x; lastY = e.y
                if (isMouse) {
                    val bs = e.buttonState
                    if (bs and MotionEvent.BUTTON_TERTIARY != 0) { panning = true; return true }
                    if (bs and MotionEvent.BUTTON_SECONDARY != 0) { rightDown = true; return true }
                }
                if (panMode) { panning = true; return true }
                cursorVisible = true
                useAim = !isMouse && eng.aimOffset && eng.placingPoint
                lastSnapKey = null; firedCand = null
                eng.pointerDown(aimWorld(e.x, e.y))
                snapTick()
                scheduleTrack()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multi = true
                eng.cancelPointer()
                cancelTrack()
                lastX = (e.getX(0) + e.getX(1)) / 2
                lastY = (e.getY(0) + e.getY(1)) / 2
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val mx = (e.getX(0) + e.getX(1)) / 2
                    val my = (e.getY(0) + e.getY(1)) / 2
                    ox += (mx - lastX).toDouble(); oy += (my - lastY).toDouble()
                    lastX = mx; lastY = my
                    syncEngine(); invalidate()
                } else if (panning) {
                    ox += (e.x - lastX).toDouble(); oy += (e.y - lastY).toDouble()
                    lastX = e.x; lastY = e.y
                    syncEngine(); invalidate()
                } else if (!multi && !rightDown) {
                    eng.pointerMove(aimWorld(e.x, e.y))
                    snapTick()
                    scheduleTrack()
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelTrack()
                when {
                    panning -> panning = false
                    rightDown -> { rightDown = false; eng.enterKey() }
                    multi -> {}
                    else -> {
                        val shift = e.metaState and KeyEvent.META_SHIFT_ON != 0
                        eng.pointerUp(aimWorld(e.x, e.y), shift)
                        if (!isMouse) cursorVisible = false
                        useAim = false
                    }
                }
                multi = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                panning = false; rightDown = false; multi = false; useAim = false
                eng.cancelPointer(); cancelTrack()
            }
        }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> {
                eng.touchMode = false
                cursorVisible = true
                eng.hover(toWorld(e.x, e.y))
                scheduleTrack()
                return true
            }
            MotionEvent.ACTION_HOVER_EXIT -> { cursorVisible = false; cancelTrack(); firedCand = null; invalidate(); return true }
            MotionEvent.ACTION_SCROLL -> {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (v != 0f) { zoomAt(e.x, e.y, 1.18.pow(v.toDouble())); return true }
            }
        }
        return super.onGenericMotionEvent(e)
    }

    // ------------------------------------------------------------ drawing
    override fun onDraw(c: Canvas) {
        drawScene(c)

        // crosshair, snap marker, tooltip
        val show = cursorVisible && (eng.cmd != null || eng.hotGrip != null || !eng.touchMode)
        if (show) {
            val p = eng.cur.point
            val x = sx(p.x); val y = sy(p.y)
            val big = eng.touchMode
            if (useAim) drawLeader(c, x, y)
            eng.cur.snap?.let { drawSnapMarker(c, it, x, y, if (big) 1.6f else 1f) }
            drawDwell(c, x, y, if (big) 1.6f else 1f)
            drawCrosshair(c, x, y)
            drawTooltip(c, x, y)
            if (big && eng.placingPoint) drawLoupe(c, x, y)
        }
    }

    /** Progress ring while holding on a snap point to acquire it for tracking. */
    private fun drawDwell(c: Canvas, x: Float, y: Float, k: Float) {
        if (pendingCand == null || dwellStart == 0L) return
        val f = ((SystemClock.uptimeMillis() - dwellStart).toFloat() / DWELL_MS).coerceIn(0f, 1f)
        val r = 13f * dp * k
        stroke.pathEffect = null
        stroke.color = 0xFF80CBC4.toInt(); stroke.strokeWidth = 2.5f * dp
        c.drawArc(RectF(x - r, y - r, x + r, y + r), -90f, 360f * f, false, stroke)
        if (f < 1f) postInvalidateOnAnimation()
    }

    private fun drawCrosshair(c: Canvas, x: Float, y: Float) {
        stroke.pathEffect = null
        stroke.color = 0xFFFFFFFF.toInt(); stroke.strokeWidth = 1f
        val arm = if (eng.touchMode) 22f * dp else 16f * dp
        c.drawLine(x - arm, y, x + arm, y, stroke)
        c.drawLine(x, y - arm, x, y + arm, stroke)
        val pb = 4f * dp
        c.drawRect(x - pb, y - pb, x + pb, y + pb, stroke)
    }

    /** Thin line + ring from the fingertip to the floating aim point. */
    private fun drawLeader(c: Canvas, ax: Float, ay: Float) {
        if (hypot(ax - fingerX, ay - fingerY) < 8f * dp) return
        stroke.pathEffect = DashPathEffect(floatArrayOf(3f * dp, 3f * dp), 0f)
        stroke.color = 0x99FFFFFF.toInt(); stroke.strokeWidth = 1f * dp
        c.drawLine(fingerX, fingerY, ax, ay, stroke)
        stroke.pathEffect = null
        c.drawCircle(fingerX, fingerY, 14f * dp, stroke)
    }

    /**
     * Magnifier shown in the top corner away from the aim point (never under the finger or hand):
     * the same drawing, zoomed, with the snap marker centred - so the snap is always visible.
     */
    private fun drawLoupe(c: Canvas, ax: Float, ay: Float) {
        val r = 56f * dp
        val m = 8f * dp
        val lx = if (ax < width / 2f) width - r - m else r + m
        val ly = r + m
        val z = LOUPE_ZOOM
        loupePath.reset(); loupePath.addCircle(lx, ly, r, Path.Direction.CW)
        c.save()
        c.clipPath(loupePath)
        c.drawColor(bgColor)
        c.save()
        c.translate(lx - ax * z, ly - ay * z)
        c.scale(z, z)
        drawScene(c)
        c.restore()
        eng.cur.snap?.let { drawSnapMarker(c, it, lx, ly, 1.3f) }
        drawCrosshair(c, lx, ly)
        c.restore()
        stroke.pathEffect = null
        stroke.color = if (eng.cur.snap != null) 0xFFFFEB3B.toInt() else 0xFF90A4AE.toInt()
        stroke.strokeWidth = 2f * dp
        c.drawCircle(lx, ly, r, stroke)
        eng.cur.snap?.let {
            tipP.textAlign = Paint.Align.CENTER
            tipP.color = 0xFFFFEB3B.toInt()
            c.drawText(it.type.label, lx, ly + r - 8f * dp, tipP)
            tipP.textAlign = Paint.Align.LEFT
        }
    }

    private fun drawScene(c: Canvas) {
        c.drawColor(bgColor)
        if (eng.gridOn) drawGrid(c)
        drawAxes(c)

        val selected = eng.sel
        for (s in eng.doc.shapes) {
            val l = eng.layerOf(s) ?: continue
            if (!l.visible) continue
            // BYLAYER-resolved at draw time, so layer edits propagate; LTSCALE x object scale applied to the pattern
            val col = Aci.rgb(Eff.aci(s, l))
            val w = if (eng.lwtOn) max(1f, (Eff.weight(s, l) * 4.0).toFloat() * dp) else 1.3f * dp
            drawShape(c, s, col, w, Eff.pattern(s, l, eng.doc.ltscale), l.locked)
        }
        for (s in eng.doc.shapes) {
            if (s.id in selected) drawShape(c, s, 0xFF4FC3F7.toInt(), 1.8f * dp, doubleArrayOf(4.0 / scale * dp, 3.0 / scale * dp), false)
        }

        // grips
        if (eng.cmd == null) {
            val hot = eng.hotGrip
            for (s in eng.selectedShapes()) gripPoints(s).forEachIndexed { i, p ->
                val isHot = hot != null && hot.id == s.id && hot.idx == i
                fill.color = if (isHot) 0xFFFF1744.toInt() else 0xFF2979FF.toInt()
                val x = sx(p.x); val y = sy(p.y); val h = 4.5f * dp
                c.drawRect(x - h, y - h, x + h, y + h, fill)
                stroke.color = 0xFFFFFFFF.toInt(); stroke.strokeWidth = 1f; stroke.pathEffect = null
                c.drawRect(x - h, y - h, x + h, y + h, stroke)
            }
        }

        // objects already picked by the running command (e.g. first FILLET line)
        eng.cmd?.hilite()?.forEach { drawShape(c, it, 0xFFFFEB3B.toInt(), 2.6f * dp, null, false) }

        // rubber band / ghosts
        for (g in eng.ghosts()) drawShape(c, g, 0xFFB0BEC5.toInt(), 1.3f * dp, doubleArrayOf(5.0 / scale * dp, 4.0 / scale * dp), false)

        // guides (polar / object-snap tracking)
        stroke.pathEffect = DashPathEffect(floatArrayOf(2f * dp, 4f * dp), 0f)
        stroke.color = 0xFF80CBC4.toInt(); stroke.strokeWidth = 1f
        val far = 5000.0
        for (g in eng.cur.guides) {
            val x1 = sx(g.o.x + g.dir.x * far); val y1 = sy(g.o.y + g.dir.y * far)
            val x0 = if (g.fwd) sx(g.o.x) else sx(g.o.x - g.dir.x * far)
            val y0 = if (g.fwd) sy(g.o.y) else sy(g.o.y - g.dir.y * far)
            c.drawLine(x0, y0, x1, y1, stroke)
        }
        stroke.pathEffect = null
        // acquired tracking points
        stroke.color = 0xFF80CBC4.toInt(); stroke.strokeWidth = 1.5f * dp
        for (t in eng.tracked) {
            val x = sx(t.x); val y = sy(t.y); val h = (if (eng.touchMode) 7f else 4f) * dp
            c.drawLine(x - h, y, x + h, y, stroke); c.drawLine(x, y - h, x, y + h, stroke)
        }

        // fence selection line
        if (eng.fenceActive && eng.fencePts.isNotEmpty()) {
            val pts = eng.fencePts + eng.cur.point
            path.reset()
            path.moveTo(sx(pts[0].x), sy(pts[0].y))
            for (i in 1 until pts.size) path.lineTo(sx(pts[i].x), sy(pts[i].y))
            stroke.color = 0xFFFFD600.toInt()
            stroke.strokeWidth = 1.6f * dp
            stroke.pathEffect = DashPathEffect(floatArrayOf(8f * dp, 5f * dp), 0f)
            c.drawPath(path, stroke)
            stroke.pathEffect = null
            fill.color = 0xFFFFD600.toInt()
            for (i in 0 until eng.fencePts.size) c.drawCircle(sx(eng.fencePts[i].x), sy(eng.fencePts[i].y), 3.5f * dp, fill)
        }

        // window selection rectangle
        val wa = eng.windowA; val wb = eng.windowB
        if (wa != null && wb != null) {
            val crossing = wb.x < wa.x
            fill.color = if (crossing) 0x3300E676 else 0x332979FF
            val r = RectF(min(sx(wa.x), sx(wb.x)), min(sy(wa.y), sy(wb.y)), max(sx(wa.x), sx(wb.x)), max(sy(wa.y), sy(wb.y)))
            c.drawRect(r, fill)
            stroke.color = if (crossing) 0xFF00E676.toInt() else 0xFF2979FF.toInt()
            stroke.strokeWidth = 1.2f * dp
            stroke.pathEffect = if (crossing) DashPathEffect(floatArrayOf(5f * dp, 4f * dp), 0f) else null
            c.drawRect(r, stroke)
            stroke.pathEffect = null
        }

    }

    private fun drawTooltip(c: Canvas, x: Float, y: Float) {
        val lines = eng.tooltipLines()
        if (lines.isEmpty()) return
        val pad = 6f * dp
        val lh = tipP.textSize * 1.25f
        var w = 0f
        for (l in lines) w = max(w, tipP.measureText(l))
        val bw = w + pad * 2
        val bh = lh * lines.size + pad
        var bx = x + 18f * dp
        var by = y + 18f * dp
        if (eng.touchMode) by = y - 30f * dp - bh
        if (bx + bw > width) bx = x - 18f * dp - bw
        if (by + bh > height) by = y - 18f * dp - bh
        if (by < 0) by = 0f
        if (bx < 0) bx = 0f
        fill.color = 0xE6263238.toInt()
        c.drawRoundRect(RectF(bx, by, bx + bw, by + bh), 4f * dp, 4f * dp, fill)
        tipP.textAlign = Paint.Align.LEFT
        for ((i, l) in lines.withIndex()) {
            tipP.color = if (l.startsWith(">")) 0xFFFFEB3B.toInt() else 0xFFECEFF1.toInt()
            c.drawText(l, bx + pad, by + pad * 0.5f + lh * (i + 1) - tipP.textSize * 0.2f, tipP)
        }
    }

    private fun drawSnapMarker(c: Canvas, s: SnapPt, x: Float, y: Float, k: Float = 1f) {
        stroke.color = 0xFFFFEB3B.toInt(); stroke.strokeWidth = 2f * dp * (if (k > 1f) 1.25f else 1f); stroke.pathEffect = null
        val h = 6f * dp * k
        when (s.type) {
            SnapType.END -> c.drawRect(x - h, y - h, x + h, y + h, stroke)
            SnapType.MID -> {
                path.reset(); path.moveTo(x - h, y + h); path.lineTo(x + h, y + h); path.lineTo(x, y - h); path.close()
                c.drawPath(path, stroke)
            }
            SnapType.CEN -> c.drawCircle(x, y, h, stroke)
            SnapType.QUA -> {
                path.reset(); path.moveTo(x, y - h); path.lineTo(x + h, y); path.lineTo(x, y + h); path.lineTo(x - h, y); path.close()
                c.drawPath(path, stroke)
            }
            SnapType.INT -> { c.drawLine(x - h, y - h, x + h, y + h, stroke); c.drawLine(x - h, y + h, x + h, y - h, stroke) }
            SnapType.PER -> {
                c.drawLine(x - h, y + h, x - h, y - h, stroke); c.drawLine(x - h, y + h, x + h, y + h, stroke)
                c.drawLine(x - h, y, x, y, stroke); c.drawLine(x, y, x, y + h, stroke)
            }
            SnapType.NEA -> {
                c.drawLine(x - h, y - h, x + h, y - h, stroke); c.drawLine(x - h, y + h, x + h, y + h, stroke)
                c.drawLine(x - h, y - h, x + h, y + h, stroke); c.drawLine(x - h, y + h, x + h, y - h, stroke)
            }
            SnapType.NOD -> { c.drawCircle(x, y, h, stroke); c.drawLine(x - h, y - h, x + h, y + h, stroke); c.drawLine(x - h, y + h, x + h, y - h, stroke) }
            SnapType.INS -> { c.drawRect(x - h, y - h, x + h, y + h, stroke); c.drawRect(x - h / 2, y - h / 2, x + h / 2, y + h / 2, stroke) }
        }
    }

    private fun drawAxes(c: Canvas) {
        gridPaint.color = 0xFF7F1D1D.toInt()
        c.drawLine(0f, sy(0.0), width.toFloat(), sy(0.0), gridPaint)
        gridPaint.color = 0xFF1B5E20.toInt()
        c.drawLine(sx(0.0), 0f, sx(0.0), height.toFloat(), gridPaint)
    }

    private fun drawGrid(c: Canvas) {
        val step = eng.gridStep()
        val tl = toWorld(0f, 0f)
        val br = toWorld(width.toFloat(), height.toFloat())
        val i0 = floor(tl.x / step).toLong(); val i1 = floor(br.x / step).toLong() + 1
        if (i1 - i0 > 600) return
        for (i in i0..i1) {
            gridPaint.color = if (i % 5L == 0L) 0xFF383843.toInt() else 0xFF25252B.toInt()
            val x = sx(i * step)
            c.drawLine(x, 0f, x, height.toFloat(), gridPaint)
        }
        val j0 = floor(br.y / step).toLong(); val j1 = floor(tl.y / step).toLong() + 1
        for (j in j0..j1) {
            gridPaint.color = if (j % 5L == 0L) 0xFF383843.toInt() else 0xFF25252B.toInt()
            val y = sy(j * step)
            c.drawLine(0f, y, width.toFloat(), y, gridPaint)
        }
    }

    private fun dashFor(pattern: DoubleArray?, scaleFactor: Double): DashPathEffect? {
        if (pattern == null) return null
        val arr = FloatArray(pattern.size) { max(1.0, pattern[it] * scaleFactor).toFloat() }
        if (arr.sum() < 6f * dp) return null
        return DashPathEffect(arr, 0f)
    }

    /** pattern is in WORLD units (like AutoCAD linetypes) -> multiplied by zoom. */
    private fun drawShape(c: Canvas, s: Shape, color: Int, width: Float, pattern: DoubleArray?, dim: Boolean) {
        stroke.color = if (dim) (color and 0x00FFFFFF) or 0x99000000.toInt() else color
        stroke.strokeWidth = width
        stroke.pathEffect = dashFor(pattern, scale)
        when (s) {
            is LineS -> { path.reset(); path.moveTo(sx(s.a.x), sy(s.a.y)); path.lineTo(sx(s.b.x), sy(s.b.y)); c.drawPath(path, stroke) }
            is PolyS -> {
                path.reset()
                if (s.pts.isNotEmpty()) path.moveTo(sx(s.pts[0].x), sy(s.pts[0].y))
                val n = s.pts.size
                for (i in 0 until s.segmentCount) {
                    val a = s.pts[i]; val b = s.pts[(i + 1) % n]
                    val arc = bulgeArc(a, b, s.bulgeAt(i))
                    if (arc == null) { path.lineTo(sx(b.x), sy(b.y)); continue }
                    // one continuous path (so dashes flow across vertices): travel from a to b along the arc
                    val r = (arc.r * scale).toFloat()
                    val sw = sweepOf(arc.a0, arc.a1)
                    val oval = RectF(sx(arc.c.x) - r, sy(arc.c.y) - r, sx(arc.c.x) + r, sy(arc.c.y) + r)
                    val startsAtA = pointOnCircle(arc.c, arc.r, arc.a0).dist(a) < pointOnCircle(arc.c, arc.r, arc.a1).dist(a)
                    if (startsAtA) path.arcTo(oval, (-Math.toDegrees(arc.a0)).toFloat(), (-Math.toDegrees(sw)).toFloat(), false)
                    else path.arcTo(oval, (-Math.toDegrees(arc.a0 + sw)).toFloat(), Math.toDegrees(sw).toFloat(), false)
                }
                if (s.closed) path.close()
                c.drawPath(path, stroke)
            }
            is CircleS -> { path.reset(); path.addCircle(sx(s.c.x), sy(s.c.y), (s.r * scale).toFloat(), Path.Direction.CW); c.drawPath(path, stroke) }
            is ArcS -> {
                val r = (s.r * scale).toFloat()
                val sw = sweepOf(s.a0, s.a1)
                val oval = RectF(sx(s.c.x) - r, sy(s.c.y) - r, sx(s.c.x) + r, sy(s.c.y) + r)
                path.reset()
                path.arcTo(oval, (-Math.toDegrees(s.a0 + sw)).toFloat(), Math.toDegrees(sw).toFloat(), true)
                c.drawPath(path, stroke)
            }
            is DimS -> { stroke.pathEffect = null; drawDim(c, s, stroke.color) }
            is TextS -> { stroke.pathEffect = null; drawText(c, s, stroke.color) }
            is SplineS -> {
                val f = s.sp.flatPoints
                path.reset(); path.moveTo(sx(f[0].x), sy(f[0].y))
                for (i in 1 until f.size) path.lineTo(sx(f[i].x), sy(f[i].y))
                c.drawPath(path, stroke)
            }
            is HatchS -> {
                val region = android.graphics.Path()
                region.fillType = android.graphics.Path.FillType.EVEN_ODD
                for (l in s.loops) {
                    val segs = polyCurves(l.poly()).flatMap { tessellate(it) }
                    if (segs.isEmpty()) continue
                    region.moveTo(sx(segs[0].a.x), sy(segs[0].a.y))
                    for (g in segs) region.lineTo(sx(g.b.x), sy(g.b.y))
                    region.close()
                }
                val fp = android.graphics.Paint(stroke)
                fp.style = android.graphics.Paint.Style.FILL; fp.pathEffect = null
                val lines = if (s.pattern == HATCH_SOLID || s.spacing * scale < 3.0) null else hatchLineCache.getOrPut(s) { if (hatchLineCache.size > 64) hatchLineCache.clear(); hatchLines(s) }
                if (s.pattern == HATCH_SOLID) { fp.alpha = 110; c.drawPath(region, fp) }
                else if (lines == null) { fp.alpha = 60; c.drawPath(region, fp) }       // lines too dense to tell apart: a tint instead
                else {
                    stroke.pathEffect = null
                    path.reset()
                    for (g in lines) { path.moveTo(sx(g.a.x), sy(g.a.y)); path.lineTo(sx(g.b.x), sy(g.b.y)) }
                    c.drawPath(path, stroke)
                }
            }
            is EllipseS -> {
                val ec = s.toCurve(); val fr = ellFrame(ec)
                val rs = max(fr.A, fr.B) * scale
                val step = 2 * Math.acos((1 - 0.25 / max(rs, 0.3)).coerceIn(-1.0, 1.0))
                val n = Math.ceil(ec.sweep() / max(step, 1e-4)).toInt().coerceIn(16, 4000)
                val segs = ellTessN(ec, n)
                path.reset(); path.moveTo(sx(segs[0].a.x), sy(segs[0].a.y))
                for (g in segs) path.lineTo(sx(g.b.x), sy(g.b.y))
                if (s.isFull()) path.close()
                c.drawPath(path, stroke)
            }
            is PointS -> {
                stroke.pathEffect = null
                val x = sx(s.p.x); val y = sy(s.p.y); val h = 5f * dp
                c.drawLine(x - h, y, x + h, y, stroke); c.drawLine(x, y - h, x, y + h, stroke); c.drawCircle(x, y, h * 0.6f, stroke)
            }
            is RayS, is XLineS -> {
                // unbounded: draw only as far as the screen reaches (a few screens each way is plenty)
                val o = if (s is RayS) s.o else (s as XLineS).o
                val d = if (s is RayS) s.d else (s as XLineS).d
                val reach = ((width + height) * 3).toFloat()
                val ox = sx(o.x); val oy = sy(o.y)
                val ex = ox + (d.x * reach).toFloat(); val ey = oy - (d.y * reach).toFloat()
                val bx = if (s is XLineS) ox - (d.x * reach).toFloat() else ox
                val by = if (s is XLineS) oy + (d.y * reach).toFloat() else oy
                path.reset(); path.moveTo(bx, by); path.lineTo(ex, ey); c.drawPath(path, stroke)
            }
        }
        stroke.pathEffect = null
    }

    private fun drawText(c: Canvas, t: TextS, color: Int) {
        val fs = (textFont(t.height) * scale).toFloat()
        if (fs < 3f) {      // too small to read: show where the text is as a thin line along its baseline
            val x0 = -textWidth(t) * t.align / 2.0
            val co = Math.cos(t.rot); val si = Math.sin(t.rot)
            c.drawLine(sx(t.pos.x + x0 * co), sy(t.pos.y + x0 * si), sx(t.pos.x + (x0 + textWidth(t)) * co), sy(t.pos.y + (x0 + textWidth(t)) * si), stroke)
            return
        }
        monoP.color = color
        monoP.textSize = fs
        monoP.textAlign = when (t.align) { 1 -> Paint.Align.CENTER; 2 -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
        val step = (textStep(t.height) * scale).toFloat()
        c.save()
        c.translate(sx(t.pos.x), sy(t.pos.y))
        c.rotate((-Math.toDegrees(t.rot)).toFloat())
        textLines(t).forEachIndexed { i, line -> c.drawText(line, 0f, i * step, monoP) }
        c.restore()
    }

    private fun drawDim(c: Canvas, d: DimS, color: Int) {
        val lay = dimLayout(d)
        val st = DisplayDimStyle.current
        for (t in lay.segs) c.drawLine(sx(t.a.x), sy(t.a.y), sx(t.b.x), sy(t.b.y), stroke)
        lay.arc?.let { s ->      // angular dimension arc
            val r = (s.r * scale).toFloat()
            val sw = sweepOf(s.a0, s.a1)
            val oval = RectF(sx(s.c.x) - r, sy(s.c.y) - r, sx(s.c.x) + r, sy(s.c.y) + r)
            path.reset()
            path.arcTo(oval, (-Math.toDegrees(s.a0 + sw)).toFloat(), Math.toDegrees(sw).toFloat(), true)
            c.drawPath(path, stroke)
        }
        fill.color = color
        for (ar in lay.arrows) {
            val n = PointD(-ar.dir.y, ar.dir.x) * (st.arrow / 6)
            val bs = ar.tip + ar.dir * st.arrow
            path.reset()
            path.moveTo(sx(ar.tip.x), sy(ar.tip.y)); path.lineTo(sx((bs + n).x), sy((bs + n).y)); path.lineTo(sx((bs - n).x), sy((bs - n).y)); path.close()
            c.drawPath(path, fill)
        }
        val px = (st.text * scale).toFloat()
        if (px < 4f) return
        textP.color = color
        textP.textSize = px
        val fm = textP.fontMetrics
        c.save()
        c.translate(sx(lay.textPos.x), sy(lay.textPos.y))
        c.rotate((-Math.toDegrees(lay.textAng)).toFloat())
        c.drawText(lay.text, 0f, -(fm.ascent + fm.descent) / 2, textP)
        c.restore()
    }

    companion object {
        /** How far (dp) the aim point floats above the fingertip in touch mode. */
        const val AIM_DP = 64f
        const val LOUPE_ZOOM = 2.5f
        const val DWELL_MS = 450L
    }
}
