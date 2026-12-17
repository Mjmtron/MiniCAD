package com.example.minicad

import kotlin.math.*

/**
 * HATCH. A hatch is a set of closed boundary loops (polylines with optional arc segments) filled by the EVEN-ODD rule, so a loop inside
 * another is a hole. Pattern: "SOLID", "LINES" (one family of parallel lines at [HatchS.angle]) or "CROSS" (that family plus its
 * perpendicular). Lines are [HatchS.spacing] apart and are anchored at [HatchS.origin] so neighbouring hatches line up.
 * Not associative: the loops are a copy of the boundary, not a link to it.
 */
const val HATCH_SOLID = "SOLID"
const val HATCH_LINES = "LINES"
const val HATCH_CROSS = "CROSS"
const val HATCH_MAX_LINES = 20000

fun HatchLoop.poly(): PolyS = PolyS(pts, true, "0", bulges = normBulges(pts.size, true, bulges))

/** The boundary as straight segments (arcs tessellated), the basis of drawing, selection and the line clipping. */
fun hatchSegs(h: HatchS): List<SegC> = h.loops.flatMap { l -> polyCurves(l.poly()).flatMap { tessellate(it) } }

private fun inSegs(segs: List<SegC>, p: PointD): Boolean {
    var inside = false
    for (s in segs) {
        val a = s.a; val b = s.b
        if ((a.y > p.y) != (b.y > p.y)) {
            val x = a.x + (p.y - a.y) * (b.x - a.x) / (b.y - a.y)
            if (x > p.x) inside = !inside
        }
    }
    return inside
}

fun hatchContains(h: HatchS, p: PointD): Boolean {
    var n = 0
    for (l in h.loops) if (inSegs(polyCurves(l.poly()).flatMap { tessellate(it) }, p)) n++
    return n % 2 == 1
}

/** Area filled: loops nested an odd number of levels deep are holes. Exact for arcs. */
fun hatchArea(h: HatchS): Double {
    val polys = h.loops.map { it.poly() }
    val segs = polys.map { pl -> polyCurves(pl).flatMap { tessellate(it) } }
    var total = 0.0
    for (i in polys.indices) {
        // a vertex that is not on another loop's outline decides the nesting depth
        val probe = polys[i].pts.firstOrNull { q -> polys.indices.none { j -> j != i && segs[j].any { distTo(it, q) < 1e-9 } } } ?: polys[i].pts[0]
        val depth = polys.indices.count { j -> j != i && inSegs(segs[j], probe) }
        total += if (depth % 2 == 0) polyArea(polys[i]) else -polyArea(polys[i])
    }
    return max(0.0, total)
}

fun hatchPerimeter(h: HatchS): Double = h.loops.sumOf { polyLength(it.poly()) }

fun hatchBox(h: HatchS): Box {
    val pts = hatchSegs(h).flatMap { listOf(it.a, it.b) }
    return Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

private fun families(h: HatchS): List<Double> = when (h.pattern) {
    HATCH_LINES -> listOf(h.angle)
    HATCH_CROSS -> listOf(h.angle, h.angle + PI / 2)
    else -> emptyList()
}

/**
 * The pattern lines clipped to the region (even-odd). Each line is cut by the boundary with the half-open rule min <= L < max, so a
 * line through a vertex is counted once and parity stays right. Null when the lines would be denser than [maxLines].
 */
fun hatchLines(h: HatchS, maxLines: Int = HATCH_MAX_LINES): List<SegC>? {
    val fam = families(h)
    if (fam.isEmpty() || h.spacing <= 1e-12) return emptyList()
    val segs = hatchSegs(h)
    if (segs.isEmpty()) return emptyList()
    val out = ArrayList<SegC>()
    val o = h.origin
    for (th in fam) {
        val u = PointD(cos(th), sin(th)); val v = PointD(-sin(th), cos(th))
        val ua = DoubleArray(segs.size) { (segs[it].a - o).dot(u) }; val ub = DoubleArray(segs.size) { (segs[it].b - o).dot(u) }
        val va = DoubleArray(segs.size) { (segs[it].a - o).dot(v) }; val vb = DoubleArray(segs.size) { (segs[it].b - o).dot(v) }
        val lo = ceil(min(va.min(), vb.min()) / h.spacing).toLong()
        val hi = floor(max(va.max(), vb.max()) / h.spacing).toLong()
        if (hi - lo + 1 + out.size > maxLines) return null
        val xs = ArrayList<Double>()
        for (k in lo..hi) {
            val l = k * h.spacing
            xs.clear()
            for (i in segs.indices) {
                val lowV = min(va[i], vb[i]); val highV = max(va[i], vb[i])
                if (lowV <= l && l < highV) xs += ua[i] + (l - va[i]) / (vb[i] - va[i]) * (ub[i] - ua[i])
            }
            xs.sort()
            var i = 0
            while (i + 1 < xs.size) {
                if (xs[i + 1] - xs[i] > 1e-12) out += SegC(o + u * xs[i] + v * l, o + u * xs[i + 1] + v * l)
                i += 2
            }
        }
    }
    return out
}

/** Distance used for selecting a hatch: anywhere inside it is "tol" away (so a real object under the tap wins), outside it is the distance to the outline. */
fun hatchHitDist(h: HatchS, p: PointD, tol: Double): Double {
    val segs = hatchSegs(h)
    if (segs.isEmpty()) return Double.MAX_VALUE
    return if (hatchContains(h, p)) max(tol * 0.99, 1e-9) else segs.minOf { distTo(it, p) } + max(tol * 0.5, 1e-9)
}

// ------------------------------------------------------------------ boundary loops from objects

/** The loops of one closed object (circle, full ellipse, closed polyline); null when the object is not a closed outline. */
fun hatchLoopsOf(s: Shape): List<HatchLoop>? = when (s) {
    is CircleS -> listOf(HatchLoop(listOf(PointD(s.c.x + s.r, s.c.y), PointD(s.c.x - s.r, s.c.y)), listOf(1.0, 1.0)))
    is PolyS -> if (s.closed && s.pts.size >= 3 || s.closed && s.hasArcs && s.pts.size >= 2) listOf(HatchLoop(s.pts, List(s.pts.size) { s.bulgeAt(it) })) else null
    is EllipseS -> if (s.isFull()) { val f = ellFrame(s); val n = 360; listOf(HatchLoop(List(n) { f.point(TAU * it / n) }, List(n) { 0.0 })) } else null
    else -> null
}

/** One edge of a foreign hatch boundary: from [a] to [b] with [bulge] (0 = straight). */
class HEdge(val a: PointD, val b: PointD, val bulge: Double)

/** Chains boundary edges (each may be stored reversed) into one closed loop; null when they do not connect end to end. */
fun hatchLoopFromEdges(edges: List<HEdge>): HatchLoop? {
    if (edges.isEmpty()) return null
    val pts = ArrayList<PointD>(); val bl = ArrayList<Double>()
    pts += edges[0].a; bl += edges[0].bulge
    var cur = edges[0].b
    for (k in 1 until edges.size) {
        val e = edges[k]
        val tol = 1e-6 * max(1.0, max(abs(cur.x), abs(cur.y)))
        if (e.a.dist(cur) <= tol) { pts += e.a; bl += e.bulge; cur = e.b }
        else if (e.b.dist(cur) <= tol) { pts += e.b; bl += -e.bulge; cur = e.a }
        else return null
    }
    if (cur.dist(pts[0]) > 1e-6 * max(1.0, max(abs(cur.x), abs(cur.y)))) return null
    return if (pts.size >= 3 || (pts.size == 2 && bl.any { abs(it) > 1e-12 })) HatchLoop(pts, bl) else null
}

// ------------------------------------------------------------------ boundary from a tapped point

class HatchBoundary(val loops: List<HatchLoop>?, val error: String?)

private fun fineSegs(c: Curve): List<SegC> {
    fun arc(cn: PointD, r: Double, a0: Double, sw: Double, closed: Boolean): List<SegC> {
        val n = max(8, ceil(sw / 0.0283).toInt())
        val pts = List(n + 1) { PointD(cn.x + r * cos(a0 + sw * it / n), cn.y + r * sin(a0 + sw * it / n)) }.toMutableList()
        if (closed) pts[n] = pts[0]
        return List(n) { SegC(pts[it], pts[it + 1]) }
    }
    return when (c) {
        is SegC -> listOf(c)
        is CircC -> arc(c.c, c.r, 0.0, TAU, true)
        is ArcC -> arc(c.c, c.r, c.a0, sweepOf(c.a0, c.a1), false)
        is EllC -> ellTessN(c, max(16, ceil(c.sweep() / 0.0283).toInt()))
        is SplC -> c.d.flatSegs
    }
}

/**
 * Finds the closed area around [p] in the drawing: every line, arc, circle, ellipse and polyline in [shapes] is cut at all crossings into a
 * planar graph, the face containing [p] is walked, and closed shapes lying wholly inside it (not touching it) become islands.
 * The result is a polygon approximation (arcs are flattened to about 1e-4 of their radius).
 */
fun findHatchBoundary(shapes: List<Shape>, p: PointD, maxSegs: Int = 6000): HatchBoundary {
    val raw = ArrayList<SegC>()
    for (s in shapes) when (s) { is LineS, is ArcS, is CircleS, is PolyS, is EllipseS, is SplineS -> for (c in curvesOf(s)) raw += fineSegs(c); else -> {} }
    raw.removeAll { it.a.dist(it.b) < 1e-12 }
    if (raw.isEmpty()) return HatchBoundary(null, "nothing to hatch against - draw the outline first.")
    if (raw.size > maxSegs) return HatchBoundary(null, "too many outline segments (${raw.size}); hide some layers or hatch a smaller area.")
    var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
    for (s in raw) for (q in listOf(s.a, s.b)) { x0 = min(x0, q.x); y0 = min(y0, q.y); x1 = max(x1, q.x); y1 = max(y1, q.y) }
    val ext = max(1.0, max(x1 - x0, y1 - y0))
    val eps = 1e-7 * ext

    // 1. every crossing / touch becomes a split point of both segments
    val splits = Array(raw.size) { ArrayList<PointD>() }
    val order = raw.indices.sortedBy { min(raw[it].a.x, raw[it].b.x) }
    for (oi in order.indices) {
        val i = order[oi]
        val si = raw[i]
        val maxX = max(si.a.x, si.b.x) + eps
        for (oj in oi + 1 until order.size) {
            val j = order[oj]
            val sj = raw[j]
            if (min(sj.a.x, sj.b.x) > maxX) break
            if (max(sj.a.y, sj.b.y) < min(si.a.y, si.b.y) - eps || min(sj.a.y, sj.b.y) > max(si.a.y, si.b.y) + eps) continue
            for (q in intersect(si, sj)) { splits[i] += q; splits[j] += q }
            for (q in listOf(si.a, si.b)) if (distTo(sj, q) < eps) splits[j] += q       // T-junctions and collinear overlaps
            for (q in listOf(sj.a, sj.b)) if (distTo(si, q) < eps) splits[i] += q
        }
    }

    // 2. nodes (points closer than eps are one node) and edges
    val nodes = ArrayList<PointD>()
    val cells = HashMap<Long, ArrayList<Int>>()
    val cs = 4 * eps
    fun key(cx: Long, cy: Long) = cx * 1_000_003L + cy
    fun nodeOf(q: PointD): Int {
        val cx = floor(q.x / cs).toLong(); val cy = floor(q.y / cs).toLong()
        for (dx in -1..1) for (dy in -1..1) cells[key(cx + dx, cy + dy)]?.let { l -> for (id in l) if (nodes[id].dist(q) < eps) return id }
        nodes += q
        cells.getOrPut(key(cx, cy)) { ArrayList() } += nodes.size - 1
        return nodes.size - 1
    }
    val edgeKeys = HashSet<Long>()
    val edges = ArrayList<IntArray>()
    for (i in raw.indices) {
        val s = raw[i]
        val d = s.b - s.a
        val l2 = d.dot(d)
        val pts = (listOf(s.a) + splits[i].sortedBy { (it - s.a).dot(d) / l2 } + listOf(s.b))
        var prev = nodeOf(pts[0])
        for (k in 1 until pts.size) {
            val cur = nodeOf(pts[k])
            if (cur != prev) {
                val a = min(prev, cur); val b = max(prev, cur)
                if (edgeKeys.add(a.toLong() * 4_000_037L + b)) edges += intArrayOf(a, b)
            }
            prev = cur
        }
    }
    val nn = nodes.size
    val nbr = Array(nn) { ArrayList<Int>() }
    for (e in edges) { nbr[e[0]] += e[1]; nbr[e[1]] += e[0] }
    for (k in 0 until nn) nbr[k].sortBy { atan2(nodes[it].y - nodes[k].y, nodes[it].x - nodes[k].x) }
    val comp = IntArray(nn) { -1 }
    var nc = 0
    for (s in 0 until nn) if (comp[s] < 0 && nbr[s].isNotEmpty()) {
        val st = ArrayDeque<Int>(); st.add(s); comp[s] = nc
        while (st.isNotEmpty()) { val a = st.removeLast(); for (b in nbr[a]) if (comp[b] < 0) { comp[b] = nc; st.add(b) } }
        nc++
    }

    fun nextHalf(a: Int, b: Int): Int {                // face on the LEFT of a->b: at b turn to the next edge clockwise from b->a
        val l = nbr[b]; val idx = l.indexOf(a)
        return l[(idx - 1 + l.size) % l.size]
    }
    fun walk(a0: Int, b0: Int): List<Int>? {
        val cyc = ArrayList<Int>()
        var a = a0; var b = b0
        val limit = 2 * edges.size + 2
        do {
            cyc += a
            val c = nextHalf(a, b); a = b; b = c
        } while (!(a == a0 && b == b0) && cyc.size <= limit)
        return if (cyc.size > limit) null else cyc
    }
    fun area(c: List<Int>): Double { var s = 0.0; for (i in c.indices) { val q = nodes[c[i]]; val r = nodes[c[(i + 1) % c.size]]; s += q.x * r.y - r.x * q.y }; return s / 2 }
    fun clean(c0: List<Int>): List<Int> {
        val c = ArrayList(c0)
        var changed = true
        while (changed && c.size >= 3) {                 // a, b, a  = a spike (an edge walked there and back): remove b and one a
            changed = false
            for (i in c.indices) {
                val n = c.size
                if (n >= 3 && c[(i - 1 + n) % n] == c[(i + 1) % n]) {
                    val rm = listOf(i, (i + 1) % n).sortedDescending()
                    for (r in rm) c.removeAt(r)
                    changed = true; break
                }
            }
        }
        var k = 0                                        // drop exactly collinear intermediate vertices
        while (c.size >= 4 && k < c.size) {
            val n = c.size
            val a = nodes[c[(k - 1 + n) % n]]; val b = nodes[c[k]]; val d = nodes[c[(k + 1) % n]]
            val u = b - a; val w = d - b
            if (abs(u.cross(w)) <= 1e-12 * u.len() * w.len() && u.dot(w) > 0) c.removeAt(k) else k++
        }
        return c
    }
    fun poly(c: List<Int>) = c.map { nodes[it] }
    fun inPoly(pl: List<PointD>, q: PointD): Boolean = inSegs(List(pl.size) { SegC(pl[it], pl[(it + 1) % pl.size]) }, q)

    // 3. the face around p: the nearest edge along a ray, walked with p on its left; a clockwise walk means p lies outside that component
    val excluded = HashSet<Int>()
    val dirs = listOf(0.0, 1.0, 2.3, 3.7, 5.1)
    var found: List<Int>? = null
    var foundComp = -1
    var guard = 0
    while (found == null && guard++ <= nc + 1) {
        var best: IntArray? = null
        for (ang in dirs) {
            val d = PointD(cos(ang), sin(ang))
            var bt = Double.MAX_VALUE; var be: IntArray? = null; var nearNode = false
            for (e in edges) {
                if (comp[e[0]] in excluded) continue
                val a = nodes[e[0]]; val b = nodes[e[1]]; val ed = b - a
                val den = d.cross(ed)
                if (abs(den) < 1e-14 * ed.len()) continue
                val t = (a - p).cross(ed) / den
                val s = (a - p).cross(d) / den
                if (t > 1e-12 && s >= 0.0 && s <= 1.0 && t < bt) { bt = t; be = e; nearNode = s * ed.len() < 100 * eps || (1 - s) * ed.len() < 100 * eps }
            }
            best = be
            if (be != null && !nearNode) break
        }
        val e = best ?: return HatchBoundary(null, "that area is not enclosed by the drawing.")
        val a = nodes[e[0]]; val b = nodes[e[1]]
        val (h0, h1) = if ((b - a).cross(p - a) >= 0) e[0] to e[1] else e[1] to e[0]
        val cyc = walk(h0, h1) ?: return HatchBoundary(null, "the outline around that point is too complicated.")
        if (area(cyc) > 1e-12 * ext * ext) { found = cyc; foundComp = comp[e[0]] } else excluded += comp[e[0]]
    }
    val outer = found ?: return HatchBoundary(null, "that area is not enclosed by the drawing.")
    val outerClean = clean(outer)
    if (outerClean.size < 3) return HatchBoundary(null, "that area is not enclosed by the drawing.")
    val outerPts = poly(outerClean)

    // 4. islands: other components whose outline lies wholly inside the face, outermost ones only
    class Cand(val cycle: List<Int>, val pts: List<PointD>)
    val cands = ArrayList<Cand>()
    val seen = HashSet<Long>()
    for (c in 0 until nc) {
        if (c == foundComp) continue
        var bestC: List<Int>? = null; var bestA = 0.0
        for (a in 0 until nn) if (comp[a] == c) for (b in nbr[a]) if (seen.add(a.toLong() * 4_000_037L + b)) {
            val cyc = walk(a, b) ?: continue
            var x = cyc[0]; var y = nextHalf(cyc[0], b)                 // mark the walked half-edges as seen
            run {
                var aa = a; var bb = b
                do { seen += aa.toLong() * 4_000_037L + bb; val cc = nextHalf(aa, bb); aa = bb; bb = cc } while (!(aa == a && bb == b))
            }
            val ar = area(cyc)
            if (ar < bestA) { bestA = ar; bestC = cyc }
        }
        val oc = bestC ?: continue
        if (bestA > -1e-12 * ext * ext) continue
        val cl = clean(oc)
        if (cl.size < 3) continue
        val pts = poly(cl)
        if (inPoly(outerPts, pts[0])) cands += Cand(cl, pts)
    }
    val islands = cands.filter { c -> cands.none { o -> o !== c && inPoly(o.pts, c.pts[0]) } }
    val loops = (listOf(outerPts) + islands.map { it.pts }).map { HatchLoop(it, List(it.size) { 0.0 }) }
    return HatchBoundary(loops, null)
}
