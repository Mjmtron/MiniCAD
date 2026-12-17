package com.example.minicad

import kotlin.math.*

/**
 * Ellipse maths. An ellipse is P(t) = c + a cos t + rot90(a) * ratio * sin t, with [a] the vector from the centre to the end of the
 * major axis and 0 < ratio <= 1. An arc runs counter-clockwise in the PARAMETER t (the DXF convention); t0 == t1 means the full ellipse.
 * In the "unit circle" coordinates of [EllFrame.local] the ellipse is the unit circle and t is the ordinary angle.
 */
class EllFrame(val c: PointD, val u: PointD, val v: PointD, val A: Double, val B: Double) {
    fun point(t: Double) = c + u * (A * cos(t)) + v * (B * sin(t))
    /** Unit-circle coordinates of [p]. */
    fun local(p: PointD): PointD { val d = p - c; return PointD(d.dot(u) / A, d.dot(v) / B) }
    fun paramOf(p: PointD): Double { val l = local(p); return atan2(l.y, l.x) }
    fun back(l: PointD) = c + u * (A * l.x) + v * (B * l.y)
}

fun ellFrame(c: PointD, a: PointD, ratio: Double): EllFrame {
    val u = a.unit()
    return EllFrame(c, u, PointD(-u.y, u.x), a.len(), a.len() * ratio)
}
fun ellFrame(e: EllipseS) = ellFrame(e.c, e.a, e.ratio)
fun ellFrame(e: EllC) = ellFrame(e.c, e.a, e.ratio)

fun EllipseS.isFull(): Boolean = abs(t1 - t0) < 1e-12 || abs(abs(t1 - t0) - TAU) < 1e-12
fun EllipseS.sweep(): Double = if (isFull()) TAU else sweepOf(t0, t1)
fun EllipseS.startPoint(): PointD = ellFrame(this).point(t0)
fun EllipseS.endPoint(): PointD = ellFrame(this).point(t1)
fun EllipseS.toCurve() = EllC(c, a, ratio, t0, if (isFull()) t0 else t1)
fun EllC.sweep(): Double = if (abs(t1 - t0) < 1e-12) TAU else sweepOf(t0, t1)
fun EllC.isFull(): Boolean = abs(t1 - t0) < 1e-12

/** Exact length of the ellipse / arc (Simpson on the arc-length integrand; 4096 steps is far below display precision). */
fun ellLength(A: Double, B: Double, t0: Double, sweep: Double): Double {
    val n = 4096
    val h = sweep / n
    fun f(t: Double) = sqrt(A * A * sin(t) * sin(t) + B * B * cos(t) * cos(t))
    var s = f(t0) + f(t0 + sweep)
    for (i in 1 until n) s += f(t0 + h * i) * if (i % 2 == 1) 4 else 2
    return s * h / 3
}
fun ellipseLength(e: EllipseS): Double { val f = ellFrame(e); return ellLength(f.A, f.B, e.t0, e.sweep()) }
fun ellipseArea(e: EllipseS): Double? { val f = ellFrame(e); return if (e.isFull()) PI * f.A * f.B else null }

/** Parameter positions 0..sweep -> points, [n] segments. */
fun ellTessN(e: EllC, n: Int): List<SegC> {
    val f = ellFrame(e)
    val sw = e.sweep()
    return (0 until n).map { SegC(f.point(e.t0 + sw * it / n), f.point(e.t0 + sw * (it + 1) / n)) }
}
fun ellTess(e: EllC): List<SegC> = ellTessN(e, max(48, ceil(e.sweep() / (TAU / 360)).toInt()))

private fun onEllArc(e: EllC, t: Double, tol: Double = 1e-7): Boolean {
    if (e.isFull()) return true
    val d = norm2pi(t - e.t0)
    return d <= e.sweep() + tol || d >= TAU - tol
}

/** Exact bounding box: the four axis extremes of the full ellipse, restricted to the arc, plus the arc's ends. */
fun ellBox(e: EllipseS): Box {
    val f = ellFrame(e)
    val pts = ArrayList<PointD>()
    val ec = e.toCurve()
    if (!e.isFull()) { pts += f.point(e.t0); pts += f.point(e.t1) }
    val tx = atan2(f.B * f.v.x, f.A * f.u.x)
    val ty = atan2(f.B * f.v.y, f.A * f.u.y)
    for (t in listOf(tx, tx + PI, ty, ty + PI)) if (onEllArc(ec, t, 1e-12)) pts += f.point(t)
    return Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

/** Nearest point of the ellipse / arc to [p]: coarse scan, then golden-section refinement; the arc's ends are candidates too. */
fun ellNearest(e: EllC, p: PointD): PointD {
    val f = ellFrame(e)
    val sw = e.sweep()
    val n = 360
    fun d2(t: Double) = f.point(t).let { (it.x - p.x) * (it.x - p.x) + (it.y - p.y) * (it.y - p.y) }
    val vs = DoubleArray(n + 1) { d2(e.t0 + sw * it / n) }
    val g = (sqrt(5.0) - 1) / 2
    var best: PointD? = null
    var bestD = Double.MAX_VALUE
    // refine EVERY local minimum of the coarse scan (two basins can differ by less than the scan resolves), keep the best
    for (i in 0..n) {
        val prev = if (i > 0) vs[i - 1] else if (e.isFull()) vs[n - 1] else Double.MAX_VALUE
        val next = if (i < n) vs[i + 1] else if (e.isFull()) vs[1] else Double.MAX_VALUE
        if (vs[i] > prev || vs[i] > next) continue
        // a full ellipse is periodic, so its window may wrap; an arc's window must stay inside the arc
        var lo = e.t0 + sw * (if (e.isFull()) i - 1 else max(0, i - 1)) / n
        var hi = e.t0 + sw * (if (e.isFull()) i + 1 else min(n, i + 1)) / n
        repeat(80) {
            val m1 = hi - g * (hi - lo); val m2 = lo + g * (hi - lo)
            if (d2(m1) < d2(m2)) hi = m2 else lo = m1
        }
        val q = f.point((lo + hi) / 2)
        val dq = q.dist(p)
        if (dq < bestD) { bestD = dq; best = q }
    }
    var res = best ?: f.point(e.t0)
    if (!e.isFull()) for (t in listOf(e.t0, e.t0 + sw)) { val q = f.point(t); if (q.dist(p) < res.dist(p)) res = q }
    return res
}

internal fun implicitOf(o: Curve): ((PointD) -> Double)? = when (o) {
    is CircC -> { q -> q.dist(o.c) - o.r }
    is ArcC -> { q -> q.dist(o.c) - o.r }
    is EllC -> { val fr = ellFrame(o); { q -> fr.local(q).let { hypot(it.x, it.y) } - 1.0 } }
    is SegC -> null
    is SplC -> null
}

internal fun onOther(o: Curve, p: PointD): Boolean = when (o) {
    is ArcC -> onArc(o.a0, o.a1, atan2(p.y - o.c.y, p.x - o.c.x), 1e-7)
    is EllC -> onEllArc(o, ellFrame(o).paramOf(p))
    else -> true
}

/** Intersections of an ellipse with a segment (exact, in unit-circle coordinates), or with a circle / arc / ellipse (scan + bisection). */
fun ellIntersect(c1: Curve, c2: Curve): List<PointD> {
    val e: EllC; val o: Curve
    if (c1 is EllC) { e = c1; o = c2 } else { e = c2 as EllC; o = c1 }
    val f = ellFrame(e)
    if (o is SegC) {
        val p0 = f.local(o.a); val p1 = f.local(o.b)
        val d = p1 - p0
        val qa = d.dot(d)
        if (qa < 1e-24) return emptyList()
        val s0 = -(p0.dot(d)) / qa                    // closest approach to the centre: no cancellation even for a 1e7-long segment
        val m = p0 + d * s0
        val h2 = 1.0 - m.dot(m)
        if (h2 < -1e-12) return emptyList()
        val h = if (h2 <= 0) 0.0 else sqrt(h2 / qa)
        val ss = if (h * sqrt(qa) < 1e-9) listOf(s0) else listOf(s0 - h, s0 + h)
        return ss.filter { it >= -1e-9 && it <= 1 + 1e-9 }
            .map { o.a + (o.b - o.a) * it }
            .filter { onEllArc(e, f.paramOf(it)) }
    }
    val g = implicitOf(o) ?: return emptyList()
    val sw = e.sweep()
    val n = 720
    val ts = DoubleArray(n + 1) { e.t0 + sw * it / n }
    val vs = DoubleArray(n + 1) { g(f.point(ts[it])) }
    val hits = ArrayList<PointD>()
    fun add(t: Double) { val p = f.point(t); if (onOther(o, p) && hits.none { it.dist(p) < 1e-7 }) hits += p }
    for (i in 0 until n) {
        val a = vs[i]; val b = vs[i + 1]
        if (a == 0.0) { add(ts[i]); continue }
        if (a * b < 0) {
            var lo = ts[i]; var hi = ts[i + 1]; var flo = a
            repeat(70) { val mid = (lo + hi) / 2; val fm = g(f.point(mid)); if (fm == 0.0) { lo = mid; hi = mid } else if (flo * fm < 0) hi = mid else { lo = mid; flo = fm } }
            add((lo + hi) / 2)
        }
    }
    if (vs[n] == 0.0 && !e.isFull()) add(ts[n])
    // tangent contact: a minimum of |g| that never changes sign (every sample is a candidate: a full ellipse wraps around, an arc is clamped at its ends)
    val full = e.isFull()
    for (i in 0..(if (full) n - 1 else n)) {
        val a = abs(vs[i]); if (a > 0.05 * (f.A + f.B)) continue
        val prev: Double? = if (i > 0) vs[i - 1] else if (full) vs[n - 1] else null
        val next: Double? = if (i < n) vs[i + 1] else null
        if (prev != null && (a > abs(prev) || prev * vs[i] <= 0)) continue
        if (next != null && (a > abs(next) || vs[i] * next <= 0)) continue
        var lo = e.t0 + sw * (if (full) i - 1 else max(0, i - 1)) / n
        var hi = e.t0 + sw * (if (full) i + 1 else min(n, i + 1)) / n
        val gr = (sqrt(5.0) - 1) / 2
        repeat(80) { val m1 = hi - gr * (hi - lo); val m2 = lo + gr * (hi - lo); if (abs(g(f.point(m1))) < abs(g(f.point(m2)))) hi = m2 else lo = m1 }
        val tm = (lo + hi) / 2
        if (abs(g(f.point(tm))) < 1e-9 * max(1.0, f.A)) add(tm)
    }
    return hits
}
