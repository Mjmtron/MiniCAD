package com.example.minicad

import kotlin.math.*

/**
 * A (possibly rational) B-spline: [deg]ree, [ctrl] control points, optional positive [weights] (NURBS), non-decreasing [knots]
 * (count = ctrl + deg + 1). The curve is defined on [u0, u1] = [knots[deg], knots[n]] and is evaluated exactly with de Boor's algorithm.
 * Unclamped / periodic knot vectors from DXF files work the same way.
 */
class SplineData(val deg: Int, val ctrl: List<PointD>, val weights: List<Double>?, val knots: List<Double>) {
    val n: Int get() = ctrl.size
    val u0: Double get() = knots[deg]
    val u1: Double get() = knots[n]

    /** Null when the data describe a usable curve, else the reason (used for imported files). */
    fun problem(): String? {
        if (deg < 1 || deg > 10) return "degree $deg is not supported"
        if (ctrl.size < deg + 1) return "too few control points for degree $deg"
        if (ctrl.size > 100000) return "too many control points"
        if (knots.size != ctrl.size + deg + 1) return "knot count does not match the control points"
        if (knots.any { !it.isFinite() } || ctrl.any { !it.x.isFinite() || !it.y.isFinite() }) return "non-finite numbers"
        for (i in 1 until knots.size) if (knots[i] < knots[i - 1]) return "knots decrease"
        if (!(knots[n] > knots[deg])) return "empty parameter range"
        if (weights != null && (weights.size != ctrl.size || weights.any { !(it > 0) || !it.isFinite() })) return "weights are not positive numbers, one per control point"
        return null
    }

    private fun span(u: Double): Int {
        // the last non-empty knot span that contains u (u == u1 belongs to the last one)
        if (u >= knots[n]) { var k = n - 1; while (k > deg && knots[k] >= knots[k + 1]) k--; return k }
        var lo = deg; var hi = n
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (u >= knots[mid]) lo = mid else hi = mid }
        return lo
    }

    fun eval(u0_: Double): PointD {
        val u = u0_.coerceIn(u0, u1)
        val k = span(u)
        val d = Array(deg + 1) { j -> val i = k - deg + j; val w = weights?.get(i) ?: 1.0; doubleArrayOf(ctrl[i].x * w, ctrl[i].y * w, w) }
        for (r in 1..deg) for (j in deg downTo r) {
            val i = k - deg + j
            val den = knots[i + deg - r + 1] - knots[i]
            val a = if (den == 0.0) 0.0 else (u - knots[i]) / den
            for (c in 0..2) d[j][c] = (1 - a) * d[j - 1][c] + a * d[j][c]
        }
        return PointD(d[deg][0] / d[deg][2], d[deg][1] / d[deg][2])
    }

    /** First derivative: second-order central difference inside the domain, second-order one-sided (3 points) near its ends. */
    fun deriv(u: Double): PointD {
        val h = (u1 - u0) * 1e-5
        return when {
            u - h < u0 -> (eval(u0) * -3.0 + eval(u0 + h) * 4.0 - eval(u0 + 2 * h)) * (1.0 / (2 * h))
            u + h > u1 -> (eval(u1) * 3.0 - eval(u1 - h) * 4.0 + eval(u1 - 2 * h)) * (1.0 / (2 * h))
            else -> (eval(u + h) - eval(u - h)) * (1.0 / (2 * h))
        }
    }

    /** Distance between the extreme control points: the size that tolerances are relative to. */
    val size: Double by lazy {
        val x0 = ctrl.minOf { it.x }; val x1 = ctrl.maxOf { it.x }; val y0 = ctrl.minOf { it.y }; val y1 = ctrl.maxOf { it.y }
        max(1e-9, hypot(x1 - x0, y1 - y0))
    }

    /** Adaptive flattening: parameters and points such that no chord is more than about 2e-6 of the size away from the curve. */
    val flat: List<Pair<Double, PointD>> by lazy {
        val tol = max(1e-12, 2e-6 * size)
        val out = ArrayList<Pair<Double, PointD>>()
        out += u0 to eval(u0)
        fun dev(a: PointD, b: PointD, p: PointD): Double {
            val d = b - a; val l = d.len()
            return if (l < 1e-300) p.dist(a) else abs((p - a).cross(d)) / l
        }
        fun rec(ua: Double, pa: PointD, ub: Double, pb: PointD, depth: Int) {
            val um = (ua + ub) / 2; val pm = eval(um)
            val uq = (ua + um) / 2; val pq = eval(uq)
            val ur = (um + ub) / 2; val pr = eval(ur)
            val e = max(dev(pa, pb, pm), max(dev(pa, pb, pq), dev(pa, pb, pr)))
            if (depth < 3 || (e > tol && depth < 18)) { rec(ua, pa, um, pm, depth + 1); rec(um, pm, ub, pb, depth + 1) }
            else out += ub to pb
        }
        for (i in deg until n) if (knots[i + 1] > knots[i]) rec(knots[i], eval(knots[i]), knots[i + 1], eval(knots[i + 1]), 0)
        out
    }
    val flatPoints: List<PointD> get() = flat.map { it.second }
    val flatSegs: List<SegC> by lazy { List(flat.size - 1) { SegC(flat[it].second, flat[it + 1].second) } }
    fun length(): Double = flatSegs.sumOf { it.a.dist(it.b) }
    fun start(): PointD = eval(u0)
    fun end(): PointD = eval(u1)

    fun mapped(f: (PointD) -> PointD) = SplineData(deg, ctrl.map(f), weights, knots)
    override fun toString() = "SplineData(deg=$deg, ctrl=$ctrl, weights=$weights, knots=$knots)"
}

class SplC(val d: SplineData) : Curve()

// ------------------------------------------------------------------ building splines

fun dedupePoints(points: List<PointD>): List<PointD> { val pts = ArrayList<PointD>(); for (p in points) if (pts.isEmpty() || pts.last().dist(p) > 1e-12) pts += p; return pts }

/** Control-vertex spline: clamped uniform knots, degree 3 (lower when there are fewer than 4 points). Null for fewer than 2 distinct points. */
fun splineFromCV(points: List<PointD>, degree: Int = 3): SplineData? {
    val pts = dedupePoints(points)
    if (pts.size < 2) return null
    val p = min(degree, pts.size - 1)
    val n = pts.size
    val knots = ArrayList<Double>()
    repeat(p + 1) { knots += 0.0 }
    for (i in 1..(n - p - 1)) knots += i.toDouble() / (n - p)
    repeat(p + 1) { knots += 1.0 }
    return SplineData(p, pts, null, knots)
}

private fun basisAt(U: DoubleArray, p: Int, n: Int, u: Double): Pair<Int, DoubleArray> {
    var span: Int
    if (u >= U[n + 1]) span = n else {
        var lo = p; var hi = n + 1
        while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (u >= U[mid]) lo = mid else hi = mid }
        span = lo
    }
    val N = DoubleArray(p + 1); val left = DoubleArray(p + 1); val right = DoubleArray(p + 1)
    N[0] = 1.0
    for (j in 1..p) {
        left[j] = u - U[span + 1 - j]; right[j] = U[span + j] - u
        var saved = 0.0
        for (r in 0 until j) { val temp = N[r] / (right[r + 1] + left[j - r]); N[r] = saved + right[r + 1] * temp; saved = left[j - r] * temp }
        N[j] = saved
    }
    return span to N
}

/**
 * Interpolating spline through the fit points (chord-length parameters, knots by averaging, cubic - lower for fewer points); the curve
 * passes exactly through every point. Null for fewer than 2 distinct points, more than 400, or a singular system.
 */
fun splineThrough(fit: List<PointD>): SplineData? {
    val pts = dedupePoints(fit)
    val m = pts.size
    if (m < 2 || m > 400) return null
    val p = min(3, m - 1); val n = m - 1
    val t = DoubleArray(m)
    var total = 0.0
    for (k in 1 until m) total += pts[k].dist(pts[k - 1])
    if (!(total > 0)) return null
    for (k in 1 until m) t[k] = t[k - 1] + pts[k].dist(pts[k - 1]) / total
    t[n] = 1.0
    val U = DoubleArray(m + p + 1)
    for (i in 0..p) U[m + p - i] = 1.0
    for (j in 1..(n - p)) { var s = 0.0; for (i in j until j + p) s += t[i]; U[j + p] = s / p }
    val A = Array(m) { DoubleArray(m + 2) }
    for (k in 0 until m) {
        val (span, N) = basisAt(U, p, n, t[k])
        for (i in 0..p) A[k][span - p + i] = N[i]
        A[k][m] = pts[k].x; A[k][m + 1] = pts[k].y
    }
    for (c in 0 until m) {                                // Gaussian elimination with partial pivoting
        var piv = c
        for (r in c + 1 until m) if (abs(A[r][c]) > abs(A[piv][c])) piv = r
        if (abs(A[piv][c]) < 1e-13) return null
        val tmp = A[c]; A[c] = A[piv]; A[piv] = tmp
        for (r in c + 1 until m) {
            val f = A[r][c] / A[c][c]
            if (f != 0.0) for (k in c until m + 2) A[r][k] -= f * A[c][k]
        }
    }
    val xs = DoubleArray(m); val ys = DoubleArray(m)
    for (r in m - 1 downTo 0) {
        var sx = A[r][m]; var sy = A[r][m + 1]
        for (k in r + 1 until m) { sx -= A[r][k] * xs[k]; sy -= A[r][k] * ys[k] }
        xs[r] = sx / A[r][r]; ys[r] = sy / A[r][r]
    }
    val sd = SplineData(p, List(m) { PointD(xs[it], ys[it]) }, null, U.toList())
    return if (sd.problem() == null) sd else null
}

// ------------------------------------------------------------------ nearest point and intersections

/** Parameter of the point of the curve nearest to [p]: every local minimum of the flattened distances is refined (golden section) on the true curve. */
fun splParam(d: SplineData, p: PointD): Double {
    val fl = d.flat
    val v = DoubleArray(fl.size) { fl[it].second.dist(p) }
    var bestU = fl[0].first; var bestD = v[0]
    val g = (sqrt(5.0) - 1) / 2
    for (i in fl.indices) {
        val prev = if (i > 0) v[i - 1] else Double.MAX_VALUE
        val next = if (i < fl.size - 1) v[i + 1] else Double.MAX_VALUE
        if (v[i] > prev || v[i] > next) continue
        var lo = fl[max(0, i - 1)].first; var hi = fl[min(fl.size - 1, i + 1)].first
        repeat(70) {
            val m1 = hi - g * (hi - lo); val m2 = lo + g * (hi - lo)
            if (d.eval(m1).dist(p) < d.eval(m2).dist(p)) hi = m2 else lo = m1
        }
        val u = (lo + hi) / 2
        val dq = d.eval(u).dist(p)
        if (dq < bestD) { bestD = dq; bestU = u }
    }
    return bestU
}

/** Nearest point of the curve to [p]. */
fun splNearest(c: SplC, p: PointD): PointD = c.d.eval(splParam(c.d, p))

fun splineClosed(d: SplineData): Boolean = d.start().dist(d.end()) < 1e-9 * max(1.0, d.size)

// ------------------------------------------------------------------ exact splitting (knot insertion) and offset

private fun insertKnot(ch: MutableList<DoubleArray>, kn: MutableList<Double>, p: Int, u: Double) {
    val n = ch.size - 1
    var k = p
    while (k < n && kn[k + 1] <= u) k++
    val s = kn.count { it == u }
    val q = ArrayList<DoubleArray>()
    for (i in 0..k - p) q += ch[i]
    for (i in k - p + 1..k - s) { val a = (u - kn[i]) / (kn[i + p] - kn[i]); q += DoubleArray(3) { c -> a * ch[i][c] + (1 - a) * ch[i - 1][c] } }
    for (i in k - s..n) q += ch[i]
    kn.add(k + 1, u)
    ch.clear(); ch.addAll(q)
}

/**
 * Splits the curve at parameter [u0_] into two exact splines (Boehm knot insertion in homogeneous coordinates, so weights are handled):
 * the first covers [u0, u], the second [u, u1]. Null when u is not strictly inside the domain.
 */
fun splitSpline(d: SplineData, u0_: Double): Pair<SplineData, SplineData>? {
    val range = d.u1 - d.u0
    if (!(u0_ > d.u0 + 1e-12 * range && u0_ < d.u1 - 1e-12 * range)) return null
    val p = d.deg
    val u = d.knots.firstOrNull { abs(it - u0_) < 1e-12 * range } ?: u0_
    val ch = d.ctrl.indices.map { i -> val w = d.weights?.get(i) ?: 1.0; doubleArrayOf(d.ctrl[i].x * w, d.ctrl[i].y * w, w) }.toMutableList()
    val kn = d.knots.toMutableList()
    var s = kn.count { it == u }
    while (s < p + 1) { insertKnot(ch, kn, p, u); s++ }
    val a = kn.indexOfFirst { it == u }
    fun mk(r: IntRange, k: List<Double>) = SplineData(p, r.map { PointD(ch[it][0] / ch[it][2], ch[it][1] / ch[it][2]) }, if (d.weights != null) r.map { ch[it][2] } else null, k)
    val left = mk(0 until a, kn.subList(0, a + p + 1).toList())
    val right = mk(a until ch.size, kn.subList(a, kn.size).toList())
    return if (left.problem() == null && right.problem() == null) left to right else null
}

/** The part of the curve between the parameters [ua] < [ub] as an exact spline. */
fun subSpline(d: SplineData, ua: Double, ub: Double): SplineData? {
    val range = d.u1 - d.u0
    var cur = d
    if (ua > d.u0 + 1e-12 * range) cur = splitSpline(cur, ua)?.second ?: return null
    if (ub < d.u1 - 1e-12 * range) cur = splitSpline(cur, ub)?.first ?: return null
    return cur
}

/**
 * Offset curve of a spline, as an interpolating spline through points sampled on the exact offset (spaced along the flattened curve, denser at bends, doubled until the
 * result is within 1e-4 of the offset distance everywhere - or refused). Refused as well when the offset folds over itself (distance larger
 * than the local radius of curvature) or for a closed spline.
 */
fun offsetSpline(s: SplineS, dist: Double, side: PointD): SplineS? {
    val sd = s.sp
    if (splineClosed(sd) || !(dist > 0) || !dist.isFinite()) return null
    val us = splParam(sd, side)
    val t0 = sd.deriv(us)
    if (t0.len() < 1e-12) return null
    val sg = if ((side - sd.eval(us)).dot(PointD(-t0.y, t0.x)) >= 0) 1.0 else -1.0
    val fl = sd.flat
    /** Sample parameters: evenly spread over the flattened points, which are denser where the curve bends. */
    fun params(n: Int): List<Double> {
        val idx = (0..n).map { k -> (k.toLong() * (fl.size - 1) / n).toInt() }.distinct()
        return idx.map { fl[it].first }
    }
    fun off(u: Double): PointD? { val t = sd.deriv(u); val l = t.len(); return if (l < 1e-12) null else sd.eval(u) + PointD(-t.y, t.x) * (sg * dist / l) }
    val tol = 1e-4 * dist + 1e-6 * sd.size
    val orig = SplC(sd)
    var n = 24
    while (true) {
        val pts = ArrayList<PointD>()
        for (u in params(n)) pts += off(u) ?: return null
        val od = splineThrough(pts)
        if (od != null) {
            var ok = true
            for (k in 0..4 * n) { val q = od.eval(od.u0 + (od.u1 - od.u0) * k / (4 * n)); if (abs(distTo(orig, q) - dist) > tol) { ok = false; break } }
            if (ok) return SplineS(od, dedupePoints(pts), s.layer, props = s.props)
        }
        if (n >= 300) return null
        n = min(300, n * 2)
    }
}
/** Roots of g along the curve: sign changes between flattened samples refined by bisection on the TRUE curve, plus touching minima. */
private fun rootsOf(d: SplineData, g: (PointD) -> Double, tolTouch: Double): List<Double> {
    val fl = d.flat
    val vs = DoubleArray(fl.size) { g(fl[it].second) }
    val out = ArrayList<Double>()
    fun addU(u: Double) { if (out.none { abs(it - u) < 1e-10 * (d.u1 - d.u0) }) out += u }
    for (i in 0 until fl.size - 1) {
        val a = vs[i]; val b = vs[i + 1]
        if (a == 0.0) { addU(fl[i].first); continue }
        if (a * b < 0) {
            var lo = fl[i].first; var hi = fl[i + 1].first; var flo = a
            repeat(80) { val mid = (lo + hi) / 2; val fm = g(d.eval(mid)); if (fm == 0.0) { lo = mid; hi = mid } else if (flo * fm < 0) hi = mid else { lo = mid; flo = fm } }
            addU((lo + hi) / 2)
        }
    }
    if (vs.last() == 0.0) addU(fl.last().first)
    val gr = (sqrt(5.0) - 1) / 2
    for (i in fl.indices) {                              // touching without crossing
        val a = abs(vs[i]); if (a > 0.05 * d.size) continue
        val prev: Double? = if (i > 0) vs[i - 1] else null
        val next: Double? = if (i < fl.size - 1) vs[i + 1] else null
        if (prev != null && (a > abs(prev) || prev * vs[i] <= 0)) continue
        if (next != null && (a > abs(next) || vs[i] * next <= 0)) continue
        var lo = fl[max(0, i - 1)].first; var hi = fl[min(fl.size - 1, i + 1)].first
        repeat(80) { val m1 = hi - gr * (hi - lo); val m2 = lo + gr * (hi - lo); if (abs(g(d.eval(m1))) < abs(g(d.eval(m2)))) hi = m2 else lo = m1 }
        val um = (lo + hi) / 2
        if (abs(g(d.eval(um))) < tolTouch) addU(um)
    }
    return out
}

fun splIntersect(c1: Curve, c2: Curve): List<PointD> {
    val s = if (c1 is SplC) c1 else c2 as SplC
    val o = if (c1 is SplC) c2 else c1
    val d = s.d
    when (o) {
        is SegC -> {
            val dir = o.b - o.a
            val len = dir.len()
            if (len < 1e-12) return emptyList()
            val nrm = PointD(-dir.y, dir.x) * (1.0 / len)
            return rootsOf(d, { q -> (q - o.a).dot(nrm) }, 1e-9 * max(1.0, d.size))
                .map { d.eval(it) }
                .filter { q -> val t = (q - o.a).dot(dir) / (len * len); t >= -1e-9 && t <= 1 + 1e-9 }
        }
        is SplC -> return splSpl(d, o.d)
        else -> {
            val g = implicitOf(o) ?: return emptyList()
            return rootsOf(d, g, 1e-9 * max(1.0, d.size)).map { d.eval(it) }.filter { onOther(o, it) }
        }
    }
}

private fun splSpl(a: SplineData, b: SplineData): List<PointD> {
    val out = ArrayList<PointD>()
    val fa = a.flat; val fb = b.flat
    val scale = max(a.size, b.size)
    for (i in 0 until fa.size - 1) {
        val s1 = SegC(fa[i].second, fa[i + 1].second)
        val bx0 = min(s1.a.x, s1.b.x) - 1e-6 * scale; val bx1 = max(s1.a.x, s1.b.x) + 1e-6 * scale
        val by0 = min(s1.a.y, s1.b.y) - 1e-6 * scale; val by1 = max(s1.a.y, s1.b.y) + 1e-6 * scale
        for (j in 0 until fb.size - 1) {
            val s2 = SegC(fb[j].second, fb[j + 1].second)
            if (max(s2.a.x, s2.b.x) < bx0 || min(s2.a.x, s2.b.x) > bx1 || max(s2.a.y, s2.b.y) < by0 || min(s2.a.y, s2.b.y) > by1) continue
            val hit = intersect(s1, s2).firstOrNull() ?: continue
            // Newton on P_a(u) = P_b(v), started from the parameters implied by the crossing of the two chords
            var u = fa[i].first + (fa[i + 1].first - fa[i].first) * (hit - s1.a).dot(s1.b - s1.a) / max(1e-300, (s1.b - s1.a).dot(s1.b - s1.a))
            var v = fb[j].first + (fb[j + 1].first - fb[j].first) * (hit - s2.a).dot(s2.b - s2.a) / max(1e-300, (s2.b - s2.a).dot(s2.b - s2.a))
            var ok = false
            for (it in 0 until 40) {
                val pa = a.eval(u); val pb = b.eval(v)
                val f = pa - pb
                if (f.len() < 1e-12 * max(1.0, scale)) { ok = true; break }
                val da = a.deriv(u); val db = b.deriv(v)
                val det = da.cross(db * -1.0)
                if (abs(det) < 1e-300) break
                // solve da*du - db*dv = -f
                val du = (f * -1.0).cross(db * -1.0) / det
                val dv = da.cross(f * -1.0) / det
                u = (u + du).coerceIn(a.u0, a.u1); v = (v + dv).coerceIn(b.u0, b.u1)
            }
            if (!ok) { val pa = a.eval(u); val pb = b.eval(v); ok = pa.dist(pb) < 1e-9 * max(1.0, scale) }
            if (ok) { val p = (a.eval(u) + b.eval(v)) * 0.5; if (out.none { it.dist(p) < 1e-7 * max(1.0, scale) }) out += p }
        }
    }
    return out
}
