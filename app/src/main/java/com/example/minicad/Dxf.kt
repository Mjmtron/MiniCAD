package com.example.minicad

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * ASCII DXF - layers (colour / on / frozen / locked / linetype) and all entity types.
 * Two flavours: plain R12 (AC1009, the smallest file, read by anything) and R2000 (AC1015, with handles, owners, subclass markers, the
 * standard tables, block records and an OBJECTS section). R2000 is chosen automatically when the drawing holds an entity that R12 does
 * not have (RAY, XLINE, ELLIPSE, HATCH, SPLINE, multi-line text); pass [version] 1009 or 2000 to force one.
 */
object Dxf {
    private fun f(v: Double) = String.format(Locale.US, "%.6f", v)

    /** Entities that did not exist in R12. */
    private fun needs2000(s: Shape) = s is RayS || s is XLineS || s is EllipseS || s is HatchS || s is SplineS || (s is TextS && textLines(s).size > 1)

    fun write(st: State, version: Int? = null): String {
        val v2000 = version == 2000 || (version == null && st.shapes.any { needs2000(it) })
        val sb = StringBuilder()
        fun g(code: Int, v: Any) {
            sb.append(code).append('\n')
            sb.append(if (v is Double) f(v) else v.toString()).append('\n')
        }
        fun pt(c: Int, p: PointD) { g(c, p.x); g(c + 10, p.y); g(c + 20, 0.0) }
        /** Layer plus object overrides. Only non-default values are written (BYLAYER = absent). */
        fun common(layer: String, pr: Props) {
            g(8, layer)
            if (!pr.linetype.equals(Props.BYLAYER, true)) g(6, pr.linetype.uppercase())
            if (pr.color != Props.BYLAYER_COLOR) g(62, pr.color)
            if (pr.ltscale != 1.0) g(48, pr.ltscale)
            if (pr.weight >= 0) g(370, Math.round(pr.weight * 100).toInt())
        }
        var nextHandle = 0x100L
        fun newHandle(): String = java.lang.Long.toHexString(nextHandle++).uppercase()
        val modelRec = "1F"; val paperRec = "1B"                                  // block records of model and paper space
        /** Start of an entity: R2000 adds handle, owner and the AcDbEntity / [sub] subclass markers. */
        fun begin(type: String, layer: String, pr: Props, sub: String?) {
            g(0, type)
            if (v2000) { g(5, newHandle()); g(330, modelRec); g(100, "AcDbEntity") }
            common(layer, pr)
            if (v2000 && sub != null) g(100, sub)
        }
        fun line(layer: String, p: PointD, q: PointD, pr: Props = Props.DEFAULT) { begin("LINE", layer, pr, "AcDbLine"); pt(10, p); pt(11, q) }

        g(0, "SECTION"); g(2, "HEADER"); g(9, "\$ACADVER"); g(1, if (v2000) "AC1015" else "AC1009")
        if (v2000) { g(9, "\$HANDSEED"); g(5, "FFFFFFF") }
        g(9, "\$LTSCALE"); g(40, st.ltscale)
        g(9, "\$CELTSCALE"); g(40, st.celtscale)
        val un = st.units
        g(9, "\$INSUNITS"); g(70, un.insUnits)
        g(9, "\$LUNITS"); g(70, when (un.linear) { LinearFormat.DECIMAL -> 2; LinearFormat.ENGINEERING -> 3; LinearFormat.ARCHITECTURAL -> 4; LinearFormat.FRACTIONAL -> 5 })
        g(9, "\$LUPREC"); g(70, un.precision.coerceIn(0, 8))
        g(9, "\$AUNITS"); g(70, when (un.angle) { AngleFormat.DEGREES -> 0; AngleFormat.DMS -> 1; AngleFormat.RADIANS -> 3 })
        g(9, "\$AUPREC"); g(70, un.anglePrecision.coerceIn(0, 8))
        val ds = st.dimStyle
        g(9, "\$DIMTXT"); g(40, ds.textHeight)
        g(9, "\$DIMASZ"); g(40, ds.arrowSize)
        g(9, "\$DIMEXO"); g(40, ds.extGap)
        g(9, "\$DIMEXE"); g(40, ds.extOver)
        g(9, "\$DIMSCALE"); g(40, ds.scale)
        g(0, "ENDSEC")

        if (v2000) {
            g(0, "SECTION"); g(2, "CLASSES"); g(0, "ENDSEC")
            g(0, "SECTION"); g(2, "TABLES")
            fun table(name: String, count: Int, body: (String) -> Unit) {
                val th = newHandle()
                g(0, "TABLE"); g(2, name); g(5, th); g(330, "0"); g(100, "AcDbSymbolTable"); g(70, count)
                body(th); g(0, "ENDTAB")
            }
            fun rec(type: String, th: String, sub: String, name: String, flags: Int = 0) {
                g(0, type); g(if (type == "DIMSTYLE") 105 else 5, newHandle()); g(330, th); g(100, "AcDbSymbolTableRecord"); g(100, sub); g(2, name); g(70, flags)
            }
            table("VPORT", 1) { th ->
                rec("VPORT", th, "AcDbViewportTableRecord", "*ACTIVE")
                pt(10, PointD(0.0, 0.0)); pt(11, PointD(1.0, 1.0)); pt(12, PointD(0.0, 0.0)); pt(13, PointD(0.0, 0.0)); pt(14, PointD(10.0, 10.0)); pt(15, PointD(0.0, 0.0))
                pt(16, PointD(0.0, 0.0)); g(36, 1.0); pt(17, PointD(0.0, 0.0)); g(40, 100.0); g(41, 1.5); g(42, 50.0)
            }
            val names = (listOf("ByBlock", "ByLayer") + (if (Ltype.names.any { it.equals("Continuous", true) }) emptyList() else listOf("Continuous")) + Ltype.names)
            table("LTYPE", names.size) { th ->
                for (n in names) {
                    rec("LTYPE", th, "AcDbLinetypeTableRecord", if (n == "ByBlock" || n == "ByLayer") n else n.uppercase())
                    val pat = Ltype.pattern(n)
                    g(3, if (pat == null) "Solid line" else n)
                    g(72, 65); g(73, pat?.size ?: 0); g(40, pat?.sum() ?: 0.0)
                    if (pat != null) pat.forEachIndexed { i, d -> g(49, if (i % 2 == 0) d else -d); g(74, 0) }
                }
            }
            val layers = if (st.layers.any { it.name == "0" }) st.layers else listOf(Layer("0")) + st.layers
            table("LAYER", layers.size) { th ->
                for (l in layers) {
                    rec("LAYER", th, "AcDbLayerTableRecord", l.name, (if (l.frozen) 1 else 0) or (if (l.locked) 4 else 0))
                    g(62, if (l.on) l.aci else -l.aci); g(6, l.linetype.uppercase()); g(370, Math.round(l.weight * 100).toInt())
                }
            }
            table("STYLE", 1) { th -> rec("STYLE", th, "AcDbTextStyleTableRecord", "Standard"); g(40, 0.0); g(41, 1.0); g(50, 0.0); g(71, 0); g(42, 0.2); g(3, "txt"); g(4, "") }
            table("VIEW", 0) { }
            table("UCS", 0) { }
            table("APPID", 1) { th -> rec("APPID", th, "AcDbRegAppTableRecord", "ACAD") }
            table("DIMSTYLE", 1) { th -> rec("DIMSTYLE", th, "AcDbDimStyleTableRecord", "Standard") }
            table("BLOCK_RECORD", 2) { th ->
                for ((name, h) in listOf("*Model_Space" to modelRec, "*Paper_Space" to paperRec)) {
                    g(0, "BLOCK_RECORD"); g(5, h); g(330, th); g(100, "AcDbSymbolTableRecord"); g(100, "AcDbBlockTableRecord"); g(2, name)
                }
            }
            g(0, "ENDSEC")
            g(0, "SECTION"); g(2, "BLOCKS")
            for ((name, h) in listOf("*Model_Space" to modelRec, "*Paper_Space" to paperRec)) {
                g(0, "BLOCK"); g(5, newHandle()); g(330, h); g(100, "AcDbEntity"); if (h == paperRec) g(67, 1); g(8, "0"); g(100, "AcDbBlockBegin")
                g(2, name); g(70, 0); pt(10, PointD(0.0, 0.0)); g(3, name); g(1, "")
                g(0, "ENDBLK"); g(5, newHandle()); g(330, h); g(100, "AcDbEntity"); if (h == paperRec) g(67, 1); g(8, "0"); g(100, "AcDbBlockEnd")
            }
            g(0, "ENDSEC")
        } else {
            g(0, "SECTION"); g(2, "TABLES")
            g(0, "TABLE"); g(2, "LTYPE"); g(70, Ltype.names.size)
            for (n in Ltype.names) {
                g(0, "LTYPE"); g(2, n.uppercase()); g(70, 0)
                val pat = Ltype.pattern(n)
                g(3, if (pat == null) "Solid line" else n)
                g(72, 65); g(73, pat?.size ?: 0); g(40, pat?.sum() ?: 0.0)
                if (pat != null) pat.forEachIndexed { i, d -> g(49, if (i % 2 == 0) d else -d) }
            }
            g(0, "ENDTAB")
            g(0, "TABLE"); g(2, "LAYER"); g(70, st.layers.size)
            for (l in st.layers) {
                g(0, "LAYER"); g(2, l.name)
                g(70, (if (l.frozen) 1 else 0) or (if (l.locked) 4 else 0))
                g(62, if (l.on) l.aci else -l.aci)
                g(6, l.linetype.uppercase())
                g(370, Math.round(l.weight * 100).toInt())
            }
            g(0, "ENDTAB")
            g(0, "ENDSEC")
        }

        g(0, "SECTION"); g(2, "ENTITIES")
        for (s in st.shapes) {
            val layer = s.layer
            when (s) {
                is LineS -> line(layer, s.a, s.b, s.props)
                is CircleS -> { begin("CIRCLE", layer, s.props, "AcDbCircle"); pt(10, s.c); g(40, s.r) }
                is ArcS -> {
                    begin("ARC", layer, s.props, "AcDbCircle"); pt(10, s.c); g(40, s.r)
                    if (v2000) g(100, "AcDbArc")
                    g(50, Math.toDegrees(norm2pi(s.a0))); g(51, Math.toDegrees(norm2pi(s.a1)))
                }
                is PolyS -> if (v2000) {
                    begin("LWPOLYLINE", layer, s.props, "AcDbPolyline")
                    g(90, s.pts.size); g(70, if (s.closed) 1 else 0)
                    for ((k, p) in s.pts.withIndex()) {
                        g(10, p.x); g(20, p.y)
                        val bl = s.bulgeAt(k)
                        if (kotlin.math.abs(bl) > 1e-12) g(42, String.format(Locale.US, "%.12f", bl))
                    }
                } else {
                    g(0, "POLYLINE"); common(layer, s.props); g(66, 1)
                    g(10, 0.0); g(20, 0.0); g(30, 0.0); g(70, if (s.closed) 1 else 0)
                    for ((k, p) in s.pts.withIndex()) {
                        g(0, "VERTEX"); g(8, layer); pt(10, p)
                        val bl = s.bulgeAt(k)
                        if (kotlin.math.abs(bl) > 1e-12) g(42, String.format(Locale.US, "%.12f", bl))     // unitless and amplified by the chord length: keep full precision
                    }
                    g(0, "SEQEND"); g(8, layer)
                }
                is SplineS -> {
                    fun h12(v: Double) = String.format(Locale.US, "%.12f", v)
                    val sp = s.sp
                    begin("SPLINE", layer, s.props, "AcDbSpline")
                    g(210, 0.0); g(220, 0.0); g(230, 1.0)
                    g(70, 8 + (if (sp.weights != null) 4 else 0)); g(71, sp.deg); g(72, sp.knots.size); g(73, sp.n); g(74, s.fit?.size ?: 0)
                    for (k in sp.knots) g(40, h12(k))
                    sp.weights?.forEach { g(41, h12(it)) }
                    for (c in sp.ctrl) { g(10, h12(c.x)); g(20, h12(c.y)); g(30, 0.0) }
                    s.fit?.forEach { f -> g(11, h12(f.x)); g(21, h12(f.y)); g(31, 0.0) }
                }
                is HatchS -> {
                    val solid = s.pattern == HATCH_SOLID
                    begin("HATCH", layer, s.props, "AcDbHatch"); pt(10, PointD(0.0, 0.0)); g(210, 0.0); g(220, 0.0); g(230, 1.0)
                    g(2, if (solid) "SOLID" else "_USER"); g(70, if (solid) 1 else 0); g(71, 0); g(91, s.loops.size)
                    for (l in s.loops) {
                        val hb = l.bulges.any { Math.abs(it) > 1e-12 }
                        g(92, 3); g(72, if (hb) 1 else 0); g(73, 1); g(93, l.pts.size)
                        for (i in l.pts.indices) { g(10, l.pts[i].x); g(20, l.pts[i].y); if (hb) g(42, String.format(Locale.US, "%.12f", l.bulges.getOrElse(i) { 0.0 })) }
                        g(97, 0)
                    }
                    g(75, 0); g(76, if (solid) 1 else 0)
                    if (!solid) {
                        val fam = if (s.pattern == HATCH_CROSS) listOf(s.angle, s.angle + Math.PI / 2) else listOf(s.angle)
                        // pattern numbers decide where every line falls, so they keep 12 decimals (an angle error grows with the distance from the origin)
                        fun h12(v: Double) = String.format(Locale.US, "%.12f", v)
                        g(52, h12(Math.toDegrees(s.angle))); g(41, h12(s.spacing)); g(77, if (s.pattern == HATCH_CROSS) 1 else 0); g(78, fam.size)
                        for (a in fam) { g(53, h12(Math.toDegrees(a))); g(43, h12(s.origin.x)); g(44, h12(s.origin.y)); g(45, h12(-s.spacing * Math.sin(a))); g(46, h12(s.spacing * Math.cos(a))); g(79, 0) }
                    }
                    g(98, 0)
                }
                is EllipseS -> {
                    begin("ELLIPSE", layer, s.props, "AcDbEllipse"); pt(10, s.c); pt(11, s.a); g(40, s.ratio)
                    // parameters are angles amplified by the axis length: keep 12 decimals, like bulges
                    fun prm(v: Double) = String.format(Locale.US, "%.12f", v)
                    if (s.isFull()) { g(41, prm(0.0)); g(42, prm(TAU)) } else { val a0 = norm2pi(s.t0); g(41, prm(a0)); g(42, prm(a0 + s.sweep())) }
                }
                is PointS -> { begin("POINT", layer, s.props, "AcDbPoint"); pt(10, s.p) }
                is RayS -> { begin("RAY", layer, s.props, "AcDbRay"); pt(10, s.o); pt(11, s.d) }
                is XLineS -> { begin("XLINE", layer, s.props, "AcDbXline"); pt(10, s.o); pt(11, s.d) }
                is TextS -> {
                    val lines = textLines(s)
                    if (lines.size == 1) {
                        begin("TEXT", layer, s.props, "AcDbText"); pt(10, s.pos); g(40, s.height)
                        g(1, TextCodec.encodeCodes(lines[0]))
                        if (s.rot != 0.0) g(50, Math.toDegrees(norm2pi(s.rot)))
                        if (s.align != 0) { g(72, s.align); pt(11, s.pos); if (v2000) g(100, "AcDbText"); g(73, 0) }
                    } else {
                        val (ins, attach) = TextCodec.mtextInsertion(s)
                        begin("MTEXT", layer, s.props, "AcDbMText"); pt(10, ins); g(40, s.height); g(41, textWidth(s)); g(71, attach)
                        g(1, TextCodec.encodeMText(lines))
                        if (s.rot != 0.0) g(50, Math.toDegrees(norm2pi(s.rot)))
                    }
                }
                is DimS -> {
                    val lay = dimLayout(s)
                    val st = DisplayDimStyle.current
                    val n = lay.segs.size + (if (lay.arc != null) 1 else 0) + lay.arrows.size + 1
                    // the comment lets MiniCAD re-open this as a real, editable dimension; other CAD apps ignore it
                    fun opt(p: PointD?) = if (p == null) "-|-" else "${f(p.x)}|${f(p.y)}"
                    val ov = s.textOverride?.let { "~" + it.replace("%", "%25").replace("|", "%7C").replace("\n", "%0A") } ?: "-"
                    g(999, listOf("MINICAD-DIM2", f(s.a.x), f(s.a.y), f(s.b.x), f(s.b.y), f(s.loc.x), f(s.loc.y), s.kind.name,
                        opt(s.textPos), opt(s.p3), ov, n.toString(), layer).joinToString("|"))
                    for (sg in lay.segs) line(layer, sg.a, sg.b, s.props)
                    lay.arc?.let { a ->
                        begin("ARC", layer, s.props, "AcDbCircle"); pt(10, a.c); g(40, a.r)
                        if (v2000) g(100, "AcDbArc")
                        g(50, Math.toDegrees(norm2pi(a.a0))); g(51, Math.toDegrees(norm2pi(a.a1)))
                    }
                    for (ar in lay.arrows) {
                        val nn = PointD(-ar.dir.y, ar.dir.x) * (st.arrow / 6)
                        val bs = ar.tip + ar.dir * st.arrow
                        begin("SOLID", layer, s.props, "AcDbTrace")
                        pt(10, ar.tip); pt(11, bs + nn); pt(12, bs - nn); pt(13, bs - nn)
                    }
                    begin("TEXT", layer, s.props, "AcDbText"); pt(10, lay.textPos); g(40, st.text)
                    g(1, TextCodec.encodeCodes(lay.text)); g(50, Math.toDegrees(lay.textAng))
                    if (v2000) { g(72, 1); pt(11, lay.textPos); g(100, "AcDbText"); g(73, 2) } else { g(72, 1); g(73, 2); pt(11, lay.textPos) }
                }
            }
        }
        g(0, "ENDSEC")
        if (v2000) {
            g(0, "SECTION"); g(2, "OBJECTS")
            g(0, "DICTIONARY"); g(5, "C"); g(330, "0"); g(100, "AcDbDictionary"); g(281, 1); g(3, "ACAD_GROUP"); g(350, "D")
            g(0, "DICTIONARY"); g(5, "D"); g(330, "C"); g(100, "AcDbDictionary"); g(281, 1)
            g(0, "ENDSEC")
        }
        g(0, "EOF")
        return sb.toString()
    }
}
