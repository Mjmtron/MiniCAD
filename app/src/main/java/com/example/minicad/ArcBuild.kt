package com.example.minicad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** [arc] = the result; [error] = why no arc could be built (shown to the user). Exactly one of them is non-null. */
class ArcResult2(val arc: ArcS?, val error: String?)

/**
 * AutoCAD's ARC construction methods as pure geometry. Arcs are stored counter-clockwise (a0 -> a1), so a clockwise arc
 * from A to B is stored as the counter-clockwise arc from B to A. Conventions follow AutoCAD: positive angles are
 * counter-clockwise, a negative chord length or radius asks for the MAJOR arc.
 */
object ArcBuild {
    private const val EPS = 1e-9

    private fun ok(a: ArcS) = ArcResult2(a, null)
    private fun fail(m: String) = ArcResult2(null, m)
    private fun finite(vararg v: Double) = v.all { it.isFinite() }
    private fun left(v: PointD) = PointD(-v.y, v.x)

    /** CCW arc from [p] to [q] with included angle [theta] (0 < theta < 2 pi). */
    private fun ccwFromChord(p: PointD, q: PointD, theta: Double, layer: String): ArcResult2 {
        val chord = p.dist(q)
        val r = chord / (2 * sin(theta / 2))
        val mid = (p + q) * 0.5
        val c = mid + left((q - p) * (1 / chord)) * (r * cos(theta / 2))
        return ok(ArcS(c, r, angleAt(c, p), angleAt(c, q), layer))
    }

    /** CCW arc about [c] starting at [a0] and sweeping [theta] (> 0). */
    private fun sweep(c: PointD, r: Double, a0: Double, theta: Double, layer: String) =
        ArcS(c, r, a0, a0 + theta, layer)

    // ------------------------------------------------------------ center-based

    /** Start, Center, End: counter-clockwise from the start; the end point only gives the final direction. */
    fun startCenterEnd(s: PointD, c: PointD, e: PointD, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, c.x, c.y, e.x, e.y)) return fail("Invalid point.")
        val r = s.dist(c)
        if (r < EPS) return fail("The start point cannot be the center.")
        if (e.dist(c) < EPS) return fail("The end point cannot be the center.")
        val a0 = angleAt(c, s); val a1 = angleAt(c, e)
        if (sweepOf(a0, a1) < 1e-9 || sweepOf(a0, a1) > 2 * PI - 1e-9) return fail("The end point is on the start ray - the arc would have no length.")
        return ok(ArcS(c, r, a0, a1, layer))
    }

    /** Start, Center, Angle: included angle, + counter-clockwise, - clockwise (|angle| must be between 0 and 360). */
    fun startCenterAngle(s: PointD, c: PointD, angleDeg: Double, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, c.x, c.y, angleDeg)) return fail("Invalid value.")
        val r = s.dist(c)
        if (r < EPS) return fail("The start point cannot be the center.")
        val th = Math.toRadians(abs(angleDeg))
        if (th < 1e-9 || th >= 2 * PI - 1e-9) return fail("The included angle must be between 0 and 360 degrees (not 0 or 360).")
        val a0 = angleAt(c, s)
        return ok(if (angleDeg > 0) sweep(c, r, a0, th, layer) else sweep(c, r, a0 - th, th, layer))
    }

    /** Start, Center, chord Length: positive = minor arc, negative = major arc; always counter-clockwise from the start. */
    fun startCenterLength(s: PointD, c: PointD, chordLen: Double, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, c.x, c.y, chordLen)) return fail("Invalid value.")
        val r = s.dist(c)
        if (r < EPS) return fail("The start point cannot be the center.")
        val l = abs(chordLen)
        if (l < EPS) return fail("The chord length must not be zero.")
        if (l > 2 * r + 1e-9) return fail("The chord is longer than the diameter (${fmt(2 * r)}).")
        val minor = 2 * asin((l / (2 * r)).coerceIn(-1.0, 1.0))
        val th = if (chordLen > 0) minor else 2 * PI - minor
        if (th >= 2 * PI - 1e-9) return fail("The chord is too short for a major arc.")
        return ok(sweep(c, r, angleAt(c, s), th, layer))
    }

    // ------------------------------------------------------------ start + end based

    /** Start, End, Angle: included angle, + counter-clockwise, - clockwise from the start. */
    fun startEndAngle(s: PointD, e: PointD, angleDeg: Double, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, e.x, e.y, angleDeg)) return fail("Invalid value.")
        if (s.dist(e) < EPS) return fail("The start and end points coincide.")
        val th = Math.toRadians(abs(angleDeg))
        if (th < 1e-9 || th >= 2 * PI - 1e-9) return fail("The included angle must be between 0 and 360 degrees (not 0 or 360).")
        return if (angleDeg > 0) ccwFromChord(s, e, th, layer) else ccwFromChord(e, s, th, layer)
    }

    /** Start, End, Radius: positive = minor arc, negative = major arc; counter-clockwise from start to end. */
    fun startEndRadius(s: PointD, e: PointD, radius: Double, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, e.x, e.y, radius)) return fail("Invalid value.")
        val chord = s.dist(e)
        if (chord < EPS) return fail("The start and end points coincide.")
        val r = abs(radius)
        if (r < EPS) return fail("The radius must not be zero.")
        if (r < chord / 2 - 1e-9) return fail("The radius is too small: it must be at least ${fmt(chord / 2)}.")
        val minor = 2 * asin((chord / (2 * r)).coerceIn(-1.0, 1.0))
        val th = if (radius > 0) minor else 2 * PI - minor
        if (th >= 2 * PI - 1e-9) return fail("No arc fits that radius.")
        return ccwFromChord(s, e, th, layer)
    }

    /** Start, End, Direction: [dirDeg] is the tangent direction of the arc AT the start point. */
    fun startEndDirection(s: PointD, e: PointD, dirDeg: Double, layer: String): ArcResult2 {
        if (!finite(s.x, s.y, e.x, e.y, dirDeg)) return fail("Invalid value.")
        val v = e - s
        val chord = v.len()
        if (chord < EPS) return fail("The start and end points coincide.")
        val d = PointD(cos(Math.toRadians(dirDeg)), sin(Math.toRadians(dirDeg)))
        val alpha = atan2(d.cross(v), d.dot(v))                    // signed angle from the direction to the chord
        if (abs(alpha) < 1e-9 || abs(abs(alpha) - PI) < 1e-9) return fail("The direction is along the chord - that would be a straight line, not an arc.")
        val r = chord / (2 * sin(abs(alpha)))
        val c = if (alpha > 0) s + left(d) * r else s - left(d) * r
        return ok(if (alpha > 0) ArcS(c, r, angleAt(c, s), angleAt(c, e), layer) else ArcS(c, r, angleAt(c, e), angleAt(c, s), layer))
    }

    // ------------------------------------------------------------ three points

    fun threePoint(p1: PointD, p2: PointD, p3: PointD, layer: String): ArcResult2 {
        if (!finite(p1.x, p1.y, p2.x, p2.y, p3.x, p3.y)) return fail("Invalid point.")
        val a = arcFrom3(p1, p2, p3, layer) ?: return fail("The points are collinear - no arc can pass through them.")
        return ok(a)
    }

    /** Where an arc starts / ends when read in its drawing direction (for tests and previews). */
    fun startPoint(a: ArcS) = pointOnCircle(a.c, a.r, a.a0)
    fun endPoint(a: ArcS) = pointOnCircle(a.c, a.r, a.a1)

}
