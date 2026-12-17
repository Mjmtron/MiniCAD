package com.example.minicad

import kotlin.math.min

enum class SnapType(val label: String, val trackable: Boolean) {
    END("Endpoint", true), MID("Midpoint", true), CEN("Center", true), QUA("Quadrant", true),
    INT("Intersection", true), PER("Perpendicular", false), NEA("Nearest", false), INS("Insertion", true), NOD("Node", true)
}

data class SnapPt(val p: PointD, val type: SnapType)

private fun perpFoot(c: Curve, from: PointD): PointD? = when (c) {
    is SegC -> {
        val d = c.b - c.a
        val l2 = d.dot(d)
        if (l2 < 1e-18) null else {
            val t = (from - c.a).dot(d) / l2
            if (t < -1e-9 || t > 1 + 1e-9) null else c.a + d * t
        }
    }
    is EllC -> null                      // perpendicular to an ellipse has several feet; not offered
    is SplC -> null                      // nor to a spline
    is CircC -> {
        val v = from - c.c
        if (v.len() < 1e-12) null else c.c + v.unit() * c.r
    }
    is ArcC -> {
        val v = from - c.c
        if (v.len() < 1e-12) null else {
            val p = c.c + v.unit() * c.r
            val q = c.c - v.unit() * c.r
            if (onArc(c.a0, c.a1, angleAt(c.c, p))) p
            else if (onArc(c.a0, c.a1, angleAt(c.c, q))) q else null
        }
    }
}

/** AutoCAD-style object snap: END MID CEN QUA INT PER NEA. */
fun findOsnap(cur: PointD, tol: Double, shapes: List<Shape>, enabled: Set<SnapType>, last: PointD?): SnapPt? {
    var best: SnapPt? = null
    var bd = Double.MAX_VALUE
    var nea: SnapPt? = null
    var nd = Double.MAX_VALUE

    fun cand(p: PointD, t: SnapType, dIn: Double = -1.0) {
        if (t !in enabled) return
        val d = if (dIn < 0) p.dist(cur) else dIn
        if (d > tol) return
        if (t == SnapType.NEA) {
            if (d < nd) { nd = d; nea = SnapPt(p, t) }
        } else if (d < bd) { bd = d; best = SnapPt(p, t) }
    }

    val near = ArrayList<Curve>()
    for (s in shapes) {
        if (s is PointS) { cand(s.p, SnapType.NOD); continue }
        val inf = isInfinite(s)
        if (!inf) {                                   // rays / construction lines are unbounded: no bounding-box shortcut
            val bb = bboxOf(s)
            if (cur.x < bb.x0 - tol || cur.x > bb.x1 + tol || cur.y < bb.y0 - tol || cur.y > bb.y1 + tol) continue
        }
        if (s is RayS) cand(s.o, SnapType.END)       // only the real start; the stand-in far end is not a point of the object
        if (s is DimS) { cand(s.a, SnapType.END); cand(s.b, SnapType.END); continue }
        if (s is TextS) { cand(s.pos, SnapType.INS); continue }
        for (c in curvesOf(s)) {
            if (!inf) when (c) {
                is SegC -> {
                    cand(c.a, SnapType.END); cand(c.b, SnapType.END)
                    cand((c.a + c.b) * 0.5, SnapType.MID)
                }
                is SplC -> { cand(c.d.start(), SnapType.END); cand(c.d.end(), SnapType.END) }
                is EllC -> {
                    val fr = ellFrame(c)
                    cand(c.c, SnapType.CEN)
                    if (!c.isFull()) { cand(fr.point(c.t0), SnapType.END); cand(fr.point(c.t1), SnapType.END); cand(fr.point(c.t0 + c.sweep() / 2), SnapType.MID) }
                    for (k in 0 until 4) { val tt = k * Math.PI / 2; if (c.isFull() || onArc(c.t0, c.t1, tt)) cand(fr.point(tt), SnapType.QUA) }
                }
                is CircC -> {
                    cand(c.c, SnapType.CEN)
                    for (k in 0 until 4) cand(pointOnCircle(c.c, c.r, k * Math.PI / 2), SnapType.QUA)
                }
                is ArcC -> {
                    cand(c.c, SnapType.CEN)
                    cand(arcPt(c, c.a0), SnapType.END); cand(arcPt(c, c.a1), SnapType.END)
                    cand(arcPt(c, c.a0 + sweepOf(c.a0, c.a1) / 2), SnapType.MID)
                    for (k in 0 until 4) {
                        val a = k * Math.PI / 2
                        if (onArc(c.a0, c.a1, a)) cand(pointOnCircle(c.c, c.r, a), SnapType.QUA)
                    }
                }
            }
            if (distTo(c, cur) <= tol) near += c
        }
    }
    if (SnapType.INT in enabled) {
        for (i in near.indices) for (j in i + 1 until near.size)
            for (p in intersect(near[i], near[j])) cand(p, SnapType.INT)
    }
    if (last != null && SnapType.PER in enabled) {
        for (c in near) perpFoot(c, last)?.let { cand(it, SnapType.PER, min(tol, distTo(c, cur) + tol * 0.4)) }
    }
    if (SnapType.NEA in enabled) {
        for (c in near) cand(nearestOn(c, cur), SnapType.NEA)
    }
    return best ?: nea
}
