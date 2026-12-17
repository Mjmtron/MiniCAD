package com.example.minicad

import kotlin.math.*

/** Affine transform  p' = (a x + c y + tx , b x + d y + ty). Similarity only (uniform scale / rotate / mirror). */
class Xform(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) {
    fun ap(p: PointD) = PointD(a * p.x + c * p.y + tx, b * p.x + d * p.y + ty)
    val det: Double get() = a * d - b * c
    val k: Double get() = sqrt(abs(det))

    companion object {
        fun translate(dx: Double, dy: Double) = Xform(1.0, 0.0, 0.0, 1.0, dx, dy)
        fun rotate(base: PointD, ang: Double): Xform {
            val co = cos(ang); val si = sin(ang)
            return Xform(co, si, -si, co, base.x - (co * base.x - si * base.y), base.y - (si * base.x + co * base.y))
        }
        fun scale(base: PointD, k: Double) = Xform(k, 0.0, 0.0, k, base.x * (1 - k), base.y * (1 - k))
        fun mirror(p1: PointD, p2: PointD): Xform {
            val u = (p2 - p1).unit()
            val a = 2 * u.x * u.x - 1
            val b = 2 * u.x * u.y
            val d = 2 * u.y * u.y - 1
            return Xform(a, b, b, d, p1.x - (a * p1.x + b * p1.y), p1.y - (b * p1.x + d * p1.y))
        }
    }
}

fun Shape.xf(t: Xform): Shape = when (this) {
    is LineS -> copy(a = t.ap(a), b = t.ap(b))
    is PolyS -> copy(pts = pts.map { t.ap(it) }, bulges = if (t.det < 0) bulges?.map { 0.0 - it } else bulges)   // a mirror turns every arc the other way
    is CircleS -> copy(c = t.ap(c), r = r * t.k)
    is ArcS -> {
        val nc = t.ap(c)
        val ns = t.ap(pointOnCircle(c, r, a0))
        val ne = t.ap(pointOnCircle(c, r, a1))
        var n0 = angleAt(nc, ns)
        var n1 = angleAt(nc, ne)
        if (t.det < 0) { val tmp = n0; n0 = n1; n1 = tmp }
        copy(c = nc, r = r * t.k, a0 = n0, a1 = n1)
    }
    is DimS -> {
        // radius / diameter / angular dimensions are defined by points only, so they just follow the transform
        val nk = when (kind) {
            DimKind.RADIUS, DimKind.DIAMETER, DimKind.ANGULAR -> kind
            else -> when {
                abs(t.b) < 1e-9 && abs(t.c) < 1e-9 -> kind
                abs(t.a) < 1e-9 && abs(t.d) < 1e-9 -> when (kind) {
                    DimKind.HORIZONTAL -> DimKind.VERTICAL
                    DimKind.VERTICAL -> DimKind.HORIZONTAL
                    else -> DimKind.ALIGNED
                }
                else -> DimKind.ALIGNED
            }
        }
        copy(a = t.ap(a), b = t.ap(b), loc = t.ap(loc), textPos = textPos?.let { t.ap(it) }, p3 = p3?.let { t.ap(it) }, kind = nk)
    }
    is SplineS -> copy(sp = sp.mapped { t.ap(it) }, fit = fit?.map { t.ap(it) })      // affine maps keep B-splines B-splines (weights and knots unchanged)
    is HatchS -> {
        val nl = loops.map { l -> val q = l.poly().xf(t) as PolyS; HatchLoop(q.pts, List(q.pts.size) { q.bulgeAt(it) }) }
        val no = t.ap(origin); val du = t.ap(origin + PointD(cos(angle), sin(angle))) - no
        copy(loops = nl, angle = atan2(du.y, du.x), spacing = spacing * t.k, origin = no)     // the pattern moves rigidly with its boundary
    }
    is EllipseS -> {
        val nc = t.ap(c); val na = t.ap(c + a) - nc
        // a mirror reverses the parameter direction: P'(-t) = mirrored P(t), so an arc t0..t1 becomes -t1..-t0
        if (t.det < 0 && !isFull()) copy(c = nc, a = na, t0 = norm2pi(-t1), t1 = norm2pi(-t0)) else copy(c = nc, a = na)
    }
    is PointS -> copy(p = t.ap(p))
    is RayS -> { val no = t.ap(o); copy(o = no, d = (t.ap(o + d) - no).unit()) }
    is XLineS -> { val no = t.ap(o); copy(o = no, d = (t.ap(o + d) - no).unit()) }
    is TextS -> {
        // Mirrored text keeps its orientation and stays readable (AutoCAD MIRRTEXT = 0); otherwise it turns with the transform.
        val np = t.ap(pos)
        val nr = if (t.det < 0) rot else { val q = t.ap(PointD(pos.x + cos(rot), pos.y + sin(rot))); atan2(q.y - np.y, q.x - np.x) }
        copy(pos = np, rot = nr, height = height * t.k)
    }
}

/** One line or arc per segment (arc segments become real arcs). */
fun explodePoly(p: PolyS): List<Shape> = polySegmentShapes(p)

private fun dedupe(v: List<Double>, tol: Double): List<Double> {
    val out = ArrayList<Double>()
    for (x in v.sorted()) if (out.isEmpty() || abs(x - out.last()) > tol) out += x
    return out
}

private fun arcParam(s: ArcS, p: PointD): Double {
    val sw = sweepOf(s.a0, s.a1)
    val v = norm2pi(angleAt(s.c, p) - s.a0)
    return if (v <= sw) v else if (v - sw < TAU - v) sw else 0.0
}

// ------------------------------------------------------------------ TRIM / EXTEND

/** Returns replacement shapes (possibly empty = object fully removed) or null when nothing to trim to. */
private fun trimShapeRaw(t: Shape, raw: PointD, others: List<Shape>): List<Shape>? {
    val edges = others.flatMap { curvesOf(it) }
    when (t) {
        is LineS -> {
            val d = t.b - t.a
            val l2 = d.dot(d)
            if (l2 < 1e-18) return null
            val seg = SegC(t.a, t.b)
            val ts = dedupe(edges.flatMap { intersect(seg, it) }.map { (it - t.a).dot(d) / l2 }, 1e-9)
            val tp = ((raw - t.a).dot(d) / l2).coerceIn(0.0, 1.0)
            val lo = ts.lastOrNull { it < tp - 1e-9 }
            val hi = ts.firstOrNull { it > tp + 1e-9 }
            if (lo == null && hi == null) return null
            val res = ArrayList<Shape>()
            if (lo != null && lo > 1e-9) res += t.copy(b = t.a + d * lo, id = Ids.next())
            if (hi != null && hi < 1 - 1e-9) res += t.copy(a = t.a + d * hi, id = Ids.next())
            return res
        }
        is ArcS -> {
            val sw = sweepOf(t.a0, t.a1)
            val arc = ArcC(t.c, t.r, t.a0, t.a1)
            val ss = dedupe(edges.flatMap { intersect(arc, it) }.map {
                val s = norm2pi(angleAt(t.c, it) - t.a0)
                if (s > sw + 1e-7) 0.0 else s
            }, 1e-9)
            val sp = arcParam(t, raw)
            val lo = ss.lastOrNull { it < sp - 1e-9 }
            val hi = ss.firstOrNull { it > sp + 1e-9 }
            if (lo == null && hi == null) return null
            val res = ArrayList<Shape>()
            if (lo != null && lo > 1e-9) res += t.copy(a1 = t.a0 + lo, id = Ids.next())
            if (hi != null && hi < sw - 1e-9) res += t.copy(a0 = t.a0 + hi, id = Ids.next())
            return res
        }
        is SplineS -> {
            val d = t.sp
            if (splineClosed(d)) return null
            val range = d.u1 - d.u0
            val sc = SplC(d)
            val ps = dedupe(edges.flatMap { intersect(sc, it) }.map { splParam(d, it) }, 1e-9 * range).filter { it > d.u0 + 1e-9 * range && it < d.u1 - 1e-9 * range }
            val sp = splParam(d, raw)
            val lo = ps.lastOrNull { it < sp - 1e-12 * range }
            val hi = ps.firstOrNull { it > sp + 1e-12 * range }
            if (lo == null && hi == null) return null
            val res = ArrayList<Shape>()
            if (lo != null) subSpline(d, d.u0, lo)?.let { res += t.copy(sp = it, fit = null, id = Ids.next()) }
            if (hi != null) subSpline(d, hi, d.u1)?.let { res += t.copy(sp = it, fit = null, id = Ids.next()) }
            return res
        }
        is EllipseS -> {
            val f = ellFrame(t)
            val full = t.isFull()
            val sw = t.sweep()
            val ec = t.toCurve()
            val ps = dedupe(edges.flatMap { intersect(ec, it) }.map {
                val s = norm2pi(f.paramOf(it) - t.t0)
                if (!full && s > sw + 1e-7) 0.0 else s
            }, 1e-9)
            var sp = norm2pi(f.paramOf(raw) - t.t0)
            if (!full && sp > sw) sp = if (sp - sw < TAU - sp) sw else 0.0
            if (full) {
                if (ps.size < 2) return null
                val lo = ps.lastOrNull { it < sp } ?: ps.last()
                val hi = ps.firstOrNull { it > sp } ?: ps.first()
                return listOf(t.copy(t0 = t.t0 + hi, t1 = t.t0 + lo, id = Ids.next()))
            }
            val lo = ps.lastOrNull { it < sp - 1e-9 }
            val hi = ps.firstOrNull { it > sp + 1e-9 }
            if (lo == null && hi == null) return null
            val res = ArrayList<Shape>()
            if (lo != null && lo > 1e-9) res += t.copy(t1 = t.t0 + lo, id = Ids.next())
            if (hi != null && hi < sw - 1e-9) res += t.copy(t0 = t.t0 + hi, id = Ids.next())
            return res
        }
        is CircleS -> {
            val circ = CircC(t.c, t.r)
            val angs = dedupe(edges.flatMap { intersect(circ, it) }.map { norm2pi(angleAt(t.c, it)) }, 1e-9)
            if (angs.size < 2) return null
            val ap = norm2pi(angleAt(t.c, raw))
            val lo = angs.lastOrNull { it < ap } ?: angs.last()
            val hi = angs.firstOrNull { it > ap } ?: angs.first()
            return listOf(ArcS(t.c, t.r, hi, lo, t.layer, props = t.props))
        }
        else -> return null
    }
}

private fun extendShapeRaw(t: Shape, raw: PointD, others: List<Shape>): Shape? {
    val edges = others.flatMap { curvesOf(it) }
    when (t) {
        is LineS -> {
            val l = (t.b - t.a).len()
            if (l < 1e-12) return null
            val u = (t.b - t.a) * (1 / l)
            val atB = raw.dist(t.b) < raw.dist(t.a)
            val o = if (atB) t.b else t.a
            val dir = if (atB) u else u * -1.0
            val hit = edges.flatMap { rayHits(it, o, dir) }.minOrNull() ?: return null
            val np = o + dir * hit
            return if (atB) t.copy(b = np) else t.copy(a = np)
        }
        is ArcS -> {
            val sw = sweepOf(t.a0, t.a1)
            val circ = CircC(t.c, t.r)
            val angs = edges.flatMap { intersect(circ, it) }.map { angleAt(t.c, it) }
            val sp = pointOnCircle(t.c, t.r, t.a0)
            val ep = pointOnCircle(t.c, t.r, t.a1)
            val atEnd = raw.dist(ep) < raw.dist(sp)
            val room = TAU - sw - 1e-7
            return if (atEnd) {
                val best = angs.map { norm2pi(it - t.a1) }.filter { it > 1e-7 && it < room }.minOrNull() ?: return null
                t.copy(a1 = t.a1 + best)
            } else {
                val best = angs.map { norm2pi(t.a0 - it) }.filter { it > 1e-7 && it < room }.minOrNull() ?: return null
                t.copy(a0 = t.a0 - best)
            }
        }
        else -> return null
    }
}

// ------------------------------------------------------------------ FILLET / CHAMFER

fun lineInter(p: PointD, d: PointD, q: PointD, e: PointD): PointD? {
    val den = d.cross(e)
    if (abs(den) < 1e-12) return null
    val t = (q - p).cross(e) / den
    return p + d * t
}

private class Side(val u: PointD, val far: PointD)

private fun sideOf(l: LineS, pick: PointD, p: PointD): Side {
    val d = (l.b - l.a).unit()
    var s = (pick - p).dot(d)
    if (abs(s) < 1e-12) s = 1.0
    val u = if (s >= 0) d else d * -1.0
    val far = if ((l.a - p).dot(u) >= (l.b - p).dot(u)) l.a else l.b
    return Side(u, far)
}

class Corner(val l1: LineS, val l2: LineS, val extra: Shape?)

fun filletLines(l1: LineS, p1: PointD, l2: LineS, p2: PointD, r: Double): Corner? {
    val p = lineInter(l1.a, l1.b - l1.a, l2.a, l2.b - l2.a) ?: return null
    val s1 = sideOf(l1, p1, p)
    val s2 = sideOf(l2, p2, p)
    val theta = acos(s1.u.dot(s2.u).coerceIn(-1.0, 1.0))
    if (theta < 1e-6 || abs(theta - PI) < 1e-6) return null
    if ((s1.far - p).dot(s1.u) < 1e-9 || (s2.far - p).dot(s2.u) < 1e-9) return null
    if (r <= 1e-12) return Corner(l1.copy(a = p, b = s1.far), l2.copy(a = p, b = s2.far), null)
    val dd = r / tan(theta / 2)
    if ((s1.far - p).dot(s1.u) <= dd + 1e-9 || (s2.far - p).dot(s2.u) <= dd + 1e-9) return null
    val t1 = p + s1.u * dd
    val t2 = p + s2.u * dd
    val c = p + (s1.u + s2.u).unit() * (r / sin(theta / 2))
    val v1 = t1 - c
    val v2 = t2 - c
    val arc = if (v1.cross(v2) > 0) ArcS(c, r, atan2(v1.y, v1.x), atan2(v2.y, v2.x), l1.layer, props = l1.props)
    else ArcS(c, r, atan2(v2.y, v2.x), atan2(v1.y, v1.x), l1.layer, props = l1.props)
    return Corner(l1.copy(a = t1, b = s1.far), l2.copy(a = t2, b = s2.far), arc)
}

// ------------------------------------------------------------------ GENERAL FILLET (line / arc / circle)

/** a / b = replacement for the first / second source (ids preserved); arc = the new fillet arc (null for radius 0). */
class FilletResult(val a: Shape?, val b: Shape?, val arc: ArcS?, val error: String?) {
    val ok: Boolean get() = error == null
}

internal class InfLine(val p: PointD, val d: PointD)
internal class Rnd(val c: PointD, val r: Double)

private fun filletable(s: Shape) = s is LineS || s is CircleS || s is ArcS

private fun lineDir(l: LineS) = (l.b - l.a).unit()

private fun offsetCurves(s: Shape, r: Double): List<Any> = when (s) {
    is LineS -> {
        val d = lineDir(s)
        val n = PointD(-d.y, d.x)
        listOf(InfLine(s.a + n * r, d), InfLine(s.a - n * r, d))
    }
    is CircleS -> roundOffsets(s.c, s.r, r)
    is ArcS -> roundOffsets(s.c, s.r, r)
    else -> emptyList()
}

private fun roundOffsets(c: PointD, rr: Double, r: Double): List<Any> {
    val out = ArrayList<Any>()
    out += Rnd(c, rr + r)
    if (rr - r > 1e-9) out += Rnd(c, rr - r)
    return out
}

private fun fullCurve(s: Shape): Any? = when (s) {
    is LineS -> InfLine(s.a, lineDir(s))
    is CircleS -> Rnd(s.c, s.r)
    is ArcS -> Rnd(s.c, s.r)
    else -> null
}

internal fun interFull(a: Any, b: Any): List<PointD> = when {
    a is InfLine && b is InfLine -> lineInter(a.p, a.d, b.p, b.d)?.let { listOf(it) } ?: emptyList()
    a is InfLine && b is Rnd -> lineRound(a, b)
    a is Rnd && b is InfLine -> lineRound(b, a)
    a is Rnd && b is Rnd -> roundRoundFull(a, b)
    else -> emptyList()
}

private fun lineRound(l: InfLine, c: Rnd): List<PointD> {
    val f = l.p - c.c
    val b = f.dot(l.d)
    val disc = b * b - (f.dot(f) - c.r * c.r)
    if (disc < -1e-9) return emptyList()
    val sq = sqrt(max(0.0, disc))
    return if (sq < 1e-9) listOf(l.p + l.d * (-b)) else listOf(l.p + l.d * (-b - sq), l.p + l.d * (-b + sq))
}

private fun roundRoundFull(a: Rnd, b: Rnd): List<PointD> {
    val d = a.c.dist(b.c)
    if (d < 1e-12 || d > a.r + b.r + 1e-9 || d < abs(a.r - b.r) - 1e-9) return emptyList()
    val x = (d * d + a.r * a.r - b.r * b.r) / (2 * d)
    val h2 = a.r * a.r - x * x
    val h = if (h2 <= 0) 0.0 else sqrt(h2)
    val u = (b.c - a.c) * (1 / d)
    val mid = a.c + u * x
    val n = PointD(-u.y, u.x)
    return if (h < 1e-9) listOf(mid) else listOf(mid + n * h, mid - n * h)
}

/** Point on [s]'s (extended) carrier curve that is tangent to a circle centred at [c]. */
private fun tangentPoint(s: Shape, c: PointD): PointD? = when (s) {
    is LineS -> { val d = lineDir(s); s.a + d * (c - s.a).dot(d) }
    is CircleS -> { val v = c - s.c; if (v.len() < 1e-12) null else s.c + v.unit() * s.r }
    is ArcS -> { val v = c - s.c; if (v.len() < 1e-12) null else s.c + v.unit() * s.r }
    else -> null
}

/** Position of angle [ang] along the arc measured from a0; extension past either end is negative / > sweep. */
private fun arcParamExt(s: ArcS, ang: Double): Double {
    val sw = sweepOf(s.a0, s.a1)
    val d = norm2pi(ang - s.a0)
    return if (d <= sw) d else if (d - sw < TAU - d) d else d - TAU
}

/** Keeps the part of [s] on the side of [pick], ending (or extended to end) at [t]. Null when nothing sensible remains. */
private fun keepTo(s: Shape, t: PointD, pick: PointD): Shape? = when (s) {
    is LineS -> {
        val d = s.b - s.a
        val l2 = d.dot(d)
        val pt = (pick - s.a).dot(d) / l2
        val tt = (t - s.a).dot(d) / l2
        if (pt >= tt) { if (1 - tt > 1e-9) s.copy(a = t) else null }
        else { if (tt > 1e-9) s.copy(b = t) else null }
    }
    is ArcS -> {
        val sw = sweepOf(s.a0, s.a1)
        val pp = arcParamExt(s, angleAt(s.c, pick))
        val tp = arcParamExt(s, angleAt(s.c, t))
        val at = angleAt(s.c, t)
        val res = if (pp >= tp) s.copy(a0 = at) else s.copy(a1 = at)
        val nsw = sweepOf(res.a0, res.a1)
        if (nsw < 1e-9 || nsw > TAU - 1e-9 || abs(tp) < 1e-12 && pp < tp) null else res
    }
    is CircleS -> s
    else -> null
}

/** True if the tangent/meeting point [t] lies on [s], or on an extension that is justified by the carriers meeting beyond that end. */
private fun extensionOk(s: Shape, t: PointD, carrierHits: List<PointD>): Boolean {
    when (s) {
        is LineS -> {
            val d = s.b - s.a
            val l2 = d.dot(d)
            fun par(x: PointD) = (x - s.a).dot(d) / l2
            val tt = par(t)
            return when {
                tt in -1e-9..1 + 1e-9 -> true
                tt > 1 -> carrierHits.any { par(it) > 1 + 1e-9 }
                else -> carrierHits.any { par(it) < -1e-9 }
            }
        }
        is ArcS -> {
            val sw = sweepOf(s.a0, s.a1)
            fun par(x: PointD) = arcParamExt(s, angleAt(s.c, x))
            val tp = par(t)
            return when {
                tp in -1e-9..sw + 1e-9 -> true
                tp > sw -> carrierHits.any { par(it) > sw + 1e-9 }
                else -> carrierHits.any { par(it) < -1e-9 }
            }
        }
        else -> return true
    }
}

/**
 * FILLET between any two of line / arc / circle. The solution closest to the two pick points is used (like AutoCAD).
 * Lines and arcs are trimmed or extended to the tangent points; circles are left whole. [trim] = false keeps the sources.
 */
fun filletShapes(s1: Shape, p1: PointD, s2: Shape, p2: PointD, r: Double, trim: Boolean = true): FilletResult {
    fun fail(m: String) = FilletResult(null, null, null, m)
    if (!filletable(s1) || !filletable(s2)) return fail("FILLET works on lines, arcs, circles and polyline segments.")
    if (r < 0) return fail("Radius cannot be negative.")
    if (s1 is LineS && (s1.b - s1.a).len() < 1e-12 || s2 is LineS && (s2.b - s2.a).len() < 1e-12) return fail("Zero-length line.")

    class Cand(val c: PointD, val t1: PointD, val t2: PointD, val k1: Shape, val k2: Shape, val score: Double)
    val cands = ArrayList<Cand>()

    val carrierHits = interFull(fullCurve(s1)!!, fullCurve(s2)!!)
    fun consider(c: PointD, t1: PointD, t2: PointD) {
        if (!extensionOk(s1, t1, carrierHits) || !extensionOk(s2, t2, carrierHits)) return
        val k1 = keepTo(s1, t1, p1) ?: return
        val k2 = keepTo(s2, t2, p2) ?: return
        cands += Cand(c, t1, t2, k1, k2, t1.dist(p1) + t2.dist(p2))
    }

    if (r <= 1e-12) {
        val f1 = fullCurve(s1)!!
        val f2 = fullCurve(s2)!!
        for (x in interFull(f1, f2)) consider(x, x, x)
    } else {
        for (o1 in offsetCurves(s1, r)) for (o2 in offsetCurves(s2, r)) for (c in interFull(o1, o2)) {
            val t1 = tangentPoint(s1, c) ?: continue
            val t2 = tangentPoint(s2, c) ?: continue
            if (t1.dist(t2) < 1e-9) continue
            consider(c, t1, t2)
        }
    }
    val best = cands.minByOrNull { it.score }
        ?: return fail(if (r <= 1e-12) "Cannot fillet: the objects do not meet." else "Cannot fillet: no tangent arc of radius ${fmt(r)} fits these objects.")

    if (r <= 1e-12) return FilletResult(if (trim) best.k1 else s1, if (trim) best.k2 else s2, null, null)
    val v1 = angleAt(best.c, best.t1)
    val v2 = angleAt(best.c, best.t2)
    val arc = if (norm2pi(v2 - v1) <= PI) ArcS(best.c, r, v1, v2, s1.layer, props = s1.props) else ArcS(best.c, r, v2, v1, s1.layer, props = s1.props)
    return FilletResult(if (trim) best.k1.normAngles() else s1, if (trim) best.k2.normAngles() else s2, arc.copy(a0 = norm2pi(arc.a0), a1 = norm2pi(arc.a1)), null)
}

/** a / b = replacements for the two lines (ids kept); cut = the new chamfer line (null when both distances are 0). */
class ChamferResult(val a: LineS?, val b: LineS?, val cut: LineS?, val error: String?) {
    val ok: Boolean get() = error == null
}

/**
 * Distance chamfer between two lines: [d1] along the first, [d2] along the second, measured from their intersection
 * on the side of each pick. Lines that do not reach the corner are extended. [trim] = false only adds the chamfer line.
 */
fun chamferShapes(l1: LineS, p1: PointD, l2: LineS, p2: PointD, d1: Double, d2: Double, trim: Boolean = true): ChamferResult {
    fun fail(m: String) = ChamferResult(null, null, null, m)
    if (d1 < 0 || d2 < 0) return fail("Chamfer distances cannot be negative.")
    val p = lineInter(l1.a, l1.b - l1.a, l2.a, l2.b - l2.a) ?: return fail("Cannot chamfer: the lines are parallel.")
    val s1 = sideOf(l1, p1, p)
    val s2 = sideOf(l2, p2, p)
    val room1 = (s1.far - p).dot(s1.u)
    val room2 = (s2.far - p).dot(s2.u)
    if (room1 <= d1 + 1e-9) return fail("First distance (${fmt(d1)}) is longer than the first line allows (${fmt(max(0.0, room1))}).")
    if (room2 <= d2 + 1e-9) return fail("Second distance (${fmt(d2)}) is longer than the second line allows (${fmt(max(0.0, room2))}).")
    val t1 = p + s1.u * d1
    val t2 = p + s2.u * d2
    val cut = if (t1.dist(t2) > 1e-9) LineS(t1, t2, l1.layer, props = l1.props) else null
    return if (trim) ChamferResult(l1.copy(a = t1, b = s1.far), l2.copy(a = t2, b = s2.far), cut, null)
    else ChamferResult(l1, l2, cut, null)
}

/**
 * Angle chamfer: the chamfer starts [len] along the first line (from the intersection) and makes [angleDeg] with that
 * line, measured inside the corner triangle (45 on a right-angle corner gives equal distances, like AutoCAD).
 */
fun chamferAngle(l1: LineS, p1: PointD, l2: LineS, p2: PointD, len: Double, angleDeg: Double, trim: Boolean = true): ChamferResult {
    if (len < 0) return ChamferResult(null, null, null, "Chamfer length cannot be negative.")
    if (!(angleDeg > 0.0 && angleDeg < 180.0)) return ChamferResult(null, null, null, "Chamfer angle must be between 0 and 180 degrees.")
    val p = lineInter(l1.a, l1.b - l1.a, l2.a, l2.b - l2.a) ?: return ChamferResult(null, null, null, "Cannot chamfer: the lines are parallel.")
    val s1 = sideOf(l1, p1, p)
    val s2 = sideOf(l2, p2, p)
    val theta = acos(s1.u.dot(s2.u).coerceIn(-1.0, 1.0))             // corner angle between the two kept sides
    val alpha = Math.toRadians(angleDeg)
    if (theta < 1e-6 || alpha + theta >= PI - 1e-9) {
        return ChamferResult(null, null, null, "Cannot chamfer: angle ${fmt(angleDeg)} is too large for a ${fmt(Math.toDegrees(theta))} degree corner.")
    }
    val d2 = len * sin(alpha) / sin(alpha + theta)                    // law of sines in the corner triangle
    return chamferShapes(l1, p1, l2, p2, len, d2, trim)
}

fun chamferLines(l1: LineS, p1: PointD, l2: LineS, p2: PointD, d1: Double, d2: Double): Corner? {
    val r = chamferShapes(l1, p1, l2, p2, d1, d2)
    return if (r.ok) Corner(r.a!!, r.b!!, r.cut) else null
}

// ------------------------------------------------------------------ OFFSET

fun offsetShape(s: Shape, d: Double, side: PointD): Shape? {
    if (!d.isFinite() || d < 1e-9 || !side.x.isFinite() || !side.y.isFinite()) return null     // offset needs a positive, finite distance
    when (s) {
        is LineS -> {
            val v = s.b - s.a
            val l = v.len()
            if (l < 1e-12) return null
            val n = PointD(-v.y / l, v.x / l)
            val sg = if ((side - s.a).dot(n) >= 0) 1.0 else -1.0
            return s.copy(a = s.a + n * (sg * d), b = s.b + n * (sg * d), id = Ids.next())
        }
        is CircleS -> {
            val nr = if (side.dist(s.c) > s.r) s.r + d else s.r - d
            return if (nr <= 1e-9) null else s.copy(r = nr, id = Ids.next())
        }
        is ArcS -> {
            val nr = if (side.dist(s.c) > s.r) s.r + d else s.r - d
            return if (nr <= 1e-9) null else s.copy(r = nr, id = Ids.next())
        }
        is PolyS -> return offsetPoly(s, d, side)
        is DimS -> return null
        is TextS -> return null
        is PointS -> return null
        is EllipseS -> return null          // the offset of an ellipse is not an ellipse
        is HatchS -> return null
        is SplineS -> return offsetSpline(s, d, side)
        is RayS -> { val n = PointD(-s.d.y, s.d.x); val sg = if ((side - s.o).dot(n) >= 0) 1.0 else -1.0; return s.copy(o = s.o + n * (sg * d), id = Ids.next()) }
        is XLineS -> { val n = PointD(-s.d.y, s.d.x); val sg = if ((side - s.o).dot(n) >= 0) 1.0 else -1.0; return s.copy(o = s.o + n * (sg * d), id = Ids.next()) }
    }
}

private fun offsetPoly(p: PolyS, d: Double, side: PointD): Shape? {
    if (p.hasArcs) return offsetPolyArcs(p, d, side)
    val segs = polySegs(p).filter { (it.b - it.a).len() > 1e-12 }
    if (segs.isEmpty()) return null
    val nearest = segs.minByOrNull { distTo(it, side) } ?: return null
    val nv = nearest.b - nearest.a
    val sg = if ((side - nearest.a).dot(PointD(-nv.y, nv.x)) >= 0) 1.0 else -1.0
    val offs = segs.map {
        val v = it.b - it.a
        val l = v.len()
        val n = PointD(-v.y / l, v.x / l) * (sg * d)
        Pair(it.a + n, it.b + n)
    }
    val n = offs.size
    val pts = ArrayList<PointD>()
    if (!p.closed) pts += offs[0].first
    val range = if (p.closed) 0 until n else 1 until n
    for (i in range) {
        val prev = offs[(i - 1 + n) % n]
        val cur = offs[i]
        pts += lineInter(prev.first, prev.second - prev.first, cur.first, cur.second - cur.first) ?: prev.second
    }
    if (!p.closed) pts += offs[n - 1].second
    if (!offsetPolyValid(segs, pts, p.closed)) return null
    return PolyS(pts, p.closed, p.layer, props = p.props)
}

// ---- OFFSET of polylines that contain arc segments

private class OSeg(val a: PointD, val b: PointD, val curve: Curve, val c: PointD?, val r: Double, val ccw: Boolean, val sw: Double) {
    val isArc: Boolean get() = c != null
    /** Unit travel direction at [p] (a point of this segment). */
    fun dirAt(p: PointD): PointD {
        if (c == null) return (b - a).unit()
        val ang = angleAt(c, p) + if (ccw) PI / 2 else -PI / 2
        return PointD(cos(ang), sin(ang))
    }
    /** Unit normal pointing to the left of the direction of travel. */
    fun leftAt(p: PointD): PointD { val t = dirAt(p); return PointD(-t.y, t.x) }
}

private fun wrapPi(x: Double): Double { val y = norm2pi(x); return if (y > PI) y - 2 * PI else y }

/**
 * Offsets every segment (line shifted, arc concentric with radius r -/+ d), then joins neighbours: line/line corners are
 * mitred (as before); inside corners that involve an arc use the intersection of the two offset curves; outside corners
 * that involve an arc are closed with a round arc of radius d about the original vertex; tangent joints stay tangent.
 * Returns null (refused) when the result would collapse, flip a segment, self-intersect or has a corner with no solution.
 */
private fun offsetPolyArcs(p: PolyS, d: Double, side: PointD): Shape? {
    val n0 = p.pts.size
    val segs = ArrayList<OSeg>()
    for (i in 0 until p.segmentCount) {
        val a = p.pts[i]; val b = p.pts[(i + 1) % n0]
        if (a.dist(b) < 1e-12) continue
        val bu = p.bulgeAt(i)
        val arc = bulgeArc(a, b, bu)
        segs += if (arc == null) OSeg(a, b, SegC(a, b), null, 0.0, true, 0.0)
        else OSeg(a, b, ArcC(arc.c, arc.r, arc.a0, arc.a1), arc.c, arc.r, bu > 0, abs(bulgeToSweep(bu)))
    }
    val n = segs.size
    if (n == 0) return null
    val near = segs.minByOrNull { distTo(it.curve, side) } ?: return null
    val np = nearestOn(near.curve, side)
    val sg = if ((side - np).dot(near.leftAt(np)) >= 0) 1.0 else -1.0

    val sa = ArrayList<PointD>(); val ea = ArrayList<PointD>(); val rr = DoubleArray(n)
    for (i in 0 until n) {
        val s = segs[i]
        sa += s.a + s.leftAt(s.a) * (sg * d)
        ea += s.b + s.leftAt(s.b) * (sg * d)
        if (s.isArc) { val nr = if (s.ccw) s.r - sg * d else s.r + sg * d; if (nr <= 1e-9) return null; rr[i] = nr }
    }
    val js = ArrayList<PointD>(sa); val je = ArrayList<PointD>(ea)
    val conn = arrayOfNulls<Double>(n)               // bulge of a round connector placed AFTER segment i
    val joints = if (p.closed) 0 until n else 1 until n
    for (j in joints) {
        val prev = (j - 1 + n) % n
        val A = segs[prev]; val B = segs[j]
        val pe = ea[prev]; val cs = sa[j]
        var jp: PointD? = null
        if (!A.isArc && !B.isArc) {
            jp = lineInter(pe, A.b - A.a, cs, B.b - B.a) ?: pe
        } else if (pe.dist(cs) < 1e-7 * max(1.0, d)) {
            jp = (pe + cs) * 0.5                                            // tangent joint stays tangent
        } else {
            val vtx = A.b
            val cr = A.dirAt(A.b).cross(B.dirAt(B.a))
            if (abs(cr) < 1e-12) return null
            if (cr * sg > 0) {                                              // inside corner: intersect the offset curves
                val fa: Any = if (A.isArc) Rnd(A.c!!, rr[prev]) else InfLine(sa[prev], (A.b - A.a).unit())
                val fb: Any = if (B.isArc) Rnd(B.c!!, rr[j]) else InfLine(cs, (B.b - B.a).unit())
                jp = interFull(fa, fb).minByOrNull { it.dist(pe) } ?: return null
            } else {                                                        // outside corner: round connector about the vertex
                val sw = wrapPi(angleAt(vtx, cs) - angleAt(vtx, pe))
                if (sw * cr <= 0 || abs(sw) < 1e-9) return null
                conn[prev] = sweepToBulge(sw)
            }
        }
        if (jp != null) { je[prev] = jp; js[j] = jp }
    }
    val bul = DoubleArray(n)
    for (i in 0 until n) {
        val s = segs[i]
        if (!s.isArc) {
            val nv = je[i] - js[i]
            if (nv.len() < 1e-9 || nv.dot(s.b - s.a) <= 0.0) return null    // collapsed or flipped
        } else {
            val c = s.c!!
            val dir = if (s.ccw) 1.0 else -1.0
            val dS = wrapPi(angleAt(c, js[i]) - angleAt(c, s.a))
            val dE = wrapPi(angleAt(c, je[i]) - angleAt(c, s.b))
            val mag = s.sw + dir * (dE - dS)
            if (mag < 1e-9 || mag > 2 * PI - 1e-6) return null
            bul[i] = dir * sweepToBulge(mag)
        }
    }
    val pts = ArrayList<PointD>(); val bl = ArrayList<Double>()
    for (i in 0 until n) {
        pts += js[i]; bl += bul[i]
        val cb = conn[i]
        if (cb != null) { pts += je[i]; bl += cb }
    }
    if (!p.closed) { pts += je[n - 1]; bl += 0.0 }
    if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) return null
    val res = PolyS(pts, p.closed, p.layer, props = p.props, bulges = normBulges(pts.size, p.closed, bl))
    val cv = polyCurves(res)
    val m = cv.size
    for (i in 0 until m) for (j in i + 1 until m) {
        val adjacent = j == i + 1 || (p.closed && i == 0 && j == m - 1)
        if (adjacent) continue
        if (intersect(cv[i], cv[j]).isNotEmpty()) return null
    }
    return res
}

/**
 * An offset polyline is accepted only if every segment keeps its length > 0 and its direction (a flipped segment means
 * the polyline collapsed at this distance) and no two non-adjacent segments cross. Anything else would need
 * self-intersection trimming, which is not implemented, so the offset is refused instead of producing bad geometry.
 */
private fun offsetPolyValid(orig: List<SegC>, pts: List<PointD>, closed: Boolean): Boolean {
    if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) return false
    val n = orig.size
    val segs = ArrayList<SegC>()
    for (i in 0 until n) {
        val a = pts[i]
        val b = if (closed) pts[(i + 1) % n] else pts[i + 1]
        segs += SegC(a, b)
    }
    for (i in 0 until n) {
        val nv = segs[i].b - segs[i].a
        val ov = orig[i].b - orig[i].a
        if (nv.len() < 1e-9 || nv.dot(ov) <= 0.0) return false
    }
    for (i in 0 until n) for (j in i + 1 until n) {
        val adjacent = j == i + 1 || (closed && i == 0 && j == n - 1)
        if (adjacent) continue
        if (intersect(segs[i], segs[j]).isNotEmpty()) return false
    }
    return true
}

// ------------------------------------------------------------------ STRETCH / BREAK / JOIN / LENGTHEN

fun stretchShape(s: Shape, r: Box, dl: PointD): Shape {
    fun mv(p: PointD) = if (r.contains(p)) p + dl else p
    return when (s) {
        is LineS -> s.copy(a = mv(s.a), b = mv(s.b))
        is PolyS -> s.copy(pts = s.pts.map { mv(it) })
        is CircleS -> if (r.contains(s.c)) s.copy(c = s.c + dl) else s
        is ArcS -> if (r.contains(s.c)) s.copy(c = s.c + dl) else s
        is DimS -> s.copy(a = mv(s.a), b = mv(s.b), loc = mv(s.loc), textPos = s.textPos?.let { mv(it) }, p3 = s.p3?.let { mv(it) })
        is TextS -> s.copy(pos = mv(s.pos))
        is PointS -> s.copy(p = mv(s.p))
        is EllipseS -> if (r.contains(s.c)) s.copy(c = s.c + dl) else s
        is SplineS -> if (s.fit != null) { val nf = s.fit.map { mv(it) }; if (nf == s.fit) s else (splineThrough(nf)?.let { s.copy(sp = it, fit = nf) } ?: s) } else s.copy(sp = s.sp.mapped { mv(it) })
        is HatchS -> s.copy(loops = s.loops.map { l -> HatchLoop(l.pts.map { mv(it) }, l.bulges) })     // vertices inside the window move, like a polyline
        is RayS -> s.copy(o = mv(s.o))
        is XLineS -> s.copy(o = mv(s.o))
    }
}

fun breakShape(s: Shape, p1: PointD, p2: PointD): List<Shape>? {
    when (s) {
        is LineS -> {
            val d = s.b - s.a
            val l2 = d.dot(d)
            if (l2 < 1e-18) return null
            var t1 = ((p1 - s.a).dot(d) / l2).coerceIn(0.0, 1.0)
            var t2 = ((p2 - s.a).dot(d) / l2).coerceIn(0.0, 1.0)
            if (t1 > t2) { val x = t1; t1 = t2; t2 = x }
            if (t2 - t1 < 1e-9) return null
            val res = ArrayList<Shape>()
            if (t1 > 1e-9) res += s.copy(b = s.a + d * t1, id = Ids.next())
            if (t2 < 1 - 1e-9) res += s.copy(a = s.a + d * t2, id = Ids.next())
            return res
        }
        is ArcS -> {
            var t1 = arcParam(s, p1)
            var t2 = arcParam(s, p2)
            if (t1 > t2) { val x = t1; t1 = t2; t2 = x }
            if (t2 - t1 < 1e-9) return null
            val sw = sweepOf(s.a0, s.a1)
            val res = ArrayList<Shape>()
            if (t1 > 1e-9) res += s.copy(a1 = s.a0 + t1, id = Ids.next())
            if (t2 < sw - 1e-9) res += s.copy(a0 = s.a0 + t2, id = Ids.next())
            return res
        }
        is SplineS -> {
            val d = s.sp
            if (splineClosed(d)) return null
            val range = d.u1 - d.u0
            var u1 = splParam(d, p1); var u2 = splParam(d, p2)
            if (u1 > u2) { val x = u1; u1 = u2; u2 = x }
            if (u2 - u1 < 1e-9 * range) return null
            val res = ArrayList<Shape>()
            if (u1 > d.u0 + 1e-9 * range) subSpline(d, d.u0, u1)?.let { res += s.copy(sp = it, fit = null, id = Ids.next()) }
            if (u2 < d.u1 - 1e-9 * range) subSpline(d, u2, d.u1)?.let { res += s.copy(sp = it, fit = null, id = Ids.next()) }
            return res
        }
        is CircleS -> {
            val a1 = angleAt(s.c, p1)
            val a2 = angleAt(s.c, p2)
            if (abs(norm2pi(a1 - a2)) < 1e-9) return null
            return listOf(ArcS(s.c, s.r, a2, a1, s.layer, props = s.props))
        }
        else -> return null
    }
}

/** An open chain of segments: vertices + one bulge per vertex (the last one unused, 0), and the objects it was built from. */
private class JPath(val pts: List<PointD>, val bulges: List<Double>, val src: List<Long>) {
    fun reversed(): JPath {
        val n = pts.size
        return JPath(pts.reversed(), List(n) { i -> if (i == n - 1) 0.0 else 0.0 - bulges[n - 2 - i] }, src)
    }
}

private fun tryMergePath(a: JPath, b: JPath): JPath? {
    val e = 1e-6
    fun cat(x: JPath, y: JPath) = JPath(x.pts + y.pts.drop(1), x.bulges.dropLast(1) + y.bulges, x.src + y.src)
    return when {
        a.pts.last().dist(b.pts.first()) < e -> cat(a, b)
        a.pts.last().dist(b.pts.last()) < e -> cat(a, b.reversed())
        a.pts.first().dist(b.pts.last()) < e -> cat(b, a)
        a.pts.first().dist(b.pts.first()) < e -> cat(b.reversed(), a)
        else -> null
    }
}

/**
 * Joins touching lines, arcs and open polylines (end to end, tolerance 1e-6) into polylines; arc segments are kept as
 * arc segments. Returns the ids of the objects that were joined and their replacements; objects that touch nothing are
 * NOT part of the result (they stay untouched). Null if nothing joined.
 */
fun joinShapes(list: List<Shape>): Pair<Set<Long>, List<Shape>>? {
    val paths = ArrayList<JPath>()
    val layers = ArrayList<String>()
    val propsL = ArrayList<Props>()
    for (s in list) {
        when {
            s is LineS -> { paths += JPath(listOf(s.a, s.b), listOf(0.0, 0.0), listOf(s.id)); layers += s.layer; propsL += s.props }
            s is ArcS -> {
                val p0 = pointOnCircle(s.c, s.r, s.a0); val p1 = pointOnCircle(s.c, s.r, s.a1)
                paths += JPath(listOf(p0, p1), listOf(sweepToBulge(sweepOf(s.a0, s.a1)), 0.0), listOf(s.id)); layers += s.layer; propsL += s.props
            }
            s is PolyS && !s.closed -> {
                paths += JPath(s.pts, List(s.pts.size) { if (it == s.pts.size - 1) 0.0 else s.bulgeAt(it) }, listOf(s.id)); layers += s.layer; propsL += s.props
            }
        }
    }
    var again = true
    while (again) {
        again = false
        loop@ for (i in paths.indices) for (j in paths.indices) {
            if (i >= j) continue
            val m = tryMergePath(paths[i], paths[j]) ?: continue
            paths[i] = m
            paths.removeAt(j); layers.removeAt(j); propsL.removeAt(j)
            again = true
            break@loop
        }
    }
    val ids = HashSet<Long>()
    val out = ArrayList<Shape>()
    for (i in paths.indices) {
        val p = paths[i]
        if (p.src.size < 2) continue                 // joined with nothing: leave the original object alone
        ids += p.src
        val n = p.pts.size
        val anyArc = p.bulges.any { abs(it) > 1e-12 }
        if (p.pts.first().dist(p.pts.last()) < 1e-6 && (n >= 4 || (n == 3 && anyArc))) {
            val pts = p.pts.dropLast(1)
            out += PolyS(pts, true, layers[i], props = propsL[i], bulges = normBulges(pts.size, true, p.bulges.dropLast(1)))
        } else if (n == 2) {
            out += (bulgeArc(p.pts[0], p.pts[1], p.bulges[0], layers[i])?.copy(props = propsL[i]) ?: LineS(p.pts[0], p.pts[1], layers[i], props = propsL[i]))
        } else {
            out += PolyS(p.pts, false, layers[i], props = propsL[i], bulges = normBulges(n, false, p.bulges))
        }
    }
    return if (out.isEmpty()) null else Pair(ids, out)
}

fun lengthenShape(s: Shape, raw: PointD, delta: Double): Shape? {
    when (s) {
        is LineS -> {
            val l = (s.b - s.a).len()
            if (l < 1e-12 || l + delta <= 1e-9) return null
            val u = (s.b - s.a) * (1 / l)
            return if (raw.dist(s.b) < raw.dist(s.a)) s.copy(b = s.b + u * delta) else s.copy(a = s.a - u * delta)
        }
        is ArcS -> {
            val da = delta / s.r
            val sw = sweepOf(s.a0, s.a1)
            if (sw + da <= 1e-9 || sw + da > TAU) return null
            val ep = pointOnCircle(s.c, s.r, s.a1)
            val sp = pointOnCircle(s.c, s.r, s.a0)
            return if (raw.dist(ep) < raw.dist(sp)) s.copy(a1 = s.a1 + da) else s.copy(a0 = s.a0 - da)
        }
        else -> return null
    }
}

// ------------------------------------------------------------------ GRIPS

fun gripPoints(s: Shape): List<PointD> = when (s) {
    is LineS -> listOf(s.a, s.b, (s.a + s.b) * 0.5)
    is PolyS -> s.pts + (0 until s.segmentCount).filter { abs(s.bulgeAt(it)) > 1e-12 }.map { segmentMid(s.pts[it], s.pts[(it + 1) % s.pts.size], s.bulgeAt(it)) }
    is CircleS -> listOf(
        s.c, PointD(s.c.x + s.r, s.c.y), PointD(s.c.x, s.c.y + s.r),
        PointD(s.c.x - s.r, s.c.y), PointD(s.c.x, s.c.y - s.r)
    )
    is ArcS -> listOf(
        s.c, pointOnCircle(s.c, s.r, s.a0), pointOnCircle(s.c, s.r, s.a1),
        pointOnCircle(s.c, s.r, s.a0 + sweepOf(s.a0, s.a1) / 2)
    )
    is DimS -> listOf(s.a, s.b, s.loc, dimTextCenter(s)) + (s.p3?.let { listOf(it) } ?: emptyList())
    // 0 = insertion point (move), 1 = a point on the baseline direction, max(width, 2 x height) away (rotate); distinct from grip 0 for every justification
    is TextS -> { val dd = max(textWidth(s), 2 * s.height); listOf(s.pos, PointD(s.pos.x + cos(s.rot) * dd, s.pos.y + sin(s.rot) * dd)) }
    is SplineS -> s.fit ?: s.sp.ctrl
    is HatchS -> hatchBox(s).let { listOf(PointD((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2)) }       // one grip: moves the whole hatch
    is EllipseS -> {
        val f = ellFrame(s)
        listOf(s.c, f.point(0.0), f.point(PI / 2)) + (if (s.isFull()) emptyList() else listOf(f.point(s.t0), f.point(s.t1)))
    }
    is PointS -> listOf(s.p)
    is RayS -> listOf(s.o)                 // the direction is changed with ROTATE about this point
    is XLineS -> listOf(s.o)
}

fun applyGrip(s: Shape, i: Int, np: PointD): Shape = when (s) {
    is LineS -> when (i) {
        0 -> s.copy(a = np)
        1 -> s.copy(b = np)
        else -> { val dl = np - (s.a + s.b) * 0.5; s.copy(a = s.a + dl, b = s.b + dl) }
    }
    is PolyS -> if (i < s.pts.size) s.copy(pts = s.pts.mapIndexed { k, p -> if (k == i) np else p })
        else {
            // an arc-midpoint grip: reshape that segment so its arc passes through the new point
            val seg = (0 until s.segmentCount).filter { abs(s.bulgeAt(it)) > 1e-12 }.getOrNull(i - s.pts.size)
            if (seg == null) s else {
                val nb = bulgeThrough(s.pts[seg], np, s.pts[(seg + 1) % s.pts.size])
                if (abs(nb) < 1e-12) s else s.copy(bulges = List(s.pts.size) { k -> if (k == seg) nb else s.bulgeAt(k) })
            }
        }
    is CircleS -> if (i == 0) s.copy(c = np) else s.copy(r = max(1e-6, np.dist(s.c)))
    is ArcS -> when (i) {
        0 -> s.copy(c = np)
        1 -> s.copy(a0 = angleAt(s.c, np))
        2 -> s.copy(a1 = angleAt(s.c, np))
        else -> s.copy(r = max(1e-6, np.dist(s.c)))
    }
    is DimS -> when (i) {
        0 -> s.copy(a = np)
        1 -> s.copy(b = np)
        2 -> s.copy(loc = np, textPos = s.textPos?.let { it + (np - s.loc) })
        3 -> s.copy(textPos = np)
        else -> s.copy(p3 = np)
    }
    is TextS -> if (i == 0) s.copy(pos = np) else if (np.dist(s.pos) < 1e-9) s else s.copy(rot = angleAt(s.pos, np))
    is SplineS -> if (i !in gripPoints(s).indices) s
        else if (s.fit != null) { val nf = s.fit.toMutableList().also { it[i] = np }; splineThrough(nf)?.let { s.copy(sp = it, fit = nf) } ?: s }
        else s.copy(sp = SplineData(s.sp.deg, s.sp.ctrl.toMutableList().also { it[i] = np }, s.sp.weights, s.sp.knots))
    is HatchS -> gripPoints(s).first().let { g -> s.xf(Xform.translate(np.x - g.x, np.y - g.y)) }
    is EllipseS -> {
        val f = ellFrame(s)
        when (i) {
            0 -> s.copy(c = np)
            1 -> if (np.dist(s.c) < 1e-9) s else s.copy(a = np - s.c)                       // new major axis, ratio kept
            2 -> s.copy(ratio = ((np - s.c).dot(f.v).let { abs(it) } / f.A).coerceIn(1e-4, 1.0))
            3 -> s.copy(t0 = norm2pi(f.paramOf(np)))
            else -> s.copy(t1 = norm2pi(f.paramOf(np)))
        }
    }
    is PointS -> s.copy(p = np)
    is RayS -> s.copy(o = np)
    is XLineS -> s.copy(o = np)
}


// ------------------------------------------------------------------ ARRAY (pure geometry)

/** Hard limit so a typo (5000 x 5000) cannot freeze the app. */
const val MAX_ARRAY_ITEMS = 10_000

/** [items] = the NEW copies only (the originals stay where they are). [error] != null -> nothing should be changed. */
class ArrayResult(val items: List<Shape>, val error: String?)

private fun arrayFail(m: String) = ArrayResult(emptyList(), m)

/** Rectangular array: copy (i, j) is moved by (j * colSp, i * rowSp). Negative spacing goes down / left. */
fun rectArray(src: List<Shape>, rows: Int, cols: Int, rowSp: Double, colSp: Double): ArrayResult {
    if (src.isEmpty()) return arrayFail("Nothing selected.")
    if (rows < 1 || cols < 1) return arrayFail("Rows and columns must be at least 1.")
    val total = rows.toLong() * cols.toLong()
    if (total > MAX_ARRAY_ITEMS) return arrayFail("Too many items ($total). The limit is $MAX_ARRAY_ITEMS.")
    if (total == 1L) return arrayFail("A 1 x 1 array adds nothing.")
    if (rows > 1 && abs(rowSp) < 1e-12) return arrayFail("Row spacing cannot be zero.")
    if (cols > 1 && abs(colSp) < 1e-12) return arrayFail("Column spacing cannot be zero.")
    val out = ArrayList<Shape>((total - 1).toInt() * src.size)
    for (i in 0 until rows) for (j in 0 until cols) {
        if (i == 0 && j == 0) continue
        val t = Xform.translate(j * colSp, i * rowSp)
        for (s in src) out += s.xf(t).fresh()
    }
    return ArrayResult(out, null)
}

/**
 * Polar array about [center]. [count] includes the original. [fillDeg] is the total angle (positive = counter-clockwise);
 * a full circle (|fill| = 360) is divided into [count] equal steps, a partial one into count - 1.
 * [rotateItems] = false keeps every copy's orientation and only moves it around the circle.
 */
fun polarArray(src: List<Shape>, center: PointD, count: Int, fillDeg: Double, rotateItems: Boolean): ArrayResult {
    if (src.isEmpty()) return arrayFail("Nothing selected.")
    if (count < 2) return arrayFail("A polar array needs at least 2 items.")
    if (count > MAX_ARRAY_ITEMS) return arrayFail("Too many items ($count). The limit is $MAX_ARRAY_ITEMS.")
    if (abs(fillDeg) < 1e-9) return arrayFail("Angle to fill cannot be zero.")
    if (abs(fillDeg) > 360.0 + 1e-9) return arrayFail("Angle to fill must be between -360 and 360.")
    val step = if (abs(fillDeg) >= 360.0 - 1e-6) fillDeg / count else fillDeg / (count - 1)
    val bs = src.map { bboxOf(it) }
    val ref = PointD((bs.minOf { it.x0 } + bs.maxOf { it.x1 }) / 2, (bs.minOf { it.y0 } + bs.maxOf { it.y1 }) / 2)
    val out = ArrayList<Shape>((count - 1) * src.size)
    for (k in 1 until count) {
        val rot = Xform.rotate(center, Math.toRadians(step * k))
        val t = if (rotateItems) rot else { val moved = rot.ap(ref); Xform.translate(moved.x - ref.x, moved.y - ref.y) }
        for (s in src) out += s.xf(t).fresh()
    }
    return ArrayResult(out, null)
}


// ------------------------------------------------------------------ angle normalisation of results

/** Arc angles of newly built geometry are kept in [0, 2 pi) so every consumer sees the same representation. */
private fun Shape.normAngles(): Shape = when (this) { is ArcS -> copy(a0 = norm2pi(a0), a1 = norm2pi(a1)); is EllipseS -> copy(t0 = norm2pi(t0), t1 = if (isFull()) norm2pi(t0) else norm2pi(t1)); else -> this }

fun trimShape(t: Shape, raw: PointD, others: List<Shape>): List<Shape>? = trimShapeRaw(t, raw, others)?.map { it.normAngles() }
fun extendShape(t: Shape, raw: PointD, others: List<Shape>): Shape? = extendShapeRaw(t, raw, others)?.normAngles()


// ------------------------------------------------------------------ POLYGON (pure geometry)

const val MIN_POLYGON_SIDES = 3
const val MAX_POLYGON_SIDES = 1024

/**
 * Regular polygon about [center]. Inscribed: [through] is a vertex (radius = circumradius).
 * Circumscribed: [through] is the midpoint of an edge (radius = apothem). The direction centre -> through sets the rotation.
 * Null when [n] is out of range or [through] coincides with the centre.
 */
fun regularPolygon(n: Int, center: PointD, through: PointD, inscribed: Boolean): List<PointD>? {
    if (n < MIN_POLYGON_SIDES || n > MAX_POLYGON_SIDES) return null
    val r = center.dist(through)
    if (!(r > 1e-9) || !r.isFinite()) return null
    val a = angleAt(center, through)
    val circ = if (inscribed) r else r / cos(PI / n)
    val start = if (inscribed) a else a + PI / n
    return List(n) { k -> pointOnCircle(center, circ, start + 2 * PI * k / n) }
}

/** Regular polygon with one edge from [p1] to [p2]; the polygon lies to the LEFT of p1 -> p2 (counter-clockwise), like AutoCAD. */
fun polygonFromEdge(n: Int, p1: PointD, p2: PointD): List<PointD>? {
    if (n < MIN_POLYGON_SIDES || n > MAX_POLYGON_SIDES) return null
    val s = p1.dist(p2)
    if (!(s > 1e-9) || !s.isFinite()) return null
    val u = (p2 - p1) * (1 / s)
    val left = PointD(-u.y, u.x)
    val apothem = s / (2 * tan(PI / n))
    val c = (p1 + p2) * 0.5 + left * apothem
    val a0 = angleAt(c, p1)
    val rr = c.dist(p1)
    return List(n) { k -> pointOnCircle(c, rr, a0 + 2 * PI * k / n) }
}
