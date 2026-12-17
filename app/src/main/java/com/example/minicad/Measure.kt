package com.example.minicad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/** Pure measurement helpers (DIST / AREA / ID / LIST). No UI, no document access. */
object Measure {
    /** Up to 4 decimals, trailing zeros removed ("12.5", "3", "0.3333"). */
    fun num(v: Double, digits: Int = 4): String {
        if (!v.isFinite()) return "?"
        var s = String.format(java.util.Locale.US, "%.${digits}f", v)
        if (s.contains('.')) s = s.trimEnd('0').trimEnd('.')
        return if (s == "-0") "0" else s
    }

    private val u: Units get() = DisplayUnits.current

    fun pt(p: PointD) = "X=${u.length(p.x)}, Y=${u.length(p.y)}"

    /** Unsigned area of a simple polygon (shoelace). Fewer than 3 points -> 0. */
    fun polygonArea(pts: List<PointD>): Double {
        if (pts.size < 3) return 0.0
        var a = 0.0
        for (i in pts.indices) { val q = pts[(i + 1) % pts.size]; a += pts[i].x * q.y - q.x * pts[i].y }
        return abs(a) / 2
    }

    fun pathLength(pts: List<PointD>, closed: Boolean): Double {
        var l = 0.0
        for (i in 0 until pts.size - 1) l += pts[i].dist(pts[i + 1])
        if (closed && pts.size > 2) l += pts.last().dist(pts.first())
        return l
    }

    /** Length of a curve (circumference for circles, perimeter for closed polylines). Null for dimensions. */
    fun length(s: Shape): Double? = when (s) {
        is LineS -> s.a.dist(s.b)
        is CircleS -> 2 * PI * s.r
        is ArcS -> s.r * sweepOf(s.a0, s.a1)
        is PolyS -> polyLength(s)
        is DimS -> null
        is TextS -> null
        is EllipseS -> ellipseLength(s)
        is HatchS -> hatchPerimeter(s)
        is SplineS -> s.sp.length()
        is PointS, is RayS, is XLineS -> null            // no finite length
    }

    /** Enclosed area: circles and closed polylines only. */
    fun area(s: Shape): Double? = when (s) {
        is CircleS -> PI * s.r * s.r
        is EllipseS -> ellipseArea(s)
        is HatchS -> hatchArea(s)
        is PolyS -> if (s.closed) polyArea(s) else null
        else -> null
    }

    fun distText(a: PointD, b: PointD): String {
        val dx = b.x - a.x; val dy = b.y - a.y
        return "Distance = ${u.length(hypot(dx, dy))},  Angle in XY plane = ${u.angle(angDeg(a, b))},  \u0394X = ${u.length(dx)},  \u0394Y = ${u.length(dy)}"
    }

    fun areaText(pts: List<PointD>): String =
        "Area = ${u.area(polygonArea(pts))},  Perimeter = ${u.length(pathLength(pts, true))}"

    fun areaText(s: Shape): String? {
        val a = area(s) ?: return null
        val per = length(s) ?: return null
        return (if (s is CircleS) "Circle: " else "Polyline: ") + "Area = ${u.area(a)},  ${if (s is CircleS) "Circumference" else "Perimeter"} = ${u.length(per)}"
    }

    private fun propsLine(p: Props): String? {
        if (p.isDefault) return null
        val parts = ArrayList<String>()
        if (p.color != Props.BYLAYER_COLOR) parts += "Color ${if (p.color == Props.BYBLOCK_COLOR) "BYBLOCK" else p.color.toString()}"
        if (!p.linetype.equals(Props.BYLAYER, true)) parts += "Linetype ${p.linetype}"
        if (p.weight >= 0) parts += "Lineweight ${num(p.weight, 2)} mm"
        if (p.ltscale != 1.0) parts += "Linetype scale ${num(p.ltscale)}"
        return parts.joinToString(", ")
    }

    /** Multi-line AutoCAD-style LIST description of one object. */
    fun describe(s: Shape): String {
        val sb = StringBuilder()
        fun line(t: String) { sb.append("  ").append(t).append('\n') }
        when (s) {
            is LineS -> {
                sb.append("LINE    Layer: ${s.layer}\n")
                line("From point: ${pt(s.a)}")
                line("To point:   ${pt(s.b)}")
                line("Length = ${u.length(s.a.dist(s.b))},  Angle = ${u.angle(angDeg(s.a, s.b))}")
                line("\u0394X = ${u.length(s.b.x - s.a.x)},  \u0394Y = ${u.length(s.b.y - s.a.y)}")
            }
            is CircleS -> {
                sb.append("CIRCLE    Layer: ${s.layer}\n")
                line("Center point: ${pt(s.c)}")
                line("Radius = ${u.length(s.r)},  Diameter = ${u.length(2 * s.r)}")
                line("Circumference = ${u.length(2 * PI * s.r)},  Area = ${u.area(PI * s.r * s.r)}")
            }
            is ArcS -> {
                sb.append("ARC    Layer: ${s.layer}\n")
                line("Center point: ${pt(s.c)}")
                line("Radius = ${u.length(s.r)}")
                val sp = pointOnCircle(s.c, s.r, s.a0); val ep = pointOnCircle(s.c, s.r, s.a1)
                line("Start angle = ${u.angle(Math.toDegrees(norm2pi(s.a0)))},  End angle = ${u.angle(Math.toDegrees(norm2pi(s.a1)))}")
                line("Start point: ${pt(sp)}")
                line("End point:   ${pt(ep)}")
                line("Included angle = ${u.angle(Math.toDegrees(sweepOf(s.a0, s.a1)))},  Arc length = ${u.length(s.r * sweepOf(s.a0, s.a1))}")
            }
            is PolyS -> {
                sb.append("POLYLINE    Layer: ${s.layer}\n")
                val arcs = (0 until s.segmentCount).count { kotlin.math.abs(s.bulgeAt(it)) > 1e-12 }
                line("${if (s.closed) "Closed" else "Open"},  ${s.pts.size} vertices" + if (arcs > 0) ",  $arcs arc segment${if (arcs == 1) "" else "s"}" else "")
                s.pts.take(8).forEachIndexed { i, p -> line("  [${i + 1}] ${pt(p)}") }
                if (s.pts.size > 8) line("  ... ${s.pts.size - 8} more")
                line((if (s.closed) "Perimeter" else "Length") + " = ${u.length(polyLength(s))}")
                if (s.closed) line("Area = ${u.area(polyArea(s))}")
            }
            is SplineS -> {
                sb.append("SPLINE    Layer: ${s.layer}\n")
                line("Degree ${s.sp.deg},  ${s.sp.n} control points" + (s.fit?.let { ",  ${it.size} fit points" } ?: "") + (if (s.sp.weights != null) ",  rational (NURBS)" else ""))
                line("Start point: ${pt(s.sp.start())}"); line("End point:   ${pt(s.sp.end())}")
                line("Length = ${u.length(s.sp.length())}")
            }
            is HatchS -> {
                sb.append("HATCH    Layer: ${s.layer}\n")
                line("Pattern: ${s.pattern}" + (if (s.pattern != HATCH_SOLID) ",  Angle = ${u.angle(Math.toDegrees(norm2pi(s.angle)))},  Spacing = ${u.length(s.spacing)}" else ""))
                line("Loops: ${s.loops.size},  Area = ${u.area(hatchArea(s))},  Perimeter = ${u.length(hatchPerimeter(s))}")
            }
            is EllipseS -> {
                val fr = ellFrame(s)
                sb.append(if (s.isFull()) "ELLIPSE" else "ELLIPSE ARC").append("    Layer: ${s.layer}\n")
                line("Center point: ${pt(s.c)}")
                line("Major radius = ${u.length(fr.A)},  Minor radius = ${u.length(fr.B)},  Ratio = ${fmtNum(s.ratio)}")
                line("Major axis angle = ${u.angle(Math.toDegrees(norm2pi(kotlin.math.atan2(s.a.y, s.a.x))))}")
                if (!s.isFull()) { line("Start point: ${pt(s.startPoint())}"); line("End point:   ${pt(s.endPoint())}") }
                line((if (s.isFull()) "Circumference" else "Arc length") + " = ${u.length(ellipseLength(s))}" + (ellipseArea(s)?.let { ",  Area = ${u.area(it)}" } ?: ""))
            }
            is PointS -> {
                sb.append("POINT    Layer: ${s.layer}\n")
                line("Location: ${pt(s.p)}")
            }
            is RayS -> {
                sb.append("RAY    Layer: ${s.layer}\n")
                line("Start point: ${pt(s.o)}")
                line("Direction angle = ${u.angle(Math.toDegrees(norm2pi(kotlin.math.atan2(s.d.y, s.d.x))))},  Unit vector = (${fmtNum(s.d.x)}, ${fmtNum(s.d.y)})")
            }
            is XLineS -> {
                sb.append("XLINE    Layer: ${s.layer}\n")
                line("Through point: ${pt(s.o)}")
                line("Direction angle = ${u.angle(Math.toDegrees(norm2pi(kotlin.math.atan2(s.d.y, s.d.x))))},  Unit vector = (${fmtNum(s.d.x)}, ${fmtNum(s.d.y)})")
            }
            is TextS -> {
                val lines = textLines(s)
                sb.append(if (lines.size > 1) "MTEXT" else "TEXT").append("    Layer: ${s.layer}\n")
                line("Insertion point: ${pt(s.pos)}")
                line("Height = ${u.length(s.height)},  Rotation = ${u.angle(Math.toDegrees(norm2pi(s.rot)))},  Justify = ${listOf("Left", "Center", "Right")[s.align.coerceIn(0, 2)]}")
                line("Contents (${lines.size} line${if (lines.size == 1) "" else "s"}):")
                lines.take(5).forEach { line("  \"$it\"") }
                if (lines.size > 5) line("  ... ${lines.size - 5} more")
            }
            is DimS -> {
                val lay = dimLayout(s)
                sb.append("DIMENSION (${dimKindName(s.kind)})    Layer: ${s.layer}\n")
                when (s.kind) {
                    DimKind.RADIUS, DimKind.DIAMETER -> { line("Center: ${pt(s.a)}"); line("Point on circle: ${pt(s.b)}") }
                    DimKind.ANGULAR -> { line("Vertex: ${pt(s.a)}"); line("First point: ${pt(s.b)}"); s.p3?.let { line("Second point: ${pt(it)}") } }
                    else -> line("Defining points: ${pt(s.a)}  and  ${pt(s.b)}")
                }
                line("Measurement = ${dimMeasured(s.kind, lay.value)}")
                if (s.textOverride != null) line("Text override = \"${s.textOverride}\"  (shows \"${lay.text}\")")
            }
        }
        propsLine(s.props)?.let { line(it) }
        return sb.toString().trimEnd()
    }
}
