package com.example.minicad

import kotlin.math.PI
import kotlin.math.*
import kotlin.math.hypot
import kotlin.math.min

class DxfResult(val state: State, val imported: Int, val skipped: Map<String, Int>)

/** Reads ASCII DXF: LAYER table + LINE, CIRCLE, ARC, LWPOLYLINE, POLYLINE/VERTEX, POINT, RAY, XLINE. MiniCAD dimensions round-trip. */
object DxfReader {
    private class Rec(val type: String, val pairs: List<Pair<Int, String>>) {
        fun d(code: Int): Double? = pairs.firstOrNull { it.first == code }?.second?.toDoubleOrNull()
        fun i(code: Int): Int? = pairs.firstOrNull { it.first == code }?.second?.toDoubleOrNull()?.toInt()
        fun s(code: Int): String? = pairs.firstOrNull { it.first == code }?.second
    }

    /** Reads one SPLINE record: any degree, knots, weights (NURBS), control points and fit points; fit points alone are interpolated. */
    private fun readSpline(prs: List<Pair<Int, String>>, ly: String, pr: Props): Pair<SplineS?, String?> {
        var deg = 3
        val knots = ArrayList<Double>(); val weights = ArrayList<Double>(); val ctrl = ArrayList<PointD>(); val fit = ArrayList<PointD>()
        var cx: Double? = null; var fx: Double? = null
        var bad = false
        for ((c, v) in prs) {
            val d = v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            when (c) {
                71 -> deg = d?.toInt() ?: -1
                40 -> if (d != null) knots += d else bad = true
                41 -> if (d != null) weights += d else bad = true
                10 -> { cx = d; if (d == null) bad = true }
                20 -> { if (cx != null && d != null) ctrl += PointD(cx, d) else bad = true; cx = null }
                11 -> { fx = d; if (d == null) bad = true }
                21 -> { if (fx != null && d != null) fit += PointD(fx, d) else bad = true; fx = null }
            }
        }
        if (bad) return null to "SPLINE with unreadable numbers"
        if (ctrl.isEmpty()) {
            if (fit.size < 2) return null to "SPLINE without control or fit points"
            val sd = splineThrough(fit) ?: return null to "SPLINE whose fit points cannot be interpolated"
            return SplineS(sd, dedupePoints(fit), ly, props = pr) to null
        }
        if (weights.isNotEmpty() && weights.size != ctrl.size) return null to "SPLINE with ${weights.size} weights for ${ctrl.size} control points"
        val w = if (weights.isEmpty() || weights.all { abs(it - 1.0) < 1e-12 }) null else weights
        val sd = SplineData(deg, ctrl, w, knots)
        sd.problem()?.let { return null to "SPLINE: $it" }
        return SplineS(sd, if (fit.size >= 2) fit else null, ly, props = pr) to null
    }

    /** Reads one HATCH record: polyline paths and line / circular-arc edge paths. Pattern: user-defined, or reduced to its first line family. */
    private fun readHatch(prs: List<Pair<Int, String>>, ly: String, pr: Props): Pair<HatchS?, String?> {
        var k = 0
        fun code() = if (k < prs.size) prs[k].first else -1
        fun num(): Double? = prs.getOrNull(k)?.second?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
        fun need(c: Int): Double? { if (code() != c) return null; val v = num(); k++; return v }
        var solid = false; var first70 = true
        while (k < prs.size && code() != 91) { if (code() == 70 && first70) { solid = num()?.toInt() == 1; first70 = false }; k++ }
        if (k >= prs.size) return null to "HATCH without boundary data"
        val nLoops = num()?.toInt() ?: return null to "HATCH without a loop count"
        k++
        if (nLoops <= 0 || nLoops > 10000) return null to "HATCH with an unusable loop count"
        val loops = ArrayList<HatchLoop>()
        val bad = "HATCH boundary data is damaged"
        for (li in 0 until nLoops) {
            while (k < prs.size && code() != 92) k++
            if (k >= prs.size) return null to "HATCH boundary data is cut off"
            val flags = num()?.toInt() ?: 0; k++
            if (flags and 2 != 0) {
                val hasB = (need(72) ?: return null to bad).toInt() != 0
                need(73) ?: return null to bad
                val n = (need(93) ?: return null to bad).toInt()
                if (n < 2 || n > 200000) return null to bad
                val pts = ArrayList<PointD>(); val bl = ArrayList<Double>()
                for (i in 0 until n) {
                    val x = need(10) ?: return null to bad
                    val y = need(20) ?: return null to bad
                    var b = 0.0
                    if (hasB && code() == 42) b = need(42) ?: 0.0
                    pts += PointD(x, y); bl += b
                }
                if (pts.size < 3 && bl.none { abs(it) > 1e-12 }) return null to bad
                loops += HatchLoop(pts, bl)
            } else {
                val ne = (need(93) ?: return null to bad).toInt()
                if (ne < 1 || ne > 100000) return null to bad
                val edges = ArrayList<HEdge>()
                var circle: HatchLoop? = null
                for (ei in 0 until ne) {
                    when ((need(72) ?: return null to bad).toInt()) {
                        1 -> {
                            val x0 = need(10) ?: return null to bad; val y0 = need(20) ?: return null to bad
                            val x1 = need(11) ?: return null to bad; val y1 = need(21) ?: return null to bad
                            edges += HEdge(PointD(x0, y0), PointD(x1, y1), 0.0)
                        }
                        2 -> {
                            val cx = need(10) ?: return null to bad; val cy = need(20) ?: return null to bad
                            val r = need(40) ?: return null to bad
                            val a0 = Math.toRadians(need(50) ?: return null to bad); val a1 = Math.toRadians(need(51) ?: return null to bad)
                            val ccw = (need(73) ?: 1.0).toInt() != 0
                            if (!(r > 0)) return null to bad
                            val sw = if (ccw) norm2pi(a1 - a0) else -norm2pi(a0 - a1)
                            if (abs(sw) < 1e-9 || abs(abs(sw) - 2 * Math.PI) < 1e-9) {
                                if (ne != 1) return null to "HATCH boundary mixes a full circle with other edges"
                                circle = HatchLoop(listOf(PointD(cx + r, cy), PointD(cx - r, cy)), listOf(1.0, 1.0))
                            } else edges += HEdge(PointD(cx + r * cos(a0), cy + r * sin(a0)), PointD(cx + r * cos(a1), cy + r * sin(a1)), tan(sw / 4))
                        }
                        else -> return null to "HATCH with an ellipse or spline boundary edge (not supported)"
                    }
                }
                loops += circle ?: hatchLoopFromEdges(edges) ?: return null to "HATCH boundary edges do not form a closed loop"
            }
            if (code() == 97) { val c = num()?.toInt() ?: 0; k++; var n = 0; while (code() == 330 && n < c) { k++; n++ } }
        }
        var patType = 1; var ang = 0.0; var sp = 0.0; var dbl = false
        val defs = ArrayList<DoubleArray>()
        var j = k
        while (j < prs.size) {
            val v = prs[j].second.trim().toDoubleOrNull()
            if (v != null && v.isFinite()) when (prs[j].first) {
                76 -> patType = v.toInt(); 52 -> ang = v; 41 -> sp = v; 77 -> dbl = v.toInt() == 1
                53 -> defs += doubleArrayOf(v, 0.0, 0.0, 0.0, 0.0)
                43 -> defs.lastOrNull()?.set(1, v); 44 -> defs.lastOrNull()?.set(2, v)
                45 -> defs.lastOrNull()?.set(3, v); 46 -> defs.lastOrNull()?.set(4, v)
            }
            j++
        }
        if (solid) return HatchS(loops, HATCH_SOLID, 0.0, 1.0, PointD(0.0, 0.0), ly, props = pr) to null
        val d0 = defs.firstOrNull()
        val origin = if (d0 != null) PointD(d0[1], d0[2]) else PointD(0.0, 0.0)
        val angle: Double; val spacing: Double; val cross: Boolean
        if (patType == 0) { angle = Math.toRadians(ang); spacing = abs(sp); cross = dbl }
        else {
            d0 ?: return null to "HATCH pattern without line definitions"
            val a = Math.toRadians(d0[0])
            angle = a; spacing = abs(d0[3] * -sin(a) + d0[4] * cos(a))
            val d1 = defs.getOrNull(1)
            cross = d1 != null && abs(abs(((d1[0] - d0[0]) % 180 + 180) % 180) - 90) < 1e-3
        }
        if (!(spacing > 1e-9)) return null to "HATCH pattern without a usable line spacing"
        return HatchS(loops, if (cross) HATCH_CROSS else HATCH_LINES, angle, spacing, origin, ly, props = pr) to null
    }

    private fun records(text: String): List<Rec> {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        val out = ArrayList<Rec>()
        var type = ""
        var cur = ArrayList<Pair<Int, String>>()
        var started = false
        fun flush() { if (started) out += Rec(type, cur); cur = ArrayList(); started = false }
        var i = 0
        while (i + 1 < lines.size) {
            val code = lines[i].trim().toIntOrNull()
            if (code == null) { i += 1; continue }
            // text content (codes 1 and 3) keeps its leading / trailing spaces; everything else is trimmed
            val v = if (code == 1 || code == 3) lines[i + 1] else lines[i + 1].trim()
            i += 2
            when (code) {
                0 -> { flush(); type = v.uppercase(); started = true }
                999 -> { flush(); out += Rec("#C", listOf(999 to v)) }
                else -> if (started) cur += (code to v)
            }
        }
        flush()
        return out
    }


    fun parse(text: String): DxfResult {
        if (text.startsWith("AutoCAD Binary DXF")) throw IllegalArgumentException("Binary DXF is not supported - save it as ASCII DXF.")
        val recs = records(text)
        if (recs.isEmpty()) throw IllegalArgumentException("This does not look like a DXF file.")

        val layers = LinkedHashMap<String, Layer>()
        layers["0"] = Layer("0")
        val shapes = ArrayList<Shape>()
        val skipped = LinkedHashMap<String, Int>()
        fun skip(t: String) { skipped[t] = (skipped[t] ?: 0) + 1 }

        var ltscale = 1.0
        var celtscale = 1.0
        var units = Units()
        var dimStyle = DimStyle()

        /** Linetype name from the file -> built-in name; unknown names are reported and shown continuous. */
        fun ltypeOf(n: String?): String {
            Ltype.canonical(n)?.let { return it }
            if (n != null && n.isNotBlank() && !n.equals("CONTINUOUS", true)) skip("linetype \"$n\" (shown as Continuous)")
            return "Continuous"
        }

        /** Object-level colour / linetype / scale / lineweight of an entity record (absent = BYLAYER). */
        fun propsOf(r: Rec): Props {
            val col = r.i(62)
            val color = if (col == null || col == 256 || col < 0) Props.BYLAYER_COLOR else if (col in 0..255) col else Props.BYLAYER_COLOR
            val lt = r.s(6)
            val linetype = if (lt == null || lt.equals("BYLAYER", true) || lt.equals("BYBLOCK", true)) Props.BYLAYER else ltypeOf(lt)
            val sc = r.d(48)?.takeIf { it > 0 } ?: 1.0
            val lw = r.i(370)
            val weight = if (lw == null || lw < 0) Props.BYLAYER_WEIGHT else lw / 100.0
            return Props(color, linetype, weight, sc)
        }

        fun layerFor(name: String?): String {
            val n = if (name.isNullOrBlank()) "0" else name
            if (!layers.containsKey(n)) layers[n] = Layer(n)
            return n
        }

        var section = ""
        var i = 0
        while (i < recs.size) {
            val r = recs[i]
            when (r.type) {
                "SECTION" -> {
                    section = r.s(2)?.uppercase() ?: ""
                    if (section == "HEADER") {
                        var k = 0
                        while (k < r.pairs.size) {
                            val (c, v) = r.pairs[k]
                            if (c == 9 && k + 1 < r.pairs.size) {
                                val num = r.pairs[k + 1].second.trim().toDoubleOrNull()
                                val name = v.uppercase()
                                if (num != null && num.isFinite()) {
                                    when (name) {
                                        "\$LTSCALE" -> if (num > 0) ltscale = num
                                        "\$CELTSCALE" -> if (num > 0) celtscale = num
                                        "\$INSUNITS" -> units = units.copy(insUnits = num.toInt())
                                        "\$LUNITS" -> units = units.copy(linear = when (num.toInt()) {
                                            3 -> LinearFormat.ENGINEERING
                                            4 -> LinearFormat.ARCHITECTURAL
                                            5 -> LinearFormat.FRACTIONAL
                                            1 -> { skip("scientific length units (shown as Decimal)"); LinearFormat.DECIMAL }
                                            else -> LinearFormat.DECIMAL
                                        })
                                        "\$LUPREC" -> units = units.copy(precision = num.toInt().coerceIn(0, 8))
                                        "\$AUNITS" -> units = units.copy(angle = when (num.toInt()) {
                                            1 -> AngleFormat.DMS
                                            3 -> AngleFormat.RADIANS
                                            2 -> { skip("grad angle units (shown as Degrees)"); AngleFormat.DEGREES }
                                            4 -> { skip("surveyor angle units (shown as Degrees)"); AngleFormat.DEGREES }
                                            else -> AngleFormat.DEGREES
                                        })
                                        "\$AUPREC" -> units = units.copy(anglePrecision = num.toInt().coerceIn(0, 8))
                                        "\$DIMTXT" -> if (num > 0) dimStyle = dimStyle.copy(textHeight = num)
                                        "\$DIMASZ" -> if (num > 0) dimStyle = dimStyle.copy(arrowSize = num)
                                        "\$DIMEXO" -> if (num >= 0) dimStyle = dimStyle.copy(extGap = num)
                                        "\$DIMEXE" -> if (num >= 0) dimStyle = dimStyle.copy(extOver = num)
                                        "\$DIMSCALE" -> if (num > 0) dimStyle = dimStyle.copy(scale = num)
                                    }
                                }
                            }
                            k++
                        }
                    }
                }
                "ENDSEC" -> section = ""
                "LAYER" -> if (section == "TABLES") {
                    val name = r.s(2) ?: ""
                    if (name.isNotEmpty() && !name.startsWith("*")) {
                        val col = r.i(62) ?: 7
                        val flags = r.i(70) ?: 0
                        val aci = if (col == 0) 7 else kotlin.math.abs(col)
                        val lw = r.i(370)
                        layers[name] = Layer(
                            name, aci, ltypeOf(r.s(6)), if (lw == null || lw < 0) 0.25 else lw / 100.0,
                            on = col >= 0, frozen = flags and 1 != 0, locked = flags and 4 != 0
                        )
                    }
                }
                "#C" -> if (section == "ENTITIES") {
                    val v = r.s(999) ?: ""
                    if (v.startsWith("MINICAD-DIM2|")) {
                        val t = v.split('|')
                        try {
                            val a = PointD(t[1].toDouble(), t[2].toDouble())
                            val b = PointD(t[3].toDouble(), t[4].toDouble())
                            val loc = PointD(t[5].toDouble(), t[6].toDouble())
                            val kind = DimKind.valueOf(t[7])
                            val tp = if (t[8] == "-") null else PointD(t[8].toDouble(), t[9].toDouble())
                            val p3 = if (t[10] == "-") null else PointD(t[10].toDouble(), t[11].toDouble())
                            val ov = if (t[12].startsWith("~")) t[12].drop(1).replace("%0A", "\n").replace("%7C", "|").replace("%25", "%") else null
                            val n = t[13].toInt()
                            val ly = layerFor(t.drop(14).joinToString("|"))
                            val pr0 = recs.getOrNull(i + 1)?.let { propsOf(it) } ?: Props.DEFAULT
                            shapes += DimS(a, b, loc, kind, tp, ly, props = pr0, p3 = p3, textOverride = ov)
                            i += n      // skip the lines / arc / arrowheads / text that belong to this dimension
                        } catch (ex: Exception) { skip("malformed dimension record (its lines are imported as plain geometry)") }
                    } else if (v.startsWith("MINICAD-DIM|")) {
                        val t = v.split('|')
                        try {
                            val a = PointD(t[1].toDouble(), t[2].toDouble())
                            val b = PointD(t[3].toDouble(), t[4].toDouble())
                            val loc = PointD(t[5].toDouble(), t[6].toDouble())
                            val kind = DimKind.valueOf(t[7])
                            val tp = if (t[8] == "-") null else PointD(t[8].toDouble(), t[9].toDouble())
                            val n = t[10].toInt()
                            val ly = layerFor(t.drop(11).joinToString("|"))
                            shapes += DimS(a, b, loc, kind, tp, ly)
                            i += n      // skip the lines / arrowheads / text that belong to this dimension
                        } catch (ex: Exception) { /* malformed comment: fall back to plain entities */ }
                    }
                }
                else -> if (section == "ENTITIES") {
                    val ly = layerFor(r.s(8))
                    val pr = propsOf(r)
                    when (r.type) {
                        "LINE" -> {
                            val x1 = r.d(10); val y1 = r.d(20); val x2 = r.d(11); val y2 = r.d(21)
                            if (x1 != null && y1 != null && x2 != null && y2 != null)
                                shapes += LineS(PointD(x1, y1), PointD(x2, y2), ly, props = pr)
                        }
                        "SPLINE" -> {
                            val (sp, why) = readSpline(r.pairs, ly, pr)
                            if (sp != null) shapes += sp else skip(why ?: "SPLINE")
                        }
                        "HATCH" -> {
                            val (h, why) = readHatch(r.pairs, ly, pr)
                            if (h != null) shapes += h else skip(why ?: "HATCH")
                        }
                        "ELLIPSE" -> {
                            val x = r.d(10); val y = r.d(20); val ax = r.d(11); val ay = r.d(21)
                            val ratio = r.d(40) ?: 1.0
                            val s0 = r.d(41) ?: 0.0; val s1 = r.d(42) ?: TAU
                            val ok = x != null && y != null && ax != null && ay != null && x.isFinite() && y.isFinite() && ax.isFinite() && ay.isFinite() &&
                                hypot(ax, ay) > 1e-12 && ratio.isFinite() && ratio > 1e-6 && ratio <= 1.0 + 1e-12 && s0.isFinite() && s1.isFinite()
                            if (!ok) skip("ELLIPSE with unusable geometry")
                            else {
                                val sw = s1 - s0
                                val full = abs(sw) < 1e-9 || abs(abs(sw) - TAU) < 1e-6          // other programs may write 2*pi with only 6 decimals
                                shapes += EllipseS(PointD(x!!, y!!), PointD(ax!!, ay!!), min(ratio, 1.0), if (full) 0.0 else norm2pi(s0), if (full) 0.0 else norm2pi(s1), ly, props = pr)
                            }
                        }
                        "POINT" -> {
                            val x = r.d(10); val y = r.d(20)
                            if (x != null && y != null && x.isFinite() && y.isFinite()) shapes += PointS(PointD(x, y), ly, props = pr) else skip("POINT without a usable location")
                        }
                        "RAY", "XLINE" -> {
                            val x = r.d(10); val y = r.d(20); val dx = r.d(11); val dy = r.d(21)
                            val ok = x != null && y != null && dx != null && dy != null && x.isFinite() && y.isFinite() && dx.isFinite() && dy.isFinite() && hypot(dx, dy) > 1e-12
                            if (!ok) skip("${r.type} without a usable direction")
                            else {
                                val u = PointD(dx!!, dy!!).unit()
                                shapes += if (r.type == "RAY") RayS(PointD(x!!, y!!), u, ly, props = pr) else XLineS(PointD(x!!, y!!), u, ly, props = pr)
                            }
                        }
                        "CIRCLE" -> {
                            val x = r.d(10); val y = r.d(20); val rad = r.d(40)
                            if (x != null && y != null && rad != null && rad > 0) {
                                val flip = (r.d(230) ?: 1.0) < 0
                                shapes += CircleS(PointD(if (flip) -x else x, y), rad, ly, props = pr)
                            }
                        }
                        "ARC" -> {
                            val x = r.d(10); val y = r.d(20); val rad = r.d(40)
                            val s0 = Math.toRadians(r.d(50) ?: 0.0); val e0 = Math.toRadians(r.d(51) ?: 360.0)
                            if (x != null && y != null && rad != null && rad > 0) {
                                val flip = (r.d(230) ?: 1.0) < 0
                                shapes += if (flip) ArcS(PointD(-x, y), rad, PI - e0, PI - s0, ly, props = pr)
                                else ArcS(PointD(x, y), rad, s0, e0, ly, props = pr)
                            }
                        }
                        "LWPOLYLINE" -> {
                            val pts = ArrayList<PointD>()
                            val bl = ArrayList<Double>()
                            var px: Double? = null
                            for ((c, v) in r.pairs) {
                                when (c) {
                                    10 -> px = v.toDoubleOrNull()
                                    20 -> { val y = v.toDoubleOrNull(); val x = px; if (x != null && y != null) { pts += PointD(x, y); bl += 0.0 }; px = null }
                                    42 -> if (bl.isNotEmpty()) bl[bl.size - 1] = v.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0     // belongs to the vertex just read
                                }
                            }
                            val closedLw = (r.i(70) ?: 0) and 1 != 0
                            if (pts.size >= 2) shapes += PolyS(pts, closedLw, ly, props = pr, bulges = normBulges(pts.size, closedLw, bl))
                        }
                        "POLYLINE" -> {
                            val closed = (r.i(70) ?: 0) and 1 != 0
                            val pts = ArrayList<PointD>()
                            val bl = ArrayList<Double>()
                            var j = i + 1
                            while (j < recs.size && recs[j].type == "VERTEX") {
                                val x = recs[j].d(10); val y = recs[j].d(20)
                                if (x != null && y != null) { pts += PointD(x, y); bl += recs[j].d(42)?.takeIf { it.isFinite() } ?: 0.0 }
                                j++
                            }
                            if (j < recs.size && recs[j].type == "SEQEND") j++
                            i = j - 1
                            if (pts.size >= 2) shapes += PolyS(pts, closed, ly, props = pr, bulges = normBulges(pts.size, closed, bl))
                        }
                        "VERTEX", "SEQEND" -> {}
                        "TEXT" -> {
                            val x = r.d(10); val y = r.d(20)
                            val h = r.d(40)?.takeIf { it > 0 }
                            if (x != null && y != null && h != null) {
                                val ap = r.d(11)?.let { ax -> r.d(21)?.let { ay -> PointD(ax, ay) } }
                                val (t, approx) = TextCodec.fromText(
                                    PointD(x, y), ap, r.s(1) ?: "", h, Math.toRadians(r.d(50) ?: 0.0),
                                    r.i(72) ?: 0, r.i(73) ?: 0, ly, pr)
                                if (t.text.isNotEmpty()) shapes += t
                                if (approx) skip("TEXT aligned/fit justification (shown left-justified)")
                                if ((r.d(41) ?: 1.0) != 1.0 || (r.d(51) ?: 0.0) != 0.0) skip("TEXT width factor / oblique angle (ignored)")
                            } else skip("TEXT without position or height")
                        }
                        "MTEXT" -> {
                            val x = r.d(10); val y = r.d(20)
                            val h = r.d(40)?.takeIf { it > 0 }
                            if (x != null && y != null && h != null) {
                                val raw = r.pairs.filter { it.first == 3 }.joinToString("") { it.second } + (r.s(1) ?: "")
                                val dir = r.d(11)?.let { dx -> r.d(21)?.let { dy -> Math.atan2(dy, dx) } }
                                val rot = r.d(50)?.let { Math.toRadians(it) } ?: dir ?: 0.0
                                val t = TextCodec.fromMText(PointD(x, y), raw, h, rot, r.i(71) ?: 1, ly, pr)
                                if (t.text.isNotEmpty()) shapes += t
                                val w = r.d(41)
                                if (w != null && w > 0 && textWidth(t) > w * 1.02) skip("MTEXT word wrap (lines kept as written)")
                            } else skip("MTEXT without position or height")
                        }
                        else -> skip(r.type)
                    }
                }
            }
            i++
        }
        if (shapes.isEmpty() && layers.size <= 1 && skipped.isEmpty()) throw IllegalArgumentException("No drawing data found in this DXF.")
        return DxfResult(State(shapes, layers.values.toList(), "0", ltscale, celtscale, units, dimStyle), shapes.size, skipped)
    }
}
