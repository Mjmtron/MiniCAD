package com.example.minicad

import kotlin.math.*

abstract class Command(val e: Engine) {
    abstract val name: String
    var prompt: String = ""
    open val chips: List<String> get() = emptyList()
    open val selecting: Boolean get() = false
    open val wantsPoint: Boolean get() = true
    open val base: PointD? get() = null
    open fun start() {}
    open fun point(p: PointD) {}
    open fun enter() { e.finish() }
    open fun cancel() {}
    open fun text(t: String): Boolean = false
    open fun ghosts(cur: PointD): List<Shape> = emptyList()
    /** Objects to draw highlighted (e.g. the first line already picked by FILLET). */
    open fun hilite(): List<Shape> = emptyList()

    /** Dynamic-input fields (Tab switches between them). Empty = single free-text input. */
    open val dynNames: List<String> get() = if (base != null && wantsPoint) listOf("Length", "Angle") else emptyList()
    open fun dynMeasure(cur: PointD): List<Double> {
        val b = base ?: return emptyList()
        return listOf(b.dist(cur), angDeg(b, cur))
    }
    /** vals[i] = value typed/locked in field i (null = free). Returns the constrained point, or null. */
    open fun dynApply(vals: List<Double?>, cur: PointD): PointD? {
        val b = base ?: return null
        val l = vals.getOrNull(0)
        val a = vals.getOrNull(1)
        if (l == null && a == null) return null
        val dir = if (a != null) PointD(cos(Math.toRadians(a)), sin(Math.toRadians(a))) else (cur - b).unit()
        val len = l ?: max(0.0, (cur - b).dot(dir))
        return b + dir * len
    }

    open fun dyn(cur: PointD): List<String> {
        val b = base ?: return listOf("X ${fmt(cur.x)}", "Y ${fmt(cur.y)}")
        return listOf("Length ${fmt(b.dist(cur))}", "Angle ${fmtAng(angDeg(b, cur))}")
    }
}

/** Commands that first need a selection set (noun-verb or verb-noun like AutoCAD). */
abstract class SelCommand(e: Engine) : Command(e) {
    /** SELECT keeps its result selected (it becomes the pick-first selection of the next command). */
    open val keepSelection: Boolean get() = false
    var phase = 0
    override val selecting: Boolean get() = phase == 0
    override fun start() {
        if (e.sel.isNotEmpty()) { phase = 1; afterSelect() }
        else { phase = 0; prompt = "$name  Select objects (click, or drag a window), then Enter:" }
    }
    override fun enter() {
        if (phase == 0) {
            if (e.sel.isEmpty()) e.finish() else { phase = 1; afterSelect() }
        } else enterAfter()
    }
    abstract fun afterSelect()
    open fun enterAfter() { e.finish() }
}

private fun numOrNull(t: String): Double? = t.toNum()

// ------------------------------------------------------------------ DRAW

class LineCmd(e: Engine) : Command(e) {
    override val name = "LINE"
    private val pts = ArrayList<PointD>()
    init { prompt = "$name  Specify first point:" }
    override val base: PointD? get() = pts.lastOrNull()
    override val chips: List<String>
        get() = when {
            pts.size >= 3 -> listOf("Undo", "Close")
            pts.isNotEmpty() -> listOf("Undo")
            else -> emptyList()
        }

    override fun point(p: PointD) {
        if (pts.isNotEmpty() && pts.last().dist(p) < 1e-9) return
        pts += p
        prompt = "$name  Specify next point or [Undo/Close], Enter to finish:"
    }

    override fun text(t: String): Boolean {
        when (t.uppercase()) {
            "U", "UNDO" -> {
                if (pts.isNotEmpty()) pts.removeAt(pts.size - 1)
                if (pts.isEmpty()) prompt = "$name  Specify first point:"
                return true
            }
            "C", "CLOSE" -> {
                if (pts.size >= 3) { commit(true); e.finish() }
                return true
            }
        }
        return false
    }

    private fun commit(close: Boolean) {
        if (pts.size < 2) return
        val layer = e.doc.current
        val segs = ArrayList<Shape>()
        for (i in 0 until pts.size - 1) segs += LineS(pts[i], pts[i + 1], layer)
        if (close) segs += LineS(pts.last(), pts.first(), layer)
        e.addNew(segs)
    }

    override fun enter() { commit(false); e.finish() }
    override fun cancel() { commit(false) }

    override fun ghosts(cur: PointD): List<Shape> {
        if (pts.isEmpty()) return emptyList()
        val all = pts + cur
        val layer = e.doc.current
        return (0 until all.size - 1).map { LineS(all[it], all[it + 1], layer) }
    }
}

/**
 * ELLIPSE: axis endpoint, other axis endpoint, then a point whose distance from the axis sets the other radius (or type the distance).
 * Options: Center (centre, axis endpoint, other radius) and Rotation (type the angle the circle is turned out of the plane: ratio = cos).
 * A distance larger than the first axis makes the first axis the minor one, like AutoCAD. U steps back; Esc cancels.
 */
class EllipseCmd(e: Engine) : Command(e) {
    override val name = "ELLIPSE"
    private enum class St { AXIS1, AXIS2, CENTER, CENTER_AXIS, OTHER, ROT }
    private var st = St.AXIS1
    private var p1: PointD? = null
    private var cen: PointD? = null
    private var ax: PointD? = null          // centre -> end of the first axis
    private var viaCenter = false
    init { refresh() }

    private fun refresh() {
        prompt = when (st) {
            St.AXIS1 -> "ELLIPSE  Specify axis endpoint or [Center]:"
            St.AXIS2 -> "ELLIPSE  Specify other endpoint of axis:"
            St.CENTER -> "ELLIPSE  Specify center of ellipse:"
            St.CENTER_AXIS -> "ELLIPSE  Specify endpoint of axis:"
            St.OTHER -> "ELLIPSE  Specify distance to other axis (tap a point or type it) or [Rotation]:"
            St.ROT -> "ELLIPSE  Specify rotation around the major axis (0 to 89.9 degrees):"
        }
    }
    override val chips: List<String> get() = when (st) { St.AXIS1 -> listOf("Center"); St.OTHER -> listOf("Rotation", "Undo"); else -> listOf("Undo") }
    override val wantsPoint: Boolean get() = st != St.ROT
    override val base: PointD? get() = when (st) { St.AXIS2 -> p1; St.CENTER_AXIS, St.OTHER -> cen; else -> null }
    override val dynNames: List<String> get() = if (st == St.AXIS2 || st == St.CENTER_AXIS) listOf("Length", "Angle") else emptyList()

    private fun build(h: Double, layer: String): EllipseS? {
        val c = cen ?: return null
        val a = ax ?: return null
        val a0 = a.len()
        if (a0 < 1e-9 || h < 1e-6 * a0) return null
        val v = PointD(-a.y / a0, a.x / a0)
        return if (h <= a0) EllipseS(c, a, h / a0, 0.0, 0.0, layer)
        else if (a0 / h < 1e-6) null
        else EllipseS(c, v * h, a0 / h, 0.0, 0.0, layer)       // the typed / tapped axis is the longer one
    }
    private fun heightOf(p: PointD): Double { val c = cen!!; val a = ax!!; val a0 = a.len(); return abs((p - c).dot(PointD(-a.y / a0, a.x / a0))) }

    private fun done(s: EllipseS?) {
        if (s == null) { e.msg("ELLIPSE: the second radius is zero or too small compared with the first."); return }
        e.addNew(listOf(s)); e.finish()
    }

    override fun point(p: PointD) {
        when (st) {
            St.AXIS1 -> { p1 = p; st = St.AXIS2 }
            St.AXIS2 -> { val q = p1!!; if (q.dist(p) < 1e-9) return; cen = (q + p) * 0.5; ax = (p - q) * 0.5; viaCenter = false; st = St.OTHER }
            St.CENTER -> { cen = p; st = St.CENTER_AXIS }
            St.CENTER_AXIS -> { if (cen!!.dist(p) < 1e-9) return; ax = p - cen!!; viaCenter = true; st = St.OTHER }
            St.OTHER -> { done(build(heightOf(p), e.doc.current)); return }
            St.ROT -> {}
        }
        refresh()
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (u == "U" || u == "UNDO") {
            when (st) {
                St.AXIS1 -> return false
                St.AXIS2 -> { p1 = null; st = St.AXIS1 }
                St.CENTER -> st = St.AXIS1
                St.CENTER_AXIS -> { cen = null; st = St.CENTER }
                St.OTHER -> st = if (viaCenter) St.CENTER_AXIS else St.AXIS2
                St.ROT -> st = St.OTHER
            }
            refresh(); return true
        }
        when (st) {
            St.AXIS1 -> if (u == "C" || u == "CENTER") { st = St.CENTER; refresh(); return true }
            St.OTHER -> {
                if (u == "R" || u == "ROTATION") { st = St.ROT; refresh(); return true }
                val h = e.units.parseLength(t) ?: return false
                if (h <= 0) { e.msg("ELLIPSE: the distance must be positive."); return true }
                done(build(h, e.doc.current)); return true
            }
            St.ROT -> {
                val a = e.units.parseAngle(t) ?: return false
                if (!(a > 0.0 && a < 89.95)) { e.msg("ELLIPSE: the rotation must be between 0 and 89.9 degrees."); return true }
                val ar = ax!!
                done(EllipseS(cen!!, ar, cos(Math.toRadians(a)), 0.0, 0.0, e.doc.current)); return true
            }
            else -> {}
        }
        return false
    }

    override fun ghosts(cur: PointD): List<Shape> {
        val l = e.doc.current
        return when (st) {
            St.AXIS2 -> p1?.let { if (it.dist(cur) < 1e-9) emptyList() else listOf(LineS(it, cur, l)) } ?: emptyList()
            St.CENTER_AXIS -> cen?.let { if (it.dist(cur) < 1e-9) emptyList() else listOf(LineS(it, cur, l)) } ?: emptyList()
            St.OTHER -> listOfNotNull(build(heightOf(cur), l))
            else -> emptyList()
        }
    }
    override fun dyn(cur: PointD): List<String> = if (st == St.OTHER) listOf("Radius ${fmt(heightOf(cur))}") else super.dyn(cur)
}

/**
 * HATCH: tap inside a closed area (found from all lines, arcs, circles, ellipses and polylines that bound it, holes inside it become islands),
 * or switch to Select and tap closed objects (circle, ellipse, closed polyline), then Enter. Pattern Solid / Lines / Cross, Angle and Spacing
 * are settings that stay for the next hatch. U steps back. Hatches are not associative: they are a copy of the boundary.
 */
class HatchCmd(e: Engine) : Command(e) {
    override val name = "HATCH"
    private enum class St { PICK, SELECT, ASK_ANGLE, ASK_SPACING }
    private var st = St.PICK
    private val made = ArrayList<Long>()
    private val pending = ArrayList<Pair<Long, List<HatchLoop>>>()
    init { refresh() }

    private fun settings() = if (e.hatchPattern == HATCH_SOLID) "Solid" else "${e.hatchPattern.lowercase().replaceFirstChar { it.uppercase() }} ${fmtAng(e.hatchAngle)}, spacing ${fmt(e.hatchSpacing)}"
    private fun refresh() {
        prompt = when (st) {
            St.PICK -> "HATCH [${settings()}]  Tap inside a closed area (Enter to finish):"
            St.SELECT -> "HATCH [${settings()}]  Tap closed objects (${pending.size} chosen), then Enter:"
            St.ASK_ANGLE -> "HATCH  Enter the pattern angle <${fmtAng(e.hatchAngle)}>:"
            St.ASK_SPACING -> "HATCH  Enter the distance between pattern lines <${fmt(e.hatchSpacing)}>:"
        }
    }
    override val chips: List<String> get() = when (st) {
        St.PICK -> listOf("Solid", "Lines", "Cross", "Angle", "Spacing", "Select") + (if (made.isNotEmpty()) listOf("Undo") else emptyList())
        St.SELECT -> listOf("Solid", "Lines", "Cross", "Angle", "Spacing", "Pick") + (if (pending.isNotEmpty() || made.isNotEmpty()) listOf("Undo") else emptyList())
        else -> emptyList()
    }
    override val wantsPoint: Boolean get() = st == St.PICK || st == St.SELECT
    override val dynNames: List<String> get() = emptyList()

    private fun make(loops: List<HatchLoop>): HatchS? {
        val h = HatchS(loops, e.hatchPattern, Math.toRadians(e.hatchAngle), e.hatchSpacing, PointD(0.0, 0.0), e.doc.current)
        if (hatchLines(h) == null) { e.msg("HATCH: the spacing is too small for this area (more than $HATCH_MAX_LINES lines) - increase it."); return null }
        return h
    }
    private fun commit(loops: List<HatchLoop>): Boolean {
        val h = make(loops) ?: return false
        e.addNew(listOf(h)); made += h.id
        return true
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (u == "U" || u == "UNDO") {
            if (pending.isNotEmpty()) { pending.removeAt(pending.size - 1); refresh(); return true }
            return undoMade(e, made)
        }
        if (st == St.ASK_ANGLE) { val a = e.units.parseAngle(t) ?: return false; e.hatchAngle = a; st = St.PICK; refresh(); return true }
        if (st == St.ASK_SPACING) {
            val v = e.units.parseLength(t) ?: return false
            if (!(v > 0)) { e.msg("HATCH: the spacing must be positive."); return true }
            e.hatchSpacing = v; st = St.PICK; refresh(); return true
        }
        when (u) {
            "SOLID", "SOL" -> e.hatchPattern = HATCH_SOLID
            "LINES", "L" -> e.hatchPattern = HATCH_LINES
            "CROSS", "C" -> e.hatchPattern = HATCH_CROSS
            "ANGLE", "A" -> { st = St.ASK_ANGLE }
            "SPACING", "SP" -> { st = St.ASK_SPACING }
            "SELECT", "SEL" -> { st = St.SELECT }
            "PICK", "P" -> { pending.clear(); st = St.PICK }
            else -> return false
        }
        refresh(); return true
    }

    override fun point(p: PointD) {
        when (st) {
            St.PICK -> {
                val r = findHatchBoundary(e.doc.shapes.filter { e.isVisible(it) }, p)
                if (r.loops == null) { e.msg("HATCH: ${r.error}"); return }
                commit(r.loops)
            }
            St.SELECT -> {
                val s = e.pickShape(p) ?: return
                if (pending.any { it.first == s.id }) { e.msg("HATCH: that object is already chosen."); return }
                val l = hatchLoopsOf(s)
                if (l == null) { e.msg("HATCH: pick a circle, an ellipse or a closed polyline here - or use Pick for any closed area."); return }
                pending += s.id to l; refresh()
            }
            else -> {}
        }
    }

    override fun enter() {
        if (st == St.SELECT && pending.isNotEmpty()) { if (commit(pending.flatMap { it.second })) { pending.clear(); e.finish() }; return }
        e.finish()
    }

    override fun hilite(): List<Shape> = pending.mapNotNull { p -> e.doc.shapes.firstOrNull { it.id == p.first } }
}

/**
 * SPLINE: tap points the curve passes through (Fit, default) or control vertices (CV), then Enter. Fit gives an interpolating cubic
 * (chord-length parameters; it passes exactly through every point); CV gives a clamped uniform cubic B-spline. U removes the last point.
 */
class SplineCmd(e: Engine) : Command(e) {
    override val name = "SPLINE"
    private var cv = false
    private val pts = ArrayList<PointD>()
    init { refresh() }
    private fun refresh() { prompt = "SPLINE [${if (cv) "control vertices" else "fit points"}]  Tap ${if (cv) "control vertices" else "points the curve passes through"} (${pts.size} so far), Enter to finish:" }
    override val chips: List<String> get() = listOf("Fit", "CV") + (if (pts.isNotEmpty()) listOf("Undo") else emptyList())
    override val dynNames: List<String> get() = emptyList()
    override val base: PointD? get() = pts.lastOrNull()
    private fun build(extra: PointD? = null): SplineS? {
        val list = dedupePoints(if (extra != null) pts + extra else pts)
        if (list.size < 2) return null
        val sd = (if (cv) splineFromCV(list) else splineThrough(list)) ?: return null
        return SplineS(sd, if (cv) null else list, e.doc.current)
    }
    override fun text(t: String): Boolean {
        when (t.trim().uppercase()) {
            "FIT", "F" -> cv = false
            "CV", "C" -> cv = true
            "U", "UNDO" -> { if (pts.isEmpty()) return false; pts.removeAt(pts.size - 1) }
            else -> return false
        }
        refresh(); return true
    }
    override fun point(p: PointD) { if (pts.isNotEmpty() && pts.last().dist(p) < 1e-9) return; pts += p; refresh() }
    override fun ghosts(cur: PointD): List<Shape> = listOfNotNull(build(cur))
    override fun enter() {
        if (dedupePoints(pts).size < 2) { e.msg("SPLINE: pick at least two different points."); return }
        val s = build()
        if (s == null) { e.msg("SPLINE: those points cannot be fitted (more than 400 fit points, or a degenerate set)."); return }
        e.addNew(listOf(s)); e.finish()
    }
}

/** Removes the object a drawing command made last (Undo inside the command steps back, like LINE). */
private fun undoMade(e: Engine, made: MutableList<Long>): Boolean {
    val id = made.lastOrNull() ?: return false
    made.removeAt(made.size - 1)
    e.doc.update { st -> st.copy(shapes = st.shapes.filter { it.id != id }) }
    e.msg("Last object removed")
    return true
}

/** POINT: every tap places a point object (snap with NODE); U removes the last one; Enter / Esc finishes. */
class PointCmd(e: Engine) : Command(e) {
    override val name = "POINT"
    private val made = ArrayList<Long>()
    init { prompt = "POINT  Specify a point (Enter to finish):" }
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = if (made.isNotEmpty()) listOf("Undo") else emptyList()
    override fun text(t: String): Boolean = (t.uppercase() == "U" || t.uppercase() == "UNDO") && undoMade(e, made)
    override fun point(p: PointD) { val s = PointS(p, e.doc.current); e.addNew(listOf(s)); made += s.id }
}

/** RAY: a start point, then any number of "through" points; each one makes a ray from the start point. */
class RayCmd(e: Engine) : Command(e) {
    override val name = "RAY"
    private var start: PointD? = null
    private val made = ArrayList<Long>()
    init { prompt = "RAY  Specify start point:" }
    override val base: PointD? get() = start
    override val chips: List<String> get() = if (start != null) listOf("Undo") else emptyList()
    override fun text(t: String): Boolean {
        if (t.uppercase() != "U" && t.uppercase() != "UNDO") return false
        if (undoMade(e, made)) return true
        if (start != null) { start = null; prompt = "RAY  Specify start point:"; return true }
        return false
    }
    override fun point(p: PointD) {
        val s = start
        if (s == null) { start = p; prompt = "RAY  Specify through point (Enter to finish):"; return }
        if (s.dist(p) < 1e-9) return
        val r = RayS(s, (p - s).unit(), e.doc.current)
        e.addNew(listOf(r)); made += r.id
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val s = start ?: return emptyList()
        return if (s.dist(cur) < 1e-9) emptyList() else listOf(RayS(s, (cur - s).unit(), e.doc.current))
    }
}

/**
 * XLINE (construction line). Options: Hor, Ver, Ang (a typed angle), Bisect (vertex, then a point on each side).
 * With no option: a point, then any number of through points. Enter / Esc finishes. (Offset: use OFFSET on the xline.)
 */
class XlineCmd(e: Engine) : Command(e) {
    override val name = "XLINE"
    private enum class Mode { FREE, HOR, VER, ASK_ANG, ANG, BIS_VERTEX, BIS_FIRST, BIS_SECOND }
    private var mode = Mode.FREE
    private var through: PointD? = null
    private var angRad = 0.0
    private var vtx: PointD? = null
    private var first: PointD? = null
    private val made = ArrayList<Long>()
    init { refresh() }

    private fun refresh() {
        prompt = when (mode) {
            Mode.FREE -> if (through == null) "XLINE  Specify a point or [Hor/Ver/Ang/Bisect]:" else "XLINE  Specify through point (Enter to finish):"
            Mode.HOR -> "XLINE  Specify through point of a horizontal line (Enter to finish):"
            Mode.VER -> "XLINE  Specify through point of a vertical line (Enter to finish):"
            Mode.ASK_ANG -> "XLINE  Enter the angle of the construction line:"
            Mode.ANG -> "XLINE  Specify through point of a ${fmtAng(Math.toDegrees(angRad))} line (Enter to finish):"
            Mode.BIS_VERTEX -> "XLINE  Bisect: specify the vertex of the angle:"
            Mode.BIS_FIRST -> "XLINE  Bisect: specify a point on the first side:"
            Mode.BIS_SECOND -> "XLINE  Bisect: specify a point on the second side (Enter to finish):"
        }
    }

    override val chips: List<String> get() = if (mode == Mode.FREE && through == null && made.isEmpty()) listOf("Hor", "Ver", "Ang", "Bisect") else if (made.isNotEmpty() || mode != Mode.FREE || through != null) listOf("Undo") else emptyList()
    override val wantsPoint: Boolean get() = mode != Mode.ASK_ANG
    override val base: PointD? get() = when (mode) {
        Mode.FREE -> through
        Mode.BIS_FIRST, Mode.BIS_SECOND -> vtx
        else -> null
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (u == "U" || u == "UNDO") {
            if (undoMade(e, made)) return true
            // nothing drawn yet: step back through the options / first point
            when (mode) {
                Mode.FREE -> { if (through == null) return false; through = null }
                Mode.BIS_FIRST -> { vtx = null; mode = Mode.BIS_VERTEX }
                Mode.BIS_SECOND -> { first = null; mode = Mode.BIS_FIRST }
                else -> { vtx = null; first = null; mode = Mode.FREE }
            }
            refresh(); return true
        }
        if (mode == Mode.ASK_ANG) {
            val a = e.units.parseAngle(t) ?: return false
            angRad = Math.toRadians(a); mode = Mode.ANG; refresh(); return true
        }
        if (mode == Mode.FREE && through == null) {
            when (t.trim().uppercase()) {
                "H", "HOR", "HORIZONTAL" -> mode = Mode.HOR
                "V", "VER", "VERTICAL" -> mode = Mode.VER
                "A", "ANG", "ANGLE" -> mode = Mode.ASK_ANG
                "B", "BISECT" -> mode = Mode.BIS_VERTEX
                else -> return false
            }
            refresh(); return true
        }
        return false
    }

    private fun add(o: PointD, d: PointD) { val x = XLineS(o, d.unit(), e.doc.current); e.addNew(listOf(x)); made += x.id }

    private fun bisector(v: PointD, a: PointD, b: PointD): PointD? {
        if (a.dist(v) < 1e-9 || b.dist(v) < 1e-9) return null
        val sum = (a - v).unit() + (b - v).unit()
        return if (sum.len() < 1e-9) null else sum.unit()       // opposite sides: every perpendicular would do
    }

    override fun point(p: PointD) {
        when (mode) {
            Mode.FREE -> { val t = through; if (t == null) { through = p; refresh() } else if (t.dist(p) >= 1e-9) add(t, p - t) }
            Mode.HOR -> add(p, PointD(1.0, 0.0))
            Mode.VER -> add(p, PointD(0.0, 1.0))
            Mode.ANG -> add(p, PointD(cos(angRad), sin(angRad)))
            Mode.ASK_ANG -> {}
            Mode.BIS_VERTEX -> { vtx = p; mode = Mode.BIS_FIRST; refresh() }
            Mode.BIS_FIRST -> { if (p.dist(vtx!!) < 1e-9) { e.msg("XLINE: that is the vertex - pick a point on the first side."); return }; first = p; mode = Mode.BIS_SECOND; refresh() }
            Mode.BIS_SECOND -> {
                val d = bisector(vtx!!, first!!, p)
                if (d == null) { e.msg("XLINE: the two sides do not make an angle (same point, or exactly opposite)."); return }
                add(vtx!!, d)
            }
        }
    }

    override fun ghosts(cur: PointD): List<Shape> {
        val l = e.doc.current
        return when (mode) {
            Mode.FREE -> { val t = through; if (t == null || t.dist(cur) < 1e-9) emptyList() else listOf(XLineS(t, (cur - t).unit(), l)) }
            Mode.HOR -> listOf(XLineS(cur, PointD(1.0, 0.0), l))
            Mode.VER -> listOf(XLineS(cur, PointD(0.0, 1.0), l))
            Mode.ANG -> listOf(XLineS(cur, PointD(cos(angRad), sin(angRad)), l))
            Mode.BIS_FIRST -> { val v = vtx!!; if (v.dist(cur) < 1e-9) emptyList() else listOf(RayS(v, (cur - v).unit(), l)) }
            Mode.BIS_SECOND -> bisector(vtx!!, first!!, cur)?.let { listOf(XLineS(vtx!!, it, l)) } ?: emptyList()
            else -> emptyList()
        }
    }
}

/**
 * PLINE with arc segments. Line mode: tap points. `A` switches to arc mode where the next tapped point ends an arc that is
 * TANGENT to the previous segment (like AutoCAD); options: Angle, CEnter, CLose, Direction, Line, Radius, Second point, Undo.
 * Esc / Enter keep what has been drawn; Close joins the last point to the first (with an arc in arc mode).
 */
class PlineCmd(e: Engine) : Command(e) {
    override val name = "PLINE"
    private enum class How { TANGENT, SECOND, ANGLE, RADIUS, DIRECTION, CENTER }
    private enum class Sub { NONE, SECOND_PT, ANGLE_VAL, RADIUS_VAL, DIR_VAL, CENTER_PT, END }
    private val pts = ArrayList<PointD>()
    private val bulges = ArrayList<Double>()          // bulge of the segment ENDING at pts[i + 1]; size = pts.size - 1
    private var arcMode = false
    private var how = How.TANGENT
    private var sub = Sub.NONE
    private var second: PointD? = null
    private var angleDeg = 0.0
    private var radius = 0.0
    private var dirRad = 0.0
    private var center: PointD? = null
    init { refresh() }

    override val base: PointD? get() = pts.lastOrNull()
    override val wantsPoint: Boolean get() = sub != Sub.ANGLE_VAL && sub != Sub.RADIUS_VAL
    override val chips: List<String> get() = when {
        sub != Sub.NONE && sub != Sub.END -> listOf("Undo")
        pts.isEmpty() -> emptyList()
        arcMode -> listOf("Angle", "Center", "Direction", "Line", "Radius", "Second") + (if (pts.size >= 3) listOf("Close") else emptyList()) + listOf("Undo")
        else -> listOf("Arc") + (if (pts.size >= 3) listOf("Close") else emptyList()) + listOf("Undo")
    }

    private fun refresh() {
        prompt = when {
            pts.isEmpty() -> "PLINE  Specify start point:"
            sub == Sub.SECOND_PT -> "PLINE  Specify the second point of the arc:"
            sub == Sub.ANGLE_VAL -> "PLINE  Specify the included angle (+ counter-clockwise, - clockwise):"
            sub == Sub.RADIUS_VAL -> "PLINE  Specify the radius of the arc:"
            sub == Sub.DIR_VAL -> "PLINE  Specify the tangent direction at the start of the arc (tap a point or type an angle):"
            sub == Sub.CENTER_PT -> "PLINE  Specify the center point of the arc:"
            sub == Sub.END && arcMode -> "PLINE  Specify the end point of the arc:"
            arcMode -> "PLINE  Specify arc end point (tangent to the previous segment) or [Angle/CEnter/CLose/Direction/Line/Radius/Second/Undo]:"
            else -> "PLINE  Specify next point or [Arc/Undo/Close], Enter to finish:"
        }
    }

    private val layer: String get() = e.doc.current

    /** Direction the polyline leaves its last vertex: the tangent for the next arc. 0 (east) when there is no segment yet. */
    private fun tangent(): Double =
        if (pts.size >= 2) polyEndDirection(PolyS(pts.toList(), false, layer, bulges = bulges.toList() + 0.0)) ?: 0.0 else 0.0

    /** The bulge of an arc from [from] to [to] by the chosen method, or an error text. */
    private fun arcTo(from: PointD, to: PointD): Pair<Double?, String?> {
        fun fromArc(r: ArcResult2): Pair<Double?, String?> { val a = r.arc ?: return null to r.error; return bulgeOfArc(a, from) to null }
        return when (how) {
            How.TANGENT -> fromArc(ArcBuild.startEndDirection(from, to, Math.toDegrees(tangent()), layer))
            How.SECOND -> { val b = bulgeThrough(from, second ?: return null to "no second point", to); if (abs(b) < 1e-12) null to "The three points are collinear - no arc passes through them." else b to null }
            How.ANGLE -> { val r = ArcBuild.startEndAngle(from, to, angleDeg, layer); if (r.arc == null) null to r.error else sweepToBulge(Math.toRadians(angleDeg)) to null }
            How.RADIUS -> fromArc(ArcBuild.startEndRadius(from, to, radius, layer))
            How.DIRECTION -> fromArc(ArcBuild.startEndDirection(from, to, Math.toDegrees(dirRad), layer))
            How.CENTER -> fromArc(ArcBuild.startCenterEnd(from, center ?: return null to "no center", to, layer))
        }
    }

    private fun resetArcOption() { how = How.TANGENT; sub = Sub.NONE; second = null; center = null }

    override fun point(p: PointD) {
        if (pts.isEmpty()) { pts += p; refresh(); return }
        when (sub) {
            Sub.SECOND_PT -> { if (p.dist(pts.last()) < 1e-9) return; second = p; how = How.SECOND; sub = Sub.END; refresh(); return }
            Sub.DIR_VAL -> { if (p.dist(pts.last()) < 1e-9) { e.msg("PLINE: tap a point away from the last point."); return }; dirRad = angleAt(pts.last(), p); how = How.DIRECTION; sub = Sub.END; refresh(); return }
            Sub.CENTER_PT -> { if (p.dist(pts.last()) < 1e-9) { e.msg("PLINE: the center cannot be the last point."); return }; center = p; how = How.CENTER; sub = Sub.END; refresh(); return }
            Sub.ANGLE_VAL, Sub.RADIUS_VAL -> return
            else -> {}
        }
        val from = pts.last()
        if (from.dist(p) < 1e-9) return
        if (!arcMode) { pts += p; bulges += 0.0; refresh(); return }
        val (b, err) = arcTo(from, p)
        if (b == null) { e.msg("PLINE: ${err ?: "cannot build that arc"}"); return }
        pts += p; bulges += b
        resetArcOption(); refresh()
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (u == "U" || u == "UNDO") {
            if (sub != Sub.NONE) { resetArcOption(); refresh(); return true }
            if (pts.isNotEmpty()) { pts.removeAt(pts.size - 1); if (bulges.isNotEmpty()) bulges.removeAt(bulges.size - 1) }
            refresh(); return true
        }
        // values for the sub-stages
        when (sub) {
            Sub.ANGLE_VAL -> { val a = e.units.parseAngle(t) ?: return false; angleDeg = a; how = How.ANGLE; sub = Sub.END; refresh(); return true }
            Sub.RADIUS_VAL -> {
                val r = e.units.parseLength(t) ?: return false
                if (abs(r) < 1e-9) { e.msg("PLINE: the radius cannot be zero."); return true }
                radius = r; how = How.RADIUS; sub = Sub.END; refresh(); return true
            }
            Sub.DIR_VAL -> { val a = e.units.parseAngle(t); if (a != null) { dirRad = Math.toRadians(a); how = How.DIRECTION; sub = Sub.END; refresh(); return true } }
            else -> {}
        }
        if (pts.isEmpty()) return false
        if (!arcMode) {
            when (u) {
                "A", "ARC" -> { arcMode = true; refresh(); return true }
                "C", "CLOSE", "CL" -> { if (pts.size >= 3) { commit(true, 0.0); e.finish() } else e.msg("PLINE: at least 3 points are needed to close."); return true }
            }
            return false
        }
        when (u) {
            "L", "LINE" -> { arcMode = false; resetArcOption(); refresh(); return true }
            "A", "ANGLE" -> { sub = Sub.ANGLE_VAL; refresh(); return true }
            "R", "RADIUS" -> { sub = Sub.RADIUS_VAL; refresh(); return true }
            "D", "DIRECTION" -> { sub = Sub.DIR_VAL; refresh(); return true }
            "S", "SECOND" -> { sub = Sub.SECOND_PT; refresh(); return true }
            "CE", "CENTER" -> { sub = Sub.CENTER_PT; refresh(); return true }
            "CL", "CLOSE" -> {
                if (pts.size < 3) { e.msg("PLINE: at least 3 points are needed to close."); return true }
                how = How.TANGENT
                val (b, err) = arcTo(pts.last(), pts.first())
                if (b == null) { e.msg("PLINE: cannot close with an arc - ${err ?: "the closing segment would be straight"}. Use Line, then Close."); return true }
                commit(true, b); e.finish(); return true
            }
            "C" -> { e.msg("PLINE: C is ambiguous - type CE for Center or CL for Close."); return true }
        }
        return false
    }

    private fun commit(close: Boolean, closeBulge: Double) {
        if (pts.size < 2) return
        val full = bulges.toList() + (if (close) closeBulge else 0.0)
        e.addNew(listOf(PolyS(pts.toList(), close, layer, bulges = normBulges(pts.size, close, full))))
    }

    override fun enter() { if (sub != Sub.NONE) { resetArcOption(); refresh(); return }; commit(false, 0.0); e.finish() }
    override fun cancel() { commit(false, 0.0) }

    override fun ghosts(cur: PointD): List<Shape> {
        if (pts.isEmpty()) return emptyList()
        val last = pts.last()
        var nb = 0.0
        var all = pts + cur
        if (arcMode && wantsPoint && (sub == Sub.NONE || sub == Sub.END) && last.dist(cur) > 1e-9) {
            val (b, _) = arcTo(last, cur)
            nb = b ?: 0.0
        }
        if (last.dist(cur) < 1e-9) all = pts.toList()
        if (all.size < 2) return emptyList()
        return listOf(PolyS(all, false, layer, bulges = normBulges(all.size, false, bulges.toList() + (if (all.size > pts.size) nb else 0.0) + 0.0)))
    }
}

class RectCmd(e: Engine) : Command(e) {
    override val name = "RECTANGLE"
    private var p1: PointD? = null
    init { prompt = "RECTANG  Specify first corner point:" }
    override val base: PointD? get() = p1
    override fun point(p: PointD) {
        val a = p1
        if (a == null) { p1 = p; prompt = "RECTANG  Specify other corner (or type width,height):" }
        else {
            if (abs(p.x - a.x) > 1e-9 && abs(p.y - a.y) > 1e-9) e.addNew(listOf(rectPoly(a, p, e.doc.current)))
            e.finish()
        }
    }
    override fun ghosts(cur: PointD): List<Shape> = p1?.let { listOf(rectPoly(it, cur, e.doc.current)) } ?: emptyList()
    override val dynNames: List<String> get() = if (p1 != null) listOf("Width", "Height") else emptyList()
    override fun dynMeasure(cur: PointD): List<Double> {
        val a = p1 ?: return emptyList()
        return listOf(abs(cur.x - a.x), abs(cur.y - a.y))
    }
    override fun dynApply(vals: List<Double?>, cur: PointD): PointD? {
        val a = p1 ?: return null
        val w = vals.getOrNull(0)
        val h = vals.getOrNull(1)
        if (w == null && h == null) return null
        val sx = if (cur.x >= a.x) 1.0 else -1.0
        val sy = if (cur.y >= a.y) 1.0 else -1.0
        return PointD(a.x + sx * (w ?: abs(cur.x - a.x)), a.y + sy * (h ?: abs(cur.y - a.y)))
    }
    override fun dyn(cur: PointD): List<String> {
        val a = p1 ?: return super.dyn(cur)
        return listOf("Width ${fmt(abs(cur.x - a.x))}", "Height ${fmt(abs(cur.y - a.y))}")
    }
}

class CircleCmd(e: Engine) : Command(e) {
    override val name = "CIRCLE"
    private var c: PointD? = null
    private var diam = false
    init { prompt = "CIRCLE  Specify center point:" }
    override val base: PointD? get() = c
    override val chips: List<String> get() = if (c != null) listOf(if (diam) "Radius" else "Diameter") else emptyList()
    override val dynNames: List<String> get() = emptyList()

    private fun done(r: Double) {
        val cc = c ?: return
        if (r > 1e-9) e.addNew(listOf(CircleS(cc, r, e.doc.current)))
        e.finish()
    }
    override fun point(p: PointD) {
        val cc = c
        if (cc == null) { c = p; prompt = "CIRCLE  Specify radius (or type a number) or [Diameter]:" }
        else done(if (diam) cc.dist(p) / 2 else cc.dist(p))
    }
    override fun text(t: String): Boolean {
        if (c == null) return false
        when (t.uppercase()) {
            "D", "DIAMETER" -> { diam = true; prompt = "CIRCLE  Specify diameter:"; return true }
            "R", "RADIUS" -> { diam = false; prompt = "CIRCLE  Specify radius:"; return true }
        }
        val v = e.units.parseLength(t) ?: return false
        if (v <= 0) return false
        done(if (diam) v / 2 else v)
        return true
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val cc = c ?: return emptyList()
        val r = if (diam) cc.dist(cur) / 2 else cc.dist(cur)
        return if (r > 1e-9) listOf(CircleS(cc, r, e.doc.current)) else emptyList()
    }
    override fun dyn(cur: PointD): List<String> {
        val cc = c ?: return super.dyn(cur)
        return listOf(if (diam) "Diameter ${fmt(cc.dist(cur))}" else "Radius ${fmt(cc.dist(cur))}")
    }
}

/**
 * ARC with AutoCAD's construction methods (prompt flow as in AutoCAD):
 *  Start -> second point -> end (3 points) | Start -> Center -> End / Angle / chord Length |
 *  Start -> End -> Angle / Direction / Radius / Center | Center -> Start -> End / Angle / chord Length.
 */
class ArcCmd(e: Engine) : Command(e) {
    override val name = "ARC"
    private enum class Stage { START, SECOND, THIRD, CENTER, CEND, ENDPT, ECEN, ANGLE, LENGTH, DIRECTION, RADIUS, CF_CENTER, CF_START }
    private var stage = Stage.START
    private var s: PointD? = null
    private var c: PointD? = null
    private var en: PointD? = null      // "end"
    private var second: PointD? = null
    init { refresh() }

    override val wantsPoint: Boolean get() = stage != Stage.ANGLE && stage != Stage.LENGTH && stage != Stage.RADIUS
    override val dynNames: List<String> get() = emptyList()
    override val base: PointD? get() = when (stage) {
        Stage.SECOND, Stage.CENTER, Stage.ENDPT, Stage.DIRECTION -> s
        Stage.THIRD -> second
        Stage.CEND -> c
        Stage.ECEN -> en
        Stage.CF_START -> c
        else -> null
    }
    override val chips: List<String> get() = when (stage) {
        Stage.START -> listOf("Center")
        Stage.SECOND -> listOf("Center", "End")
        Stage.CEND -> listOf("Angle", "Length")
        Stage.ECEN -> listOf("Angle", "Direction", "Radius")
        else -> emptyList()
    }

    private fun refresh() {
        prompt = when (stage) {
            Stage.START -> "ARC  Specify start point or [Center]:"
            Stage.SECOND -> "ARC  Specify second point of arc or [Center/End]:"
            Stage.THIRD -> "ARC  Specify end point:"
            Stage.CENTER, Stage.CF_CENTER -> "ARC  Specify center point:"
            Stage.CF_START -> "ARC  Specify start point:"
            Stage.CEND -> "ARC  Specify end point or [Angle/chord Length]:"
            Stage.ENDPT -> "ARC  Specify end point of arc:"
            Stage.ECEN -> "ARC  Specify center point or [Angle/Direction/Radius]:"
            Stage.ANGLE -> "ARC  Specify included angle (+ counter-clockwise, - clockwise):"
            Stage.LENGTH -> "ARC  Specify chord length (negative = major arc):"
            Stage.DIRECTION -> "ARC  Specify tangent direction at the start point (type an angle or tap a point):"
            Stage.RADIUS -> "ARC  Specify radius (negative = major arc):"
        }
    }

    private val layer: String get() = e.doc.current

    private fun done(r: ArcResult2): Boolean {
        val arc = r.arc
        if (arc == null) { e.msg("ARC: ${r.error}"); return false }
        e.addNew(listOf(arc))
        e.finish()
        return true
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        when (stage) {
            Stage.START -> if (u == "C" || u == "CENTER") { stage = Stage.CF_CENTER; refresh(); return true }
            Stage.SECOND -> when (u) {
                "C", "CENTER" -> { stage = Stage.CENTER; refresh(); return true }
                "E", "END" -> { stage = Stage.ENDPT; refresh(); return true }
            }
            Stage.CEND -> when (u) {
                "A", "ANGLE" -> { stage = Stage.ANGLE; refresh(); return true }
                "L", "LENGTH", "CHORD" -> { stage = Stage.LENGTH; refresh(); return true }
            }
            Stage.ECEN -> when (u) {
                "A", "ANGLE" -> { stage = Stage.ANGLE; refresh(); return true }
                "D", "DIRECTION" -> { stage = Stage.DIRECTION; refresh(); return true }
                "R", "RADIUS" -> { stage = Stage.RADIUS; refresh(); return true }
            }
            Stage.ANGLE -> {
                val a = e.units.parseAngle(t) ?: return false
                val cc = c; val ss = s; val ee = en
                if (cc != null && ss != null) done(ArcBuild.startCenterAngle(ss, cc, a, layer))
                else if (ss != null && ee != null) done(ArcBuild.startEndAngle(ss, ee, a, layer))
                return true
            }
            Stage.LENGTH -> {
                val l = e.units.parseLength(t) ?: return false
                val cc = c; val ss = s
                if (cc != null && ss != null) done(ArcBuild.startCenterLength(ss, cc, l, layer))
                return true
            }
            Stage.RADIUS -> {
                val r = e.units.parseLength(t) ?: return false
                val ss = s; val ee = en
                if (ss != null && ee != null) done(ArcBuild.startEndRadius(ss, ee, r, layer))
                return true
            }
            Stage.DIRECTION -> {
                val a = e.units.parseAngle(t) ?: return false
                val ss = s; val ee = en
                if (ss != null && ee != null) done(ArcBuild.startEndDirection(ss, ee, a, layer))
                return true
            }
            else -> {}
        }
        return false
    }

    override fun point(p: PointD) {
        when (stage) {
            Stage.START -> { s = p; stage = Stage.SECOND; refresh() }
            Stage.SECOND -> { second = p; stage = Stage.THIRD; refresh() }
            Stage.THIRD -> { val a = s; val b = second; if (a != null && b != null) done(ArcBuild.threePoint(a, b, p, layer)) }
            Stage.CENTER -> { c = p; stage = Stage.CEND; refresh() }
            Stage.CF_CENTER -> { c = p; stage = Stage.CF_START; refresh() }
            Stage.CF_START -> { s = p; stage = Stage.CEND; refresh() }
            Stage.CEND -> { val a = s; val cc = c; if (a != null && cc != null) done(ArcBuild.startCenterEnd(a, cc, p, layer)) }
            Stage.ENDPT -> { en = p; stage = Stage.ECEN; refresh() }
            Stage.ECEN -> { val a = s; val ee = en; if (a != null && ee != null) done(ArcBuild.startCenterEnd(a, p, ee, layer)) }
            Stage.DIRECTION -> {
                val a = s; val ee = en
                if (a != null && ee != null) {
                    if (p.dist(a) < 1e-9) { e.msg("ARC: tap a point away from the start point."); return }
                    done(ArcBuild.startEndDirection(a, ee, Math.toDegrees(angleAt(a, p)), layer))
                }
            }
            else -> {}
        }
    }

    /** Live preview of the arc the next tapped point would create (a plain line until the arc is defined). */
    override fun ghosts(cur: PointD): List<Shape> {
        val a = s
        fun arcOr(r: ArcResult2?, from: PointD?): List<Shape> =
            r?.arc?.let { listOf(it) } ?: (from?.let { listOf(LineS(it, cur, layer)) } ?: emptyList())
        return when (stage) {
            Stage.SECOND -> if (a != null) listOf(LineS(a, cur, layer)) else emptyList()
            Stage.THIRD -> { val b = second; if (a != null && b != null) arcOr(ArcBuild.threePoint(a, b, cur, layer), a) else emptyList() }
            Stage.CEND -> { val cc = c; if (a != null && cc != null) arcOr(ArcBuild.startCenterEnd(a, cc, cur, layer), cc) else emptyList() }
            Stage.CF_START -> c?.let { listOf(LineS(it, cur, layer)) } ?: emptyList()
            Stage.CENTER -> if (a != null) listOf(LineS(a, cur, layer)) else emptyList()
            Stage.ENDPT -> if (a != null) listOf(LineS(a, cur, layer)) else emptyList()
            Stage.ECEN -> { val ee = en; if (a != null && ee != null) arcOr(ArcBuild.startCenterEnd(a, cur, ee, layer), ee) else emptyList() }
            Stage.DIRECTION -> { val ee = en; if (a != null && ee != null && cur.dist(a) > 1e-9) arcOr(ArcBuild.startEndDirection(a, ee, Math.toDegrees(angleAt(a, cur)), layer), null) else emptyList() }
            else -> emptyList()
        }
    }
}

class DimCmd(e: Engine, private val aligned: Boolean) : Command(e) {
    override val name = if (aligned) "DIMALIGNED" else "DIMLINEAR"
    private val pts = ArrayList<PointD>()
    private var forced: DimKind? = null
    init { prompt = "$name  Specify first extension line origin:" }
    override val base: PointD? get() = pts.lastOrNull()
    override val chips: List<String>
        get() = if (pts.size == 2 && !aligned) listOf("Horizontal", "Vertical") else emptyList()
    override val dynNames: List<String> get() = if (pts.size == 2) emptyList() else super.dynNames

    private fun make(loc: PointD): DimS {
        val k = if (aligned) DimKind.ALIGNED else (forced ?: autoKind(pts[0], pts[1], loc))
        return DimS(pts[0], pts[1], loc, k, null, e.doc.current)
    }

    override fun point(p: PointD) {
        when (pts.size) {
            0 -> { pts += p; prompt = "$name  Specify second extension line origin:" }
            1 -> {
                if (p.dist(pts[0]) < 1e-9) return
                pts += p
                prompt = "$name  Specify dimension line location (drag, then click) " +
                    if (aligned) ":" else "or [Horizontal/Vertical]:"
            }
            else -> { e.addNew(listOf(make(p))); e.finish() }
        }
    }

    override fun text(t: String): Boolean {
        if (pts.size != 2 || aligned) return false
        when (t.uppercase()) {
            "H", "HORIZONTAL" -> { forced = DimKind.HORIZONTAL; return true }
            "V", "VERTICAL" -> { forced = DimKind.VERTICAL; return true }
        }
        return false
    }

    override fun ghosts(cur: PointD): List<Shape> = when (pts.size) {
        1 -> listOf(LineS(pts[0], cur, e.doc.current))
        2 -> listOf(make(cur))
        else -> emptyList()
    }

    override fun dyn(cur: PointD): List<String> {
        if (pts.size == 2) return listOf("Dimension ${fmt(dimGeom(make(cur)).value)}")
        return super.dyn(cur)
    }
}

// ------------------------------------------------------------------ MODIFY

class EraseCmd(e: Engine) : SelCommand(e) {
    override val name = "ERASE"
    override fun afterSelect() { e.eraseSelected(); e.finish() }
}

class MoveCmd(e: Engine) : SelCommand(e) {
    override val name = "MOVE"
    private var bp: PointD? = null
    override val base: PointD? get() = bp
    override fun afterSelect() { prompt = "MOVE  Specify base point:" }
    override fun point(p: PointD) {
        val b = bp
        if (b == null) { bp = p; prompt = "MOVE  Specify second point:" }
        else { e.transformSelected(Xform.translate(p.x - b.x, p.y - b.y), false); e.finish() }
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val b = bp ?: return emptyList()
        val t = Xform.translate(cur.x - b.x, cur.y - b.y)
        return e.selectedShapes().map { it.xf(t) }
    }
}

class CopyCmd(e: Engine) : SelCommand(e) {
    override val name = "COPY"
    private var bp: PointD? = null
    override val base: PointD? get() = bp
    override fun afterSelect() { prompt = "COPY  Specify base point:" }
    override fun point(p: PointD) {
        val b = bp
        if (b == null) { bp = p; prompt = "COPY  Specify second point (repeat), Enter to finish:" }
        else e.transformSelected(Xform.translate(p.x - b.x, p.y - b.y), true)
    }
    override fun enterAfter() { e.finish() }
    override fun ghosts(cur: PointD): List<Shape> {
        val b = bp ?: return emptyList()
        val t = Xform.translate(cur.x - b.x, cur.y - b.y)
        return e.selectedShapes().map { it.xf(t) }
    }
}

class RotateCmd(e: Engine) : SelCommand(e) {
    override val name = "ROTATE"
    private var bp: PointD? = null
    private var copy = false
    override val base: PointD? get() = bp
    override val chips: List<String> get() = if (bp != null) listOf(if (copy) "Move" else "Copy") else emptyList()
    override val dynNames: List<String> get() = emptyList()

    override fun afterSelect() { prompt = "ROTATE  Specify base point:" }
    private fun apply(ang: Double) {
        val b = bp ?: return
        e.transformSelected(Xform.rotate(b, ang), copy)
        e.finish()
    }
    override fun point(p: PointD) {
        val b = bp
        if (b == null) { bp = p; prompt = "ROTATE  Specify rotation angle (point or degrees) or [Copy]:" }
        else apply(atan2(p.y - b.y, p.x - b.x))
    }
    override fun text(t: String): Boolean {
        if (bp == null) return false
        if (t.equals("C", true) || t.equals("COPY", true) || t.equals("MOVE", true)) { copy = !copy; return true }
        val v = e.units.parseAngle(t) ?: return false
        apply(Math.toRadians(v))
        return true
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val b = bp ?: return emptyList()
        val t = Xform.rotate(b, atan2(cur.y - b.y, cur.x - b.x))
        return e.selectedShapes().map { it.xf(t) }
    }
    override fun dyn(cur: PointD): List<String> {
        val b = bp ?: return super.dyn(cur)
        return listOf("Angle ${fmtAng(angDeg(b, cur))}")
    }
}

class ScaleCmd(e: Engine) : SelCommand(e) {
    override val name = "SCALE"
    private var bp: PointD? = null
    private var ref: Double? = null
    override val base: PointD? get() = bp
    override val dynNames: List<String> get() = emptyList()
    override fun afterSelect() { prompt = "SCALE  Specify base point:" }
    private fun apply(k: Double) {
        val b = bp ?: return
        if (k <= 1e-9) { e.msg("Scale factor must be positive."); return }
        e.transformSelected(Xform.scale(b, k), false)
        e.finish()
    }
    override fun point(p: PointD) {
        val b = bp
        val r = ref
        when {
            b == null -> { bp = p; prompt = "SCALE  Type a scale factor, or pick a reference length:" }
            r == null -> {
                val l = b.dist(p)
                if (l > 1e-9) { ref = l; prompt = "SCALE  Specify new length (pick a point or type a value):" }
            }
            else -> apply(b.dist(p) / r)
        }
    }
    override fun text(t: String): Boolean {
        if (bp == null) return false
        val v = numOrNull(t) ?: return false
        val r = ref
        apply(if (r == null) v else v / r)
        return true
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val b = bp ?: return emptyList()
        val r = ref ?: return emptyList()
        val k = b.dist(cur) / r
        if (k <= 1e-9) return emptyList()
        val t = Xform.scale(b, k)
        return e.selectedShapes().map { it.xf(t) }
    }
    override fun dyn(cur: PointD): List<String> {
        val b = bp ?: return super.dyn(cur)
        val r = ref ?: return listOf("Length ${fmt(b.dist(cur))}")
        return listOf("Scale ${fmtNum(b.dist(cur) / r)}")
    }
}

class MirrorCmd(e: Engine) : SelCommand(e) {
    override val name = "MIRROR"
    private var p1: PointD? = null
    private var p2: PointD? = null
    override val base: PointD? get() = p1
    override val chips: List<String> get() = if (p2 != null) listOf("Yes", "No") else emptyList()
    override fun afterSelect() { prompt = "MIRROR  Specify first point of mirror line:" }
    override fun point(p: PointD) {
        val a = p1
        when {
            a == null -> { p1 = p; prompt = "MIRROR  Specify second point of mirror line:" }
            p2 == null -> {
                if (p.dist(a) < 1e-9) return
                p2 = p; prompt = "MIRROR  Erase source objects? [Yes/No] <No>:"
            }
        }
    }
    private fun apply(erase: Boolean) {
        val a = p1 ?: return
        val b = p2 ?: return
        e.transformSelected(Xform.mirror(a, b), !erase)
        e.finish()
    }
    override fun text(t: String): Boolean {
        if (p2 == null) return false
        when (t.uppercase()) {
            "Y", "YES" -> { apply(true); return true }
            "N", "NO" -> { apply(false); return true }
        }
        return false
    }
    override fun enterAfter() { if (p2 != null) apply(false) else e.finish() }
    override fun ghosts(cur: PointD): List<Shape> {
        val a = p1 ?: return emptyList()
        val b = p2 ?: cur
        if (a.dist(b) < 1e-9) return emptyList()
        val t = Xform.mirror(a, b)
        return e.selectedShapes().map { it.xf(t) } + LineS(a, b, e.doc.current)
    }
}

class OffsetCmd(e: Engine) : Command(e) {
    override val name = "OFFSET"
    private var phase = 0
    private var first: PointD? = null
    private var obj: Shape? = null
    init { prompt = "OFFSET  Specify offset distance <${fmt(e.offDist)}> (type, or pick 2 points):" }
    override val base: PointD? get() = if (phase == 0) first else null
    override val dynNames: List<String> get() = emptyList()

    private fun toPhase1() { phase = 1; obj = null; prompt = "OFFSET  Select object to offset (Enter to exit) [distance ${fmt(e.offDist)}]:" }
    override fun enter() { if (phase == 0) toPhase1() else e.finish() }
    override fun text(t: String): Boolean {
        if (phase != 0) return false
        val v = e.units.parseLength(t) ?: return false
        if (v <= 0) return false
        e.offDist = v; toPhase1(); return true
    }
    override fun point(p: PointD) {
        when (phase) {
            0 -> {
                val f = first
                if (f == null) { first = p; prompt = "OFFSET  Specify second point:" }
                else if (f.dist(p) > 1e-9) { e.offDist = f.dist(p); toPhase1() }
            }
            1 -> {
                val s = e.pickShape(e.raw)
                if (s is HatchS) { e.msg("OFFSET: hatches cannot be offset - offset the boundary and hatch again."); return }
                if (s is EllipseS) { e.msg("OFFSET: the offset of an ellipse is not an ellipse, so ellipses cannot be offset."); return }
                if (s == null || s is DimS || s is TextS || s is PointS) { e.msg("Select a line, arc, circle, polyline, ray or construction line."); return }
                obj = s; phase = 2; prompt = "OFFSET  Specify point on side to offset:"
            }
            else -> {
                val o = obj
                if (o != null) {
                    val n = offsetShape(o, e.offDist, e.raw)
                    if (n == null) e.msg("Cannot offset by that distance (the result would collapse, self-intersect or have no size).") else e.add(listOf(n))
                }
                toPhase1()
            }
        }
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val o = obj ?: return emptyList()
        if (phase != 2) return emptyList()
        return listOfNotNull(offsetShape(o, e.offDist, cur))
    }
    override fun dyn(cur: PointD): List<String> =
        if (phase == 0) super.dyn(cur) else listOf("Offset ${fmt(e.offDist)}")
}

class TrimCmd(e: Engine, private var ext: Boolean) : Command(e) {
    override val name = if (ext) "EXTEND" else "TRIM"
    override val chips: List<String> get() = listOf(if (ext) "Trim" else "Extend")
    init { setPrompt() }
    private fun setPrompt() {
        prompt = if (ext) "EXTEND  Click near the end of an object to extend it (Enter to exit):"
        else "TRIM  Click the part of an object to trim (Enter to exit):"
    }
    override fun text(t: String): Boolean {
        if (t.uppercase().startsWith("E") || t.uppercase().startsWith("T")) { ext = !ext; setPrompt(); return true }
        return false
    }
    override fun point(p: PointD) {
        val hit = e.pickShape(e.raw)
        if (hit == null) { e.msg("Nothing there."); return }
        if (hit is PointS || hit is RayS || hit is XLineS) {
            e.msg("${name}: points, rays and construction lines cannot be ${if (ext) "extended" else "trimmed"} (rays and construction lines work as ${if (ext) "boundaries" else "cutting edges"}).")
            return
        }
        if (hit is SplineS && ext) { e.msg("EXTEND: splines cannot be extended yet (they can be trimmed, and used as boundaries)."); return }
        if (hit is SplineS && splineClosed(hit.sp)) { e.msg("${name}: closed splines cannot be trimmed yet."); return }
        if (hit is HatchS) { e.msg("${name}: hatches cannot be ${if (ext) "extended" else "trimmed"}."); return }
        if (ext && hit is EllipseS) { e.msg("EXTEND: ellipses cannot be extended yet (they can be trimmed, and used as boundaries)."); return }
        val t = e.resolveTarget(hit, e.raw)
        if (t == null) { e.msg("Cannot ${if (ext) "extend" else "trim"} that object."); return }
        // other segments of the same polyline act as boundaries too
        val others = e.visibleShapes().filter { it.id != t.sourceId } + t.siblings
        if (ext) {
            val r = extendShape(t.work, e.raw, others)
            if (r == null) e.msg("No boundary to extend to.") else e.commitEdit(t, listOf(r))
        } else {
            val r = trimShape(t.work, e.raw, others)
            if (r == null) e.msg("No cutting edge crosses that object.") else e.commitEdit(t, r)
        }
    }
    override fun dyn(cur: PointD): List<String> = emptyList()
}

class FilletCmd(e: Engine, private val chamfer: Boolean) : Command(e) {
    override val name = if (chamfer) "CHAMFER" else "FILLET"

    /** A picked object. Polyline picks are resolved to ONE segment without touching the document; [lines] are all its segments. */
    private class Pick(val work: Shape, val src: PolyS?, val lines: List<Shape>, val seg: Int, val at: PointD)
    private class Outcome(val a: Shape?, val b: Shape?, val extra: Shape?, val err: String?)

    private var first: Pick? = null
    private var mode = 0   // 0 select, 1 radius / dist1, 2 dist2
    init { refresh() }
    override val wantsPoint: Boolean get() = mode == 0
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = when {
        mode != 0 -> emptyList()
        chamfer -> listOf("Distance", "Angle", "Trim", "d=2", "d=5", "d=10")
        else -> listOf("Radius", "Trim", "r=0", "r=2", "r=5", "r=10", "r=20")
    }
    private fun refresh() {
        val what = if (chamfer) "line" else "object"
        prompt = when {
            mode == 1 -> if (chamfer) "CHAMFER  First distance <${fmt(e.chamD1)}>:" else "FILLET  Radius <${fmt(e.filletR)}>:"
            mode == 2 -> "CHAMFER  Second distance <${fmt(e.chamD2)}>:"
            mode == 3 -> "CHAMFER  Chamfer length on the first line <${fmt(e.chamD1)}>:"
            mode == 4 -> "CHAMFER  Chamfer angle from the first line <${fmtAng(e.chamAngle)}>:"
            first == null -> if (chamfer) "CHAMFER  Select first line or [Distance/Angle/Trim] (${if (e.chamByAngle) "length=${fmt(e.chamD1)}, angle=${fmtAng(e.chamAngle)}" else "d1=${fmt(e.chamD1)}, d2=${fmt(e.chamD2)}"}, ${if (e.filletTrim) "Trim" else "No trim"}):"
                             else "FILLET  Select first object or [Radius/Trim] (r=${fmt(e.filletR)}, ${if (e.filletTrim) "Trim" else "No trim"}):"
            else -> "$name  Select second $what:"
        }
    }
    /** Sets the radius / distances; returns false if [v] is not usable. */
    private fun setValue(v1: Double, v2: Double? = null): Boolean {
        if (v1 < 0 || (v2 != null && v2 < 0)) return false
        if (!chamfer) e.filletR = v1
        else { e.chamD1 = v1; e.chamD2 = v2 ?: v1 }
        e.msg(if (!chamfer) "Fillet radius = ${fmt(e.filletR)}" else "Chamfer distances = ${fmt(e.chamD1)}, ${fmt(e.chamD2)}")
        return true
    }

    /** Accepts "10", "R", "R10", "R=10", "R 10", "radius 10", "T"/"TRIM", chamfer "5", "5,8", "D 5 8". */
    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        // waiting for a value after the Radius / Distance option
        if (mode >= 1) {
            val nums = u.removePrefix("R").removePrefix("D").removePrefix("=").trim().split(',', ' ').filter { it.isNotEmpty() }.map { if (mode == 4) e.units.parseAngle(it) else e.units.parseLength(it) }
            if (nums.isEmpty() || nums.any { it == null }) return false
            if (!chamfer) { if (!setValue(nums[0]!!)) return false; mode = 0 }
            else if (mode == 3) {
                if (nums[0]!! < 0) { e.msg("CHAMFER: length cannot be negative."); return true }
                e.chamD1 = nums[0]!!; mode = 4
            } else if (mode == 4) {
                val a = nums[0]!!
                if (!(a > 0.0 && a < 180.0)) { e.msg("CHAMFER: angle must be between 0 and 180 degrees."); return true }
                e.chamAngle = a; e.chamByAngle = true; mode = 0
                e.msg("Chamfer: length ${fmt(e.chamD1)}, angle ${fmtAng(a)}")
            }
            else if (nums.size >= 2) { if (!setValue(nums[0]!!, nums[1]!!)) return false; e.chamByAngle = false; mode = 0 }
            else if (mode == 1) { if (nums[0]!! < 0) { e.msg("CHAMFER: distance cannot be negative."); return true }; e.chamD1 = nums[0]!!; mode = 2 }
            else { if (nums[0]!! < 0) { e.msg("CHAMFER: distance cannot be negative."); return true }; e.chamD2 = nums[0]!!; e.chamByAngle = false; mode = 0 }
            refresh(); return true
        }
        // option words
        if (chamfer && (u == "A" || u == "ANGLE")) { mode = 3; first = null; refresh(); return true }
        if (u == "T" || u == "TRIM") {
            e.filletTrim = !e.filletTrim
            e.msg(if (e.filletTrim) "Trim mode: sources are trimmed/extended to the fillet" else "No-trim mode: sources are left as they are")
            refresh(); return true
        }
        if (u == "R" || u == "RADIUS" || u == "D" || u == "DISTANCE") { mode = 1; first = null; refresh(); return true }
        // value given directly: bare number, or with an R / D prefix ("R10", "R=10", "r 10")
        val body = u.removePrefix("RADIUS").removePrefix("DISTANCE").removePrefix("R").removePrefix("D").removePrefix("=").trim()
        val nums = body.split(',', ' ').filter { it.isNotEmpty() }.map { e.units.parseLength(it) }
        if (nums.isEmpty() || nums.size > 2 || nums.any { it == null }) return false
        if (!chamfer && nums.size != 1) return false
        if (!setValue(nums[0]!!, nums.getOrNull(1))) return false
        refresh(); return true
    }
    override fun enter() {
        if (mode == 1 && chamfer) { mode = 2; refresh() }
        else if (mode == 3) { mode = 4; refresh() }
        else if (mode >= 1) { mode = 0; refresh() }
        else e.finish()
    }

    /** Resolves the object under [at] WITHOUT modifying the drawing (polylines -> nearest segment). */
    private fun peek(at: PointD, prev: Pick?): Pick? {
        val hit = e.pickShape(at) ?: return null
        return when (hit) {
            is LineS -> Pick(hit, null, emptyList(), -1, at)
            is ArcS, is CircleS -> if (chamfer) null else Pick(hit, null, emptyList(), -1, at)
            is PolyS -> {
                val lines = if (prev?.src?.id == hit.id) prev.lines else explodePoly(hit)
                if (lines.isEmpty()) return null
                val idx = lines.indices.minByOrNull { hitDist(lines[it], at) } ?: return null
                Pick(lines[idx], hit, lines, idx, at)
            }
            else -> null
        }
    }
    private fun same(a: Pick, b: Pick) = if (a.src != null && b.src != null) a.src.id == b.src.id && a.seg == b.seg else a.work.id == b.work.id

    private fun compute(f: Pick, g: Pick): Outcome {
        if (!chamfer) {
            val r = filletShapes(f.work, f.at, g.work, g.at, e.filletR, e.filletTrim)
            return Outcome(r.a, r.b, r.arc, r.error)
        }
        val l1 = f.work as? LineS; val l2 = g.work as? LineS
        if (l1 == null || l2 == null) return Outcome(null, null, null, "CHAMFER works on straight lines and straight polyline segments (not arcs).")
        val res = if (e.chamByAngle) chamferAngle(l1, f.at, l2, g.at, e.chamD1, e.chamAngle, e.filletTrim)
                  else chamferShapes(l1, f.at, l2, g.at, e.chamD1, e.chamD2, e.filletTrim)
        return Outcome(res.a, res.b, res.cut, res.error)
    }

    override fun hilite(): List<Shape> = listOfNotNull(first?.let { e.doc.shapeById(it.work.id) ?: it.work })

    /** Live preview of the result while the second object is being aimed at. */
    override fun ghosts(cur: PointD): List<Shape> {
        val f = first ?: return emptyList()
        if (mode != 0) return emptyList()
        val g = peek(e.raw, f) ?: return emptyList()
        if (same(f, g)) return emptyList()
        val o = compute(f, g)
        if (o.err != null) return emptyList()
        return listOfNotNull(o.a, o.b, o.extra)
    }

    override fun point(p: PointD) {
        if (mode != 0) return
        if (e.pickShape(e.raw) == null) { e.msg("Nothing there - tap closer to an object."); return }
        val pk = peek(e.raw, first)
        if (pk == null) {
            e.msg(if (chamfer) "CHAMFER works on lines and polyline segments (not arcs, circles, text or dimensions)."
                  else "FILLET works on lines, arcs, circles and polyline segments (not text or dimensions).")
            return
        }
        val f = first
        if (f == null) { first = pk; refresh(); return }
        if (same(f, pk)) { e.msg("Select a different object."); return }
        val o = compute(f, pk)
        if (o.err != null) { e.msg(o.err); first = null; refresh(); return }
        // single commit: nothing in the document changed before this point, so Esc / failure leave it untouched
        val remove = HashSet<Long>()
        val add = ArrayList<Shape>()
        val chosen = setOf(f.work.id, pk.work.id)
        for (q in listOf(f, pk)) {
            if (q.src != null) { if (remove.add(q.src.id)) add += q.lines.filter { it.id !in chosen } }
            else remove += q.work.id
        }
        o.a?.let { add += it }
        o.b?.let { add += it }
        o.extra?.let { add += it }
        e.replaceShapes(remove, add)
        if (!chamfer && e.filletR <= 1e-12) e.msg("Radius is 0 - objects were joined at the corner. Tap Radius to round it.")
        first = null
        refresh()
    }
    override fun dyn(cur: PointD): List<String> = emptyList()
}

class StretchCmd(e: Engine) : SelCommand(e) {
    override val name = "STRETCH"
    private var rect: Box? = null
    private var bp: PointD? = null
    override val base: PointD? get() = bp
    init { prompt = "STRETCH  Drag a crossing window (right-to-left) over the part to stretch, then Enter:" }
    override fun start() {
        phase = 0
        prompt = "STRETCH  Drag a crossing window (right-to-left) over the part to stretch, then Enter:"
    }
    fun window(r: Box, hits: List<Shape>) {
        rect = r
        e.sel.clear(); hits.forEach { e.sel.add(it.id) }
        prompt = "STRETCH  ${hits.size} object(s) found. Press Enter to continue."
    }
    override fun afterSelect() {
        if (rect == null) { e.msg("Drag a crossing window first."); phase = 0; return }
        prompt = "STRETCH  Specify base point:"
    }
    override fun point(p: PointD) {
        val b = bp
        val r = rect ?: return
        if (b == null) { bp = p; prompt = "STRETCH  Specify second point:" }
        else {
            val d = p - b
            e.mapShapes(e.sel.toSet()) { stretchShape(it, r, d) }
            e.finish()
        }
    }
    override fun ghosts(cur: PointD): List<Shape> {
        val b = bp ?: return emptyList()
        val r = rect ?: return emptyList()
        return e.selectedShapes().map { stretchShape(it, r, cur - b) }
    }
}

class ArrayCmd(e: Engine) : SelCommand(e) {
    override val name = "ARRAY"

    private enum class Mode { CHOOSE, RECT, POLAR }
    private var mode = Mode.CHOOSE
    private var step = 0                 // index into the current mode's steps; == steps.size means "preview / confirm"
    private var editing = false          // re-entering one value from the confirm stage
    private var rows = 3
    private var cols = 3
    private var rowSp = 10.0
    private var colSp = 10.0
    private var count = 6
    private var fill = 360.0
    private var rotate = true
    private var center: PointD? = null

    private val rectSteps = listOf("ROWS", "COLS", "ROWSP", "COLSP")
    private val polarSteps = listOf("CENTER", "ITEMS", "ANGLE", "ROTATE")
    private val steps: List<String> get() = if (mode == Mode.RECT) rectSteps else polarSteps
    private val confirming: Boolean get() = mode != Mode.CHOOSE && step >= steps.size
    private val current: String? get() = steps.getOrNull(step).takeIf { mode != Mode.CHOOSE }

    override val dynNames: List<String> get() = emptyList()
    override val wantsPoint: Boolean get() = phase > 0 && current == "CENTER"
    override val chips: List<String> get() = when {
        phase == 0 -> emptyList()
        mode == Mode.CHOOSE -> listOf("Rectangular", "Polar")
        confirming && mode == Mode.RECT -> listOf("Accept", "Rows", "Columns", "RowSp", "ColSp")
        confirming -> listOf("Accept", "Center", "Items", "Angle", "Rotate")
        current == "ROTATE" -> listOf("Yes", "No")
        else -> emptyList()
    }

    override fun afterSelect() { prompt = "ARRAY  Choose type [Rectangular/Polar]:" }

    private fun ask() {
        prompt = if (confirming) {
            val n = build().items.size
            "ARRAY  Preview: $n copies. Enter = accept, Esc = cancel, or edit a value."
        } else when (current) {
            "ROWS" -> "ARRAY  Number of rows <$rows>:"
            "COLS" -> "ARRAY  Number of columns <$cols>:"
            "ROWSP" -> "ARRAY  Distance between rows <${fmt(rowSp)}> (negative = down):"
            "COLSP" -> "ARRAY  Distance between columns <${fmt(colSp)}> (negative = left):"
            "CENTER" -> "ARRAY  Specify center point of array:"
            "ITEMS" -> "ARRAY  Number of items (including the original) <$count>:"
            "ANGLE" -> "ARRAY  Angle to fill <${fmtAng(fill)}> (+ = counter-clockwise, - = clockwise):"
            else -> "ARRAY  Rotate arrayed items? [Yes/No] <${if (rotate) "Yes" else "No"}>:"
        }
    }

    private fun build(): ArrayResult {
        val sh = e.selectedShapes()
        return when (mode) {
            Mode.RECT -> rectArray(sh, rows, cols, rowSp, colSp)
            Mode.POLAR -> center?.let { polarArray(sh, it, count, fill, rotate) } ?: ArrayResult(emptyList(), "Specify the center point.")
            else -> ArrayResult(emptyList(), "Choose Rectangular or Polar.")
        }
    }

    /** Live preview of the finished array (capped so the canvas stays responsive). */
    override fun ghosts(cur: PointD): List<Shape> {
        if (phase == 0 || mode == Mode.CHOOSE) return emptyList()
        val r = build()
        return if (r.error != null) emptyList() else r.items.take(400)
    }

    private fun advance() {
        if (editing) { editing = false; step = steps.size } else step++
        ask()
    }

    private fun gotoStep(name: String): Boolean {
        val i = steps.indexOf(name)
        if (i < 0) return false
        step = i; editing = true; ask(); return true
    }

    private fun commit() {
        val r = build()
        if (r.error != null) { e.msg("ARRAY: ${r.error}"); return }
        e.add(r.items)
        e.msg("ARRAY: ${r.items.size} copies created")
        e.finish()
    }

    private fun whole(t: String, min: Int): Int? {
        val v = numOrNull(t)
        if (v == null) { e.msg("ARRAY: enter a number."); return null }
        if (v != Math.floor(v) || v < min) { e.msg("ARRAY: enter a whole number of at least $min."); return null }
        if (v > MAX_ARRAY_ITEMS) { e.msg("ARRAY: too many (limit $MAX_ARRAY_ITEMS)."); return null }
        return v.toInt()
    }

    override fun text(t: String): Boolean {
        if (phase == 0) return false
        val u = t.trim().uppercase()
        if (mode == Mode.CHOOSE) {
            if (u == "R" || u == "RECTANGULAR") { mode = Mode.RECT; step = 0; ask(); return true }
            if (u == "P" || u == "POLAR") { mode = Mode.POLAR; step = 0; ask(); return true }
            return false
        }
        if (confirming) {
            if (u == "A" || u == "ACCEPT") { commit(); return true }
            val target = when (u) {
                "ROWS" -> "ROWS"
                "C", "COLS", "COLUMNS" -> if (mode == Mode.RECT) "COLS" else "CENTER"
                "RS", "RSP", "ROWSP", "ROWSPACING" -> "ROWSP"
                "CS", "CSP", "COLSP", "COLUMNSPACING" -> "COLSP"
                "I", "ITEMS" -> "ITEMS"
                "ANGLE", "ANG" -> "ANGLE"
                "CENTER" -> "CENTER"
                "ROTATE" -> "ROTATE"
                else -> return false
            }
            return gotoStep(target)
        }
        when (current) {
            "ROWS" -> whole(t, 1)?.let { rows = it; advance() }
            "COLS" -> whole(t, 1)?.let { cols = it; advance() }
            "ROWSP" -> e.units.parseLength(t)?.let { rowSp = it; advance() } ?: e.msg("ARRAY: enter a number.")
            "COLSP" -> e.units.parseLength(t)?.let { colSp = it; advance() } ?: e.msg("ARRAY: enter a number.")
            "ITEMS" -> whole(t, 2)?.let { count = it; advance() }
            "ANGLE" -> e.units.parseAngle(t)?.let { fill = it; advance() } ?: e.msg("ARRAY: enter a number.")
            "ROTATE" -> when (u) {
                "Y", "YES" -> { rotate = true; advance() }
                "N", "NO" -> { rotate = false; advance() }
                else -> e.msg("ARRAY: answer Yes or No.")
            }
            else -> return false        // CENTER: let the engine read a typed coordinate
        }
        return true
    }

    override fun point(p: PointD) {
        if (current == "CENTER") { center = p; advance() }
    }

    override fun enterAfter() {
        when {
            mode == Mode.CHOOSE -> e.finish()
            confirming -> commit()
            current == "CENTER" -> e.msg("ARRAY: specify the center point first.")
            else -> advance()           // keep the default shown in the prompt
        }
    }
}

class ExplodeCmd(e: Engine) : SelCommand(e) {
    override val name = "EXPLODE"
    override fun afterSelect() {
        val n = e.explodeSelected()
        e.msg(if (n == 0) "EXPLODE: nothing to explode (only polylines can be exploded)." else "EXPLODE: $n polyline(s) exploded")
        e.finish()
    }
}

class JoinCmd(e: Engine) : SelCommand(e) {
    override val name = "JOIN"
    override fun afterSelect() {
        e.msg(if (e.joinSelected()) "JOIN: objects joined" else "JOIN: no touching lines, arcs or open polylines found")
        e.finish()
    }
}

class BreakCmd(e: Engine) : Command(e) {
    override val name = "BREAK"
    private var target: Engine.EditTarget? = null
    private var first: PointD? = null
    init { prompt = "BREAK  Select object (the click is the first break point):" }
    override val base: PointD? get() = first
    override fun point(p: PointD) {
        val t = target
        val f = first
        if (t == null || f == null) {
            val hit = e.pickShape(e.raw)
            if (hit == null) { e.msg("Nothing there."); return }
            val tt = e.resolveTarget(hit, e.raw)
            if (tt == null) { e.msg("Cannot break that object."); return }
            val c = curvesOf(tt.work).firstOrNull() ?: return
            target = tt; first = nearestOn(c, e.raw)
            prompt = "BREAK  Specify second break point:"
        } else {
            val r = breakShape(t.work, f, p)
            if (r == null) e.msg("Cannot break there.") else e.commitEdit(t, r)
            e.finish()
        }
    }
}

class LengthenCmd(e: Engine) : Command(e) {
    override val name = "LENGTHEN"
    private var phase = 0
    init { prompt = "LENGTHEN  Enter delta length <${fmt(e.lenDelta)}> (negative shortens):" }
    override val wantsPoint: Boolean get() = phase == 1
    override fun enter() { if (phase == 0) { phase = 1; prompt = "LENGTHEN  Click near the end to change (delta ${fmt(e.lenDelta)}), Enter to exit:" } else e.finish() }
    override fun text(t: String): Boolean {
        if (phase != 0) return false
        val v = e.units.parseLength(t) ?: return false
        e.lenDelta = v; phase = 1
        prompt = "LENGTHEN  Click near the end to change (delta ${fmt(e.lenDelta)}), Enter to exit:"
        return true
    }
    override fun point(p: PointD) {
        if (phase != 1) return
        val hit = e.pickShape(e.raw)
        if (hit == null) { e.msg("Nothing there."); return }
        val r = lengthenShape(hit, e.raw, e.lenDelta)
        if (r == null) e.msg("Only lines and arcs can be lengthened by that amount.") else e.mapShapes(setOf(hit.id)) { r }
    }
    override fun dyn(cur: PointD): List<String> = emptyList()
}


// ------------------------------------------------------------------ PROPERTIES

/** LTSCALE (global) and CELTSCALE (scale for new objects). Type a positive number, Enter keeps the current value. */
class ScaleSettingCmd(e: Engine, private val entity: Boolean) : Command(e) {
    override val name = if (entity) "CELTSCALE" else "LTSCALE"
    override val wantsPoint: Boolean get() = false
    override val dynNames: List<String> get() = emptyList()
    init {
        val cur = if (entity) e.doc.celtscale else e.doc.ltscale
        prompt = "$name  Enter new ${if (entity) "default object linetype scale" else "linetype scale factor"} <${fmtNum(cur)}>:"
    }
    override fun text(t: String): Boolean {
        val v = numOrNull(t)
        if (v == null) { e.msg("$name: enter a positive number."); return true }
        val err = e.setLtScale(v, entity)
        if (err != null) { e.msg("$name: $err"); return true }
        e.msg("$name = ${fmtNum(v)}")
        e.finish()
        return true
    }
    override fun dyn(cur: PointD): List<String> = emptyList()
}

/** Parses a colour: ACI 1..255, or BYLAYER / BYBLOCK. */
internal fun parseColor(t: String): Int? {
    val u = t.trim().uppercase()
    if (u == "BYLAYER" || u == "BYL") return Props.BYLAYER_COLOR
    if (u == "BYBLOCK" || u == "BYB") return Props.BYBLOCK_COLOR
    val v = u.toIntOrNull() ?: return null
    return if (v in 1..255) v else null
}

/** CHPROP: change Color / LAyer / LType / ltScale / LWeight of the selected objects (one undo step for the whole command). */
class ChPropCmd(e: Engine) : SelCommand(e) {
    override val name = "CHPROP"
    private var opt: String? = null
    override val wantsPoint: Boolean get() = phase == 0
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = if (phase > 0 && opt == null) listOf("Color", "LAyer", "LType", "ltScale", "LWeight") else emptyList()
    override fun afterSelect() { askOption() }
    private fun askOption() { opt = null; prompt = "CHPROP  Property to change [Color/LAyer/LType/ltScale/LWeight], Enter to finish:" }

    override fun text(t: String): Boolean {
        if (phase == 0) return false
        val u = t.trim().uppercase()
        val o = opt
        if (o == null) {
            val which = when (u) {
                "C", "COLOR", "COLOUR" -> "C"
                "LA", "LAYER" -> "LA"
                "LT", "LTYPE", "LINETYPE" -> "LT"
                "S", "LTS", "LTSCALE" -> "S"
                "LW", "LWEIGHT", "LINEWEIGHT" -> "LW"
                else -> return false
            }
            opt = which
            prompt = when (which) {
                "C" -> "CHPROP  New color (1-255, BYLAYER) <BYLAYER>:"
                "LA" -> "CHPROP  New layer name:"
                "LT" -> "CHPROP  New linetype (${Ltype.names.joinToString("/")}/BYLAYER):"
                "S" -> "CHPROP  New linetype scale <1.0>:"
                else -> "CHPROP  New lineweight in mm (e.g. 0.25) or BYLAYER:"
            }
            return true
        }
        val ids = e.editableIds(e.sel.toSet())
        if (ids.isEmpty()) { e.msg("CHPROP: no editable objects (locked or hidden layer)."); askOption(); return true }
        when (o) {
            "C" -> { val c = parseColor(u) ?: return bad("Color must be 1-255, BYLAYER or BYBLOCK."); apply(ids) { it.copy(color = c) } }
            "LT" -> {
                val n = if (u == "BYLAYER" || u == "BYL") Props.BYLAYER else Ltype.canonical(t.trim()) ?: return bad("Unknown linetype \"${t.trim()}\".")
                apply(ids) { it.copy(linetype = n) }
            }
            "S" -> { val v = numOrNull(t)?.takeIf { it > 0 } ?: return bad("Scale must be a positive number."); apply(ids) { it.copy(ltscale = v) } }
            "LW" -> {
                val w = if (u == "BYLAYER" || u == "BYL") Props.BYLAYER_WEIGHT
                        else (numOrNull(t)?.takeIf { it >= 0 } ?: return bad("Lineweight must be 0 or more (mm), or BYLAYER.")).let { Ltype.nearestStandardWeight(it) }
                apply(ids) { it.copy(weight = w) }
            }
            "LA" -> {
                val l = e.doc.layers.firstOrNull { it.name.equals(t.trim(), true) } ?: return bad("Layer \"${t.trim()}\" does not exist.")
                e.mapShapes(ids) { it.withLayer(l.name) }
                e.purgeSelection()
                e.msg("CHPROP: ${ids.size} object(s) moved to layer ${l.name}")
            }
        }
        askOption()
        return true
    }
    private fun bad(m: String): Boolean { e.msg("CHPROP: $m"); return true }
    private fun apply(ids: Set<Long>, f: (Props) -> Props) {
        e.mapShapes(ids) { it.withProps(f(it.props)) }
        e.msg("CHPROP: ${ids.size} object(s) updated")
    }
    override fun enterAfter() { if (opt != null) askOption() else e.finish() }
}

/** MATCHPROP: pick a source object, then destination objects; layer and all object properties are copied. */
class MatchPropCmd(e: Engine) : Command(e) {
    override val name = "MATCHPROP"
    private var src: Shape? = null
    override val dynNames: List<String> get() = emptyList()
    init { prompt = "MATCHPROP  Select source object:" }
    override fun hilite(): List<Shape> = listOfNotNull(src?.let { e.doc.shapeById(it.id) })
    override fun point(p: PointD) {
        val hit = e.pickShape(e.raw)
        if (hit == null) { e.msg("Nothing there."); return }
        val s = src
        if (s == null) { src = hit; prompt = "MATCHPROP  Select destination object(s), Enter to finish:"; return }
        if (hit.id == s.id) return
        val from = e.doc.shapeById(s.id) ?: s
        e.mapShapes(setOf(hit.id)) { it.withLayer(from.layer).withProps(from.props) }
    }
    override fun dyn(cur: PointD): List<String> = emptyList()
}


// ------------------------------------------------------------------ MEASURE

/** DIST: distance, angle and deltas between two points. */
class DistCmd(e: Engine) : Command(e) {
    override val name = "DIST"
    private var first: PointD? = null
    init { prompt = "DIST  Specify first point:" }
    override val base: PointD? get() = first
    override fun point(p: PointD) {
        val a = first
        if (a == null) { first = p; prompt = "DIST  Specify second point:"; return }
        e.msg(Measure.distText(a, p))
        e.finish()
    }
}

/** ID: coordinates of a point. */
class IdCmd(e: Engine) : Command(e) {
    override val name = "ID"
    init { prompt = "ID  Specify point:" }
    override fun point(p: PointD) { e.msg("Point: ${Measure.pt(p)}"); e.finish() }
}

/** AREA: area and perimeter of a polygon given by points, or of a closed polyline / circle (Object option). */
class AreaCmd(e: Engine) : Command(e) {
    override val name = "AREA"
    private val pts = ArrayList<PointD>()
    private var objectMode = false
    init { refresh() }
    override val base: PointD? get() = if (objectMode) null else pts.lastOrNull()
    override val chips: List<String> get() = when {
        objectMode -> emptyList()
        pts.isEmpty() -> listOf("Object")
        pts.size >= 3 -> listOf("Undo", "Done")
        else -> listOf("Undo")
    }
    private fun refresh() {
        prompt = when {
            objectMode -> "AREA  Select a closed polyline or circle:"
            pts.isEmpty() -> "AREA  Specify first corner point or [Object]:"
            pts.size < 3 -> "AREA  Specify next corner point:"
            else -> "AREA  Specify next corner point, or Enter / Done to finish (${pts.size} points):"
        }
    }
    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (!objectMode && pts.isEmpty() && (u == "O" || u == "OBJECT")) { objectMode = true; refresh(); return true }
        if (u == "DONE") { enter(); return true }
        if (!objectMode && (u == "U" || u == "UNDO") && pts.isNotEmpty()) { pts.removeAt(pts.size - 1); refresh(); return true }
        return false
    }
    override fun enter() {
        if (objectMode || pts.isEmpty()) { e.finish(); return }
        if (pts.size < 3) { e.msg("AREA: at least 3 points are needed."); e.finish(); return }
        e.msg(Measure.areaText(pts))
        e.finish()
    }
    override fun point(p: PointD) {
        if (!objectMode) { pts += p; refresh(); return }
        val hit = e.pickShape(e.raw)
        if (hit == null) { e.msg("Nothing there - tap closer to an object."); return }
        val t = Measure.areaText(hit)
        if (t == null) { e.msg("AREA: select a closed polyline or a circle."); return }
        e.msg(t)
        e.finish()
    }
    override fun ghosts(cur: PointD): List<Shape> {
        if (objectMode || pts.isEmpty()) return emptyList()
        val all = pts + cur
        val out = ArrayList<Shape>()
        for (i in 0 until all.size - 1) out += LineS(all[i], all[i + 1], e.doc.current)
        if (all.size > 2) out += LineS(all.last(), all.first(), e.doc.current)
        return out
    }
}

/** LIST: geometry and properties of the selected objects, shown in a report dialog. */
class ListCmd(e: Engine) : SelCommand(e) {
    override val name = "LIST"
    override val wantsPoint: Boolean get() = phase == 0
    override val dynNames: List<String> get() = emptyList()
    override fun afterSelect() {
        val shapes = e.selectedShapes()
        if (shapes.isEmpty()) { e.msg("LIST: nothing selected."); e.finish(); return }
        val shown = shapes.take(50)
        val text = shown.joinToString("\n\n") { Measure.describe(it) } +
            if (shapes.size > shown.size) "\n\n... ${shapes.size - shown.size} more object(s) not shown" else ""
        e.msg("LIST: ${shapes.size} object(s)")
        e.report(text)
        e.finish()
    }
}

// ------------------------------------------------------------------ POLYGON

/** POLYGON: regular polygon (closed polyline) by centre + radius (inscribed / circumscribed) or by one edge. */
class PolygonCmd(e: Engine) : Command(e) {
    override val name = "POLYGON"
    private enum class Stage { SIDES, CENTER, MODE, RADIUS, EDGE1, EDGE2 }
    private var stage = Stage.SIDES
    private var center: PointD? = null
    private var edgeStart: PointD? = null
    init { refresh() }

    override val wantsPoint: Boolean get() = stage != Stage.SIDES && stage != Stage.MODE
    override val base: PointD? get() = when (stage) { Stage.RADIUS -> center; Stage.EDGE2 -> edgeStart; else -> null }
    override val dynNames: List<String> get() = if (stage == Stage.RADIUS) listOf("Radius") else if (stage == Stage.EDGE2) listOf("Length", "Angle") else emptyList()
    override val chips: List<String> get() = when (stage) {
        Stage.CENTER -> listOf("Edge")
        Stage.MODE -> listOf("Inscribed", "Circumscribed")
        else -> emptyList()
    }

    private fun refresh() {
        prompt = when (stage) {
            Stage.SIDES -> "POLYGON  Number of sides <${e.polySides}> ($MIN_POLYGON_SIDES-$MAX_POLYGON_SIDES):"
            Stage.CENTER -> "POLYGON  Specify center of polygon or [Edge]:"
            Stage.MODE -> "POLYGON  [Inscribed in circle / Circumscribed about circle] <${if (e.polyInscribed) "Inscribed" else "Circumscribed"}>:"
            Stage.RADIUS -> "POLYGON  Specify radius of circle (${if (e.polyInscribed) "tap a corner" else "tap the middle of an edge"}, or type a distance):"
            Stage.EDGE1 -> "POLYGON  Specify first endpoint of edge:"
            Stage.EDGE2 -> "POLYGON  Specify second endpoint of edge:"
        }
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        when (stage) {
            Stage.SIDES -> {
                val v = t.toNum() ?: return false
                if (v != Math.floor(v) || v < MIN_POLYGON_SIDES || v > MAX_POLYGON_SIDES) {
                    e.msg("POLYGON: enter a whole number of sides from $MIN_POLYGON_SIDES to $MAX_POLYGON_SIDES."); return true
                }
                e.polySides = v.toInt(); stage = Stage.CENTER; refresh(); return true
            }
            Stage.CENTER -> if (u == "E" || u == "EDGE") { stage = Stage.EDGE1; refresh(); return true }
            Stage.MODE -> when (u) {
                "I", "INSCRIBED" -> { e.polyInscribed = true; stage = Stage.RADIUS; refresh(); return true }
                "C", "CIRCUMSCRIBED" -> { e.polyInscribed = false; stage = Stage.RADIUS; refresh(); return true }
                else -> { e.msg("POLYGON: answer I (inscribed) or C (circumscribed)."); return true }
            }
            else -> {}
        }
        return false
    }

    override fun enter() {
        when (stage) {
            Stage.SIDES -> { stage = Stage.CENTER; refresh() }
            Stage.MODE -> { stage = Stage.RADIUS; refresh() }
            else -> e.finish()
        }
    }

    private fun shapeFor(p: PointD): PolyS? {
        val pts = when (stage) {
            Stage.RADIUS -> center?.let { regularPolygon(e.polySides, it, p, e.polyInscribed) }
            Stage.EDGE2 -> edgeStart?.let { polygonFromEdge(e.polySides, it, p) }
            else -> null
        } ?: return null
        return PolyS(pts, true, e.doc.current)
    }

    override fun ghosts(cur: PointD): List<Shape> = shapeFor(cur)?.let { listOf(it) } ?: emptyList()

    override fun point(p: PointD) {
        when (stage) {
            Stage.CENTER -> { center = p; stage = Stage.MODE; refresh() }
            Stage.EDGE1 -> { edgeStart = p; stage = Stage.EDGE2; refresh() }
            Stage.RADIUS, Stage.EDGE2 -> {
                val s = shapeFor(p)
                if (s == null) { e.msg("POLYGON: that point is too close - the polygon would have no size."); return }
                e.addNew(listOf(s))
                e.finish()
            }
            else -> {}
        }
    }
}


// ------------------------------------------------------------------ UNITS

/**
 * UNITS: length format + precision, angle format + precision, drawing units. Enter keeps the value shown in <>.
 * Nothing changes until the end (or "Done"), so Esc cancels cleanly; applying is ONE undo step.
 */
class UnitsCmd(e: Engine) : Command(e) {
    override val name = "UNITS"
    private enum class Stage { LINEAR, LPREC, ANGLE, APREC, INS }
    private var stage = Stage.LINEAR
    private var u = e.units
    init { refresh() }
    override val wantsPoint: Boolean get() = false
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = when (stage) {
        Stage.LINEAR -> listOf("Decimal", "Engineering", "Architectural", "Fractional", "Done")
        Stage.ANGLE -> listOf("Degrees", "Dms", "Radians", "Done")
        Stage.INS -> listOf("Unitless", "Inches", "Feet", "Millimeters", "Centimeters", "Meters")
        else -> listOf("Done")
    }

    private fun refresh() {
        val frac = u.linear == LinearFormat.ARCHITECTURAL || u.linear == LinearFormat.FRACTIONAL
        prompt = when (stage) {
            Stage.LINEAR -> "UNITS  Length format [Decimal/Engineering/Architectural/Fractional] <${u.linear.label}>:"
            Stage.LPREC -> if (frac) "UNITS  Length precision, 0-8 (smallest fraction is 1/2^n) <${u.precision}>:" else "UNITS  Length precision, decimal places 0-8 <${u.precision}>:"
            Stage.ANGLE -> "UNITS  Angle format [Degrees/Dms/Radians] <${u.angle.label}>:"
            Stage.APREC -> "UNITS  Angle precision, 0-8 <${u.anglePrecision}>:"
            Stage.INS -> "UNITS  Drawing units [Unitless/Inches/Feet/Millimeters/Centimeters/Meters] <${Units.insName(u.insUnits)}>:"
        }
    }

    private fun next() {
        stage = when (stage) {
            Stage.LINEAR -> Stage.LPREC
            Stage.LPREC -> Stage.ANGLE
            Stage.ANGLE -> Stage.APREC
            Stage.APREC -> Stage.INS
            Stage.INS -> { commit(); return }
        }
        refresh()
    }

    private fun commit() {
        if (u != e.units) e.setUnits(u)
        e.msg("UNITS  ${e.units.summary()}")
        e.msg("Example: 12.5 -> ${e.units.length(12.5)},  45\u00B0 -> ${e.units.angle(45.0)}")
        e.finish()
    }

    private fun precision(t: String): Int? = t.toNum()?.takeIf { it == Math.floor(it) && it in 0.0..8.0 }?.toInt()

    override fun text(t: String): Boolean {
        val s = t.trim().uppercase()
        if (s == "DONE") { commit(); return true }
        when (stage) {
            Stage.LINEAR -> {
                u = u.copy(linear = when (s) {
                    "D", "DECIMAL" -> LinearFormat.DECIMAL
                    "E", "ENGINEERING" -> LinearFormat.ENGINEERING
                    "A", "ARCHITECTURAL" -> LinearFormat.ARCHITECTURAL
                    "F", "FRACTIONAL" -> LinearFormat.FRACTIONAL
                    else -> { e.msg("UNITS: choose Decimal, Engineering, Architectural or Fractional."); return true }
                })
            }
            Stage.LPREC -> { val p = precision(t); if (p == null) { e.msg("UNITS: enter a whole number from 0 to 8."); return true }; u = u.copy(precision = p) }
            Stage.ANGLE -> {
                u = u.copy(angle = when (s) {
                    "D", "DEG", "DEGREES" -> AngleFormat.DEGREES
                    "DMS", "M" -> AngleFormat.DMS
                    "R", "RAD", "RADIANS" -> AngleFormat.RADIANS
                    else -> { e.msg("UNITS: choose Degrees, Dms or Radians."); return true }
                })
            }
            Stage.APREC -> { val p = precision(t); if (p == null) { e.msg("UNITS: enter a whole number from 0 to 8."); return true }; u = u.copy(anglePrecision = p) }
            Stage.INS -> {
                u = u.copy(insUnits = when (s) {
                    "U", "UNITLESS" -> 0
                    "I", "IN", "INCHES" -> 1
                    "F", "FT", "FEET" -> 2
                    "MM", "MILLIMETERS" -> 4
                    "CM", "CENTIMETERS" -> 5
                    "M", "METERS" -> 6
                    else -> { e.msg("UNITS: choose Unitless, Inches, Feet, Millimeters, Centimeters or Meters."); return true }
                })
            }
        }
        next()
        return true
    }

    override fun enter() = next()
}


// ------------------------------------------------------------------ TEXT / MTEXT

/**
 * TEXT (one line) and MTEXT (several lines): start point [or Justify] -> height -> rotation -> the text itself, typed in
 * the command line. MTEXT takes one line per Enter; an empty Enter finishes. Height and justification are remembered.
 */
class TextCmd(e: Engine, private val multi: Boolean) : Command(e) {
    override val name = if (multi) "MTEXT" else "TEXT"
    private enum class Stage { POS, JUSTIFY, HEIGHT, ROT, CONTENT }
    private var stage = Stage.POS
    private var pos: PointD? = null
    private var height = e.textHeight
    private var rot = 0.0
    private val lines = ArrayList<String>()
    init { refresh() }

    override val wantsPoint: Boolean get() = stage == Stage.POS || stage == Stage.HEIGHT || stage == Stage.ROT
    override val base: PointD? get() = if (stage == Stage.HEIGHT || stage == Stage.ROT) pos else null
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = when (stage) {
        Stage.POS -> listOf("Justify")
        Stage.JUSTIFY -> listOf("Left", "Center", "Right")
        else -> emptyList()
    }
    private val justName: String get() = listOf("Left", "Center", "Right")[e.textAlign.coerceIn(0, 2)]

    private fun refresh() {
        prompt = when (stage) {
            Stage.POS -> "$name  Specify ${if (multi) "insertion" else "start"} point or [Justify] ($justName):"
            Stage.JUSTIFY -> "$name  Justification [Left/Center/Right] <$justName>:"
            Stage.HEIGHT -> "$name  Specify height <${fmt(height)}> (type a value or tap a point):"
            Stage.ROT -> "$name  Specify rotation angle <0> (type a value or tap a point):"
            Stage.CONTENT -> if (multi) "$name  Enter text, one line per Enter (empty Enter = finish)${if (lines.isEmpty()) "" else " - ${lines.size} line(s)"}:"
                             else "$name  Enter text:"
        }
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        when (stage) {
            Stage.POS -> if (u == "J" || u == "JUSTIFY") { stage = Stage.JUSTIFY; refresh(); return true }
            Stage.JUSTIFY -> {
                when (u) {
                    "L", "LEFT" -> e.textAlign = 0
                    "C", "CENTER", "M", "MIDDLE" -> e.textAlign = 1
                    "R", "RIGHT" -> e.textAlign = 2
                    else -> { e.msg("$name: choose Left, Center or Right."); return true }
                }
                stage = Stage.POS; refresh(); return true
            }
            Stage.HEIGHT -> {
                val v = e.units.parseLength(t) ?: return false
                if (v <= 0) { e.msg("$name: height must be greater than zero."); return true }
                height = v; e.textHeight = v; stage = Stage.ROT; refresh(); return true
            }
            Stage.ROT -> {
                val a = e.units.parseAngle(t) ?: return false
                rot = Math.toRadians(a); stage = Stage.CONTENT; refresh(); return true
            }
            Stage.CONTENT -> {
                if (multi) { lines += t; refresh() } else if (t.isNotEmpty()) { lines += t; commit() }
                return true
            }
        }
        return false
    }

    override fun enter() {
        when (stage) {
            Stage.JUSTIFY -> { stage = Stage.POS; refresh() }
            Stage.HEIGHT -> { stage = Stage.ROT; refresh() }
            Stage.ROT -> { stage = Stage.CONTENT; refresh() }
            Stage.CONTENT -> if (multi && lines.isNotEmpty()) commit() else e.finish()
            Stage.POS -> e.finish()
        }
    }

    override fun point(p: PointD) {
        when (stage) {
            Stage.POS -> { pos = p; stage = Stage.HEIGHT; refresh() }
            Stage.HEIGHT -> {
                val h = pos?.dist(p) ?: 0.0
                if (h <= 1e-9) { e.msg("$name: that point is too close to the start point."); return }
                height = h; e.textHeight = h; stage = Stage.ROT; refresh()
            }
            Stage.ROT -> { rot = pos?.let { norm2pi(angleAt(it, p)) } ?: 0.0; stage = Stage.CONTENT; refresh() }
            else -> {}
        }
    }

    private fun make(at: PointD, txt: String, h: Double, r: Double) = TextS(at, txt, h, r, e.textAlign, e.doc.current)

    override fun ghosts(cur: PointD): List<Shape> = when (stage) {
        Stage.POS -> listOf(make(cur, "Text", e.textHeight, 0.0))
        Stage.HEIGHT -> pos?.let { p -> val h = p.dist(cur); if (h > 1e-9) listOf(make(p, "Text", h, 0.0)) else emptyList() } ?: emptyList()
        Stage.ROT -> pos?.let { listOf(make(it, "Text", height, angleAt(it, cur))) } ?: emptyList()
        Stage.CONTENT -> if (lines.isNotEmpty()) pos?.let { listOf(make(it, lines.joinToString("\n"), height, rot)) } ?: emptyList() else emptyList()
        else -> emptyList()
    }

    private fun commit() {
        val p = pos
        if (p == null || lines.isEmpty()) { e.finish(); return }
        e.addNew(listOf(make(p, lines.joinToString("\n"), height, rot)))
        e.finish()
    }
}

/**
 * DDEDIT (ED): pick a text object and type its new contents (line by line for multi-line text), or pick a dimension and
 * type its text (`<>` = the measurement; `<>` alone or Enter on an empty line restores the measurement).
 */
class TextEditCmd(e: Engine) : Command(e) {
    override val name = "DDEDIT"
    private var target: TextS? = null
    private var dim: DimS? = null
    private val lines = ArrayList<String>()
    init { prompt = "DDEDIT  Select a text object or dimension:" }
    override val wantsPoint: Boolean get() = target == null && dim == null
    override val dynNames: List<String> get() = emptyList()
    override fun hilite(): List<Shape> = listOfNotNull((target ?: dim)?.let { e.doc.shapeById(it.id) })
    private val multi: Boolean get() = target?.text?.contains('\n') == true

    override fun point(p: PointD) {
        val hit = e.pickShape(e.raw)
        if (hit is DimS) {
            dim = hit
            prompt = "DDEDIT  Enter dimension text, <> = measurement <${applyOverride(hit.textOverride, dimMeasured(hit.kind, dimLayout(hit).value))}> (Enter keeps it):"
            return
        }
        if (hit !is TextS) { e.msg(if (hit == null) "Nothing there - tap on a text object or dimension." else "DDEDIT: select a text object or a dimension."); return }
        target = hit
        val first = hit.text.lineSequence().first().take(30)
        prompt = if (multi) "DDEDIT  Enter new text, one line per Enter (empty Enter = finish), current: \"$first...\":"
                 else "DDEDIT  Enter new text <$first>:"
    }

    override fun text(t: String): Boolean {
        dim?.let { d ->
            val ov = if (t.isEmpty() || t.trim() == "<>") null else t
            e.mapShapes(setOf(d.id)) { (it as? DimS)?.copy(textOverride = ov) ?: it }
            e.finish()
            return true
        }
        if (target == null) return false
        if (multi) lines += t else if (t.isNotEmpty()) { lines += t; commit() }
        return true
    }

    override fun enter() { if (target != null && multi && lines.isNotEmpty()) commit() else e.finish() }

    private fun commit() {
        val tg = target ?: return
        val txt = lines.joinToString("\n")
        e.mapShapes(setOf(tg.id)) { (it as? TextS)?.copy(text = txt) ?: it }
        e.finish()
    }
}

// ------------------------------------------------------------------ RADIUS / DIAMETER / ANGULAR DIMENSIONS

private fun centerOf(s: Shape): PointD? = when (s) { is CircleS -> s.c; is ArcS -> s.c; else -> null }
private fun radiusOf(s: Shape): Double = when (s) { is CircleS -> s.r; is ArcS -> s.r; else -> 0.0 }

/** DIMRADIUS / DIMDIAMETER: tap an arc or circle, then the text location (outside = leader, inside = along the radius). */
class DimRadialCmd(e: Engine, private val diameter: Boolean) : Command(e) {
    override val name = if (diameter) "DIMDIAMETER" else "DIMRADIUS"
    private var target: Shape? = null
    private var onCircle: PointD? = null
    init { prompt = "$name  Select an arc or circle:" }
    override val dynNames: List<String> get() = emptyList()
    override fun hilite(): List<Shape> = listOfNotNull(target?.let { e.doc.shapeById(it.id) })

    private fun make(loc: PointD): DimS? {
        val t = target ?: return null
        val c = centerOf(t) ?: return null
        val r = radiusOf(t)
        val dir = (onCircle ?: (c + PointD(r, 0.0))) - c
        val u = if (dir.len() < 1e-9) PointD(1.0, 0.0) else dir * (1 / dir.len())
        return DimS(c, c + u * r, loc, if (diameter) DimKind.DIAMETER else DimKind.RADIUS, null, e.doc.current)
    }

    override fun point(p: PointD) {
        if (target == null) {
            val hit = e.pickShape(e.raw)
            if (hit == null) { e.msg("Nothing there - tap closer to an arc or circle."); return }
            if (hit !is CircleS && hit !is ArcS) { e.msg("$name: select an arc or a circle."); return }
            target = hit; onCircle = e.raw
            prompt = "$name  Specify dimension line location (inside the circle = text along the ${if (diameter) "diameter" else "radius"}, outside = leader):"
            return
        }
        val d = make(p) ?: return
        e.addNew(listOf(d))
        e.finish()
    }

    override fun ghosts(cur: PointD): List<Shape> = make(cur)?.let { listOf(it) } ?: emptyList()
}

/**
 * DIMANGULAR: two lines, an arc, a circle (two points on it), or Vertex (vertex + two points); then the arc location.
 * The arc is the one of the two between the rays that contains the tapped location.
 */
class DimAngularCmd(e: Engine) : Command(e) {
    override val name = "DIMANGULAR"
    private enum class Stage { FIRST, SECOND, CIRCLE_P2, V_VERTEX, V_P1, V_P2, LOC }
    private var stage = Stage.FIRST
    private var line1: LineS? = null
    private var pick1: PointD? = null
    private var v: PointD? = null
    private var p1: PointD? = null
    private var p2: PointD? = null
    init { refresh() }

    override val dynNames: List<String> get() = emptyList()
    override val base: PointD? get() = when (stage) { Stage.CIRCLE_P2, Stage.V_P1, Stage.V_P2 -> v; else -> null }
    override val chips: List<String> get() = if (stage == Stage.FIRST) listOf("Vertex") else emptyList()
    override fun hilite(): List<Shape> = listOfNotNull(line1?.let { e.doc.shapeById(it.id) })

    private fun refresh() {
        prompt = when (stage) {
            Stage.FIRST -> "$name  Select a line, arc or circle, or [Vertex]:"
            Stage.SECOND -> "$name  Select the second line:"
            Stage.CIRCLE_P2 -> "$name  Specify the second angle endpoint:"
            Stage.V_VERTEX -> "$name  Specify the angle vertex:"
            Stage.V_P1 -> "$name  Specify the first angle endpoint:"
            Stage.V_P2 -> "$name  Specify the second angle endpoint:"
            Stage.LOC -> "$name  Specify the dimension arc location:"
        }
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        if (stage == Stage.FIRST && (u == "V" || u == "VERTEX")) { stage = Stage.V_VERTEX; refresh(); return true }
        return false
    }

    /** End of [l] on the side of [pick] that is farthest from the vertex (where the dimension's extension line starts). */
    private fun farEnd(l: LineS, vert: PointD, pick: PointD): PointD {
        val side = pick - vert
        val cands = listOf(l.a, l.b).filter { (it - vert).dot(side) > 1e-9 }
        return cands.maxByOrNull { it.dist(vert) } ?: pick
    }

    private fun make(loc: PointD): DimS? {
        val vv = v ?: return null; val a = p1 ?: return null; val b = p2 ?: return null
        return DimS(vv, a, loc, DimKind.ANGULAR, null, e.doc.current, p3 = b)
    }

    override fun point(p: PointD) {
        when (stage) {
            Stage.FIRST -> {
                val hit = e.pickShape(e.raw)
                when (hit) {
                    null -> e.msg("Nothing there - tap closer to a line, arc or circle.")
                    is LineS -> { line1 = hit; pick1 = e.raw; stage = Stage.SECOND; refresh() }
                    is ArcS -> { v = hit.c; p1 = pointOnCircle(hit.c, hit.r, hit.a0); p2 = pointOnCircle(hit.c, hit.r, hit.a1); stage = Stage.LOC; refresh() }
                    is CircleS -> {
                        v = hit.c
                        val d = e.raw - hit.c
                        p1 = hit.c + (if (d.len() < 1e-9) PointD(1.0, 0.0) else d * (1 / d.len())) * hit.r
                        stage = Stage.CIRCLE_P2; refresh()
                    }
                    else -> e.msg("$name: select a line, an arc or a circle.")
                }
            }
            Stage.SECOND -> {
                val hit = e.pickShape(e.raw)
                val l1 = line1 ?: return
                if (hit == null) { e.msg("Nothing there - tap closer to the second line."); return }
                if (hit !is LineS) { e.msg("$name: select a line."); return }
                if (hit.id == l1.id) { e.msg("$name: select a different line."); return }
                val vx = lineInter(l1.a, l1.b - l1.a, hit.a, hit.b - hit.a)
                if (vx == null) { e.msg("$name: the lines are parallel - there is no angle between them."); return }
                v = vx; p1 = farEnd(l1, vx, pick1 ?: l1.a); p2 = farEnd(hit, vx, e.raw)
                stage = Stage.LOC; refresh()
            }
            Stage.CIRCLE_P2 -> {
                val c = v ?: return
                val d = p - c
                if (d.len() < 1e-9) { e.msg("$name: tap a point away from the center."); return }
                p2 = c + d * (1 / d.len()) * (p1?.dist(c) ?: 1.0)
                stage = Stage.LOC; refresh()
            }
            Stage.V_VERTEX -> { v = p; stage = Stage.V_P1; refresh() }
            Stage.V_P1 -> { if (p.dist(v ?: p) < 1e-9) { e.msg("$name: tap a point away from the vertex."); return }; p1 = p; stage = Stage.V_P2; refresh() }
            Stage.V_P2 -> { if (p.dist(v ?: p) < 1e-9) { e.msg("$name: tap a point away from the vertex."); return }; p2 = p; stage = Stage.LOC; refresh() }
            Stage.LOC -> {
                val d = make(p) ?: return
                if (dimLayout(d).arc == null) { e.msg("$name: the two rays coincide - there is no angle to dimension."); return }
                e.addNew(listOf(d)); e.finish()
            }
        }
    }

    override fun ghosts(cur: PointD): List<Shape> = when (stage) {
        Stage.CIRCLE_P2, Stage.V_P1, Stage.V_P2 -> v?.let { listOf(LineS(it, cur, e.doc.current)) } ?: emptyList()
        Stage.LOC -> make(cur)?.let { listOf(it) } ?: emptyList()
        else -> emptyList()
    }
}

/** DIMCENTER: a centre mark (two short crossing lines) at the centre of an arc or circle. */
class DimCenterCmd(e: Engine) : Command(e) {
    override val name = "DIMCENTER"
    init { prompt = "$name  Select an arc or circle:" }
    override val dynNames: List<String> get() = emptyList()
    override fun point(p: PointD) {
        val hit = e.pickShape(e.raw)
        if (hit == null) { e.msg("Nothing there - tap closer to an arc or circle."); return }
        val c = centerOf(hit)
        if (c == null) { e.msg("$name: select an arc or a circle."); return }
        val h = max(e.dimStyle.arrow, 1e-6)
        val ly = e.doc.current
        e.addNew(listOf(LineS(PointD(c.x - h, c.y), PointD(c.x + h, c.y), ly), LineS(PointD(c.x, c.y - h), PointD(c.x, c.y + h), ly)))
        e.finish()
    }
}

/** DIMSTYLE: text height, arrow size, extension line gap / overshoot, overall scale. Enter keeps each value; applied at the end. */
class DimStyleCmd(e: Engine) : Command(e) {
    override val name = "DIMSTYLE"
    private enum class Stage { TEXT, ARROW, GAP, OVER, SCALE }
    private var stage = Stage.TEXT
    private var ds = e.dimStyle
    init { refresh() }
    override val wantsPoint: Boolean get() = false
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = listOf("Done")

    private fun refresh() {
        prompt = when (stage) {
            Stage.TEXT -> "$name  Text height <${fmt(ds.textHeight)}>:"
            Stage.ARROW -> "$name  Arrow size <${fmt(ds.arrowSize)}>:"
            Stage.GAP -> "$name  Extension line gap from the object <${fmt(ds.extGap)}>:"
            Stage.OVER -> "$name  Extension line overshoot <${fmt(ds.extOver)}>:"
            Stage.SCALE -> "$name  Overall dimension scale <${fmtNum(ds.scale)}> (multiplies all sizes):"
        }
    }

    private fun next() {
        stage = when (stage) {
            Stage.TEXT -> Stage.ARROW
            Stage.ARROW -> Stage.GAP
            Stage.GAP -> Stage.OVER
            Stage.OVER -> Stage.SCALE
            Stage.SCALE -> { commit(); return }
        }
        refresh()
    }

    private fun commit() {
        if (ds != e.dimStyle) e.setDimStyle(ds)
        e.msg("DIMSTYLE  text ${fmt(e.dimStyle.text)}, arrow ${fmt(e.dimStyle.arrow)}, gap ${fmt(e.dimStyle.gap)}, overshoot ${fmt(e.dimStyle.over)}  (scale ${fmtNum(e.dimStyle.scale)})")
        e.finish()
    }

    override fun text(t: String): Boolean {
        if (t.trim().equals("DONE", true)) { commit(); return true }
        if (stage == Stage.SCALE) {
            val v = t.toNum() ?: return false
            if (v <= 0) { e.msg("DIMSTYLE: the scale must be greater than zero."); return true }
            ds = ds.copy(scale = v)
        } else {
            val v = e.units.parseLength(t) ?: return false
            val minOk = if (stage == Stage.GAP || stage == Stage.OVER) v >= 0 else v > 0
            if (!minOk) { e.msg("DIMSTYLE: enter a ${if (stage == Stage.GAP || stage == Stage.OVER) "zero or positive" else "positive"} value."); return true }
            ds = when (stage) {
                Stage.TEXT -> ds.copy(textHeight = v)
                Stage.ARROW -> ds.copy(arrowSize = v)
                Stage.GAP -> ds.copy(extGap = v)
                else -> ds.copy(extOver = v)
            }
        }
        next()
        return true
    }

    override fun enter() = next()
}


// ------------------------------------------------------------------ SELECTION COMMANDS

/** SELECT: build a selection with taps, window / crossing, All, Previous, Last, Fence, Remove; it stays selected afterwards. */
class SelectCmd(e: Engine) : SelCommand(e) {
    override val name = "SELECT"
    private var keep = true
    override val keepSelection: Boolean get() = keep
    override fun cancel() { keep = false }          // Esc discards the selection; Enter keeps it
    override val wantsPoint: Boolean get() = true
    override val dynNames: List<String> get() = emptyList()
    override fun start() { phase = 0; prompt = "SELECT  Select objects (tap, drag a window / crossing, or use the options), Enter when done:" }
    override fun afterSelect() {
        e.msg("SELECT: ${e.sel.size} object(s) selected - they stay selected for the next command.")
        e.finish()
    }
}

/** QSELECT: select by object type, layer, colour and linetype (colour / linetype after BYLAYER resolution). */
class QSelectCmd(e: Engine) : Command(e) {
    override val name = "QSELECT"
    private enum class Stage { TYPE, LAYER, COLOR, LTYPE, APPLY }
    private var stage = Stage.TYPE
    private var type = TypeFilter.ALL
    private var layer: String? = null
    private var color: Int? = null
    private var ltype: String? = null
    init { refresh() }
    override val wantsPoint: Boolean get() = false
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = when (stage) {
        Stage.TYPE -> TypeFilter.entries.map { it.label }
        Stage.APPLY -> listOf("Replace", "Add", "Remove")
        Stage.LAYER -> listOf("Any") + e.doc.layers.map { it.name }.take(6)
        Stage.LTYPE -> listOf("Any") + Ltype.names
        Stage.COLOR -> listOf("Any")
    }

    private fun refresh() {
        prompt = when (stage) {
            Stage.TYPE -> "QSELECT  Object type [All/Line/Circle/Arc/Polyline/Text/Dimension] <${type.label}>:"
            Stage.LAYER -> "QSELECT  Layer name, or Any <${layer ?: "Any"}>:"
            Stage.COLOR -> "QSELECT  Colour 1-255 (as displayed, BYLAYER resolved), or Any <${color ?: "Any"}>:"
            Stage.LTYPE -> "QSELECT  Linetype (${Ltype.names.joinToString("/")}), or Any <${ltype ?: "Any"}>:"
            Stage.APPLY -> "QSELECT  Apply [Replace / Add to / Remove from] the current selection <Replace>:"
        }
    }

    private fun next() {
        stage = when (stage) {
            Stage.TYPE -> Stage.LAYER
            Stage.LAYER -> Stage.COLOR
            Stage.COLOR -> Stage.LTYPE
            Stage.LTYPE -> Stage.APPLY
            Stage.APPLY -> { apply("REPLACE"); return }
        }
        refresh()
    }

    private fun apply(how: String) {
        val f = SelFilter(type, layer, color, ltype)
        val hits = e.doc.shapes.filter { e.isVisible(it) && e.isSelectable(it) && f.matches(it) { s -> e.layerOf(s) } }.map { it.id }
        when (how) {
            "ADD" -> e.sel.addAll(hits)
            "REMOVE" -> e.sel.removeAll(hits.toSet())
            else -> { e.sel.clear(); e.sel.addAll(hits) }
        }
        e.msg("QSELECT: ${hits.size} object(s) matched; ${e.sel.size} selected - they stay selected for the next command.")
        e.finish()
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        val any = u == "ANY" || u == "*"
        when (stage) {
            Stage.TYPE -> { type = TypeFilter.parse(t) ?: run { e.msg("QSELECT: choose All, Line, Circle, Arc, Polyline, Text, Dimension, Point, Ray, Xline, Ellipse, Hatch or Spline."); return true } }
            Stage.LAYER -> {
                if (any) layer = null
                else layer = e.doc.layers.firstOrNull { it.name.equals(t.trim(), true) }?.name ?: run { e.msg("QSELECT: layer \"${t.trim()}\" does not exist."); return true }
            }
            Stage.COLOR -> {
                if (any) color = null
                else color = t.toNum()?.takeIf { it == Math.floor(it) && it in 1.0..255.0 }?.toInt() ?: run { e.msg("QSELECT: enter a colour number from 1 to 255, or Any."); return true }
            }
            Stage.LTYPE -> {
                if (any) ltype = null
                else ltype = Ltype.canonical(t.trim()) ?: run { e.msg("QSELECT: unknown linetype \"${t.trim()}\"."); return true }
            }
            Stage.APPLY -> {
                when (u) {
                    "R", "REPLACE" -> apply("REPLACE")
                    "A", "ADD" -> apply("ADD")
                    "REM", "REMOVE" -> apply("REMOVE")
                    else -> e.msg("QSELECT: choose Replace, Add or Remove.")
                }
                return true
            }
        }
        next()
        return true
    }

    override fun enter() = next()
}

/** SELECTSIMILAR: add every object similar to the selected ones (same type; Layer: + layer; All: + colour, linetype, weight, scale). */
class SelectSimilarCmd(e: Engine) : Command(e) {
    override val name = "SELECTSIMILAR"
    private var armed = false
    override val wantsPoint: Boolean get() = !armed
    override val dynNames: List<String> get() = emptyList()
    override val chips: List<String> get() = if (armed) listOf("Type", "Layer", "All", "Apply") else emptyList()
    override fun start() { if (e.sel.isNotEmpty()) { armed = true }; refresh() }
    private fun refresh() {
        prompt = if (!armed) "SELECTSIMILAR  Tap an object to match:"
                 else "SELECTSIMILAR  Match [Type / Layer / All] <${e.similarMode.label}>, Enter = apply:"
    }
    override fun point(p: PointD) {
        if (armed) return
        val s = e.pickShape(e.raw)
        if (s == null) { e.msg("Nothing there - tap closer to an object."); return }
        e.sel.add(s.id); armed = true; refresh()
    }
    override fun text(t: String): Boolean {
        if (!armed) return false
        if (t.trim().equals("APPLY", true)) { run(); return true }
        val m = SimilarMode.parse(t) ?: return false
        e.similarMode = m; refresh(); return true
    }
    override fun enter() { if (armed) run() else e.finish() }
    private fun run() {
        val refs = e.selectedShapes()
        if (refs.isEmpty()) { e.msg("SELECTSIMILAR: nothing selected."); e.finish(); return }
        val before = e.sel.size
        for (s in e.doc.shapes) if (e.isVisible(s) && e.isSelectable(s) && refs.any { r -> isSimilar(r, s, e.similarMode) { x -> e.layerOf(x) } }) e.sel.add(s.id)
        e.msg("SELECTSIMILAR (${e.similarMode.label}): ${e.sel.size - before} more object(s) added; ${e.sel.size} selected - they stay selected for the next command.")
        e.finish()
    }
}


// ------------------------------------------------------------------ PEDIT

/**
 * PEDIT: edit one polyline: Close / Open, Join (touching lines, arcs and polylines), Reverse, Undo. A line or arc can be
 * turned into a polyline first. Every change keeps the object's identity, layer and properties.
 */
class PeditCmd(e: Engine) : Command(e) {
    override val name = "PEDIT"
    private enum class Stage { PICK, CONVERT, OPTIONS, JOIN }
    private var stage = Stage.PICK
    private var target: PolyS? = null
    private var convertFrom: Shape? = null
    private val history = ArrayList<PolyS>()
    private val toJoin = ArrayList<Long>()
    init { refresh() }

    override val wantsPoint: Boolean get() = stage == Stage.PICK || stage == Stage.JOIN
    override val dynNames: List<String> get() = emptyList()
    override fun hilite(): List<Shape> = (listOfNotNull(target?.let { e.doc.shapeById(it.id) }) + toJoin.mapNotNull { e.doc.shapeById(it) })
    override val chips: List<String> get() = when (stage) {
        Stage.CONVERT -> listOf("Yes", "No")
        Stage.OPTIONS -> listOf(if (target?.closed == true) "Open" else "Close", "Join", "Reverse") + (if (history.isNotEmpty()) listOf("Undo") else emptyList())
        Stage.JOIN -> listOf("Done")
        else -> emptyList()
    }

    private fun refresh() {
        prompt = when (stage) {
            Stage.PICK -> "PEDIT  Select a polyline (or a line / arc to turn into one):"
            Stage.CONVERT -> "PEDIT  That object is not a polyline. Turn it into one? [Yes/No] <Yes>:"
            Stage.OPTIONS -> "PEDIT  Option [${if (target?.closed == true) "Open" else "Close"}/Join/Reverse${if (history.isNotEmpty()) "/Undo" else ""}], Enter to finish:"
            Stage.JOIN -> "PEDIT  Select lines, arcs or polylines touching its ends (tap each), Enter / Done when finished (${toJoin.size} selected):"
        }
    }

    private fun toPoly(s: Shape): PolyS? = when (s) {
        is PolyS -> s
        is LineS -> PolyS(listOf(s.a, s.b), false, s.layer, s.id, s.props)
        is ArcS -> PolyS(listOf(pointOnCircle(s.c, s.r, s.a0), pointOnCircle(s.c, s.r, s.a1)), false, s.layer, s.id, s.props,
            bulges = listOf(sweepToBulge(sweepOf(s.a0, s.a1)), 0.0))
        else -> null
    }

    private fun apply(np: PolyS, msg: String) {
        val old = target ?: return
        history += old
        e.mapShapes(setOf(old.id)) { np }
        target = np
        e.msg("PEDIT: $msg")
        refresh()
    }

    override fun point(p: PointD) {
        val hit = e.pickShape(e.raw)
        when (stage) {
            Stage.PICK -> {
                if (hit == null) { e.msg("Nothing there - tap closer to a polyline, line or arc."); return }
                if (hit is PolyS) { target = hit; stage = Stage.OPTIONS; refresh(); return }
                if (hit is LineS || hit is ArcS) { convertFrom = hit; stage = Stage.CONVERT; refresh(); return }
                e.msg("PEDIT: select a polyline, a line or an arc.")
            }
            Stage.JOIN -> {
                if (hit == null) { e.msg("Nothing there - tap closer to the object to join."); return }
                val t = target
                if (hit.id == t?.id) return
                if (hit !is LineS && hit !is ArcS && !(hit is PolyS && !hit.closed)) { e.msg("PEDIT: only lines, arcs and open polylines can be joined."); return }
                if (hit.id in toJoin) toJoin.remove(hit.id) else toJoin += hit.id
                refresh()
            }
            else -> {}
        }
    }

    private fun runJoin() {
        val t = target ?: return
        val others = toJoin.mapNotNull { e.doc.shapeById(it) }
        toJoin.clear()
        val cur = e.doc.shapeById(t.id) as? PolyS ?: t
        val r = joinShapes(listOf(cur) + others)
        if (r == null) { e.msg("PEDIT: nothing touches the ends of the polyline - nothing joined."); stage = Stage.OPTIONS; refresh(); return }
        e.replaceShapes(r.first, r.second)
        e.msg("PEDIT: joined ${others.size + 1} object(s) into ${r.second.size} polyline(s)")
        e.finish()
    }

    override fun text(t: String): Boolean {
        val u = t.trim().uppercase()
        when (stage) {
            Stage.CONVERT -> {
                when (u) {
                    "Y", "YES" -> {
                        val src = convertFrom
                        val np = src?.let { toPoly(it) }
                        if (src == null || np == null) { e.finish(); return true }
                        e.replaceShapes(setOf(src.id), listOf(np))
                        target = np; stage = Stage.OPTIONS; refresh()
                    }
                    "N", "NO" -> e.finish()
                    else -> e.msg("PEDIT: answer Yes or No.")
                }
                return true
            }
            Stage.OPTIONS -> {
                val tg = target ?: return false
                when (u) {
                    "C", "CLOSE" -> {
                        if (tg.closed) e.msg("PEDIT: the polyline is already closed.")
                        else if (tg.pts.size < 3) e.msg("PEDIT: a polyline needs at least 3 vertices to be closed.")
                        else apply(tg.copy(closed = true, bulges = normBulges(tg.pts.size, true, tg.bulges)), "closed")
                    }
                    "O", "OPEN" -> {
                        if (!tg.closed) e.msg("PEDIT: the polyline is already open.")
                        else apply(tg.copy(closed = false, bulges = normBulges(tg.pts.size, false, tg.bulges)), "opened (the closing segment was removed)")
                    }
                    "R", "REVERSE" -> apply(reversePoly(tg), "direction reversed")
                    "J", "JOIN" -> {
                        if (tg.closed) e.msg("PEDIT: a closed polyline has no free ends to join.")
                        else { stage = Stage.JOIN; toJoin.clear(); refresh() }
                    }
                    "U", "UNDO" -> {
                        if (history.isEmpty()) e.msg("PEDIT: nothing to undo.")
                        else { val prev = history.removeAt(history.size - 1); e.mapShapes(setOf(tg.id)) { prev }; target = prev; e.msg("PEDIT: undone"); refresh() }
                    }
                    else -> return false
                }
                return true
            }
            Stage.JOIN -> { if (u == "DONE") { runJoin(); return true } }
            else -> {}
        }
        return false
    }

    override fun enter() {
        when (stage) {
            Stage.JOIN -> runJoin()
            Stage.CONVERT -> text("Y")
            else -> e.finish()
        }
    }
}
