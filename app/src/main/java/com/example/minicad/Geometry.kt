package com.example.minicad

import java.util.Locale
import kotlin.math.*

const val EPS = 1e-9
const val TAU = 2 * PI

/** A LENGTH in the document's current units (decimal / feet-inches / fractions). */
fun fmt(v: Double): String = DisplayUnits.current.length(v)
/** An ANGLE in degrees, shown in the document's angular format, unit symbol included. */
fun fmtAng(deg: Double): String = DisplayUnits.current.angle(deg)
/** A unitless number (scale factor, count): up to 4 decimals, zeros trimmed. */
fun fmtNum(v: Double): String {
    if (!v.isFinite()) return "?"
    var s = String.format(Locale.US, "%.4f", v)
    if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
    return if (s == "-0") "0" else s
}

fun angDeg(a: PointD, b: PointD): Double {
    var d = Math.toDegrees(atan2(b.y - a.y, b.x - a.x))
    if (d < 0) d += 360.0
    return d
}

fun norm2pi(a: Double): Double {
    var r = a % TAU
    if (r < 0) r += TAU
    return r
}

fun angleAt(c: PointD, p: PointD) = atan2(p.y - c.y, p.x - c.x)

data class Box(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
    fun contains(p: PointD) = p.x >= x0 && p.x <= x1 && p.y >= y0 && p.y <= y1
}

fun boxOf(a: PointD, b: PointD) = Box(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))

// ---------------------------------------------------------------- curves

sealed class Curve
data class SegC(val a: PointD, val b: PointD) : Curve()
data class ArcC(val c: PointD, val r: Double, val a0: Double, val a1: Double) : Curve()
data class CircC(val c: PointD, val r: Double) : Curve()
/** Ellipse / elliptical arc, see Ellipse.kt (t0 == t1: the whole ellipse). */
data class EllC(val c: PointD, val a: PointD, val ratio: Double, val t0: Double, val t1: Double) : Curve()

fun sweepOf(a0: Double, a1: Double): Double {
    val s = norm2pi(a1 - a0)
    return if (s < 1e-12) TAU else s
}

fun onArc(a0: Double, a1: Double, ang: Double, tol: Double = 1e-9): Boolean {
    val d = norm2pi(ang - a0)
    return d <= sweepOf(a0, a1) + tol || d >= TAU - tol
}

fun arcPt(c: ArcC, ang: Double) = PointD(c.c.x + c.r * cos(ang), c.c.y + c.r * sin(ang))
fun pointOnCircle(c: PointD, r: Double, ang: Double) = PointD(c.x + r * cos(ang), c.y + r * sin(ang))

fun polySegs(p: PolyS): List<SegC> {
    val n = p.pts.size
    if (n < 2) return emptyList()
    val m = if (p.closed) n else n - 1
    return (0 until m).map { SegC(p.pts[it], p.pts[(it + 1) % n]) }
}

// ---------------------------------------------------------------- text metrics
// Text is drawn in a monospace font (advance = 0.6 em), so these estimates match what is on screen.

const val TEXT_CAP_RATIO = 0.72
fun textFont(h: Double) = h / TEXT_CAP_RATIO
fun textCharW(h: Double) = 0.6 * textFont(h)
/** Distance between baselines of consecutive lines. */
fun textStep(h: Double) = 1.2 * textFont(h)
fun textLines(t: TextS): List<String> = t.text.split('\n')
fun textWidth(t: TextS): Double = max(1, textLines(t).maxOf { it.length }) * textCharW(t.height)

/** The text's bounding rectangle (rotated with the text), counter-clockwise from the lower left. */
fun textCorners(t: TextS): List<PointD> {
    val w = textWidth(t)
    val n = textLines(t).size
    val x0 = -w * t.align / 2.0
    val y0 = -(n - 1) * textStep(t.height) - 0.2 * textFont(t.height)
    val y1 = t.height
    val c = cos(t.rot); val s = sin(t.rot)
    fun m(x: Double, y: Double) = PointD(t.pos.x + x * c - y * s, t.pos.y + x * s + y * c)
    return listOf(m(x0, y0), m(x0 + w, y0), m(x0 + w, y1), m(x0, y1))
}

fun textBoxSegs(t: TextS): List<SegC> { val c = textCorners(t); return List(4) { SegC(c[it], c[(it + 1) % 4]) } }

/** Distance from [p] to the text rectangle; 0 anywhere inside it (so a tap on the text itself selects it). */
fun textHitDist(t: TextS, p: PointD): Double {
    val w = textWidth(t)
    val n = textLines(t).size
    val c = cos(t.rot); val s = sin(t.rot)
    val dx = p.x - t.pos.x; val dy = p.y - t.pos.y
    val lx = dx * c + dy * s
    val ly = -dx * s + dy * c
    val x0 = -w * t.align / 2.0
    val y0 = -(n - 1) * textStep(t.height) - 0.2 * textFont(t.height)
    val cx = lx.coerceIn(x0, x0 + w)
    val cy = ly.coerceIn(y0, t.height)
    return hypot(lx - cx, ly - cy)
}

fun curvesOf(s: Shape): List<Curve> = when (s) {
    is LineS -> listOf(SegC(s.a, s.b))
    is CircleS -> listOf(CircC(s.c, s.r))
    is ArcS -> listOf(ArcC(s.c, s.r, s.a0, s.a1))
    is PolyS -> polyCurves(s)
    is DimS -> emptyList()
    is TextS -> emptyList()
    is PointS -> emptyList()
    is RayS -> listOf(SegC(s.o, s.o + s.d * XREACH))
    is XLineS -> listOf(SegC(s.o - s.d * XREACH, s.o + s.d * XREACH))
    is EllipseS -> listOf(s.toCurve())
    is HatchS -> emptyList()               // a hatch is not an edge: no snaps, no cutting edge
    is SplineS -> listOf(SplC(s.sp))
}

/**
 * Rays and construction lines are unbounded. Everywhere that works on curves they are stood in for by a segment this long
 * (the same trick `rayHits` already used); the places that must NOT see that length (zoom extents, window selection,
 * snapping to ends / midpoints, the renderer) use [isInfinite] and handle them explicitly.
 */
const val XREACH = 1e7
fun isInfinite(s: Shape) = s is RayS || s is XLineS

fun intersect(c1: Curve, c2: Curve): List<PointD> = when {
    c1 is SplC || c2 is SplC -> splIntersect(c1, c2)
    c1 is EllC || c2 is EllC -> ellIntersect(c1, c2)
    c1 is SegC && c2 is SegC -> segSeg(c1, c2)
    c1 is SegC -> segRound(c1, c2)
    c2 is SegC -> segRound(c2, c1)
    else -> roundRound(c1, c2)
}

private fun segSeg(s: SegC, t: SegC): List<PointD> {
    val d1 = s.b - s.a
    val d2 = t.b - t.a
    val den = d1.cross(d2)
    if (abs(den) < 1e-12) return emptyList()
    val w = t.a - s.a
    val u = w.cross(d2) / den
    val v = w.cross(d1) / den
    val e = 1e-9
    return if (u >= -e && u <= 1 + e && v >= -e && v <= 1 + e) listOf(s.a + d1 * u) else emptyList()
}

private fun centerRadius(c: Curve): Pair<PointD, Double> = when (c) {
    is ArcC -> Pair(c.c, c.r)
    is CircC -> Pair(c.c, c.r)
    is SegC -> Pair(c.a, 0.0)
    is EllC -> Pair(c.c, 0.0)
    is SplC -> Pair(c.d.ctrl[0], 0.0)
}

private fun onCurveArc(c: Curve, p: PointD): Boolean =
    c !is ArcC || onArc(c.a0, c.a1, atan2(p.y - c.c.y, p.x - c.c.x), 1e-7)

private fun segRound(s: SegC, o: Curve): List<PointD> {
    if (o is SegC) return emptyList()
    val (c, r) = centerRadius(o)
    val d = s.b - s.a
    val f = s.a - c
    val qa = d.dot(d)
    if (qa < 1e-18) return emptyList()
    val qb = 2 * f.dot(d)
    val qc = f.dot(f) - r * r
    val disc = qb * qb - 4 * qa * qc
    if (disc < 0) return emptyList()
    val sq = sqrt(disc)
    val ts = if (sq < 1e-9) listOf(-qb / (2 * qa)) else listOf((-qb - sq) / (2 * qa), (-qb + sq) / (2 * qa))
    return ts.filter { it >= -1e-9 && it <= 1 + 1e-9 }
        .map { s.a + d * it }
        .filter { onCurveArc(o, it) }
}

private fun roundRound(a: Curve, b: Curve): List<PointD> {
    val (c1, r1) = centerRadius(a)
    val (c2, r2) = centerRadius(b)
    val d = c1.dist(c2)
    if (d < 1e-12 || d > r1 + r2 + 1e-9 || d < abs(r1 - r2) - 1e-9) return emptyList()
    val x = (d * d + r1 * r1 - r2 * r2) / (2 * d)
    val h2 = r1 * r1 - x * x
    val h = if (h2 <= 0) 0.0 else sqrt(h2)
    val ux = (c2 - c1) * (1 / d)
    val mid = c1 + ux * x
    val nrm = PointD(-ux.y, ux.x)
    val pts = if (h < 1e-9) listOf(mid) else listOf(mid + nrm * h, mid - nrm * h)
    return pts.filter { onCurveArc(a, it) && onCurveArc(b, it) }
}

fun nearestOn(c: Curve, p: PointD): PointD = when (c) {
    is EllC -> ellNearest(c, p)
    is SplC -> splNearest(c, p)
    is SegC -> {
        val d = c.b - c.a
        val l2 = d.dot(d)
        if (l2 == 0.0) c.a else c.a + d * ((p - c.a).dot(d) / l2).coerceIn(0.0, 1.0)
    }
    is CircC -> {
        val v = p - c.c
        if (v.len() < 1e-12) PointD(c.c.x + c.r, c.c.y) else c.c + v.unit() * c.r
    }
    is ArcC -> {
        val ang = atan2(p.y - c.c.y, p.x - c.c.x)
        if (onArc(c.a0, c.a1, ang)) {
            val v = p - c.c
            if (v.len() < 1e-12) arcPt(c, c.a0) else c.c + v.unit() * c.r
        } else {
            val s = arcPt(c, c.a0)
            val e = arcPt(c, c.a1)
            if (p.dist(s) <= p.dist(e)) s else e
        }
    }
}

fun distTo(c: Curve, p: PointD) = p.dist(nearestOn(c, p))

/** Distances t>0 along ray o + d*t (d = unit) where the ray meets curve c. */
fun rayHits(c: Curve, o: PointD, d: PointD): List<Double> {
    val ray = SegC(o, o + d * 1e7)
    return intersect(ray, c).map { (it - o).dot(d) }.filter { it > 1e-7 }
}

fun tessellate(c: Curve): List<SegC> = when (c) {
    is SegC -> listOf(c)
    is CircC -> arcSegs(c.c, c.r, 0.0, TAU)
    is ArcC -> arcSegs(c.c, c.r, c.a0, sweepOf(c.a0, c.a1))
    is EllC -> ellTess(c)
    is SplC -> c.d.flatSegs
}

private fun arcSegs(cn: PointD, r: Double, a0: Double, sw: Double): List<SegC> {
    val n = max(6, ceil(sw / (TAU / 72)).toInt())
    return (0 until n).map { i ->
        SegC(pointOnCircle(cn, r, a0 + sw * i / n), pointOnCircle(cn, r, a0 + sw * (i + 1) / n))
    }
}

// ---------------------------------------------------------------- dimensions

class DimGeom(val p1: PointD, val p2: PointD, val value: Double, val ang: Double)

fun dimGeom(d: DimS): DimGeom = when (d.kind) {
    DimKind.HORIZONTAL -> DimGeom(PointD(d.a.x, d.loc.y), PointD(d.b.x, d.loc.y), abs(d.b.x - d.a.x), 0.0)
    DimKind.VERTICAL -> DimGeom(PointD(d.loc.x, d.a.y), PointD(d.loc.x, d.b.y), abs(d.b.y - d.a.y), PI / 2)
    DimKind.ALIGNED -> {
        val v = d.b - d.a
        val l = v.len()
        val u = if (l < 1e-12) PointD(1.0, 0.0) else v * (1 / l)
        val n = PointD(-u.y, u.x)
        val off = (d.loc - d.a).dot(n)
        DimGeom(d.a + n * off, d.b + n * off, l, atan2(u.y, u.x))
    }
    DimKind.RADIUS, DimKind.DIAMETER, DimKind.ANGULAR -> DimGeom(d.a, d.b, d.a.dist(d.b), atan2(d.b.y - d.a.y, d.b.x - d.a.x))
}

fun normTextAng(a: Double): Double {
    var r = a
    while (r > PI / 2 + 1e-9) r -= PI
    while (r <= -PI / 2 + 1e-9) r += PI
    return r
}

fun dimTextCenter(d: DimS): PointD = dimLayout(d).textPos

fun autoKind(a: PointD, b: PointD, loc: PointD): DimKind {
    val mx = (a.x + b.x) / 2
    val my = (a.y + b.y) / 2
    return if (abs(loc.y - my) >= abs(loc.x - mx)) DimKind.HORIZONTAL else DimKind.VERTICAL
}

fun dimSegs(d: DimS): List<SegC> = dimAllSegs(dimLayout(d))

// ---------------------------------------------------------------- shape queries

fun hitDist(s: Shape, p: PointD, tol: Double = 0.0): Double = when (s) {
    is HatchS -> hatchHitDist(s, p, tol)
    is PointS -> s.p.dist(p)
    is TextS -> textHitDist(s, p)
    is DimS -> min(
        dimSegs(s).minOfOrNull { distTo(it, p) } ?: Double.MAX_VALUE,
        dimTextCenter(s).dist(p)
    )
    else -> curvesOf(s).minOfOrNull { distTo(it, p) } ?: Double.MAX_VALUE
}

private fun shapeSegs(s: Shape): List<SegC> =
    when (s) { is DimS -> dimSegs(s); is TextS -> textBoxSegs(s); is HatchS -> hatchSegs(s); else -> curvesOf(s).flatMap { tessellate(it) } }

/** True if the polyline [fence] (2 or more points) crosses or touches the shape's outline (fence selection). */
fun crossesPath(s: Shape, fence: List<PointD>): Boolean {
    if (fence.size < 2) return false
    val segs = shapeSegs(s)
    for (i in 0 until fence.size - 1) {
        val f = SegC(fence[i], fence[i + 1])
        if (f.a.dist(f.b) < 1e-12) continue
        if (s is PointS && distTo(f, s.p) <= 1e-9) return true
        for (t in segs) if (intersect(f, t).isNotEmpty()) return true
    }
    // a fence that starts or ends inside a text box still selects the text (its outline is not crossed)
    if (s is TextS && fence.any { textHitDist(s, it) <= 1e-9 }) return true
    return false
}

fun bboxOf(s: Shape): Box {
    val pts = ArrayList<PointD>()
    // a point is its own box; a ray / construction line counts only by its base point (zoom extents ignores the infinite part)
    if (s is EllipseS) return ellBox(s)
    if (s is HatchS) return hatchBox(s)
    when (s) { is PointS -> pts += s.p; is RayS -> pts += s.o; is XLineS -> pts += s.o; else -> for (t in shapeSegs(s)) { pts += t.a; pts += t.b } }
    if (s is DimS) pts += dimTextCenter(s)
    if (pts.isEmpty()) return Box(0.0, 0.0, 0.0, 0.0)
    return Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

fun insideBox(s: Shape, r: Box): Boolean {
    if (isInfinite(s)) return false                      // a window can never contain something unbounded
    val b = bboxOf(s)
    return b.x0 >= r.x0 && b.x1 <= r.x1 && b.y0 >= r.y0 && b.y1 <= r.y1
}

private fun segHitsBox(t: SegC, r: Box): Boolean {
    if (r.contains(t.a) || r.contains(t.b)) return true
    val c = listOf(PointD(r.x0, r.y0), PointD(r.x1, r.y0), PointD(r.x1, r.y1), PointD(r.x0, r.y1))
    for (i in 0 until 4) if (intersect(t, SegC(c[i], c[(i + 1) % 4])).isNotEmpty()) return true
    return false
}

fun crossesBox(s: Shape, r: Box): Boolean {
    if (s is PointS) return r.contains(s.p)
    if (s is HatchS) return hatchSegs(s).any { segHitsBox(it, r) } || hatchContains(s, PointD(r.x0, r.y0))
    for (t in shapeSegs(s)) if (segHitsBox(t, r)) return true
    if (s is DimS && r.contains(dimTextCenter(s))) return true
    if (s is TextS && textHitDist(s, PointD((r.x0 + r.x1) / 2, (r.y0 + r.y1) / 2)) <= 1e-9) return true   // window entirely inside the text
    return false
}

fun rectPoly(a: PointD, b: PointD, layer: String) =
    PolyS(listOf(a, PointD(b.x, a.y), b, PointD(a.x, b.y)), true, layer)

fun arcFrom3(p1: PointD, p2: PointD, p3: PointD, layer: String): ArcS? {
    val ax = p1.x; val ay = p1.y
    val bx = p2.x; val by = p2.y
    val cx = p3.x; val cy = p3.y
    val d = 2 * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
    if (abs(d) < 1e-12) return null
    val a2 = ax * ax + ay * ay
    val b2 = bx * bx + by * by
    val c2 = cx * cx + cy * cy
    val ux = (a2 * (by - cy) + b2 * (cy - ay) + c2 * (ay - by)) / d
    val uy = (a2 * (cx - bx) + b2 * (ax - cx) + c2 * (bx - ax)) / d
    val c = PointD(ux, uy)
    val r = c.dist(p1)
    val ccw = (p2 - p1).cross(p3 - p2) > 0
    val s = angleAt(c, p1)
    val e = angleAt(c, p3)
    return if (ccw) ArcS(c, r, s, e, layer) else ArcS(c, r, e, s, layer)
}


private val PLAIN_NUMBER = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")

/** Strict number parsing for everything the user types: rejects NaN, Infinity, hex, "5f"/"5d" suffixes and overflow (1e999). */
fun String.toNum(): Double? {
    val t = trim()
    if (!PLAIN_NUMBER.matches(t)) return null
    return t.toDoubleOrNull()?.takeIf { it.isFinite() }
}
