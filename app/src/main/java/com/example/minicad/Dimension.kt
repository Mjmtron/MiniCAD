package com.example.minicad

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Dimension style: sizes in drawing units, all multiplied by [scale] (DIMSCALE).
 * [textHeight] = DIMTXT, [arrowSize] = DIMASZ, [extGap] = DIMEXO (gap to the object), [extOver] = DIMEXE (extension past the line).
 */
data class DimStyle(
    val textHeight: Double = 2.5,
    val arrowSize: Double = 2.5,
    val extGap: Double = 0.625,
    val extOver: Double = 1.25,
    val scale: Double = 1.0
) {
    val text: Double get() = textHeight * scale
    val arrow: Double get() = arrowSize * scale
    val gap: Double get() = extGap * scale
    val over: Double get() = extOver * scale
}

/** The style used by the shared dimension helpers; kept in sync with the open document by [Drawing]. */
object DisplayDimStyle {
    @Volatile var current: DimStyle = DimStyle()
}

class DimArrow(val tip: PointD, val dir: PointD)

/**
 * Everything needed to draw, select, export and describe a dimension, computed once from its defining points.
 * [value] is a length in drawing units, or degrees when [isAngle]; [text] is what is shown (measurement or override).
 */
class DimLayout(
    val segs: List<SegC>,
    val arc: ArcS?,
    val arrows: List<DimArrow>,
    val textPos: PointD,
    val textAng: Double,
    val text: String,
    val value: Double,
    val isAngle: Boolean
)

/** The measurement text without any override ("R5", "\u00D85", "1'-0\"", "45\u00B0"). */
fun dimMeasured(kind: DimKind, value: Double): String = when (kind) {
    DimKind.RADIUS -> "R" + fmt(value)
    DimKind.DIAMETER -> "\u00D8" + fmt(value)
    DimKind.ANGULAR -> fmtAng(value)
    else -> fmt(value)
}

/** Replaces `<>` in an override by the measurement; an override without `<>` replaces it entirely. */
fun applyOverride(override: String?, measured: String): String =
    if (override == null) measured else override.replace("<>", measured)

private fun unitOr(v: PointD, fallback: PointD): PointD { val l = v.len(); return if (l < 1e-12) fallback else v * (1 / l) }
private fun leftOf(v: PointD) = PointD(-v.y, v.x)

fun dimLayout(d: DimS, st: DimStyle = DisplayDimStyle.current): DimLayout = when (d.kind) {
    DimKind.ALIGNED, DimKind.HORIZONTAL, DimKind.VERTICAL -> linearLayout(d, st)
    DimKind.RADIUS -> radialLayout(d, st, diameter = false)
    DimKind.DIAMETER -> radialLayout(d, st, diameter = true)
    DimKind.ANGULAR -> angularLayout(d, st)
}

private fun extLine(o: PointD, p: PointD, st: DimStyle): SegC? {
    val v = p - o
    val l = v.len()
    if (l < 1e-9) return null
    val u = v * (1 / l)
    return SegC(o + u * min(st.gap, l), p + u * st.over)
}

private fun linearLayout(d: DimS, st: DimStyle): DimLayout {
    val g = dimGeom(d)
    val segs = ArrayList<SegC>()
    extLine(d.a, g.p1, st)?.let { segs += it }
    extLine(d.b, g.p2, st)?.let { segs += it }
    segs += SegC(g.p1, g.p2)
    val u = unitOr(g.p2 - g.p1, PointD(1.0, 0.0))
    val ang = normTextAng(g.ang)
    val text = applyOverride(d.textOverride, dimMeasured(d.kind, g.value))
    val pos = d.textPos ?: ((g.p1 + g.p2) * 0.5 + PointD(-sin(ang), cos(ang)) * (st.text * 0.85))
    return DimLayout(segs, null, listOf(DimArrow(g.p1, u), DimArrow(g.p2, u * -1.0)), pos, ang, text, g.value, false)
}

/** Radius / diameter: [DimS.a] = centre, [DimS.b] = a point on the circle, [DimS.loc] = where the text goes. */
private fun radialLayout(d: DimS, st: DimStyle, diameter: Boolean): DimLayout {
    val c = d.a
    val r = c.dist(d.b)
    val u = unitOr(d.b - c, PointD(1.0, 0.0))
    val b = c + u * r
    val value = if (diameter) 2 * r else r
    val text = applyOverride(d.textOverride, dimMeasured(d.kind, value))
    val segs = ArrayList<SegC>()
    val arrows = ArrayList<DimArrow>()
    val inside = d.loc.dist(c) <= r - 1e-9
    val pos: PointD
    val ang: Double
    if (inside) {
        // text inside the circle: the dimension line runs along the radius (or the whole diameter)
        if (diameter) {
            val b2 = c * 2.0 - b
            segs += SegC(b2, b)
            arrows += DimArrow(b, u * -1.0); arrows += DimArrow(b2, u)
        } else {
            segs += SegC(c, b)
            arrows += DimArrow(b, u * -1.0)
        }
        ang = normTextAng(atan2(u.y, u.x))
        val anchor = if (diameter) c else (c + b) * 0.5
        pos = anchor + PointD(-sin(ang), cos(ang)) * (st.text * 0.85)
    } else {
        // text outside: a leader from the circle to the text location
        val attach = if (diameter && d.loc.dist(c * 2.0 - b) < d.loc.dist(b)) c * 2.0 - b else b
        val v = d.loc - attach
        val ud = unitOr(v, u)
        segs += SegC(attach, d.loc)
        arrows += DimArrow(attach, ud)
        ang = 0.0
        val half = text.length * 0.3 * st.text + st.text * 0.3
        pos = d.loc + PointD(if (v.x >= 0) 1.0 else -1.0, 0.0) * half
    }
    return DimLayout(segs, null, arrows, d.textPos ?: pos, ang, text, value, false)
}

/**
 * Angular: [DimS.a] = vertex, [DimS.b] and [DimS.p3] = points on the two rays, [DimS.loc] = a point on the dimension arc.
 * The arc is the one of the two between the rays that contains the direction of [DimS.loc].
 */
private fun angularLayout(d: DimS, st: DimStyle): DimLayout {
    val v = d.a
    val q1 = d.b
    val q2 = d.p3 ?: d.b
    val a1 = angleAt(v, q1); val a2 = angleAt(v, q2); val aLoc = angleAt(v, d.loc)
    val th = sweepOf(a1, a2)
    if (th < 1e-9 || th > TAU - 1e-9 || v.dist(q1) < 1e-9 || v.dist(q2) < 1e-9) {
        val pos = d.textPos ?: d.loc
        return DimLayout(emptyList(), null, emptyList(), pos, 0.0, applyOverride(d.textOverride, dimMeasured(DimKind.ANGULAR, 0.0)), 0.0, true)
    }
    val firstArc = sweepOf(a1, aLoc) <= th                       // loc lies inside the counter-clockwise arc from ray 1 to ray 2
    val s0 = if (firstArc) a1 else a2
    val sw = if (firstArc) th else TAU - th
    val ra = max(d.loc.dist(v), 1e-6)
    val arc = ArcS(v, ra, s0, s0 + sw, "0")
    val pA = pointOnCircle(v, ra, s0)
    val pB = pointOnCircle(v, ra, s0 + sw)
    val qStart = if (firstArc) q1 else q2
    val qEnd = if (firstArc) q2 else q1
    val segs = ArrayList<SegC>()
    if (v.dist(qStart) < ra - 1e-9) extLine(qStart, pA, st)?.let { segs += it }
    if (v.dist(qEnd) < ra - 1e-9) extLine(qEnd, pB, st)?.let { segs += it }
    val arrows = listOf(
        DimArrow(pA, PointD(-sin(s0), cos(s0))),
        DimArrow(pB, PointD(sin(s0 + sw), -cos(s0 + sw)))
    )
    val deg = Math.toDegrees(sw)
    val mid = s0 + sw / 2
    val pos = d.textPos ?: (v + PointD(cos(mid), sin(mid)) * (ra + st.text * 0.85))
    val text = applyOverride(d.textOverride, dimMeasured(DimKind.ANGULAR, deg))
    return DimLayout(segs, arc, arrows, pos, normTextAng(mid + PI / 2), text, deg, true)
}

/** All line work of a dimension as straight segments (the angular arc is tessellated). */
fun dimAllSegs(l: DimLayout): List<SegC> =
    l.segs + (l.arc?.let { a -> curvesOf(a).flatMap { tessellate(it) } } ?: emptyList())

/** Short human description of what a dimension measures (LIST). */
fun dimKindName(k: DimKind) = when (k) {
    DimKind.ALIGNED -> "aligned"; DimKind.HORIZONTAL -> "horizontal"; DimKind.VERTICAL -> "vertical"
    DimKind.RADIUS -> "radius"; DimKind.DIAMETER -> "diameter"; DimKind.ANGULAR -> "angular"
}

