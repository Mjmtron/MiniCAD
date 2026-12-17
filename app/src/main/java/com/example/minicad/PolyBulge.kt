package com.example.minicad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sin
import kotlin.math.tan

/*
 * Arc segments in polylines, AutoCAD style. [PolyS.bulges] holds one value per vertex: the bulge of the segment that
 * STARTS at that vertex (the last value of an open polyline is unused / 0). bulge = tan(sweep / 4): 0 is a straight
 * segment, + is an arc turning counter-clockwise from the vertex to the next one, - clockwise, 1 is a semicircle.
 */

private const val BULGE_EPS = 1e-12

fun bulgeToSweep(b: Double): Double = 4 * atan(b)
fun sweepToBulge(theta: Double): Double = tan(theta / 4)

val PolyS.segmentCount: Int get() = if (pts.size < 2) 0 else if (closed) pts.size else pts.size - 1
fun PolyS.bulgeAt(i: Int): Double = bulges?.getOrNull(i) ?: 0.0
val PolyS.hasArcs: Boolean get() = bulges?.any { abs(it) > BULGE_EPS } == true

/** Bulge list of the right size (open polylines: last value 0); null when every segment is straight. */
fun normBulges(count: Int, closed: Boolean, b: List<Double>?): List<Double>? {
    if (b == null) return null
    val out = List(count) { i -> if (!closed && i == count - 1) 0.0 else (b.getOrNull(i) ?: 0.0).takeIf { it.isFinite() } ?: 0.0 }
    return if (out.any { abs(it) > BULGE_EPS }) out else null
}

/** The arc of one bulged segment as a counter-clockwise [ArcS]; null when straight or degenerate. */
fun bulgeArc(p: PointD, q: PointD, bulge: Double, layer: String = "0"): ArcS? {
    if (!bulge.isFinite() || abs(bulge) < BULGE_EPS || p.dist(q) < 1e-12) return null
    return ArcBuild.startEndAngle(p, q, Math.toDegrees(bulgeToSweep(bulge)), layer).arc
}

/** Bulge of [arc] when travelled from [start] to [end] (its two end points, in either order): + if counter-clockwise. */
fun bulgeOfArc(arc: ArcS, start: PointD): Double {
    val sw = sweepOf(arc.a0, arc.a1)
    val startsHere = pointOnCircle(arc.c, arc.r, arc.a0).dist(start) <= pointOnCircle(arc.c, arc.r, arc.a1).dist(start)
    return sweepToBulge(if (startsHere) sw else -sw)
}

/** Bulge of the arc through three points p -> m -> q (0 if they are collinear). */
fun bulgeThrough(p: PointD, m: PointD, q: PointD): Double {
    val a = arcFrom3(p, m, q, "0") ?: return 0.0
    return bulgeOfArc(a, p)
}

/** Midpoint of a bulged segment's arc (the grip that reshapes it); the chord midpoint for straight segments. */
fun segmentMid(p: PointD, q: PointD, bulge: Double): PointD {
    val a = bulgeArc(p, q, bulge) ?: return (p + q) * 0.5
    return pointOnCircle(a.c, a.r, a.a0 + sweepOf(a.a0, a.a1) / 2)      // the arc is stored counter-clockwise, so this is its middle either way
}

/** One LineS / ArcS per segment (layer and properties of the polyline, fresh ids). */
fun polySegmentShapes(p: PolyS): List<Shape> {
    val n = p.pts.size
    return (0 until p.segmentCount).map { i ->
        val a = p.pts[i]; val b = p.pts[(i + 1) % n]
        bulgeArc(a, b, p.bulgeAt(i), p.layer)?.copy(props = p.props) ?: LineS(a, b, p.layer, props = p.props)
    }
}

/** The outline as curves (straight segments and arcs). */
fun polyCurves(p: PolyS): List<Curve> {
    val n = p.pts.size
    return (0 until p.segmentCount).map { i ->
        val a = p.pts[i]; val b = p.pts[(i + 1) % n]
        bulgeArc(a, b, p.bulgeAt(i))?.let { ArcC(it.c, it.r, it.a0, it.a1) } ?: SegC(a, b)
    }
}

fun polyLength(p: PolyS): Double {
    val n = p.pts.size
    var l = 0.0
    for (i in 0 until p.segmentCount) {
        val a = p.pts[i]; val b = p.pts[(i + 1) % n]
        val arc = bulgeArc(a, b, p.bulgeAt(i))
        l += if (arc != null) arc.r * sweepOf(arc.a0, arc.a1) else a.dist(b)
    }
    return l
}

/** Enclosed area of a CLOSED polyline including its arc segments (shoelace + circular segments). */
fun polyArea(p: PolyS): Double {
    val n = p.pts.size
    if (n < 2) return 0.0
    var a = 0.0
    for (i in 0 until n) { val q = p.pts[(i + 1) % n]; a += p.pts[i].x * q.y - q.x * p.pts[i].y }
    var total = a / 2
    for (i in 0 until p.segmentCount) {
        val b = p.bulgeAt(i)
        if (abs(b) < BULGE_EPS) continue
        val chord = p.pts[i].dist(p.pts[(i + 1) % n])
        val th = bulgeToSweep(b)
        val r = chord / (2 * sin(abs(th) / 2))
        total += r * r / 2 * (th - sin(th))                  // signed circular-segment area
    }
    return abs(total)
}

/** The same path travelled the other way: vertex order reversed, bulges negated and moved to their new start vertices. */
fun reversePoly(p: PolyS): PolyS {
    val n = p.pts.size
    val pts = p.pts.reversed()
    // "0.0 - x" instead of "-x": reversing must never produce a negative zero
    val nb = p.bulges?.let { old -> List(n) { i -> 0.0 - (old.getOrNull(Math.floorMod(n - 2 - i, n)) ?: 0.0) } }
    return p.copy(pts = pts, bulges = normBulges(n, p.closed, nb))
}

/** Direction (radians) in which the polyline leaves its LAST vertex (for continuing with a tangent arc); null if undefined. */
fun polyEndDirection(p: PolyS): Double? {
    if (p.pts.size < 2) return null
    val i = p.pts.size - 2
    val a = p.pts[i]; val b = p.pts.last()
    val arc = bulgeArc(a, b, p.bulgeAt(i))
    if (arc == null) { if (a.dist(b) < 1e-12) return null; return angleAt(a, b) }
    val sw = sweepOf(arc.a0, arc.a1)
    val ccw = pointOnCircle(arc.c, arc.r, arc.a0).dist(a) < pointOnCircle(arc.c, arc.r, arc.a1).dist(a)
    // at the end of a CCW arc the travel direction is the end angle + 90 deg; for a CW arc it is the end angle - 90 deg
    return if (ccw) arc.a0 + sw + PI / 2 else arc.a0 - PI / 2
}
