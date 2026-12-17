package com.example.minicad

import kotlin.math.abs

// Minimal headless test runner (no JUnit so the project keeps zero dependencies).
// Run with: ./run_tests.sh

private var passed = 0
private var failed = 0
private val failures = ArrayList<String>()

private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) passed++ else { failed++; failures += "FAIL: $name $detail" }
}
private fun near(a: Double, b: Double, tol: Double = 1e-7) = abs(a - b) <= tol
private fun nearP(a: PointD, b: PointD, tol: Double = 1e-7) = a.dist(b) <= tol
private fun test(name: String, body: () -> Unit) {
    // the display helpers are process-wide; every test starts from the defaults so tests cannot leak settings into each other
    DisplayUnits.current = Units(); DisplayDimStyle.current = DimStyle()
    try { body() } catch (t: Throwable) { failed++; failures += "CRASH: $name -> $t" }
}

private fun line(x0: Double, y0: Double, x1: Double, y1: Double) = LineS(PointD(x0, y0), PointD(x1, y1), "0")
private fun circ(x: Double, y: Double, r: Double) = CircleS(PointD(x, y), r, "0")
private fun arc(x: Double, y: Double, r: Double, a0Deg: Double, a1Deg: Double) =
    ArcS(PointD(x, y), r, Math.toRadians(a0Deg), Math.toRadians(a1Deg), "0")

/** Fillet arc must be tangent to a source: centre distance = R + r or |R - r| (round) / r (line). */
private fun tangentTo(s: Shape, f: ArcS): Boolean = when (s) {
    is LineS -> {
        val d = (s.b - s.a).unit()
        near(abs((f.c - s.a).cross(d)), f.r)
    }
    is CircleS -> { val d = f.c.dist(s.c); near(d, s.r + f.r) || near(d, abs(s.r - f.r)) }
    is ArcS -> { val d = f.c.dist(s.c); near(d, s.r + f.r) || near(d, abs(s.r - f.r)) }
    else -> false
}

private fun onShape(s: Shape, p: PointD): Boolean = when (s) {
    is LineS -> distTo(SegC(s.a, s.b), p) < 1e-6 || run {
        // extended carrier is fine for the result: endpoint must equal p
        nearP(s.a, p) || nearP(s.b, p)
    }
    is ArcS -> near(p.dist(s.c), s.r)
    is CircleS -> near(p.dist(s.c), s.r)
    else -> false
}

fun main() {
    // ---- line-line: parity with the original filletLines
    test("line-line right angle") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val r = filletShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 2.0)
        check("ll ok", r.ok, r.error ?: "")
        val a = r.arc!!
        check("ll centre", nearP(a.c, PointD(2.0, 2.0)))
        check("ll radius", near(a.r, 2.0))
        val a1 = r.a as LineS; val b1 = r.b as LineS
        check("ll trimmed l1", nearP(a1.a, PointD(2.0, 0.0)) && nearP(a1.b, PointD(10.0, 0.0)))
        check("ll trimmed l2", nearP(b1.a, PointD(0.0, 2.0)) && nearP(b1.b, PointD(0.0, 10.0)))
        check("ll ids kept", a1.id == l1.id && b1.id == l2.id)
        val old = filletLines(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 2.0)!!
        check("ll matches old arc", nearP(old.extra!!.let { it as ArcS }.c, a.c))
        check("ll arc is quarter", near(sweepOf(a.a0, a.a1), Math.PI / 2))
    }
    test("line-line picks choose the corner") {
        // lines cross at origin; picking the negative sides must put the arc in the opposite quadrant
        val l1 = line(-10.0, 0.0, 10.0, 0.0); val l2 = line(0.0, -10.0, 0.0, 10.0)
        val r = filletShapes(l1, PointD(-5.0, 0.0), l2, PointD(0.0, -5.0), 1.0)
        check("quad ok", r.ok)
        check("quad centre (-1,-1)", nearP(r.arc!!.c, PointD(-1.0, -1.0)))
    }
    test("line-line zero radius") {
        val l1 = line(0.0, 0.0, 4.0, 0.0); val l2 = line(6.0, -3.0, 6.0, 5.0)
        val r = filletShapes(l1, PointD(2.0, 0.0), l2, PointD(6.0, 3.0), 0.0)
        check("zero ok", r.ok, r.error ?: "")
        check("zero no arc", r.arc == null)
        check("zero extended", nearP((r.a as LineS).b, PointD(6.0, 0.0)))
        check("zero trimmed", nearP((r.b as LineS).a, PointD(6.0, 0.0)))
    }
    test("line-line parallel fails") {
        val r = filletShapes(line(0.0, 0.0, 10.0, 0.0), PointD(5.0, 0.0), line(0.0, 3.0, 10.0, 3.0), PointD(5.0, 3.0), 1.0)
        check("parallel rejected", !r.ok && r.error != null)
    }
    test("line-line radius too big fails") {
        val r = filletShapes(line(0.0, 0.0, 3.0, 0.0), PointD(1.5, 0.0), line(0.0, 0.0, 0.0, 3.0), PointD(0.0, 1.5), 50.0)
        check("too big rejected", !r.ok)
    }

    // ---- line-circle
    test("line-circle") {
        val c = circ(0.0, 0.0, 5.0); val l = line(-10.0, 8.0, 10.0, 8.0)
        val r = filletShapes(l, PointD(6.0, 8.0), c, PointD(3.0, 4.0), 3.0)
        check("lc ok", r.ok, r.error ?: "")
        val f = r.arc!!
        check("lc tangent line", tangentTo(l, f))
        check("lc tangent circle", tangentTo(c, f))
        check("lc picked side", f.c.x > 0)
        check("lc circle untouched", r.b === c)
        check("lc line trimmed at tangent", abs((r.a as LineS).a.x - f.c.x) < 1e-7 || abs((r.a as LineS).b.x - f.c.x) < 1e-7)
    }

    // ---- line-arc / arc-line
    test("line-arc and arc-line") {
        val a = arc(0.0, 0.0, 5.0, 0.0, 180.0); val l = line(-10.0, 8.0, 10.0, 8.0)
        val r1 = filletShapes(l, PointD(4.0, 8.0), a, PointD(3.0, 4.0), 2.0)
        check("la ok", r1.ok, r1.error ?: "")
        check("la tangent", tangentTo(l, r1.arc!!) && tangentTo(a, r1.arc!!))
        val r2 = filletShapes(a, PointD(3.0, 4.0), l, PointD(4.0, 8.0), 2.0)
        check("al ok", r2.ok, r2.error ?: "")
        check("al tangent", tangentTo(l, r2.arc!!) && tangentTo(a, r2.arc!!))
        check("al same solution", nearP(r1.arc!!.c, r2.arc!!.c))
    }

    // ---- arc-arc, arc-circle, circle-circle
    test("arc-arc") {
        val a1 = arc(0.0, 0.0, 5.0, 0.0, 90.0); val a2 = arc(8.0, 0.0, 5.0, 90.0, 180.0)
        val r = filletShapes(a1, PointD(0.0, 5.0), a2, PointD(8.0, 5.0), 1.0)
        check("aa ok", r.ok, r.error ?: "")
        check("aa tangent", tangentTo(a1, r.arc!!) && tangentTo(a2, r.arc!!))
    }
    test("arc-circle") {
        val a = arc(0.0, 0.0, 5.0, 0.0, 180.0); val c = circ(12.0, 0.0, 4.0)
        val r = filletShapes(a, PointD(4.0, 3.0), c, PointD(10.0, 3.0), 2.0)
        check("ac ok", r.ok, r.error ?: "")
        check("ac tangent", tangentTo(a, r.arc!!) && tangentTo(c, r.arc!!))
    }
    test("circle-circle") {
        val c1 = circ(0.0, 0.0, 5.0); val c2 = circ(14.0, 0.0, 5.0)
        val r = filletShapes(c1, PointD(5.0, 0.5), c2, PointD(9.0, 0.5), 3.0)
        check("cc ok", r.ok, r.error ?: "")
        check("cc tangent", tangentTo(c1, r.arc!!) && tangentTo(c2, r.arc!!))
        check("cc both untouched", r.a === c1 && r.b === c2)
    }
    test("circle-circle impossible") {
        val r = filletShapes(circ(0.0, 0.0, 1.0), PointD(1.0, 0.0), circ(100.0, 0.0, 1.0), PointD(99.0, 0.0), 0.1)
        check("cc far rejected", !r.ok)
    }
    test("arc zero radius extends to meet line") {
        val a = arc(0.0, 0.0, 5.0, 0.0, 45.0); val l = line(-10.0, 4.0, 10.0, 4.0)
        val r = filletShapes(a, PointD(3.5, 3.5), l, PointD(8.0, 4.0), 0.0)
        check("az ok", r.ok, r.error ?: "")
        check("az arc ends on line", near((r.a as ArcS).let { pointOnCircle(it.c, it.r, it.a1) }.y, 4.0, 1e-6) ||
            near((r.a as ArcS).let { pointOnCircle(it.c, it.r, it.a0) }.y, 4.0, 1e-6))
    }
    test("unsupported shape rejected without result") {
        val d = DimS(PointD(0.0, 0.0), PointD(1.0, 0.0), PointD(0.0, 1.0), DimKind.ALIGNED, null, "0")
        val r = filletShapes(d, PointD(0.0, 0.0), line(0.0, 0.0, 1.0, 1.0), PointD(0.5, 0.5), 1.0)
        check("dim rejected", !r.ok && r.a == null && r.b == null && r.arc == null)
    }
    test("no-trim keeps sources") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val r = filletShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 2.0, trim = false)
        check("notrim", r.ok && r.a === l1 && r.b === l2 && r.arc != null)
    }

    // ---- undo / redo grouping (existing Drawing)
    test("undo groups one logical command") {
        val d = Drawing()
        d.beginGroup()
        d.update { it.copy(shapes = it.shapes + line(0.0, 0.0, 1.0, 1.0)) }
        d.update { it.copy(shapes = it.shapes + line(1.0, 1.0, 2.0, 0.0)) }
        d.update { it.copy(shapes = it.shapes + circ(0.0, 0.0, 1.0)) }
        d.endGroup()
        check("3 shapes", d.shapes.size == 3)
        check("undo once", d.undo() && d.shapes.isEmpty())
        check("redo once", d.redo() && d.shapes.size == 3)
        check("redo exhausted", !d.redo())
    }
    test("new edit after undo clears redo") {
        val d = Drawing()
        d.update { it.copy(shapes = it.shapes + line(0.0, 0.0, 1.0, 0.0)) }
        d.undo()
        d.update { it.copy(shapes = it.shapes + circ(0.0, 0.0, 1.0)) }
        check("redo cleared", !d.redo())
    }
    test("undo on empty history is a no-op") {
        val d = Drawing()
        check("nothing to undo", !d.undo() && d.shapes.isEmpty())
    }


    // ---- command-level: drive the real Engine like the UI does
    fun newEng(vararg shapes: Shape): Engine {
        val e = Engine()
        e.add(shapes.toList())            // one history entry for the setup
        return e
    }
    fun pick(e: Engine, x: Double, y: Double) { e.hover(PointD(x, y)); e.click(false) }

    test("FILLET line-line via engine = ONE undo step") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val e = newEng(l1, l2)
        val setup = e.doc.shapes
        e.filletR = 2.0
        e.submit("F"); pick(e, 5.0, 0.0); pick(e, 0.0, 5.0)
        check("cmd3 shapes", e.doc.shapes.size == 3, "got ${e.doc.shapes.size}")
        e.escape()
        check("undo restores setup", e.doc.undo() && e.doc.shapes == setup)
        check("redo reapplies", e.doc.redo() && e.doc.shapes.size == 3)
        check("undo again", e.doc.undo() && e.doc.shapes == setup)
        check("only setup left", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("FILLET polyline: Esc after first pick leaves polyline intact") {
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 10.0)), false, "0")
        val e = newEng(poly)
        val setup = e.doc.shapes
        e.filletR = 2.0
        e.submit("F"); pick(e, 5.0, 0.0)
        check("doc untouched after first pick", e.doc.shapes == setup)
        e.escape()
        check("doc untouched after Esc", e.doc.shapes == setup)
        check("no extra history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("FILLET failure records no history and keeps drawing") {
        val l1 = line(0.0, 0.0, 3.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 3.0)
        val e = newEng(l1, l2)
        val setup = e.doc.shapes
        e.filletR = 50.0
        e.submit("F"); pick(e, 1.5, 0.0); pick(e, 0.0, 1.5)
        check("unchanged after failed fillet", e.doc.shapes == setup)
        e.escape()
        check("setup is the only history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("FILLET closed polyline corner (two segments of one polyline)") {
        val rect = rectPoly(PointD(0.0, 0.0), PointD(10.0, 10.0), "0")
        val e = newEng(rect)
        val setup = e.doc.shapes
        e.filletR = 2.0
        e.submit("F"); pick(e, 5.0, 0.0); pick(e, 10.0, 5.0)
        // 4 segments -> 2 untouched + 2 trimmed + 1 arc
        check("rect fillet count", e.doc.shapes.size == 5, "got ${e.doc.shapes.size}")
        check("has one arc", e.doc.shapes.count { it is ArcS } == 1)
        e.escape()
        check("rect undo restores polyline", e.doc.undo() && e.doc.shapes == setup)
    }
    test("FILLET arc-line via engine and undo") {
        val a = arc(0.0, 0.0, 5.0, 0.0, 180.0); val l = line(-10.0, 8.0, 10.0, 8.0)
        val e = newEng(a, l)
        val setup = e.doc.shapes
        e.filletR = 2.0
        e.submit("F"); pick(e, 3.0, 4.0); pick(e, 4.0, 8.0)
        check("arc-line 3 shapes", e.doc.shapes.size == 3, "got ${e.doc.shapes.size}")
        e.escape()
        check("arc-line undo", e.doc.undo() && e.doc.shapes == setup)
    }
    test("FILLET circle-circle via engine leaves circles whole") {
        val e = newEng(circ(0.0, 0.0, 5.0), circ(14.0, 0.0, 5.0))
        e.filletR = 3.0
        e.submit("F"); pick(e, 5.0, 0.5); pick(e, 9.0, 0.5)
        check("cc engine", e.doc.shapes.size == 3 && e.doc.shapes.count { it is CircleS } == 2)
        e.escape()
    }
    test("FILLET Trim option toggles no-trim") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val e = newEng(l1, l2)
        e.filletR = 2.0
        e.submit("F"); e.submit("T")
        check("trim off", !e.filletTrim)
        pick(e, 5.0, 0.0); pick(e, 0.0, 5.0)
        check("no-trim: sources kept + arc", e.doc.shapes.size == 3 && e.doc.shapes.filterIsInstance<LineS>().all { it.a == PointD(0.0, 0.0) })
        e.escape()
    }
    test("CHAMFER still works and rejects arcs without damage") {
        val a = arc(0.0, 0.0, 5.0, 0.0, 180.0); val l = line(-10.0, 8.0, 10.0, 8.0)
        val e = newEng(a, l)
        val setup = e.doc.shapes
        e.submit("CHA"); pick(e, 3.0, 4.0)
        check("chamfer rejects arc", e.doc.shapes == setup)
        e.escape()
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val e2 = newEng(l1, l2)
        e2.chamD1 = 2.0; e2.chamD2 = 2.0
        e2.submit("CHA"); pick(e2, 5.0, 0.0); pick(e2, 0.0, 5.0)
        check("chamfer line-line 3 shapes", e2.doc.shapes.size == 3)
        e2.escape()
        check("chamfer undo one step", e2.doc.undo() && e2.doc.shapes.size == 2)
    }

    // ---- command-line undo / redo aliases
    test("U / UNDO / REDO via command line") {
        val e = newEng(line(0.0, 0.0, 5.0, 5.0))
        e.submit("L"); pick(e, 0.0, 0.0); pick(e, 10.0, 0.0); e.enterKey()
        check("line added", e.doc.shapes.size == 2, "got ${e.doc.shapes.size}")
        e.submit("U")
        check("U undoes", e.doc.shapes.size == 1)
        e.submit("REDO")
        check("REDO redoes", e.doc.shapes.size == 2)
        e.submit("UNDO")
        check("UNDO undoes", e.doc.shapes.size == 1)
    }
    test("Esc during LINE leaves no partial history entry") {
        val e = newEng()
        e.add(listOf(circ(0.0, 0.0, 1.0)))
        e.submit("L"); pick(e, 0.0, 0.0)
        e.escape()
        check("single point line not added", e.doc.shapes.size == 1)
        check("undo removes circle only", e.doc.undo() && e.doc.shapes.isEmpty())
    }


    // ---- history state that drives the Undo / Redo buttons
    test("canUndo / canRedo follow history") {
        val e = Engine()
        check("empty: both disabled", !e.canUndo && !e.canRedo)
        e.add(listOf(line(0.0, 0.0, 1.0, 1.0)))
        check("after draw: undo on, redo off", e.canUndo && !e.canRedo)
        e.undo()
        check("after undo: undo off, redo on", !e.canUndo && e.canRedo)
        e.redo()
        check("after redo: undo on, redo off", e.canUndo && !e.canRedo)
        e.undo()
        e.add(listOf(circ(0.0, 0.0, 1.0)))
        check("new edit clears redo", e.canUndo && !e.canRedo)
    }
    test("Undo inside a command only cancels it, previous work is kept") {
        val e = newEng(circ(0.0, 0.0, 5.0), line(0.0, 0.0, 9.0, 9.0))
        e.submit("M")                       // MOVE waiting for a selection
        check("undo available while command active", e.canUndo)
        e.undo()
        check("command cancelled", e.cmd == null)
        check("completed work not undone", e.doc.shapes.size == 2)
        check("redo not offered", !e.canRedo)
    }
    test("Undo inside LINE steps back one point") {
        val e = newEng()
        e.submit("L"); pick(e, 0.0, 0.0); pick(e, 5.0, 0.0)
        e.undo()
        check("LINE still active", e.cmd != null)
        e.escape()
        check("nothing drawn", e.doc.shapes.isEmpty())
    }


    // ---- TRIM / EXTEND / BREAK: no mutation before commit
    test("TRIM line against line, one undo step") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0), line(5.0, -5.0, 5.0, 5.0))
        val setup = e.doc.shapes
        e.submit("TR"); pick(e, 8.0, 0.0)
        check("trim result", e.doc.shapes.size == 2 && e.doc.shapes.filterIsInstance<LineS>().any { nearP(it.a, PointD(0.0, 0.0)) && nearP(it.b, PointD(5.0, 0.0)) } , e.doc.shapes.toString())
        e.escape()
        check("trim undo", e.doc.undo() && e.doc.shapes == setup)
    }
    test("TRIM polyline with no cutting edge leaves polyline intact") {
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0)), false, "0")   // no neighbours, nothing crosses it
        val e = newEng(poly)
        val setup = e.doc.shapes
        e.submit("TR"); pick(e, 5.0, 0.0)
        check("failed trim: polyline not exploded", e.doc.shapes == setup)
        e.escape()
        check("failed trim: no history entry", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("TRIM polyline segment cut by another segment of the same polyline") {
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 10.0), PointD(5.0, -5.0)), false, "0")
        val e = newEng(poly)
        val setup = e.doc.shapes
        e.submit("TR"); pick(e, 2.0, 0.0)
        check("exploded to 3 lines", e.doc.shapes.size == 3 && e.doc.shapes.all { it is LineS }, e.doc.shapes.toString())
        val trimmed = e.doc.shapes.filterIsInstance<LineS>().firstOrNull { it.a.y == 0.0 && it.b.y == 0.0 }
        check("first segment starts at crossing", trimmed != null && near(minOf(trimmed.a.x, trimmed.b.x), 6.6666666667, 1e-6))
        e.escape()
        check("undo restores polyline", e.doc.undo() && e.doc.shapes == setup)
    }
    test("EXTEND with no boundary changes nothing") {
        val e = newEng(line(0.0, 0.0, 5.0, 0.0))
        val setup = e.doc.shapes
        e.submit("EX"); pick(e, 5.0, 0.0)
        check("no boundary: unchanged", e.doc.shapes == setup)
        e.escape()
        check("no extra history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("EXTEND line to line, undo") {
        val e = newEng(line(0.0, 0.0, 5.0, 0.0), line(8.0, -5.0, 8.0, 5.0))
        val setup = e.doc.shapes
        e.submit("EX"); pick(e, 5.0, 0.0)
        check("extended to x=8", e.doc.shapes.filterIsInstance<LineS>().any { nearP(it.b, PointD(8.0, 0.0)) && nearP(it.a, PointD(0.0, 0.0)) })
        e.escape()
        check("extend undo", e.doc.undo() && e.doc.shapes == setup)
    }
    test("BREAK polyline: Esc after first point leaves polyline intact") {
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 10.0)), false, "0")
        val e = newEng(poly)
        val setup = e.doc.shapes
        e.submit("BR"); pick(e, 4.0, 0.0)
        check("doc untouched after first point", e.doc.shapes == setup)
        e.escape()
        check("doc untouched after Esc", e.doc.shapes == setup)
        check("no extra history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("BREAK line completes as one undo step") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0))
        val setup = e.doc.shapes
        e.submit("BR"); pick(e, 3.0, 0.0); pick(e, 6.0, 0.0)
        check("two pieces", e.doc.shapes.size == 2)
        check("undo restores line", e.doc.undo() && e.doc.shapes == setup)
    }
    test("BREAK polyline segment: siblings preserved, undo restores") {
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 10.0)), false, "0")
        val e = newEng(poly)
        val setup = e.doc.shapes
        e.submit("BR"); pick(e, 3.0, 0.0); pick(e, 6.0, 0.0)
        // segment 1 -> 2 pieces, segment 2 untouched = 3 lines
        check("3 lines", e.doc.shapes.size == 3 && e.doc.shapes.all { it is LineS }, e.doc.shapes.toString())
        check("undo restores polyline", e.doc.undo() && e.doc.shapes == setup)
    }
    test("OFFSET and LENGTHEN: one undo step each") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0))
        val setup = e.doc.shapes
        e.offDist = 2.0
        e.submit("O"); e.enterKey(); pick(e, 5.0, 0.0); pick(e, 5.0, 5.0); e.escape()
        check("offset added", e.doc.shapes.size == 2, "got ${e.doc.shapes.size}")
        check("offset undo", e.doc.undo() && e.doc.shapes == setup)
    }


    // ================= per-object properties =================
    val custom = Props(color = 3, linetype = "Hidden", weight = 0.7, ltscale = 2.0)
    val redDashed = Layer("L1", 1, "Dashed", 0.5)

    test("BYLAYER inheritance and overrides resolve correctly") {
        val plain = line(0.0, 0.0, 1.0, 0.0)
        check("aci by layer", Eff.aci(plain, redDashed) == 1)
        check("linetype by layer", Eff.linetype(plain, redDashed) == "Dashed")
        check("weight by layer", near(Eff.weight(plain, redDashed), 0.5))
        val o = plain.withProps(custom)
        check("aci override", Eff.aci(o, redDashed) == 3)
        check("linetype override", Eff.linetype(o, redDashed) == "Hidden")
        check("weight override", near(Eff.weight(o, redDashed), 0.7))
        check("BYBLOCK behaves like BYLAYER", Eff.aci(plain.withProps(Props(color = Props.BYBLOCK_COLOR)), redDashed) == 1)
        check("missing layer falls back", Eff.aci(plain, null) == 7 && Eff.linetype(plain, null) == "Continuous")
        check("zero weight override is kept (0.00 mm is a valid lineweight)", near(Eff.weight(plain.withProps(Props(weight = 0.0)), redDashed), 0.0))
    }
    test("changing a layer updates only inheriting objects") {
        val inheriting = line(0.0, 0.0, 1.0, 0.0)
        val overridden = line(0.0, 0.0, 1.0, 0.0).withProps(Props(color = 5))
        val before = redDashed
        val after = redDashed.copy(aci = 2, linetype = "Center", weight = 1.0)
        check("inheriting follows layer", Eff.aci(inheriting, before) == 1 && Eff.aci(inheriting, after) == 2)
        check("inheriting linetype follows", Eff.linetype(inheriting, after) == "Center")
        check("override ignores layer change", Eff.aci(overridden, before) == 5 && Eff.aci(overridden, after) == 5)
    }
    test("linetype patterns and scaling") {
        for (n in Ltype.names.drop(1)) {
            val pt = Ltype.pattern(n)
            check("$n pattern exists, even, positive", pt != null && pt.size % 2 == 0 && pt.all { it > 0 }, n)
        }
        check("continuous has no pattern", Ltype.pattern("Continuous") == null && Ltype.pattern("nonsense") == null)
        val d2 = Ltype.pattern("Dashed", 2.0)!!
        check("scale x2", near(d2[0], 24.0) && near(d2[1], 12.0))
        check("bad scale -> 1", Ltype.pattern("Dashed", -3.0)!![0] == 12.0 && Ltype.pattern("Dashed", 0.0)!![0] == 12.0)
        val sh = line(0.0, 0.0, 1.0, 0.0).withProps(Props(ltscale = 3.0))
        val pat = Eff.pattern(sh, redDashed, 2.0)!!      // Dashed 12 x LTSCALE 2 x object 3
        check("global x object scale", near(pat[0], 72.0) && near(pat[1], 36.0))
        check("canonical names", Ltype.canonical("hidden") == "Hidden" && Ltype.canonical("HIDDEN2") == "Hidden"
            && Ltype.canonical("CENTERX2") == "Center" && Ltype.canonical("DASHDOT") == "DashDot" && Ltype.canonical("ACAD_ISO02W100") == null)
    }
    test("lineweights snap to AutoCAD standard values") {
        check("0.26 -> 0.25", near(Ltype.nearestStandardWeight(0.26), 0.25))
        check("0.5 stays", near(Ltype.nearestStandardWeight(0.5), 0.5))
        check("3.0 -> 2.11", near(Ltype.nearestStandardWeight(3.0), 2.11))
        check("0.0 stays", near(Ltype.nearestStandardWeight(0.0), 0.0))
    }

    // ---- properties survive modification commands
    test("properties survive fillet / trim / break / explode / offset") {
        val l1 = line(0.0, 0.0, 10.0, 0.0).withProps(custom) as LineS
        val l2 = line(0.0, 0.0, 0.0, 10.0)
        val f = filletShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 2.0)
        check("fillet arc inherits first object's props", f.arc!!.props == custom)
        check("fillet trimmed line keeps props", (f.a as LineS).props == custom && (f.b as LineS).props == Props.DEFAULT)
        val cutter = line(5.0, -5.0, 5.0, 5.0)
        val tr = trimShape(l1, PointD(8.0, 0.0), listOf(cutter))!!
        check("trim keeps props", tr.all { it.props == custom })
        val br = breakShape(l1, PointD(3.0, 0.0), PointD(6.0, 0.0))!!
        check("break keeps props on both pieces", br.size == 2 && br.all { it.props == custom })
        val poly = PolyS(listOf(PointD(0.0, 0.0), PointD(5.0, 0.0), PointD(5.0, 5.0)), false, "0", props = custom)
        check("explode keeps props", explodePoly(poly).all { it.props == custom })
        check("offset keeps props", offsetShape(l1, 2.0, PointD(5.0, 5.0))!!.props == custom)
        val circ = CircleS(PointD(0.0, 0.0), 5.0, "0", props = custom)
        val cutLine = line(0.0, -10.0, 0.0, 10.0)
        val tc = trimShape(circ, PointD(5.0, 0.0), listOf(cutLine, line(3.0, -10.0, 3.0, 10.0)))
        check("circle->arc keeps props", tc != null && tc.all { it.props == custom })
        val xf = l1.xf(Xform.translate(1.0, 1.0))
        check("move/rotate/scale/mirror keep props", xf.props == custom && xf.fresh().props == custom && xf.fresh().id != xf.id)
        val j = joinShapes(listOf(line(0.0, 0.0, 1.0, 0.0).withProps(custom), line(1.0, 0.0, 2.0, 0.0).withProps(custom)))
        check("join keeps props", j != null && j.second.all { it.props == custom })
    }
    test("COPY keeps properties and gives new ids (engine)") {
        val src = line(0.0, 0.0, 5.0, 0.0).withProps(custom)
        val e = newEng(src)
        e.sel.add(src.id)
        e.submit("CO"); pick(e, 0.0, 0.0); pick(e, 0.0, 7.0); e.escape()
        check("copy made", e.doc.shapes.size == 2, "got ${e.doc.shapes.size}")
        check("copy has props", e.doc.shapes.all { it.props == custom })
        check("distinct ids", e.doc.shapes.map { it.id }.toSet().size == 2)
    }

    // ---- LTSCALE / CELTSCALE
    test("LTSCALE command: set, validate, undo") {
        val e = newEng(line(0.0, 0.0, 5.0, 0.0))
        e.submit("LTSCALE"); e.submit("2.5")
        check("ltscale set", near(e.doc.ltscale, 2.5) && e.cmd == null)
        e.submit("LTSCALE"); e.submit("-3"); e.submit("abc")
        check("invalid input rejected, command still waiting", near(e.doc.ltscale, 2.5) && e.cmd != null)
        e.escape()
        check("esc leaves value", near(e.doc.ltscale, 2.5))
        e.undo()
        check("undo restores 1.0", near(e.doc.ltscale, 1.0))
        e.redo()
        check("redo restores 2.5", near(e.doc.ltscale, 2.5))
    }
    test("CELTSCALE applies to NEW objects only") {
        val old = line(0.0, 0.0, 5.0, 0.0)
        val e = newEng(old)
        e.submit("CELTSCALE"); e.submit("0.5")
        check("celtscale set", near(e.doc.celtscale, 0.5))
        e.submit("L"); pick(e, 0.0, 5.0); pick(e, 5.0, 5.0); e.escape()
        val fresh = e.doc.shapes.first { it.id != old.id }
        check("new line gets 0.5", near(fresh.props.ltscale, 0.5))
        check("existing line untouched", near(e.doc.shapes.first { it.id == old.id }.props.ltscale, 1.0))
        e.submit("C"); pick(e, 20.0, 20.0); pick(e, 22.0, 20.0)
        check("new circle gets 0.5", e.doc.shapes.filterIsInstance<CircleS>().all { near(it.props.ltscale, 0.5) })
    }

    // ---- CHPROP / MATCHPROP
    test("CHPROP changes properties, one undo step, validates input") {
        val a = line(0.0, 0.0, 5.0, 0.0); val b = circ(10.0, 0.0, 2.0)
        val e = newEng(a, b)
        e.doc.update { it.copy(layers = it.layers + Layer("Walls", 1)) }
        val setup = e.doc.shapes
        e.sel.add(a.id); e.sel.add(b.id)
        e.submit("CHPROP")
        e.submit("C"); e.submit("99")
        e.submit("C"); e.submit("1000"); e.enterKey()                 // invalid -> still asking; Enter returns to the option prompt
        check("invalid colour rejected", e.doc.shapes.all { it.props.color == 99 })
        e.submit("LT"); e.submit("hidden")
        e.submit("LW"); e.submit("0.26")
        e.submit("S"); e.submit("2")
        e.submit("LT"); e.submit("bogus"); e.enterKey()
        check("props applied", e.doc.shapes.all { it.props == Props(99, "Hidden", 0.25, 2.0) }, e.doc.shapes.map { it.props }.toString())
        e.submit("LA"); e.submit("nolayer"); e.enterKey()
        check("unknown layer rejected", e.doc.shapes.all { it.layer == "0" })
        e.submit("LA"); e.submit("walls")
        check("layer changed", e.doc.shapes.all { it.layer == "Walls" })
        e.escape()
        check("whole CHPROP = one undo step", e.doc.undo() && e.doc.shapes == setup)
    }
    test("CHPROP BYLAYER resets overrides") {
        val a = line(0.0, 0.0, 5.0, 0.0).withProps(custom)
        val e = newEng(a)
        e.sel.add(a.id)
        e.submit("CHPROP"); e.submit("C"); e.submit("BYLAYER"); e.submit("LT"); e.submit("bylayer"); e.submit("LW"); e.submit("bylayer")
        e.escape()
        check("reset to bylayer", e.doc.shapes[0].props.color == 256 && e.doc.shapes[0].props.linetype == "BYLAYER" && e.doc.shapes[0].props.weight < 0)
    }
    test("CHPROP does not edit objects on locked layers") {
        val a = line(0.0, 0.0, 5.0, 0.0).withProps(Props(color = 4))
        val e = newEng(a)
        e.doc.update { it.copy(layers = it.layers.map { l -> l.copy(locked = true) }) }
        e.sel.add(a.id)
        e.submit("CHPROP"); e.submit("C"); e.submit("2"); e.escape()
        check("locked layer object unchanged", e.doc.shapes[0].props.color == 4)
    }
    test("MATCHPROP copies layer and properties") {
        val src = line(0.0, 0.0, 5.0, 0.0).copy(layer = "0").withProps(custom)
        val dst = line(0.0, 10.0, 5.0, 10.0)
        val e = newEng(src, dst)
        e.submit("MA"); pick(e, 2.5, 0.0); pick(e, 2.5, 10.0); e.escape()
        check("dest matched", e.doc.shapes.first { it.id == dst.id }.props == custom)
        check("source unchanged", e.doc.shapes.first { it.id == src.id }.props == custom)
        check("undo", e.doc.undo() && e.doc.shapes.first { it.id == dst.id }.props == Props.DEFAULT)
    }

    // ---- DXF round trip
    test("DXF round trip keeps object props, layer weight, LTSCALE") {
        val ln = line(0.0, 0.0, 10.0, 5.0).copy(layer = "Walls").withProps(custom)
        val ci = CircleS(PointD(3.0, 4.0), 2.5, "Walls", props = Props(color = 2))
        val ar = ArcS(PointD(1.0, 1.0), 3.0, 0.5, 2.0, "0", props = Props(weight = 0.35))
        val pl = PolyS(listOf(PointD(0.0, 0.0), PointD(4.0, 0.0), PointD(4.0, 3.0)), true, "Walls", props = Props(linetype = "Center", ltscale = 0.5))
        val plain = line(1.0, 1.0, 2.0, 2.0)
        val st = State(listOf(ln, ci, ar, pl, plain), listOf(Layer("0"), Layer("Walls", 1, "Dashed", 0.5)), "0", 1.5, 0.25)
        val txt = Dxf.write(st)
        val res = DxfReader.parse(txt)
        check("no skipped entities", res.skipped.isEmpty(), res.skipped.toString())
        check("ltscale", near(res.state.ltscale, 1.5))
        check("celtscale", near(res.state.celtscale, 0.25))
        val walls = res.state.layers.first { it.name == "Walls" }
        check("layer props", walls.aci == 1 && walls.linetype == "Dashed" && near(walls.weight, 0.5))
        check("shape count", res.state.shapes.size == 5)
        val rl = res.state.shapes.filterIsInstance<LineS>().first { it.props.color == 3 }
        check("line props", rl.props == custom && rl.layer == "Walls" && nearP(rl.b, PointD(10.0, 5.0)))
        check("circle props", res.state.shapes.filterIsInstance<CircleS>().single().props == Props(color = 2))
        check("arc weight", near(res.state.shapes.filterIsInstance<ArcS>().single().props.weight, 0.35))
        val rp = res.state.shapes.filterIsInstance<PolyS>().single()
        check("poly props + closed", rp.props == Props(linetype = "Center", ltscale = 0.5) && rp.closed && rp.pts.size == 3)
        check("default shape stays BYLAYER", res.state.shapes.filterIsInstance<LineS>().first { it.props.isDefault }.props == Props.DEFAULT)
    }
    test("DXF import reports unknown linetypes instead of hiding them") {
        val ln = line(0.0, 0.0, 10.0, 5.0).withProps(Props(linetype = "Hidden"))
        val txt = Dxf.write(State(listOf(ln), listOf(Layer("0")), "0")).replace("HIDDEN", "ACAD_ISO02W100")
        val res = DxfReader.parse(txt)
        check("reported", res.skipped.keys.any { it.contains("ACAD_ISO02W100") }, res.skipped.toString())
        check("fallback continuous", res.state.shapes.filterIsInstance<LineS>().single().props.linetype == "Continuous")
    }
    test("DXF aliases HIDDEN2 / CENTERX2 import as built-ins") {
        val ln = line(0.0, 0.0, 10.0, 5.0).withProps(Props(linetype = "Hidden"))
        val txt = Dxf.write(State(listOf(ln), listOf(Layer("0")), "0")).replace("\nHIDDEN\n", "\nHIDDEN2\n")
        val res = DxfReader.parse(txt)
        check("alias recognised", res.state.shapes.filterIsInstance<LineS>().single().props.linetype == "Hidden" && res.skipped.isEmpty(), res.skipped.toString())
    }
    test("DXF without props reads as BYLAYER (old files)") {
        val txt = Dxf.write(State(listOf(line(0.0, 0.0, 1.0, 1.0)), listOf(Layer("0")), "0"))
        val res = DxfReader.parse(txt)
        check("defaults", res.state.shapes[0].props.isDefault && near(res.state.ltscale, 1.0))
    }


    // ================= ARRAY =================
    test("rectArray geometry, ids and properties") {
        val src = line(0.0, 0.0, 2.0, 0.0).withProps(custom)
        val r = rectArray(listOf(src), 2, 3, 10.0, 5.0)
        check("rect ok, 5 new copies", r.error == null && r.items.size == 5, r.error ?: "${r.items.size}")
        val starts = r.items.map { (it as LineS).a }
        check("positions", listOf(PointD(5.0, 0.0), PointD(10.0, 0.0), PointD(0.0, 10.0), PointD(5.0, 10.0), PointD(10.0, 10.0)).all { p -> starts.any { nearP(it, p) } })
        check("props kept", r.items.all { it.props == custom && it.layer == src.layer })
        check("fresh ids", r.items.map { it.id }.toSet().size == 5 && r.items.none { it.id == src.id })
        val neg = rectArray(listOf(src), 2, 2, -4.0, -3.0)
        check("negative spacing goes down/left", neg.items.map { (it as LineS).a }.any { nearP(it, PointD(-3.0, -4.0)) })
    }
    test("rectArray validation") {
        val s = listOf<Shape>(line(0.0, 0.0, 1.0, 0.0))
        check("1x1 rejected", rectArray(s, 1, 1, 5.0, 5.0).error != null)
        check("zero row spacing rejected", rectArray(s, 3, 1, 0.0, 5.0).error != null)
        check("zero col spacing rejected", rectArray(s, 1, 3, 5.0, 0.0).error != null)
        check("zero spacing fine when only 1 row", rectArray(s, 1, 3, 0.0, 5.0).error == null)
        check("too many rejected", rectArray(s, 5000, 5000, 1.0, 1.0).error != null)
        check("no overflow on huge input", rectArray(s, Int.MAX_VALUE, Int.MAX_VALUE, 1.0, 1.0).error != null)
        check("exactly at limit allowed", rectArray(s, 100, 100, 1.0, 1.0).error == null)
        check("nothing selected", rectArray(emptyList(), 2, 2, 1.0, 1.0).error != null)
        check("rows < 1", rectArray(s, 0, 3, 1.0, 1.0).error != null)
    }
    test("polarArray full circle, partial, clockwise") {
        val src = listOf<Shape>(line(10.0, 0.0, 12.0, 0.0))
        val full = polarArray(src, PointD(0.0, 0.0), 4, 360.0, true)
        check("full: 3 copies", full.error == null && full.items.size == 3)
        val a = full.items.map { (it as LineS).a }
        check("full: 90/180/270", listOf(PointD(0.0, 10.0), PointD(-10.0, 0.0), PointD(0.0, -10.0)).all { p -> a.any { nearP(it, p, 1e-6) } })
        val part = polarArray(src, PointD(0.0, 0.0), 3, 180.0, true)      // 3 items over 180 -> step 90
        val pa = part.items.map { (it as LineS).a }
        check("partial step = fill/(n-1)", part.items.size == 2 && pa.any { nearP(it, PointD(0.0, 10.0), 1e-6) } && pa.any { nearP(it, PointD(-10.0, 0.0), 1e-6) })
        val cw = polarArray(src, PointD(0.0, 0.0), 2, -90.0, true)
        check("negative = clockwise", nearP((cw.items[0] as LineS).a, PointD(0.0, -10.0), 1e-6))
        val circ2 = polarArray(listOf(circ(10.0, 0.0, 1.0)), PointD(0.0, 0.0), 4, 360.0, true)
        check("circles keep radius", circ2.items.all { near((it as CircleS).r, 1.0) })
    }
    test("polarArray item rotation off keeps orientation") {
        val src = listOf<Shape>(line(10.0, 0.0, 12.0, 0.0))              // reference point = (11, 0)
        val r = polarArray(src, PointD(0.0, 0.0), 4, 360.0, false)
        val first = r.items[0] as LineS                                   // reference moves to (0, 11)
        check("still horizontal", near(first.a.y, first.b.y))
        check("centre of item on circle", nearP(PointD((first.a.x + first.b.x) / 2, first.a.y), PointD(0.0, 11.0), 1e-6))
        val rot = polarArray(src, PointD(0.0, 0.0), 4, 360.0, true).items[0] as LineS
        check("rotated variant is vertical", near(rot.a.x, rot.b.x, 1e-6))
    }
    test("polarArray validation") {
        val s = listOf<Shape>(line(10.0, 0.0, 12.0, 0.0)); val c = PointD(0.0, 0.0)
        check("count 1", polarArray(s, c, 1, 360.0, true).error != null)
        check("fill 0", polarArray(s, c, 4, 0.0, true).error != null)
        check("fill > 360", polarArray(s, c, 4, 400.0, true).error != null)
        check("too many", polarArray(s, c, 20000, 360.0, true).error != null)
        check("nothing selected", polarArray(emptyList(), c, 4, 360.0, true).error != null)
    }

    // ---- ARRAY command flow
    fun arrayEng(shape: Shape): Engine { val e = newEng(shape); e.sel.add(shape.id); return e }
    test("ARRAY rectangular: preview, confirm with Enter, one undo step") {
        val src = line(0.0, 0.0, 2.0, 0.0)
        val e = arrayEng(src)
        val setup = e.doc.shapes
        e.submit("AR"); e.submit("R")
        check("preview from the start (defaults 3x3)", e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 8)
        e.submit("2"); e.submit("3"); e.submit("10"); e.submit("20")
        check("preview shows 5 copies", e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 5)
        check("drawing unchanged before accept", e.doc.shapes == setup)
        e.enterKey()
        check("6 shapes after accept", e.doc.shapes.size == 6, "got ${e.doc.shapes.size}")
        check("command finished", e.cmd == null)
        check("single undo restores", e.doc.undo() && e.doc.shapes == setup)
        check("redo", e.doc.redo() && e.doc.shapes.size == 6)
    }
    test("ARRAY: Esc at preview changes nothing and adds no history") {
        val e = arrayEng(line(0.0, 0.0, 2.0, 0.0))
        val setup = e.doc.shapes
        e.submit("AR"); e.submit("R"); e.submit("2"); e.submit("2"); e.submit("5"); e.submit("5")
        e.escape()
        check("unchanged", e.doc.shapes == setup)
        check("only setup in history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("ARRAY: invalid input is rejected without advancing") {
        val e = arrayEng(line(0.0, 0.0, 2.0, 0.0))
        e.submit("AR"); e.submit("R")
        e.submit("abc"); e.submit("2.5"); e.submit("0"); e.submit("-3")
        check("still asking for rows", e.prompt.contains("rows"), e.prompt)
        e.submit("4")
        check("moved on to columns", e.prompt.contains("columns"), e.prompt)
        e.submit("100000")
        check("limit enforced at entry", e.prompt.contains("columns"), e.prompt)
        e.escape()
    }
    test("ARRAY: invalid combination stays in the command, no change") {
        val src = line(0.0, 0.0, 2.0, 0.0)
        val e = arrayEng(src)
        val setup = e.doc.shapes
        e.submit("AR"); e.submit("R"); e.submit("3"); e.submit("1"); e.submit("0"); e.submit("5")   // 3 rows, zero row spacing
        e.enterKey()
        check("rejected: still active, unchanged", e.cmd != null && e.doc.shapes == setup)
        e.submit("RS"); e.submit("8")                                                                // fix the row spacing
        e.enterKey()
        check("accepted after fixing", e.doc.shapes.size == 3, "got ${e.doc.shapes.size}")
    }
    test("ARRAY: edit a value from the preview stage") {
        val e = arrayEng(line(0.0, 0.0, 2.0, 0.0))
        e.submit("AR"); e.submit("R"); e.submit("2"); e.submit("2"); e.submit("5"); e.submit("5")
        check("4 items -> 3 copies", e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 3)
        e.submit("ROWS"); e.submit("4")
        check("back at preview with 7 copies", e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 7 && e.prompt.contains("Preview"), e.prompt)
        e.escape()
    }
    test("ARRAY polar via command line, no rotation") {
        val src = line(10.0, 0.0, 12.0, 0.0)
        val e = arrayEng(src)
        e.submit("AR"); e.submit("P")
        check("no preview before the centre", e.cmd!!.ghosts(PointD(0.0, 0.0)).isEmpty())
        pick(e, 0.0, 0.0)
        e.submit("4"); e.submit("360"); e.submit("N")
        check("preview 3 copies", e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 3)
        e.enterKey()
        check("4 shapes", e.doc.shapes.size == 4)
        check("all horizontal (not rotated)", e.doc.shapes.filterIsInstance<LineS>().all { near(it.a.y, it.b.y) })
    }
    test("ARRAY polar with typed centre coordinates") {
        val e = arrayEng(line(10.0, 0.0, 12.0, 0.0))
        e.submit("AR"); e.submit("P"); e.submit("0,0")
        check("centre accepted from typed coordinates", e.prompt.contains("items"), e.prompt)
        e.submit("3"); e.submit("90"); e.submit("Y"); e.enterKey()
        check("3 shapes", e.doc.shapes.size == 3, "got ${e.doc.shapes.size}")
    }
    test("ARRAY keeps properties through the command") {
        val e = arrayEng(line(0.0, 0.0, 2.0, 0.0).withProps(custom))
        e.submit("AR"); e.submit("R"); e.submit("1"); e.submit("3"); e.submit("1"); e.submit("5"); e.enterKey()
        check("3 shapes all with props", e.doc.shapes.size == 3 && e.doc.shapes.all { it.props == custom })
    }


    // ================= CHAMFER =================
    test("chamfer distance geometry") {
        val l1 = line(0.0, 0.0, 10.0, 0.0).withProps(custom) as LineS; val l2 = line(0.0, 0.0, 0.0, 10.0)
        val r = chamferShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 3.0, 1.0)
        check("ok", r.ok, r.error ?: "")
        check("cut from (3,0) to (0,1)", nearP(r.cut!!.a, PointD(3.0, 0.0)) && nearP(r.cut!!.b, PointD(0.0, 1.0)))
        check("lines trimmed", nearP(r.a!!.a, PointD(3.0, 0.0)) && nearP(r.a!!.b, PointD(10.0, 0.0)) && nearP(r.b!!.a, PointD(0.0, 1.0)))
        check("cut inherits props", r.cut!!.props == custom && r.a!!.id == l1.id)
        val z = chamferShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 0.0, 0.0)
        check("zero distances join at the corner, no cut", z.ok && z.cut == null && nearP(z.a!!.a, PointD(0.0, 0.0)))
    }
    test("chamfer extends lines that do not reach the corner") {
        val l1 = line(0.0, 0.0, 4.0, 0.0); val l2 = line(6.0, -3.0, 6.0, 5.0)
        val z = chamferShapes(l1, PointD(2.0, 0.0), l2, PointD(6.0, 3.0), 0.0, 0.0)
        fun ends(l: LineS) = listOf(l.a, l.b)
        check("first line now spans (0,0)-(6,0) (extended)", z.ok && ends(z.a!!).any { nearP(it, PointD(6.0, 0.0)) } && ends(z.a!!).any { nearP(it, PointD(0.0, 0.0)) }, z.error ?: "")
        check("second line now starts at (6,0), kept to (6,5)", ends(z.b!!).any { nearP(it, PointD(6.0, 0.0)) } && ends(z.b!!).any { nearP(it, PointD(6.0, 5.0)) })
    }
    test("chamfer angle method") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val r45 = chamferAngle(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 4.0, 45.0)
        check("45 deg on right corner = equal distances", r45.ok && nearP(r45.cut!!.a, PointD(4.0, 0.0)) && nearP(r45.cut!!.b, PointD(0.0, 4.0)), r45.error ?: "")
        val r30 = chamferAngle(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 4.0, 30.0)
        check("30 deg: d2 = 4 sin30 / sin120", r30.ok && near(r30.cut!!.b.y, 4.0 * 0.5 / Math.sin(Math.toRadians(120.0)), 1e-9))
        // non-right corner: second line at 60 degrees; angle at t1 inside the corner triangle must equal the requested angle
        val m2 = line(0.0, 0.0, 5.0, 5.0 * Math.sqrt(3.0))
        val r = chamferAngle(l1, PointD(5.0, 0.0), m2, PointD(2.5, 2.5 * Math.sqrt(3.0)), 3.0, 50.0)
        check("60-deg corner ok", r.ok, r.error ?: "")
        val t1 = r.cut!!.a; val t2 = r.cut!!.b
        val v1 = PointD(0.0, 0.0) - t1; val v2 = t2 - t1
        val ang = Math.toDegrees(Math.acos(v1.dot(v2) / (v1.len() * v2.len())))
        check("interior angle at first point = 50", near(ang, 50.0, 1e-6), "$ang")
        check("first distance = 3", near(t1.dist(PointD(0.0, 0.0)), 3.0))
        check("second point is on the second line", near(Math.abs(t2.cross(PointD(0.5, Math.sqrt(3.0) / 2))), 0.0, 1e-9))
    }
    test("chamfer errors are specific and change nothing") {
        val l1 = line(0.0, 0.0, 3.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 3.0)
        check("parallel", chamferShapes(l1, PointD(1.0, 0.0), line(0.0, 2.0, 3.0, 2.0), PointD(1.0, 2.0), 1.0, 1.0).error!!.contains("parallel"))
        check("first too long", chamferShapes(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 9.0, 1.0).error!!.contains("First distance"))
        check("second too long", chamferShapes(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 1.0, 9.0).error!!.contains("Second distance"))
        check("negative", chamferShapes(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), -1.0, 1.0).error != null)
        check("angle 90 on right corner impossible", chamferAngle(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 1.0, 90.0).error != null)
        check("angle 0 / 180 / NaN rejected", chamferAngle(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 1.0, 0.0).error != null &&
            chamferAngle(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 1.0, 180.0).error != null &&
            chamferAngle(l1, PointD(1.0, 0.0), l2, PointD(0.0, 1.0), 1.0, Double.NaN).error != null)
    }
    test("chamfer no-trim keeps the lines") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0)
        val r = chamferShapes(l1, PointD(5.0, 0.0), l2, PointD(0.0, 5.0), 2.0, 2.0, trim = false)
        check("sources unchanged + cut", r.ok && r.a === l1 && r.b === l2 && r.cut != null)
    }

    test("CHAMFER command: distance flow, one undo step") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0), line(0.0, 0.0, 0.0, 10.0))
        val setup = e.doc.shapes
        e.submit("CHA"); e.submit("D"); e.submit("3"); e.submit("2")
        check("distances set", near(e.chamD1, 3.0) && near(e.chamD2, 2.0) && !e.chamByAngle)
        pick(e, 5.0, 0.0); pick(e, 0.0, 5.0)
        check("3 shapes", e.doc.shapes.size == 3)
        e.escape()
        check("undo", e.doc.undo() && e.doc.shapes == setup)
    }
    test("CHAMFER command: angle flow and validation") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0), line(0.0, 0.0, 0.0, 10.0))
        e.submit("CHA"); e.submit("A"); e.submit("-4")
        check("negative length rejected", e.prompt.contains("length"), e.prompt)
        e.submit("4"); e.submit("200")
        check("bad angle rejected, still asking", e.prompt.contains("angle"), e.prompt)
        e.submit("45")
        check("angle method active", e.chamByAngle && near(e.chamAngle, 45.0) && near(e.chamD1, 4.0))
        pick(e, 5.0, 0.0); pick(e, 0.0, 5.0)
        val cut = e.doc.shapes.filterIsInstance<LineS>().first { it.a.x > 0 && it.b.y > 0 && it.a.y == 0.0 || it.b.x > 0 && it.a.y > 0 && it.b.y == 0.0 }
        check("cut spans (4,0)-(0,4)", (nearP(cut.a, PointD(4.0, 0.0)) && nearP(cut.b, PointD(0.0, 4.0))) || (nearP(cut.b, PointD(4.0, 0.0)) && nearP(cut.a, PointD(0.0, 4.0))))
        e.escape()
    }
    test("CHAMFER command: failure and Esc leave the drawing alone") {
        val e = newEng(line(0.0, 0.0, 3.0, 0.0), line(0.0, 0.0, 0.0, 3.0))
        val setup = e.doc.shapes
        e.chamD1 = 9.0; e.chamD2 = 9.0; e.chamByAngle = false
        e.submit("CHA"); pick(e, 1.0, 0.0); pick(e, 0.0, 1.0)
        check("too-long distance: unchanged", e.doc.shapes == setup)
        e.escape()
        check("only setup in history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("CHAMFER / FILLET share the Trim option") {
        val e = newEng(line(0.0, 0.0, 10.0, 0.0), line(0.0, 0.0, 0.0, 10.0))
        e.chamD1 = 2.0; e.chamD2 = 2.0; e.chamByAngle = false
        e.submit("CHA"); e.submit("T")
        check("trim off", !e.filletTrim)
        pick(e, 5.0, 0.0); pick(e, 0.0, 5.0)
        check("no-trim chamfer: original lines kept + cut", e.doc.shapes.size == 3 && e.doc.shapes.filterIsInstance<LineS>().count { it.a == PointD(0.0, 0.0) || it.b == PointD(0.0, 0.0) } == 2)
        e.escape()
    }
    test("CHAMFER on a closed polyline corner") {
        val rect = rectPoly(PointD(0.0, 0.0), PointD(10.0, 10.0), "0")
        val e = newEng(rect)
        val setup = e.doc.shapes
        e.chamD1 = 2.0; e.chamD2 = 2.0; e.chamByAngle = false; e.filletTrim = true
        e.submit("CHA"); pick(e, 5.0, 0.0); pick(e, 10.0, 5.0)
        check("5 lines", e.doc.shapes.size == 5 && e.doc.shapes.all { it is LineS }, "got ${e.doc.shapes.size}")
        e.escape()
        check("undo restores polyline", e.doc.undo() && e.doc.shapes == setup)
    }


    // ================= OFFSET validity, strict numbers, angle normalisation =================
    fun rectP(w: Double, h: Double) = PolyS(listOf(PointD(0.0, 0.0), PointD(w, 0.0), PointD(w, h), PointD(0.0, h)), true, "0")
    fun shoelace(p: PolyS): Double { var a = 0.0; for (i in p.pts.indices) { val q = p.pts[(i + 1) % p.pts.size]; a += p.pts[i].x * q.y - q.x * p.pts[i].y }; return Math.abs(a) / 2 }

    test("offset refuses non-finite, zero and negative distances") {
        val l = line(0.0, 0.0, 10.0, 0.0); val side = PointD(0.0, 5.0)
        check("NaN", offsetShape(l, Double.NaN, side) == null)
        check("Infinity", offsetShape(l, Double.POSITIVE_INFINITY, side) == null)
        check("zero", offsetShape(l, 0.0, side) == null)
        check("negative", offsetShape(l, -2.0, side) == null)
        check("NaN side point", offsetShape(l, 2.0, PointD(Double.NaN, 1.0)) == null)
        check("valid still works", offsetShape(l, 2.0, side).let { it is LineS && near(it.a.y, 2.0) && it.id != l.id })
    }
    test("offset of closed polylines: valid results keep orientation, collapses are refused") {
        val inner = offsetShape(rectP(10.0, 10.0), 1.0, PointD(5.0, 5.0)) as PolyS
        check("inward area 64", near(shoelace(inner), 64.0))
        val outer = offsetShape(rectP(10.0, 10.0), 1.0, PointD(-5.0, -5.0)) as PolyS
        check("outward area 144", near(shoelace(outer), 144.0))
        check("collapse 10x4 by 3 refused", offsetShape(rectP(10.0, 4.0), 3.0, PointD(5.0, 2.0)) == null)
        check("collapse 10x1 by 2 refused", offsetShape(rectP(10.0, 1.0), 2.0, PointD(5.0, 0.5)) == null)
        check("exactly degenerate square refused", offsetShape(rectP(10.0, 10.0), 5.0, PointD(5.0, 5.0)) == null)
        val ell = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 5.0), PointD(5.0, 5.0), PointD(5.0, 10.0), PointD(0.0, 10.0)), true, "0", props = custom)
        val ein = offsetShape(ell, 1.0, PointD(2.0, 2.0)) as PolyS
        check("L-shape inward valid (area 75 -> 49 + ...)", ein.pts.size == 6 && shoelace(ein) < shoelace(ell) && ein.props == custom)
        check("L-shape outward valid", (offsetShape(ell, 1.0, PointD(-3.0, -3.0)) as PolyS).let { shoelace(it) > shoelace(ell) })
    }
    test("offset of open polylines") {
        val open = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 10.0)), false, "0")
        check("outside corner", (offsetShape(open, 1.0, PointD(5.0, -5.0)) as PolyS).pts.last().let { nearP(it, PointD(11.0, 10.0)) })
        check("inside corner", offsetShape(open, 1.0, PointD(5.0, 5.0)) != null)
        val flat = PolyS(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 2.0)), false, "0")
        check("segment flipped by a large inward offset is refused", offsetShape(flat, 5.0, PointD(5.0, 1.0)) == null)
    }
    test("OFFSET command: bad distances ignored, collapse reported, drawing untouched") {
        val e = newEng(rectP(10.0, 4.0))
        val setup = e.doc.shapes
        e.submit("O"); e.submit("nan"); e.submit("-3"); e.submit("0"); e.submit("1e999")
        check("distance prompt still waiting", e.prompt.contains("offset distance"), e.prompt)
        e.submit("3"); pick(e, 5.0, 0.0); pick(e, 5.0, 2.0)
        check("collapse: nothing added", e.doc.shapes == setup)
        check("message explains", e.history.lastOrNull()?.contains("Cannot offset") == true, e.history.lastOrNull() ?: "")
        e.escape()
        check("no extra history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("strict number parsing") {
        val good = mapOf("5" to 5.0, "-2.5" to -2.5, ".5" to 0.5, "1e3" to 1000.0, "  7  " to 7.0, "+3" to 3.0, "10." to 10.0)
        for ((k, v) in good) check("parse '$k'", k.toNum() == v, "${k.toNum()}")
        for (bad in listOf("nan", "NaN", "Infinity", "-Infinity", "1e999", "5d", "5f", "0x10", "", "--2", "1,5", "1 2", "e5"))
            check("reject '$bad'", bad.toNum() == null)
    }
    test("typed NaN / Infinity never reach commands") {
        val e = newEng(line(0.0, 0.0, 5.0, 0.0))
        e.submit("LTSCALE"); e.submit("nan"); e.submit("Infinity"); e.submit("1e999")
        check("LTSCALE unchanged", near(e.doc.ltscale, 1.0) && e.cmd != null)
        e.escape()
        e.sel.add(e.doc.shapes[0].id)
        e.submit("AR"); e.submit("R"); e.submit("1e999"); e.submit("NaN")
        check("array rows still asked", e.prompt.contains("rows"), e.prompt)
        e.escape()
        e.filletR = 1.0
        e.submit("F"); e.submit("R"); e.submit("nan")
        check("fillet radius unchanged", near(e.filletR, 1.0))
        e.escape()
    }
    test("trim / extend / fillet results use normalised arc angles") {
        fun ok(sh: Shape) = sh !is ArcS || (sh.a0 >= 0 && sh.a0 < TAU && sh.a1 >= 0 && sh.a1 < TAU)
        val seam = trimShape(arc(0.0, 0.0, 5.0, 300.0, 60.0), PointD(5.0, 0.0), listOf(line(-1.0, -2.0, 9.0, -2.0), line(-1.0, 2.0, 9.0, 2.0)))!!
        check("two arcs", seam.size == 2)
        check("angles in [0, 2pi)", seam.all { ok(it) })
        check("sweeps preserved (36.42 deg each)", seam.all { near(Math.toDegrees(sweepOf((it as ArcS).a0, it.a1)), 36.4216, 1e-3) }, seam.toString())
        val ex = extendShape(arc(0.0, 0.0, 5.0, 350.0, 20.0), PointD(5.0, 0.5), listOf(line(-10.0, 3.0, 10.0, 3.0)))
        check("extend normalised", ex != null && ok(ex))
        val f = filletShapes(arc(0.0, 0.0, 5.0, 0.0, 180.0), PointD(3.0, 4.0), line(-10.0, 8.0, 10.0, 8.0), PointD(4.0, 8.0), 2.0)
        check("fillet normalised", f.ok && ok(f.arc!!) && ok(f.a!!) && ok(f.b!!))
    }


    test("TRIM / EXTEND edge cases keep behaving") {
        val base = line(0.0, 0.0, 10.0, 0.0)
        val three = listOf(line(2.0, -1.0, 2.0, 1.0), line(4.0, -1.0, 4.0, 1.0), line(8.0, -1.0, 8.0, 1.0))
        val mid = trimShape(base, PointD(5.0, 0.0), three)!!
        check("middle of 3 cutters keeps both outer pieces", mid.size == 2 && mid.filterIsInstance<LineS>().let { ls ->
            ls.any { nearP(it.a, PointD(0.0, 0.0)) && nearP(it.b, PointD(4.0, 0.0)) } && ls.any { nearP(it.a, PointD(8.0, 0.0)) && nearP(it.b, PointD(10.0, 0.0)) } })
        check("no cutter -> null", trimShape(base, PointD(1.0, 0.0), listOf(line(20.0, -1.0, 20.0, 1.0))) == null)
        check("tangent circle is not a cutter", trimShape(base, PointD(5.0, 0.0), listOf(circ(5.0, 2.0, 2.0))) == null)
        val a = trimShape(arc(0.0, 0.0, 5.0, 0.0, 180.0), PointD(4.0, 3.0), listOf(line(0.0, -10.0, 0.0, 10.0)))!!
        check("arc trimmed at the line, far part kept (90..180)", a.size == 1 && (a[0] as ArcS).let { near(Math.toDegrees(it.a0), 90.0, 1e-6) && near(Math.toDegrees(it.a1), 180.0, 1e-6) })
        val c = trimShape(circ(0.0, 0.0, 5.0), PointD(5.0, 0.0), listOf(line(0.0, -10.0, 0.0, 10.0), line(3.0, -10.0, 3.0, 10.0)))!!
        check("circle + 2 lines -> one arc", c.size == 1 && c[0] is ArcS)
        val lc = extendShape(line(0.0, 0.0, 2.0, 0.0), PointD(2.0, 0.0), listOf(circ(8.0, 0.0, 3.0)))
        check("extend to circle reaches x=5", lc is LineS && nearP(lc.b, PointD(5.0, 0.0)))
        val near2 = extendShape(line(0.0, 0.0, 10.0, 0.0), PointD(6.0, 0.0), listOf(line(12.0, -3.0, 12.0, 3.0), line(-2.0, -3.0, -2.0, 3.0)))
        check("extend uses the end nearest the pick", near2 is LineS && nearP(near2.b, PointD(12.0, 0.0)) && nearP(near2.a, PointD(0.0, 0.0)))
        check("already touching -> null", extendShape(line(0.0, 0.0, 5.0, 0.0), PointD(5.0, 0.0), listOf(line(5.0, -3.0, 5.0, 3.0))) == null)
    }


    // ================= MEASURE =================
    test("Measure.num formatting") {
        check("trims zeros", Measure.num(12.5) == "12.5" && Measure.num(3.0) == "3" && Measure.num(0.33333333) == "0.3333")
        check("negative zero", Measure.num(-0.00001) == "0")
        check("non-finite", Measure.num(Double.NaN) == "?")
    }
    test("Measure area / length") {
        val rect = listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 4.0), PointD(0.0, 4.0))
        check("rect area 40, either winding", near(Measure.polygonArea(rect), 40.0) && near(Measure.polygonArea(rect.reversed()), 40.0))
        check("perimeter 28", near(Measure.pathLength(rect, true), 28.0) && near(Measure.pathLength(rect, false), 24.0))
        val ell = listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 5.0), PointD(5.0, 5.0), PointD(5.0, 10.0), PointD(0.0, 10.0))
        check("L-shape area 75", near(Measure.polygonArea(ell), 75.0))
        check("<3 points has no area", Measure.polygonArea(rect.take(2)) == 0.0)
        check("line length", near(Measure.length(line(0.0, 0.0, 3.0, 4.0))!!, 5.0))
        check("circle circumference + area", near(Measure.length(circ(0.0, 0.0, 2.0))!!, 4 * Math.PI) && near(Measure.area(circ(0.0, 0.0, 2.0))!!, 4 * Math.PI))
        check("arc length 90 deg r5", near(Measure.length(arc(0.0, 0.0, 5.0, 0.0, 90.0))!!, 5 * Math.PI / 2))
        check("arc across the seam", near(Measure.length(arc(0.0, 0.0, 5.0, 350.0, 10.0))!!, 5 * Math.toRadians(20.0)))
        check("open poly has length, no area", Measure.area(PolyS(rect, false, "0")) == null && near(Measure.length(PolyS(rect, false, "0"))!!, 24.0))
        check("closed poly area", near(Measure.area(PolyS(rect, true, "0"))!!, 40.0))
        check("line has no area", Measure.area(line(0.0, 0.0, 1.0, 1.0)) == null)
    }
    test("Measure texts") {
        val d = Measure.distText(PointD(0.0, 0.0), PointD(3.0, 4.0))
        check("dist text", d.contains("Distance = 5,") && d.contains("53.13") && d.contains("\u0394X = 3") && d.contains("\u0394Y = 4"), d)
        check("area text polygon", Measure.areaText(listOf(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(10.0, 4.0), PointD(0.0, 4.0))) == "Area = 40,  Perimeter = 28")
        check("area text open poly is null", Measure.areaText(PolyS(listOf(PointD(0.0, 0.0), PointD(1.0, 0.0)), false, "0")) == null)
        check("area text circle", Measure.areaText(circ(0.0, 0.0, 1.0))!!.contains("Circumference = 6.2832"))
    }
    test("Measure.describe (LIST)") {
        val l = Measure.describe(line(0.0, 0.0, 3.0, 4.0).copy(layer = "Walls").withProps(custom))
        check("line", l.startsWith("LINE") && l.contains("Layer: Walls") && l.contains("Length = 5") && l.contains("From point: X=0, Y=0"), l)
        check("props line shown only when overridden", l.contains("Color 3") && l.contains("Linetype Hidden") && l.contains("Lineweight 0.7 mm") && l.contains("Linetype scale 2"))
        check("no props line by default", !Measure.describe(line(0.0, 0.0, 1.0, 1.0)).contains("Linetype"))
        val c = Measure.describe(circ(1.0, 2.0, 3.0))
        check("circle", c.contains("Radius = 3") && c.contains("Diameter = 6") && c.contains("Area = 28.2743"), c)
        val a = Measure.describe(arc(0.0, 0.0, 5.0, 0.0, 90.0))
        check("arc", a.contains("Included angle = 90") && a.contains("Arc length = 7.854") && a.contains("End point:   X=0, Y=5"), a)
        val many = PolyS(List(12) { PointD(it.toDouble(), (it % 2).toDouble()) }, false, "0")
        val pd = Measure.describe(many)
        check("poly lists 8 vertices then 'more'", pd.contains("12 vertices") && pd.contains("[8]") && !pd.contains("[9]") && pd.contains("4 more"), pd)
        val sq = Measure.describe(PolyS(listOf(PointD(0.0, 0.0), PointD(2.0, 0.0), PointD(2.0, 2.0), PointD(0.0, 2.0)), true, "0"))
        check("closed poly area + perimeter", sq.contains("Closed") && sq.contains("Perimeter = 8") && sq.contains("Area = 4"), sq)
        val dm = Measure.describe(DimS(PointD(0.0, 0.0), PointD(6.0, 0.0), PointD(0.0, 3.0), DimKind.ALIGNED, null, "0"))
        check("dimension measurement", dm.contains("DIMENSION") && dm.contains("Measurement = 6"), dm)
    }

    // ---- measure commands
    test("DIST / ID commands") {
        val e = newEng()
        e.submit("DI"); pick(e, 0.0, 0.0); pick(e, 3.0, 4.0)
        check("distance reported, command ends", e.cmd == null && e.history.last().contains("Distance = 5"), e.history.last())
        e.submit("ID"); pick(e, 2.0, 3.0)
        check("id reported", e.cmd == null && e.history.last() == "Point: X=2, Y=3", e.history.last())
        e.submit("DIST"); pick(e, 1.0, 1.0); e.escape()
        check("Esc cancels, nothing in history of the drawing", e.cmd == null && e.doc.shapes.isEmpty())
    }
    test("AREA by points, undo point, minimum points") {
        val e = newEng()
        e.submit("AA"); pick(e, 0.0, 0.0); pick(e, 10.0, 0.0); pick(e, 10.0, 4.0); pick(e, 0.0, 4.0)
        check("preview polygon while picking", e.cmd!!.ghosts(PointD(5.0, 6.0)).size == 5)
        e.undo()                                           // removes the last point only
        check("undo removed one point, command alive", e.cmd != null && e.cmd!!.ghosts(PointD(0.0, 4.0)).size == 4)
        pick(e, 0.0, 4.0); e.enterKey()
        check("area 40 perimeter 28", e.cmd == null && e.history.last() == "Area = 40,  Perimeter = 28", e.history.last())
        e.submit("AREA"); pick(e, 0.0, 0.0); pick(e, 1.0, 1.0); e.enterKey()
        check("2 points rejected", e.cmd == null && e.history.any { it.contains("at least 3 points") })
        check("measuring never changes the drawing", e.doc.shapes.isEmpty())
    }
    test("AREA object mode") {
        val rect = rectP(10.0, 4.0)
        val open = PolyS(listOf(PointD(20.0, 0.0), PointD(30.0, 0.0), PointD(30.0, 5.0)), false, "0")
        val e = newEng(rect, open, circ(50.0, 0.0, 2.0))
        e.submit("AA"); e.submit("O")
        pick(e, 25.0, 0.0)
        check("open polyline rejected, still waiting", e.cmd != null && e.history.last().contains("closed polyline or a circle"), e.history.last())
        pick(e, 5.0, 0.0)
        check("closed polyline", e.cmd == null && e.history.last().contains("Area = 40") && e.history.last().contains("Perimeter = 28"), e.history.last())
        e.submit("AA"); e.submit("O"); pick(e, 52.0, 0.0)
        check("circle", e.history.last().contains("Area = 12.5664") && e.history.last().contains("Circumference"), e.history.last())
    }
    test("LIST command reports in a dialog text") {
        val a = line(0.0, 0.0, 3.0, 4.0).withProps(custom); val b = circ(5.0, 5.0, 2.0)
        val e = newEng(a, b)
        var got = ""
        e.onReport = { got = it }
        e.sel.add(a.id); e.sel.add(b.id)
        e.submit("LI")
        check("callback got the text", got.contains("LINE") && got.contains("CIRCLE") && got.contains("Length = 5") && got.contains("Radius = 2"), got)
        check("lastReport kept", e.lastReport == got && e.cmd == null)
        check("summary line", e.history.any { it.contains("LIST: 2 object(s)") })
        check("drawing unchanged", e.doc.shapes.size == 2)
    }

    // ================= POLYGON =================
    test("regularPolygon geometry") {
        val sq = regularPolygon(4, PointD(0.0, 0.0), PointD(5.0, 0.0), true)!!
        check("inscribed square vertices", listOf(PointD(5.0, 0.0), PointD(0.0, 5.0), PointD(-5.0, 0.0), PointD(0.0, -5.0)).zip(sq).all { (w, g) -> nearP(w, g, 1e-9) })
        val cs = regularPolygon(4, PointD(0.0, 0.0), PointD(5.0, 0.0), false)!!
        check("circumscribed square apothem 5 -> corners (+-5, +-5)", listOf(PointD(5.0, 5.0), PointD(-5.0, 5.0), PointD(-5.0, -5.0), PointD(5.0, -5.0)).zip(cs).all { (w, g) -> nearP(w, g, 1e-9) })
        for (n in listOf(3, 5, 6, 8, 12, 100)) {
            val pts = regularPolygon(n, PointD(2.0, -1.0), PointD(2.0 + 7.0, -1.0), true)!!
            check("n=$n vertices on the circle", pts.size == n && pts.all { near(it.dist(PointD(2.0, -1.0)), 7.0, 1e-9) })
            check("n=$n equal sides", pts.indices.map { pts[it].dist(pts[(it + 1) % n]) }.let { l -> l.all { near(it, l[0], 1e-9) } })
            check("n=$n area formula", near(Measure.polygonArea(pts), n / 2.0 * 49.0 * Math.sin(2 * Math.PI / n), 1e-6))
            val circPts = regularPolygon(n, PointD(0.0, 0.0), PointD(3.0, 0.0), false)!!
            val mid = (circPts[0] + circPts[1]) * 0.5
            check("n=$n circumscribed: edge midpoint at the apothem", near(mid.dist(PointD(0.0, 0.0)), 3.0, 1e-9))
        }
        val rot = regularPolygon(3, PointD(0.0, 0.0), PointD(0.0, 4.0), true)!!
        check("rotation follows the picked point", nearP(rot[0], PointD(0.0, 4.0), 1e-9))
        check("invalid sides", regularPolygon(2, PointD(0.0, 0.0), PointD(1.0, 0.0), true) == null && regularPolygon(1025, PointD(0.0, 0.0), PointD(1.0, 0.0), true) == null)
        check("zero radius", regularPolygon(5, PointD(1.0, 1.0), PointD(1.0, 1.0), true) == null)
        check("non-finite", regularPolygon(5, PointD(0.0, 0.0), PointD(Double.NaN, 1.0), true) == null)
    }
    test("polygonFromEdge geometry") {
        val tri = polygonFromEdge(3, PointD(0.0, 0.0), PointD(10.0, 0.0))!!
        check("equilateral above the edge", nearP(tri[0], PointD(0.0, 0.0), 1e-9) && nearP(tri[1], PointD(10.0, 0.0), 1e-9) && nearP(tri[2], PointD(5.0, 5.0 * Math.sqrt(3.0)), 1e-9))
        val below = polygonFromEdge(3, PointD(10.0, 0.0), PointD(0.0, 0.0))!!
        check("reversed edge flips to the other side", below[2].y < 0)
        val hex = polygonFromEdge(6, PointD(0.0, 0.0), PointD(2.0, 0.0))!!
        check("hexagon with side 2", hex.indices.all { near(hex[it].dist(hex[(it + 1) % 6]), 2.0, 1e-9) })
        check("zero-length edge", polygonFromEdge(5, PointD(1.0, 1.0), PointD(1.0, 1.0)) == null)
    }

    // ---- POLYGON command
    test("POLYGON command: centre + inscribed radius, one undo step, remembers sides") {
        val e = newEng()
        e.submit("POL"); e.submit("6"); pick(e, 0.0, 0.0); e.submit("I")
        check("preview follows the cursor", e.cmd!!.ghosts(PointD(5.0, 0.0)).size == 1)
        pick(e, 5.0, 0.0)
        val p = e.doc.shapes.single() as PolyS
        check("hexagon, closed", p.closed && p.pts.size == 6 && p.pts.all { near(it.dist(PointD(0.0, 0.0)), 5.0, 1e-9) } && e.cmd == null)
        check("sides remembered", e.polySides == 6)
        check("undo", e.doc.undo() && e.doc.shapes.isEmpty())
        e.submit("POL"); e.enterKey()
        check("Enter keeps the default sides", e.prompt.contains("center"), e.prompt)
        e.escape()
    }
    test("POLYGON command: circumscribed and edge options") {
        val e = newEng()
        e.submit("POL"); e.submit("4"); pick(e, 0.0, 0.0); e.submit("C"); pick(e, 5.0, 0.0)
        val sq = e.doc.shapes.single() as PolyS
        check("circumscribed square is 10 wide", near(sq.pts.maxOf { it.x }, 5.0, 1e-9) && near(sq.pts.minOf { it.x }, -5.0, 1e-9) && near(Measure.polygonArea(sq.pts), 100.0, 1e-6))
        check("choice remembered", !e.polyInscribed)
        e.submit("POL"); e.enterKey(); e.submit("E"); pick(e, 0.0, 20.0); pick(e, 10.0, 20.0)
        val tri = e.doc.shapes.filterIsInstance<PolyS>().last()
        check("edge square sits above the edge", e.doc.shapes.size == 2 && tri.pts.size == 4 && tri.pts.maxOf { it.y } > 20.0 && nearP(tri.pts[0], PointD(0.0, 20.0)))
    }
    test("POLYGON command: validation and cancellation") {
        val e = newEng()
        e.submit("POL"); e.submit("2"); e.submit("1025"); e.submit("4.5"); e.submit("abc")
        check("still asking for sides", e.prompt.contains("sides"), e.prompt)
        e.submit("5")
        check("then centre", e.prompt.contains("center"), e.prompt)
        pick(e, 0.0, 0.0); e.submit("maybe")
        check("bad mode answer rejected, still at the mode prompt", e.prompt.contains("Inscribed"), e.prompt)
        e.submit("I")
        check("valid answer moves on to the radius", e.prompt.contains("radius"), e.prompt)
        e.escape()
        check("Esc added nothing, no history", e.doc.shapes.isEmpty() && e.cmd == null)
        e.submit("POL"); e.submit("4"); pick(e, 0.0, 0.0); e.submit("I"); pick(e, 0.0, 0.0)
        check("zero radius refused, command alive", e.cmd != null && e.doc.shapes.isEmpty())
        e.escape()
    }
    test("POLYGON: typed radius and CELTSCALE / properties for new objects") {
        val e = newEng()
        e.submit("CELTSCALE"); e.submit("0.5")
        e.submit("POL"); e.submit("4"); pick(e, 0.0, 0.0); e.submit("I")
        e.hover(PointD(1.0, 0.0)); e.submit("5")
        val p = e.doc.shapes.filterIsInstance<PolyS>().singleOrNull()
        check("typed radius makes a polygon", p != null && p.pts.all { near(it.dist(PointD(0.0, 0.0)), 5.0, 1e-9) }, e.doc.shapes.toString())
        check("new polygon takes CELTSCALE", p != null && near(p.props.ltscale, 0.5))
    }


    // ================= UNITS =================
    val arch = Units(linear = LinearFormat.ARCHITECTURAL, precision = 4)
    val engU = Units(linear = LinearFormat.ENGINEERING, precision = 4)
    val frac = Units(linear = LinearFormat.FRACTIONAL, precision = 4)

    test("decimal formatting") {
        check("precision", Units(precision = 2).length(3.14159) == "3.14" && Units(precision = 0).length(3.6) == "4" && Units(precision = 8).length(1.0 / 3) == "0.33333333")
        check("trim vs fixed", Units().length(2.5) == "2.5" && Units().lengthFixed(2.5) == "2.5000" && Units().length(3.0) == "3")
        check("negative zero and NaN", Units().length(-0.00001) == "0" && Units().length(Double.NaN) == "?" && Units().length(Double.POSITIVE_INFINITY) == "?")
        check("coord readout caps at 3 places", Units().coord(1.23456) == "1.235" && Units(precision = 1).coord(1.23456) == "1.2")
        check("area is decimal in every format", arch.area(144.5) == "144.5")
        check("out-of-range precision is clamped, not a crash", Units(precision = 99).length(1.0) == "1" && Units(precision = -5).length(1.6) == "2")
    }
    test("fractional / architectural / engineering formatting") {
        check("fractional", frac.length(62.5) == "62 1/2" && frac.length(0.5) == "1/2" && frac.length(3.0) == "3" && frac.length(0.0625) == "1/16" && frac.length(-2.25) == "-2 1/4")
        check("fractional rounds to the precision", frac.length(3.97) == "4" && Units(linear = LinearFormat.FRACTIONAL, precision = 1).length(2.3) == "2 1/2")
        check("architectural", arch.length(62.5) == "5'-2 1/2\"" && arch.length(12.0) == "1'-0\"" && arch.length(0.5) == "1/2\"" && arch.length(6.0) == "6\"" && arch.length(72.5) == "6'-0 1/2\"")
        check("architectural carries 11.99 in to 1 ft", arch.length(11.99) == "1'-0\"")
        check("architectural negative and zero", arch.length(-62.5) == "-5'-2 1/2\"" && arch.length(0.0) == "0\"" && arch.length(-0.0001) == "0\"")
        check("architectural precision 0", Units(linear = LinearFormat.ARCHITECTURAL, precision = 0).length(62.4) == "5'-2\"")
        check("engineering", engU.length(62.5) == "5'-2.5\"" && engU.length(6.25) == "6.25\"" && engU.length(12.0) == "1'-0\"" && Units(linear = LinearFormat.ENGINEERING, precision = 0).length(62.4) == "5'-2\"")
        check("engineering negative", engU.length(-62.5) == "-5'-2.5\"")
    }
    test("angle formatting") {
        check("degrees", Units().angle(53.13456) == "53.13\u00B0" && Units(anglePrecision = 0).angle(53.13456) == "53\u00B0" && Units().angle(90.0) == "90\u00B0")
        val dms = { p: Int -> Units(angle = AngleFormat.DMS, anglePrecision = p) }
        check("dms precision 2", dms(2).angle(53.13) == "53\u00B007'48\"", dms(2).angle(53.13))
        check("dms precision 1 and 0", dms(1).angle(53.13) == "53\u00B008'" && dms(0).angle(53.13) == "53\u00B0")
        check("dms precision 3", dms(3).angle(45.0) == "45\u00B000'00.0\"")
        check("dms carries 29.99999 to 30", dms(2).angle(29.99999) == "30\u00B000'00\"")
        check("dms negative and zero", dms(1).angle(-10.5) == "-10\u00B030'" && dms(2).angle(0.0) == "0\u00B000'00\"")
        val rad = Units(angle = AngleFormat.RADIANS, anglePrecision = 4)
        check("radians", rad.angle(180.0) == "3.1416r" && rad.angle(90.0) == "1.5708r")
    }
    test("length parsing") {
        check("decimal is strict", Units().parseLength("5") == 5.0 && Units().parseLength("nan") == null && Units().parseLength("5'") == null && Units().parseLength("1e999") == null)
        check("plain number is inches", arch.parseLength("62.5") == 62.5)
        check("feet", arch.parseLength("5'") == 60.0)
        check("feet and inches", near(arch.parseLength("5'-2 1/2\"")!!, 62.5) && near(arch.parseLength("5'2.5\"")!!, 62.5) && near(arch.parseLength("5' 3")!!, 63.0))
        check("fractions", near(arch.parseLength("1/2")!!, 0.5) && near(arch.parseLength("3-1/4\"")!!, 3.25) && near(arch.parseLength("3 1/4")!!, 3.25))
        check("signs", near(arch.parseLength("-5'-2\"")!!, -62.0) && near(arch.parseLength("+3")!!, 3.0))
        check("garbage rejected", listOf("", "abc", "'", "\"", "5'x", "1/0", "5''", "--3", "3 1/", "1//2").all { arch.parseLength(it) == null })
        check("same parser for engineering / fractional", engU.parseLength("5'2.5\"") == 62.5 && frac.parseLength("62 1/2") == 62.5)
    }
    test("angle parsing") {
        val u = Units()
        check("plain, decimal, radians suffix", u.parseAngle("45") == 45.0 && u.parseAngle("45.5") == 45.5 && near(u.parseAngle("0.7853981633974483r")!!, 45.0, 1e-9))
        check("dms forms", u.parseAngle("45d") == 45.0 && u.parseAngle("45d30'") == 45.5 && near(u.parseAngle("45d30'15\"")!!, 45.50416666, 1e-6) && u.parseAngle("-12d") == -12.0 && u.parseAngle("12\u00B030'") == 12.5)
        check("garbage rejected", listOf("", "abc", "d", "45dd", "nan", "Infinity", "1e999").all { u.parseAngle(it) == null })
        check("radians format reads plain numbers as radians", near(Units(angle = AngleFormat.RADIANS).parseAngle("3.14159265358979")!!, 180.0, 1e-9))
        check("explicit suffix wins over the format", Units(angle = AngleFormat.RADIANS).parseAngle("90d") == 90.0)
    }
    test("what is displayed can be typed back (round trips)") {
        for (v in listOf(0.0, 0.0625, 1.5, 11.9375, 12.0, 12.0625, 100.125, 1234.5625, -62.5, -0.5))
            check("architectural $v", near(arch.parseLength(arch.length(v))!!, v, 1e-9), arch.length(v))
        for (v in listOf(0.0, 0.5, 62.5, 100.25, -62.5)) {
            check("engineering $v", near(engU.parseLength(engU.length(v))!!, v, 1e-9), engU.length(v))
            check("fractional $v", near(frac.parseLength(frac.length(v))!!, v, 1e-9), frac.length(v))
        }
        val dms = Units(angle = AngleFormat.DMS, anglePrecision = 2)
        for (a in listOf(0.0, 10.0, 53.13, 179.999, -45.5, 359.0)) check("dms $a", near(dms.parseAngle(dms.angle(a))!!, a, 1.0 / 3600), dms.angle(a))
    }

    // ---- integration
    test("parsePoint honours the units") {
        val c = PointD(0.0, 0.0)
        val p = parsePoint("5'2\",1'", null, c, false, arch)!!
        check("absolute x,y in feet-inches", nearP(p, PointD(62.0, 12.0)))
        val r = parsePoint("@1'<90", PointD(10.0, 10.0), c, false, arch)!!
        check("relative polar, length + angle", nearP(r, PointD(10.0, 22.0), 1e-9))
        val d = parsePoint("@1'<45d30'", PointD(0.0, 0.0), c, false, arch)!!
        check("dms angle", near(d.len(), 12.0, 1e-9) && near(Math.toDegrees(Math.atan2(d.y, d.x)), 45.5, 1e-9))
        check("decimal behaviour unchanged", nearP(parsePoint("3,4", null, c, false, Units())!!, PointD(3.0, 4.0)) && parsePoint("3'", PointD(0.0, 0.0), PointD(1.0, 0.0), false, Units()) == null)
    }
    test("typed lengths and angles in commands follow the units") {
        val e = newEng(line(0.0, 0.0, 100.0, 0.0))
        e.setUnits(arch)
        check("display follows the document", fmt(12.0) == "1'-0\"" && DisplayUnits.current == arch)
        e.submit("O")
        check("prompt shows the default distance in feet-inches", e.prompt.contains("<10\">"), e.prompt)
        e.submit("1'")
        check("offset distance 1' = 12", near(e.offDist, 12.0))
        e.escape()
        e.submit("C"); pick(e, 200.0, 200.0); e.submit("2 1/3\"")
        val c = e.doc.shapes.filterIsInstance<CircleS>().single()
        check("radius typed as a fraction is stored EXACTLY (not rounded to 1/16)", c.r == 7.0 / 3.0, "${c.r}")
        check("...and shown rounded to the precision", Measure.describe(c).contains("Radius = 2 5/16\""), Measure.describe(c))
        e.sel.add(e.doc.shapes.filterIsInstance<LineS>().single().id)
        e.submit("RO"); pick(e, 0.0, 0.0); e.submit("45d30'")
        val l = e.doc.shapes.filterIsInstance<LineS>().single()
        check("rotated by 45 deg 30 min", near(Math.toDegrees(Math.atan2(l.b.y, l.b.x)), 45.5, 1e-9), "${l.b}")
        e.escape()
        e.filletR = 1.0
        e.submit("F"); e.submit("R"); e.submit("1'")
        check("fillet radius", near(e.filletR, 12.0))
        e.escape()
        e.sel.clear(); e.sel.add(l.id)
        e.submit("AR"); e.submit("R"); e.submit("1"); e.submit("2"); e.submit("1"); e.submit("2'")
        check("array spacing", e.cmd!!.prompt.contains("Preview") && e.cmd!!.ghosts(PointD(0.0, 0.0)).size == 1)
        e.escape()
    }
    test("measure output follows the units") {
        val e = newEng()
        e.setUnits(arch)
        e.submit("DI"); pick(e, 0.0, 0.0); pick(e, 30.0, 40.0)
        check("distance 50 in = 4'-2\"", e.history.last().contains("Distance = 4'-2\""), e.history.last())
        e.setUnits(Units(angle = AngleFormat.DMS, anglePrecision = 2))
        e.submit("DI"); pick(e, 0.0, 0.0); pick(e, 30.0, 40.0)
        check("angle in dms", e.history.last().contains("53\u00B007'48\""), e.history.last())
    }
    test("units are part of the document: undo / redo / reload") {
        val e = newEng(line(0.0, 0.0, 1.0, 1.0))
        e.setUnits(arch)
        check("applied", e.units == arch && DisplayUnits.current == arch)
        e.undo()
        check("undo restores decimal and the display helper", e.units == Units() && fmt(12.0) == "12" && DisplayUnits.current == Units())
        e.redo()
        check("redo", e.units == arch && fmt(12.0) == "1'-0\"")
        e.doc.load(State(emptyList(), listOf(Layer("0")), "0"))
        check("loading another document resets the display units", DisplayUnits.current == Units())
    }

    // ---- UNITS command
    test("UNITS command: full flow, one undo step") {
        val e = newEng(line(0.0, 0.0, 1.0, 1.0))
        e.submit("UN")
        check("starts at length format", e.prompt.contains("Length format"), e.prompt)
        e.submit("A"); check("-> precision", e.prompt.contains("Length precision"), e.prompt)
        e.submit("3"); check("-> angle format", e.prompt.contains("Angle format"), e.prompt)
        e.submit("DMS"); check("-> angle precision", e.prompt.contains("Angle precision"), e.prompt)
        e.submit("1"); check("-> drawing units", e.prompt.contains("Drawing units"), e.prompt)
        check("nothing applied before the last step", e.units == Units())
        e.submit("MM")
        check("applied", e.units == Units(LinearFormat.ARCHITECTURAL, 3, AngleFormat.DMS, 1, 4) && e.cmd == null)
        check("summary shown", e.history.any { it.contains("Example: 12.5") && it.contains("1'-0 1/2\"") }, e.history.takeLast(3).toString())
        e.undo()
        check("one undo step", e.units == Units())
    }
    test("UNITS command: Enter keeps defaults, Done applies early, Esc cancels, bad input rejected") {
        val e = newEng()
        e.submit("UN"); repeat(5) { e.enterKey() }
        check("Enter x5 changes nothing and ends", e.cmd == null && e.units == Units())
        check("no history entry for a no-op", e.doc.undo() == false)
        e.submit("UN"); e.submit("E"); e.submit("Done")
        check("Done after the first answer", e.units.linear == LinearFormat.ENGINEERING && e.units.precision == 4 && e.cmd == null)
        e.submit("UN"); e.submit("X"); e.submit("D")
        check("bad format name rejected, then accepted", e.prompt.contains("Length precision"), e.prompt)
        e.submit("9"); e.submit("2.5"); e.submit("abc")
        check("bad precision rejected", e.prompt.contains("Length precision"), e.prompt)
        e.submit("2"); e.submit("Radians"); e.submit("4"); e.submit("Unitless")
        check("applied", e.units == Units(LinearFormat.DECIMAL, 2, AngleFormat.RADIANS, 4, 0))
        e.submit("UNITS"); e.submit("F"); e.escape()
        check("Esc discards pending choices", e.units == Units(LinearFormat.DECIMAL, 2, AngleFormat.RADIANS, 4, 0))
    }

    // ---- DXF
    test("DXF header round trip keeps units") {
        val un = Units(LinearFormat.ARCHITECTURAL, 3, AngleFormat.DMS, 2, 4)
        val txt = Dxf.write(State(listOf(line(0.0, 0.0, 1.0, 1.0)), listOf(Layer("0")), "0", 1.0, 1.0, un))
        val res = DxfReader.parse(txt)
        check("units restored", res.state.units == un, res.state.units.toString())
        check("nothing reported", res.skipped.isEmpty(), res.skipped.toString())
        val old = DxfReader.parse(Dxf.write(State(listOf(line(0.0, 0.0, 1.0, 1.0)), listOf(Layer("0")), "0")))
        check("default units for plain files", old.state.units == Units())
    }
    test("DXF import reports unsupported unit systems instead of hiding them") {
        val base = Dxf.write(State(listOf(line(0.0, 0.0, 1.0, 1.0)), listOf(Layer("0")), "0"))
        val sci = base.replace(Regex("(\\\$LUNITS\\s+70\\s+)2"), "$11")
        val a = DxfReader.parse(sci)
        check("scientific -> decimal + report", a.state.units.linear == LinearFormat.DECIMAL && a.skipped.keys.any { it.contains("scientific") }, a.skipped.toString())
        val surv = base.replace(Regex("(\\\$AUNITS\\s+70\\s+)0"), "$14")
        val b = DxfReader.parse(surv)
        check("surveyor -> degrees + report", b.state.units.angle == AngleFormat.DEGREES && b.skipped.keys.any { it.contains("surveyor") }, b.skipped.toString())
        val wild = base.replace(Regex("(\\\$LUPREC\\s+70\\s+)4"), "$1\u0039\u0039")
        check("out-of-range precision clamped", DxfReader.parse(wild).state.units.precision == 8)
    }


    // ================= TEXT =================
    fun txt(x: Double, y: Double, s: String, h: Double = 2.5, rot: Double = 0.0, al: Int = 0) = TextS(PointD(x, y), s, h, rot, al, "0")

    test("text metrics and bounding rectangle") {
        val t = txt(10.0, 20.0, "AB")
        val fs = 2.5 / 0.72
        val w = 2 * 0.6 * fs
        check("width = chars x 0.6 em", near(textWidth(t), w))
        val c = textCorners(t)
        check("left aligned box", nearP(c[0], PointD(10.0, 20.0 - 0.2 * fs)) && nearP(c[2], PointD(10.0 + w, 22.5)))
        val cc = textCorners(txt(0.0, 0.0, "AB", al = 1)); val rc = textCorners(txt(0.0, 0.0, "AB", al = 2))
        check("centre and right justification", near(cc[0].x, -w / 2) && near(cc[1].x, w / 2) && near(rc[0].x, -w) && near(rc[1].x, 0.0))
        val two = textCorners(txt(0.0, 0.0, "A\nBBBB"))
        check("2nd line extends downwards; width follows the longest line", near(two[0].y, -(1.2 * fs) - 0.2 * fs) && near(two[1].x - two[0].x, 4 * 0.6 * fs))
        val rot = textCorners(txt(0.0, 0.0, "AB", rot = Math.PI / 2))
        check("rotated box turns with the text", near(rot[1].x, 0.2 * fs, 1e-9) && near(rot[1].y, w, 1e-9) && near(rot[2].x, -2.5, 1e-9))
        check("empty text still has a box", textWidth(txt(0.0, 0.0, "")) > 0)
        check("bbox covers the rotated corners", bboxOf(txt(0.0, 0.0, "AB", rot = Math.PI / 2)).let { near(it.y1, w, 1e-9) && near(it.x0, -2.5, 1e-9) })
    }
    test("text selection: inside = hit, outside = distance, window / crossing") {
        val t = txt(0.0, 0.0, "HELLO WORLD")
        check("inside the box is distance 0", hitDist(t, PointD(3.0, 1.0)) == 0.0)
        check("outside: distance to the box", near(hitDist(t, PointD(-3.0, 1.0)), 3.0))
        val r = txt(0.0, 0.0, "HELLO", rot = Math.PI / 2)
        check("inside a rotated box", hitDist(r, PointD(-1.0, 3.0)) == 0.0 && hitDist(r, PointD(3.0, 1.0)) > 0.5)
        val b = bboxOf(t)
        check("window select needs the whole box", insideBox(t, Box(-1.0, -5.0, 100.0, 10.0)) && !insideBox(t, Box(-1.0, -5.0, 5.0, 10.0)))
        check("crossing select", crossesBox(t, Box(5.0, -5.0, 6.0, 10.0)) && !crossesBox(t, Box(b.x1 + 5, 0.0, b.x1 + 9, 3.0)))
        check("tiny window inside the text still crosses it", crossesBox(t, Box(3.0, 0.5, 3.2, 0.7)))
        check("no curves: text is never a trim boundary or snap target", curvesOf(t).isEmpty())
    }
    test("text transforms: move, rotate, scale, mirror") {
        val t = txt(10.0, 0.0, "Hi", h = 2.0, rot = 0.3).withProps(custom) as TextS
        val m = t.xf(Xform.translate(5.0, 7.0)) as TextS
        check("move keeps rotation/height/props", nearP(m.pos, PointD(15.0, 7.0)) && near(m.rot, 0.3) && near(m.height, 2.0) && m.props == custom && m.id == t.id)
        val r = t.xf(Xform.rotate(PointD(0.0, 0.0), Math.PI / 2)) as TextS
        check("rotate turns the position and the text", nearP(r.pos, PointD(0.0, 10.0), 1e-9) && near(r.rot, 0.3 + Math.PI / 2, 1e-9))
        val sc = t.xf(Xform.scale(PointD(0.0, 0.0), 3.0)) as TextS
        check("scale multiplies position and height", nearP(sc.pos, PointD(30.0, 0.0)) && near(sc.height, 6.0) && near(sc.rot, 0.3, 1e-9))
        val mi = t.xf(Xform.mirror(PointD(0.0, -1.0), PointD(0.0, 1.0))) as TextS
        check("mirror moves the anchor but keeps the text readable (MIRRTEXT 0)", nearP(mi.pos, PointD(-10.0, 0.0), 1e-9) && near(mi.rot, 0.3) && near(mi.height, 2.0))
        check("stretch moves it only if the anchor is inside", (stretchShape(t, Box(5.0, -5.0, 15.0, 5.0), PointD(1.0, 1.0)) as TextS).pos == PointD(11.0, 1.0) && (stretchShape(t, Box(50.0, 50.0, 60.0, 60.0), PointD(1.0, 1.0)) as TextS).pos == t.pos)
        check("offset / break are refused", offsetShape(t, 1.0, PointD(0.0, 5.0)) == null)
    }
    test("text grips: move and rotate") {
        val t = txt(0.0, 0.0, "ABCD", rot = 0.0)
        val g = gripPoints(t)
        check("2 grips: insertion and baseline end", g.size == 2 && nearP(g[0], t.pos) && nearP(g[1], PointD(textWidth(t), 0.0), 1e-9))
        check("grip 0 moves", (applyGrip(t, 0, PointD(5.0, 6.0)) as TextS).pos == PointD(5.0, 6.0))
        val rot = applyGrip(t, 1, PointD(0.0, 10.0)) as TextS
        check("grip 1 rotates about the insertion point", near(rot.rot, Math.PI / 2, 1e-9) && rot.pos == t.pos)
        for (al in 0..2) check("rotate grip is distinct from the move grip (justify $al)", gripPoints(txt(0.0, 0.0, "AB", al = al)).let { it[1].dist(it[0]) >= 5.0 - 1e-9 })
        check("degenerate drag ignored", applyGrip(t, 1, t.pos) == t)
    }
    test("insertion-point snap") {
        val t = txt(10.0, 10.0, "Some text")
        val s = findOsnap(PointD(10.2, 10.1), 1.0, listOf(t), setOf(SnapType.INS), null)
        check("snaps to the insertion point", s != null && s.type == SnapType.INS && nearP(s.p, PointD(10.0, 10.0)))
        check("no end/mid snaps on the text box", findOsnap(PointD(12.0, 12.0), 0.5, listOf(t), setOf(SnapType.END, SnapType.MID, SnapType.INT), null) == null)
    }

    // ---- escape codes
    test("TEXT escape codes") {
        check("%%d %%p %%c", TextCodec.decodeCodes("45%%d  %%p0.1  %%c20") == "45\u00B0  \u00B10.1  \u230020")
        check("underline / overline toggles dropped", TextCodec.decodeCodes("%%uabc%%u") == "abc")
        check("%%nnn char code and %%%", TextCodec.decodeCodes("%%065") == "A" && TextCodec.decodeCodes("50%%%") == "50%")
        check("incomplete code left alone", TextCodec.decodeCodes("100%%") == "100%%" && TextCodec.decodeCodes("a%b") == "a%b")
        check("encode is the inverse for the 3 symbols", TextCodec.encodeCodes("45\u00B0 \u00B10.1 \u230020") == "45%%d %%p0.1 %%c20")
    }
    test("MTEXT codes") {
        check("paragraphs", TextCodec.decodeMText("Line1\\PLine2") == "Line1\nLine2")
        check("font / height / colour groups removed", TextCodec.decodeMText("{\\fArial|b0;Bold} \\H2.5x;Big \\C1;red") == "Bold Big red")
        check("stacked fractions", TextCodec.decodeMText("\\S1/2;") == "1/2" && TextCodec.decodeMText("\\S1#2;") == "1/2")
        check("escapes", TextCodec.decodeMText("a\\\\b \\{x\\}") == "a\\b {x}")
        check("underline markers, nbsp, unicode", TextCodec.decodeMText("\\LUnder\\l\\~x\\U+00B0") == "Under x\u00B0")
        check("plain text and %% codes", TextCodec.decodeMText("T = 20%%d") == "T = 20\u00B0")
        val lines = listOf("a {b} \\c", "45\u00B0 \u00B1 \u2300", "")
        check("encode -> decode round trip", TextCodec.decodeMText(TextCodec.encodeMText(lines)) == lines.joinToString("\n"), TextCodec.encodeMText(lines))
    }
    test("MTEXT / TEXT placement from DXF") {
        val h = 2.5; val step = textStep(h)
        val tl = TextCodec.fromMText(PointD(0.0, 0.0), "A", h, 0.0, 1, "0", Props.DEFAULT)
        check("top-left: first baseline one cap-height below the insertion", nearP(tl.pos, PointD(0.0, -h)) && tl.align == 0)
        val mc = TextCodec.fromMText(PointD(0.0, 0.0), "A", h, 0.0, 5, "0", Props.DEFAULT)
        check("middle-centre", nearP(mc.pos, PointD(0.0, -h / 2)) && mc.align == 1)
        val br = TextCodec.fromMText(PointD(0.0, 0.0), "A", h, 0.0, 9, "0", Props.DEFAULT)
        check("bottom-right: last baseline at the insertion", nearP(br.pos, PointD(0.0, 0.0)) && br.align == 2)
        val bl3 = TextCodec.fromMText(PointD(0.0, 0.0), "a\\Pb\\Pc", h, 0.0, 7, "0", Props.DEFAULT)
        check("3 lines bottom-left", nearP(bl3.pos, PointD(0.0, 2 * step)) && textLines(bl3).size == 3)
        val rotd = TextCodec.fromMText(PointD(0.0, 0.0), "A", h, Math.PI / 2, 1, "0", Props.DEFAULT)
        check("rotated 90 deg", nearP(rotd.pos, PointD(h, 0.0), 1e-9))
        val (t0, ap0) = TextCodec.fromText(PointD(3.0, 4.0), null, "x%%d", h, 0.0, 0, 0, "0", Props.DEFAULT)
        check("plain TEXT", nearP(t0.pos, PointD(3.0, 4.0)) && t0.text == "x\u00B0" && !ap0)
        val (t1, _) = TextCodec.fromText(PointD(0.0, 0.0), PointD(9.0, 9.0), "x", h, 0.0, 1, 0, "0", Props.DEFAULT)
        check("centre justification anchors at the alignment point", nearP(t1.pos, PointD(9.0, 9.0)) && t1.align == 1)
        val (t2, _) = TextCodec.fromText(PointD(0.0, 0.0), PointD(9.0, 9.0), "x", h, 0.0, 0, 3, "0", Props.DEFAULT)
        check("top vertical justification", nearP(t2.pos, PointD(9.0, 9.0 - h)))
        val (_, ap3) = TextCodec.fromText(PointD(0.0, 0.0), PointD(9.0, 9.0), "x", h, 0.0, 3, 0, "0", Props.DEFAULT)
        check("aligned/fit is flagged as approximated", ap3)
    }

    // ---- DXF round trip
    test("DXF TEXT / MTEXT round trip") {
        val a = TextS(PointD(1.0, 2.0), "Plain 45\u00B0", 3.0, 0.0, 0, "Walls", props = custom)
        val b = TextS(PointD(10.0, -4.0), "Centred \u00B1 \u2300", 5.0, Math.toRadians(30.0), 1, "0")
        val c = TextS(PointD(-3.0, 7.0), "first {x}\nsecond \\ line\nthird", 2.0, Math.toRadians(90.0), 2, "0")
        val st = State(listOf(a, b, c), listOf(Layer("0"), Layer("Walls")), "0")
        val txtDxf = Dxf.write(st)
        check("single-line is written as TEXT, multi-line as MTEXT", txtDxf.contains("TEXT") && txtDxf.contains("MTEXT") && txtDxf.contains("%%d") && !txtDxf.contains("\u00B0"))
        val res = DxfReader.parse(txtDxf)
        check("nothing reported", res.skipped.isEmpty(), res.skipped.toString())
        val out = res.state.shapes.filterIsInstance<TextS>()
        check("3 texts", out.size == 3, out.toString())
        fun same(x: TextS, y: TextS) = nearP(x.pos, y.pos, 1e-6) && x.text == y.text && near(x.height, y.height) && near(norm2pi(x.rot), norm2pi(y.rot), 1e-6) && x.align == y.align && x.layer == y.layer && x.props == y.props
        check("single-line left", same(a, out.first { it.text.startsWith("Plain") }), out.toString())
        check("single-line centred + rotated", same(b, out.first { it.text.startsWith("Centred") }))
        check("multi-line right-justified + rotated", same(c, out.first { it.text.startsWith("first") }))
    }
    test("DXF import: dimensions keep their own text, unsupported text features are reported") {
        val dim = DimS(PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(0.0, 5.0), DimKind.ALIGNED, null, "0")
        val res = DxfReader.parse(Dxf.write(State(listOf(dim, txt(0.0, 20.0, "note")), listOf(Layer("0")), "0")))
        check("1 dimension + 1 real text (the dimension's text is not duplicated)", res.state.shapes.count { it is DimS } == 1 && res.state.shapes.count { it is TextS } == 1, res.state.shapes.toString())
        val base = Dxf.write(State(listOf(txt(0.0, 0.0, "abc")), listOf(Layer("0")), "0"))
        val wf = DxfReader.parse(base.replace("\n1\nabc\n", "\n1\nabc\n41\n0.8\n"))
        check("width factor reported", wf.skipped.keys.any { it.contains("width factor") } && wf.state.shapes.any { it is TextS }, wf.skipped.toString())
        val fit = DxfReader.parse(base.replace("\n1\nabc\n", "\n1\nabc\n72\n5\n11\n4.0\n21\n4.0\n"))
        check("fit justification reported", fit.skipped.keys.any { it.contains("aligned/fit") }, fit.skipped.toString())
        val mt = "0\nSECTION\n2\nENTITIES\n0\nMTEXT\n8\n0\n10\n0.0\n20\n0.0\n40\n2.5\n41\n5.0\n71\n1\n1\nthis line is far longer than the reference width\n0\nENDSEC\n0\nEOF\n"
        val w = DxfReader.parse(mt)
        check("mtext imported, wrapping reported", w.state.shapes.single() is TextS && w.skipped.keys.any { it.contains("word wrap") }, w.skipped.toString())
        val chunk = "0\nSECTION\n2\nENTITIES\n0\nMTEXT\n8\n0\n10\n0.0\n20\n0.0\n40\n2.5\n71\n1\n3\nfirst part, \n1\nsecond part\n0\nENDSEC\n0\nEOF\n"
        check("continuation chunks (code 3) are joined", (DxfReader.parse(chunk).state.shapes.single() as TextS).text == "first part, second part")
        val bad = "0\nSECTION\n2\nENTITIES\n0\nTEXT\n8\n0\n10\n0.0\n20\n0.0\n1\nno height\n0\nENDSEC\n0\nEOF\n"
        val b = DxfReader.parse(bad)
        check("TEXT without a height is reported, not dropped silently", b.state.shapes.isEmpty() && b.skipped.keys.any { it.contains("without") }, b.skipped.toString())
    }

    test("DXF reader keeps spaces inside text and reports files with nothing importable") {
        val sp = "0\nSECTION\n2\nENTITIES\n0\nTEXT\n8\n0\n10\n0.0\n20\n0.0\n40\n2.5\n1\n  two  spaces \n0\nENDSEC\n0\nEOF\n"
        check("leading and trailing spaces are kept", (DxfReader.parse(sp).state.shapes.single() as TextS).text == "  two  spaces ")
        val only = "0\nSECTION\n2\nENTITIES\n0\nHATCH\n8\n0\n0\nENDSEC\n0\nEOF\n"
        val r = DxfReader.parse(only)
        check("only unsupported entities: empty drawing + report, not an error", r.state.shapes.isEmpty() && r.skipped.keys.any { it.contains("HATCH") }, r.skipped.toString())
        check("a truly empty ENTITIES section is still an error", runCatching { DxfReader.parse("0\nSECTION\n2\nENTITIES\n0\nENDSEC\n0\nEOF\n") }.isFailure)
    }

    // ---- commands
    test("TEXT command: full flow, remembered height, one undo step") {
        val e = newEng()
        e.submit("DT"); pick(e, 5.0, 5.0)
        check("asks for the height", e.prompt.contains("height"), e.prompt)
        e.submit("3"); check("then the rotation", e.prompt.contains("rotation"), e.prompt)
        e.submit("30"); check("then the text", e.prompt.contains("Enter text"), e.prompt)
        e.submit("Hello 12,5 L")
        val t = e.doc.shapes.single() as TextS
        check("created", t.text == "Hello 12,5 L" && nearP(t.pos, PointD(5.0, 5.0)) && near(t.height, 3.0) && near(Math.toDegrees(t.rot), 30.0, 1e-9) && t.align == 0 && t.layer == "0")
        check("typed text is never read as a command or coordinate; command ended", e.cmd == null)
        check("height remembered", near(e.textHeight, 3.0))
        e.undo()
        check("one undo step", e.doc.shapes.isEmpty())
    }
    test("TEXT command: defaults with Enter, height / rotation by tapping") {
        val e = newEng()
        e.textHeight = 4.0
        e.submit("DT"); pick(e, 0.0, 0.0); e.enterKey(); e.enterKey(); e.submit("a")
        val a = e.doc.shapes.single() as TextS
        check("Enter keeps the remembered height and rotation 0", near(a.height, 4.0) && a.rot == 0.0)
        e.submit("DT"); pick(e, 0.0, 20.0); pick(e, 0.0, 26.0); pick(e, 0.0, 30.0); e.submit("b")
        val b = e.doc.shapes.filterIsInstance<TextS>().first { it.text == "b" }
        check("tapped height = distance, tapped rotation = direction", near(b.height, 6.0) && near(Math.toDegrees(b.rot), 90.0, 1e-9), "${b.height} ${Math.toDegrees(b.rot)}")
    }
    test("TEXT command: validation, preview, cancellation, justification") {
        val e = newEng()
        e.submit("DT"); pick(e, 0.0, 0.0)
        check("ghost follows the cursor while choosing the height", e.cmd!!.ghosts(PointD(0.0, 3.0)).size == 1 && (e.cmd!!.ghosts(PointD(0.0, 3.0))[0] as TextS).height == 3.0)
        e.submit("0"); e.submit("-2")
        check("non-positive height rejected", e.prompt.contains("height"), e.prompt)
        e.escape()
        check("Esc adds nothing and no history", e.doc.shapes.isEmpty() && e.cmd == null && !e.doc.undo())
        e.submit("DT"); e.submit("J"); e.submit("middle?"); 
        check("bad justification rejected", e.prompt.contains("Justification"), e.prompt)
        e.submit("C")
        check("back to the start point", e.prompt.contains("start point"), e.prompt)
        pick(e, 0.0, 0.0); e.enterKey(); e.enterKey(); e.submit("mid")
        check("centre justification used and remembered", (e.doc.shapes.single() as TextS).align == 1 && e.textAlign == 1)
        e.submit("DT"); pick(e, 0.0, 9.0); e.enterKey(); e.enterKey(); e.enterKey()
        check("empty Enter at the text prompt cancels", e.doc.shapes.size == 1 && e.cmd == null)
    }
    test("TEXT height typed in the drawing's units") {
        val e = newEng()
        e.setUnits(Units(LinearFormat.ARCHITECTURAL, 4))
        e.submit("DT"); pick(e, 0.0, 0.0); e.submit("1/4\""); e.submit("45d"); e.submit("x")
        val t = e.doc.shapes.single() as TextS
        check("1/4 inch height, 45 degrees", near(t.height, 0.25) && near(Math.toDegrees(t.rot), 45.0, 1e-9))
    }
    test("MTEXT command: several lines, empty Enter finishes") {
        val e = newEng()
        e.submit("T"); pick(e, 0.0, 0.0); e.submit("2"); e.submit("0")
        check("multi-line prompt", e.prompt.contains("one line per Enter"), e.prompt)
        e.submit("line one"); e.submit("line two")
        check("not created until finished", e.doc.shapes.isEmpty())
        check("ghost shows the lines so far", (e.cmd!!.ghosts(PointD(0.0, 0.0)).single() as TextS).text == "line one\nline two")
        e.enterKey()
        val t = e.doc.shapes.single() as TextS
        check("one object with 2 lines", t.text == "line one\nline two" && e.cmd == null)
        e.undo()
        check("one undo step", e.doc.shapes.isEmpty())
        e.submit("MT"); pick(e, 0.0, 0.0); e.enterKey(); e.enterKey(); e.enterKey()
        check("finishing with no lines cancels", e.doc.shapes.isEmpty() && e.cmd == null)
    }
    test("DDEDIT command") {
        val one = txt(0.0, 0.0, "old text", h = 5.0).withProps(custom) as TextS
        val multi = txt(0.0, 50.0, "a\nb", h = 5.0)
        val e = newEng(one, multi, line(100.0, 100.0, 110.0, 100.0))
        val setup = e.doc.shapes
        e.submit("ED"); pick(e, 105.0, 100.0)
        check("a line is refused, still waiting", e.cmd != null && e.history.last().contains("select a text"), e.history.last())
        pick(e, 500.0, 500.0)
        check("empty space is refused too", e.cmd != null)
        pick(e, 3.0, 1.0)
        check("prompt shows the current text", e.prompt.contains("old text"), e.prompt)
        e.submit("new text")
        val t = e.doc.shapes.filterIsInstance<TextS>().first { it.id == one.id }
        check("replaced in place: id, position, height, props kept", t.text == "new text" && t.pos == one.pos && t.height == 5.0 && t.props == custom && e.cmd == null)
        e.undo()
        check("undo restores the old text", e.doc.shapes == setup)
        e.submit("ED"); pick(e, 3.0, 49.0); e.submit("x"); e.submit("y"); e.submit("z"); e.enterKey()
        check("multi-line text is edited line by line", e.doc.shapes.filterIsInstance<TextS>().first { it.id == multi.id }.text == "x\ny\nz")
        e.submit("ED"); pick(e, 3.0, 1.0); e.escape()
        check("Esc leaves the text alone", e.doc.shapes.filterIsInstance<TextS>().first { it.id == one.id }.text == "old text")
    }
    test("text works with the generic editing commands") {
        val src = txt(0.0, 0.0, "tag", h = 2.0).withProps(custom) as TextS
        val e = newEng(src)
        e.sel.add(src.id)
        e.submit("M"); pick(e, 0.0, 0.0); pick(e, 10.0, 5.0)
        check("MOVE", (e.doc.shapes.single() as TextS).pos == PointD(10.0, 5.0))
        e.sel.clear(); e.sel.add(src.id)
        e.submit("CO"); pick(e, 0.0, 0.0); pick(e, 0.0, 20.0); e.escape()
        check("COPY keeps text, height and properties; new id", e.doc.shapes.size == 2 && e.doc.shapes.all { it is TextS && it.props == custom && it.height == 2.0 } && e.doc.shapes.map { it.id }.toSet().size == 2)
        e.sel.clear(); e.sel.add(src.id)
        e.submit("SC"); pick(e, 10.0, 5.0); e.submit("2")
        check("SCALE doubles the height", near((e.doc.shapes.first { it.id == src.id } as TextS).height, 4.0))
        e.sel.clear(); e.sel.addAll(e.doc.shapes.map { it.id })
        e.submit("AR"); e.submit("R"); e.submit("1"); e.submit("2"); e.submit("1"); e.submit("10"); e.enterKey()
        check("ARRAY copies texts", e.doc.shapes.count { it is TextS } == 4)
    }
    test("commands that cannot work on text refuse cleanly") {
        val t = txt(0.0, 0.0, "tag", h = 5.0)
        val e = newEng(t)
        val setup = e.doc.shapes
        e.filletR = 1.0
        e.submit("F"); pick(e, 3.0, 1.0)
        check("FILLET refuses text", e.doc.shapes == setup && e.history.last().contains("text"), e.history.last()); e.escape()
        e.submit("CHA"); pick(e, 3.0, 1.0)
        check("CHAMFER refuses text", e.doc.shapes == setup && e.history.last().contains("text"), e.history.last()); e.escape()
        e.offDist = 2.0
        e.submit("O"); e.enterKey(); pick(e, 3.0, 1.0)
        check("OFFSET refuses text", e.doc.shapes == setup); e.escape()
        e.submit("TR"); pick(e, 3.0, 1.0)
        check("TRIM refuses text", e.doc.shapes == setup); e.escape()
        e.submit("AA"); e.submit("O"); pick(e, 3.0, 1.0)
        check("AREA object mode refuses text", e.history.last().contains("closed polyline"), e.history.last()); e.escape()
        check("measure: no length, no area", Measure.length(t) == null && Measure.area(t) == null)
        check("nothing was added to the history", e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("LIST describes text") {
        val e = newEng(txt(1.0, 2.0, "Line A\nLine B", h = 2.5, rot = Math.PI / 2, al = 1).withProps(custom) as TextS)
        e.sel.addAll(e.doc.shapes.map { it.id }); e.submit("LI")
        val r = e.lastReport
        check("report", r.startsWith("MTEXT") && r.contains("Insertion point: X=1, Y=2") && r.contains("Height = 2.5") && r.contains("Rotation = 90") && r.contains("Justify = Center") && r.contains("\"Line B\"") && r.contains("Color 3"), r)
    }


    // ================= ARC construction =================
    fun sweepDeg(a: ArcS) = Math.toDegrees(sweepOf(a.a0, a.a1))
    fun ends(a: ArcS) = listOf(ArcBuild.startPoint(a), ArcBuild.endPoint(a))
    fun hasEnds(a: ArcS, p: PointD, q: PointD, tol: Double = 1e-7) =
        (nearP(ends(a)[0], p, tol) && nearP(ends(a)[1], q, tol)) || (nearP(ends(a)[0], q, tol) && nearP(ends(a)[1], p, tol))
    val O = PointD(0.0, 0.0)

    test("arc: three points") {
        val a = ArcBuild.threePoint(PointD(0.0, 0.0), PointD(5.0, 5.0), PointD(10.0, 0.0), "0").arc!!
        check("circle through the points", nearP(a.c, PointD(5.0, 0.0)) && near(a.r, 5.0) && hasEnds(a, PointD(0.0, 0.0), PointD(10.0, 0.0)))
        check("passes through the middle point (upper half)", near(sweepDeg(a), 180.0) && ends(a).none { it.y > 1e-9 } && near(a.a0, 0.0, 1e-9))
        check("collinear refused", ArcBuild.threePoint(PointD(0.0, 0.0), PointD(1.0, 1.0), PointD(2.0, 2.0), "0").error != null)
        check("NaN refused", ArcBuild.threePoint(PointD(0.0, 0.0), PointD(Double.NaN, 1.0), PointD(2.0, 0.0), "0").error != null)
    }
    test("arc: start, center, end") {
        val a = ArcBuild.startCenterEnd(PointD(5.0, 0.0), O, PointD(0.0, 7.0), "0").arc!!
        check("counter-clockwise 0..90, radius from the start point", near(a.r, 5.0) && near(Math.toDegrees(a.a0), 0.0) && near(sweepDeg(a), 90.0))
        check("the end point only gives the direction", nearP(ArcBuild.endPoint(a), PointD(0.0, 5.0), 1e-9))
        check("far side is a 270 degree arc", near(sweepDeg(ArcBuild.startCenterEnd(PointD(5.0, 0.0), O, PointD(0.0, -7.0), "0").arc!!), 270.0))
        check("end on the start ray", ArcBuild.startCenterEnd(PointD(5.0, 0.0), O, PointD(9.0, 0.0), "0").error != null)
        check("end at the center", ArcBuild.startCenterEnd(PointD(5.0, 0.0), O, O, "0").error != null)
        check("start at the center", ArcBuild.startCenterEnd(O, O, PointD(1.0, 0.0), "0").error != null)
        check("NaN", ArcBuild.startCenterEnd(PointD(5.0, 0.0), O, PointD(Double.NaN, 0.0), "0").error != null)
    }
    test("arc: start, center, angle") {
        val s = PointD(5.0, 0.0)
        val ccw = ArcBuild.startCenterAngle(s, O, 90.0, "0").arc!!
        check("+90 counter-clockwise from the start", nearP(ArcBuild.startPoint(ccw), s, 1e-9) && nearP(ArcBuild.endPoint(ccw), PointD(0.0, 5.0), 1e-9))
        val cw = ArcBuild.startCenterAngle(s, O, -90.0, "0").arc!!
        check("-90 clockwise from the start (stored as the CCW arc that ends at the start)", hasEnds(cw, s, PointD(0.0, -5.0), 1e-9) && near(sweepDeg(cw), 90.0) && nearP(ArcBuild.endPoint(cw), s, 1e-9))
        check("359.9 allowed; 0, 360, 720 and NaN refused", ArcBuild.startCenterAngle(s, O, 359.9, "0").arc != null &&
            listOf(0.0, 360.0, -360.0, 720.0, Double.NaN).all { ArcBuild.startCenterAngle(s, O, it, "0").error != null })
    }
    test("arc: start, center, chord length") {
        val s = PointD(5.0, 0.0); val l = 5 * Math.sqrt(2.0)
        check("minor arc for a positive chord", near(sweepDeg(ArcBuild.startCenterLength(s, O, l, "0").arc!!), 90.0))
        check("major arc for a negative chord", near(sweepDeg(ArcBuild.startCenterLength(s, O, -l, "0").arc!!), 270.0))
        check("chord = diameter is a semicircle", near(sweepDeg(ArcBuild.startCenterLength(s, O, 10.0, "0").arc!!), 180.0))
        check("longer than the diameter / zero refused", ArcBuild.startCenterLength(s, O, 10.1, "0").error!!.contains("diameter") && ArcBuild.startCenterLength(s, O, 0.0, "0").error != null)
        check("chord length agrees with the stored arc", ArcBuild.startCenterLength(s, O, 3.0, "0").arc!!.let { near(ArcBuild.startPoint(it).dist(ArcBuild.endPoint(it)), 3.0, 1e-9) })
    }
    test("arc: start, end, angle") {
        val s = PointD(0.0, 0.0); val e = PointD(10.0, 0.0)
        val a90 = ArcBuild.startEndAngle(s, e, 90.0, "0").arc!!
        check("+90: centre above the chord, arc below it", nearP(a90.c, PointD(5.0, 5.0), 1e-9) && near(a90.r, 5 * Math.sqrt(2.0)) && near(sweepDeg(a90), 90.0) && nearP(ArcBuild.startPoint(a90), s, 1e-9) && nearP(ArcBuild.endPoint(a90), e, 1e-9))
        val m90 = ArcBuild.startEndAngle(s, e, -90.0, "0").arc!!
        check("-90: clockwise, centre below, arc above", nearP(m90.c, PointD(5.0, -5.0), 1e-9) && hasEnds(m90, s, e) && ends(m90).none { it.y < -1e-9 })
        check("180 is a semicircle", ArcBuild.startEndAngle(s, e, 180.0, "0").arc!!.let { nearP(it.c, PointD(5.0, 0.0), 1e-9) && near(it.r, 5.0) })
        val a270 = ArcBuild.startEndAngle(s, e, 270.0, "0").arc!!
        check("270: major arc, centre on the other side", near(sweepDeg(a270), 270.0) && nearP(a270.c, PointD(5.0, -5.0), 1e-9) && hasEnds(a270, s, e))
        check("0 / 360 / coincident points / NaN refused", listOf(0.0, 360.0, Double.NaN).all { ArcBuild.startEndAngle(s, e, it, "0").error != null } && ArcBuild.startEndAngle(s, s, 90.0, "0").error != null)
    }
    test("arc: start, end, radius") {
        val s = PointD(0.0, 0.0); val e = PointD(10.0, 0.0); val r90 = 5 * Math.sqrt(2.0)
        val minor = ArcBuild.startEndRadius(s, e, r90, "0").arc!!
        check("positive radius = minor arc", nearP(minor.c, PointD(5.0, 5.0), 1e-9) && near(sweepDeg(minor), 90.0))
        val major = ArcBuild.startEndRadius(s, e, -r90, "0").arc!!
        check("negative radius = major arc", nearP(major.c, PointD(5.0, -5.0), 1e-9) && near(sweepDeg(major), 270.0) && hasEnds(major, s, e))
        check("radius = half the chord is a semicircle (both signs)", ArcBuild.startEndRadius(s, e, 5.0, "0").arc!!.let { nearP(it.c, PointD(5.0, 0.0), 1e-9) } && ArcBuild.startEndRadius(s, e, -5.0, "0").arc != null)
        check("radius too small says how big it must be", ArcBuild.startEndRadius(s, e, 4.9, "0").error!!.contains("5"))
        check("zero / NaN / coincident refused", ArcBuild.startEndRadius(s, e, 0.0, "0").error != null && ArcBuild.startEndRadius(s, e, Double.NaN, "0").error != null && ArcBuild.startEndRadius(s, s, 5.0, "0").error != null)
    }
    test("arc: start, end, direction") {
        val s = PointD(0.0, 0.0); val e = PointD(10.0, 0.0)
        val up = ArcBuild.startEndDirection(s, e, 90.0, "0").arc!!
        check("tangent upward at the start -> clockwise semicircle over the top", nearP(up.c, PointD(5.0, 0.0), 1e-9) && near(up.r, 5.0) && hasEnds(up, s, e) && near(sweepDeg(up), 180.0))
        val dn = ArcBuild.startEndDirection(s, e, -90.0, "0").arc!!
        check("tangent downward -> counter-clockwise semicircle below", nearP(dn.c, PointD(5.0, 0.0), 1e-9) && hasEnds(dn, s, e))
        val sh = ArcBuild.startEndDirection(s, e, 45.0, "0").arc!!
        check("45 degrees: centre on the perpendicular to the direction", near((sh.c - s).dot(PointD(Math.cos(Math.PI / 4), Math.sin(Math.PI / 4))), 0.0, 1e-9) && near(sh.c.dist(s), sh.c.dist(e), 1e-9))
        check("direction along the chord is a straight line", ArcBuild.startEndDirection(s, e, 0.0, "0").error != null && ArcBuild.startEndDirection(s, e, 180.0, "0").error != null)
        check("coincident / NaN refused", ArcBuild.startEndDirection(s, s, 45.0, "0").error != null && ArcBuild.startEndDirection(s, e, Double.NaN, "0").error != null)
    }
    test("arc: methods agree with each other (random inputs)") {
        val rnd = java.util.Random(42)
        repeat(300) {
            val c = PointD(rnd.nextDouble() * 100 - 50, rnd.nextDouble() * 100 - 50)
            val r = 1 + rnd.nextDouble() * 50
            val a0 = rnd.nextDouble() * 360
            val th = 5 + rnd.nextDouble() * 350                       // 5..355 deg
            val s = pointOnCircle(c, r, Math.toRadians(a0))
            val base = ArcBuild.startCenterAngle(s, c, th, "0").arc!!
            val e = ArcBuild.endPoint(base)
            // start-end-angle must rebuild the same circle
            val sea = ArcBuild.startEndAngle(s, e, th, "0").arc!!
            check("SEA = SCA (centre, radius, sweep)", nearP(sea.c, c, 1e-6) && near(sea.r, r, 1e-6) && near(sweepDeg(sea), th, 1e-6), "th=$th")
            // start-end-radius with the sign picked by the included angle
            val ser = ArcBuild.startEndRadius(s, e, if (th < 180) r else -r, "0").arc!!
            check("SER = SCA", nearP(ser.c, c, 1e-6) && near(sweepDeg(ser), th, 1e-6), "th=$th")
            // start-center-length with the chord of that arc
            val chord = s.dist(e)
            val scl = ArcBuild.startCenterLength(s, c, if (th < 180) chord else -chord, "0").arc!!
            check("SCL = SCA", near(sweepDeg(scl), th, 1e-6) && nearP(ArcBuild.endPoint(scl), e, 1e-6), "th=$th")
            // start-center-end with the end point
            val sce = ArcBuild.startCenterEnd(s, c, e, "0").arc!!
            check("SCE = SCA", near(sweepDeg(sce), th, 1e-6))
            // direction: the tangent of the CCW arc at its start is the left perpendicular of the radius
            val dir = Math.toDegrees(angleAt(c, s)) + 90.0
            val sed = ArcBuild.startEndDirection(s, e, dir, "0").arc!!
            check("SED = SCA", nearP(sed.c, c, 1e-6) && near(sweepDeg(sed), th, 1e-6), "th=$th")
        }
    }
    test("arc: clockwise arcs are stored counter-clockwise and still start / end where asked") {
        val rnd = java.util.Random(7)
        repeat(100) {
            val s = PointD(rnd.nextDouble() * 40 - 20, rnd.nextDouble() * 40 - 20)
            val e = PointD(s.x + 5 + rnd.nextDouble() * 20, s.y + rnd.nextDouble() * 20 - 10)
            val th = 10 + rnd.nextDouble() * 330
            val cw = ArcBuild.startEndAngle(s, e, -th, "0").arc!!
            check("CW arc ends on s and e", hasEnds(cw, s, e, 1e-6) && near(sweepDeg(cw), th, 1e-6))
            check("CW arc leaves s clockwise: its stored END is s", nearP(ArcBuild.endPoint(cw), s, 1e-6))
        }
    }

    // ---- ARC command
    fun arcOf(e: Engine) = e.doc.shapes.filterIsInstance<ArcS>().single()
    test("ARC command: three points (unchanged behaviour), one undo step") {
        val e = newEng()
        e.submit("A"); pick(e, 0.0, 0.0); pick(e, 5.0, 5.0)
        check("preview of the arc while aiming at the end point", e.cmd!!.ghosts(PointD(10.0, 0.0)).single() is ArcS)
        pick(e, 10.0, 0.0)
        val a = arcOf(e)
        check("arc through the three points", nearP(a.c, PointD(5.0, 0.0)) && near(a.r, 5.0) && e.cmd == null)
        e.undo(); check("undo", e.doc.shapes.isEmpty())
        e.submit("A"); pick(e, 0.0, 0.0); pick(e, 1.0, 1.0); pick(e, 2.0, 2.0)
        check("collinear: message, nothing created, still waiting", e.doc.shapes.isEmpty() && e.cmd != null && e.history.last().contains("collinear"), e.history.last())
        pick(e, 10.0, 0.0)
        check("then a valid end point works", e.doc.shapes.size == 1)
    }
    test("ARC command: start, center, end / angle / length") {
        val e = newEng()
        e.submit("A"); pick(e, 5.0, 0.0); e.submit("C"); pick(e, 0.0, 0.0)
        check("asks for the end point with options", e.prompt.contains("end point") && e.prompt.contains("Angle"), e.prompt)
        check("preview", e.cmd!!.ghosts(PointD(0.0, 7.0)).single() is ArcS)
        pick(e, 9.0, 0.0)
        check("end on the start ray is refused and the command keeps waiting", e.doc.shapes.isEmpty() && e.cmd != null && e.history.last().contains("no length"), e.history.last())
        pick(e, 0.0, 7.0)
        check("SCE 0..90", near(sweepDeg(arcOf(e)), 90.0) && e.cmd == null)
        e.undo()
        e.submit("A"); pick(e, 5.0, 0.0); e.submit("C"); pick(e, 0.0, 0.0); e.submit("A")
        check("angle prompt", e.prompt.contains("included angle"), e.prompt)
        e.submit("0"); e.submit("400"); e.submit("abc")
        check("invalid angles rejected, still asking", e.doc.shapes.isEmpty() && e.prompt.contains("included angle") && e.cmd != null, e.prompt)
        e.submit("-90d")
        check("clockwise 90 typed with a d suffix", near(sweepDeg(arcOf(e)), 90.0) && nearP(ArcBuild.endPoint(arcOf(e)), PointD(5.0, 0.0), 1e-9))
        e.undo()
        e.submit("A"); pick(e, 5.0, 0.0); e.submit("CENTER"); pick(e, 0.0, 0.0); e.submit("L"); e.submit("11"); e.submit("5")
        check("chord longer than the diameter rejected, then 5 accepted", e.doc.shapes.size == 1 && near(ArcBuild.startPoint(arcOf(e)).dist(ArcBuild.endPoint(arcOf(e))), 5.0, 1e-9))
    }
    test("ARC command: start, end, angle / direction / radius / center") {
        val e = newEng()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 10.0, 0.0)
        check("prompt offers Angle / Direction / Radius", e.prompt.contains("Angle/Direction/Radius"), e.prompt)
        e.submit("A"); e.submit("90")
        check("SEA", nearP(arcOf(e).c, PointD(5.0, 5.0), 1e-9)); e.undo()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("End"); pick(e, 10.0, 0.0); e.submit("R"); e.submit("4"); e.submit("-5")
        check("radius too small rejected; negative radius = major arc", near(sweepDeg(arcOf(e)), 180.0) && nearP(arcOf(e).c, PointD(5.0, 0.0), 1e-9)); e.undo()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 10.0, 0.0); e.submit("D")
        check("direction prompt", e.prompt.contains("tangent direction"), e.prompt)
        check("preview while choosing the direction", e.cmd!!.ghosts(PointD(0.0, 5.0)).single() is ArcS)
        pick(e, 0.0, 5.0)
        check("tapping a point sets the direction (up -> semicircle over the top)", nearP(arcOf(e).c, PointD(5.0, 0.0), 1e-9) && e.cmd == null); e.undo()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 10.0, 0.0); e.submit("D"); e.submit("-90")
        check("typed direction", nearP(arcOf(e).c, PointD(5.0, 0.0), 1e-9)); e.undo()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 10.0, 0.0); e.submit("D"); e.submit("0")
        check("direction along the chord refused, still asking", e.doc.shapes.isEmpty() && e.prompt.contains("tangent"), e.prompt); e.escape()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 10.0, 0.0)
        check("preview while choosing the centre", e.cmd!!.ghosts(PointD(5.0, 5.0)).single() is ArcS)
        pick(e, 5.0, 5.0)
        check("start-end-centre: radius from start-centre, end gives the direction", arcOf(e).let { nearP(it.c, PointD(5.0, 5.0)) && near(it.r, 5 * Math.sqrt(2.0)) && near(sweepDeg(it), 90.0) && nearP(ArcBuild.startPoint(it), PointD(0.0, 0.0), 1e-9) })
    }
    test("ARC command: centre first") {
        val e = newEng()
        e.submit("A"); e.submit("C")
        check("centre prompt", e.prompt.contains("center point"), e.prompt)
        pick(e, 0.0, 0.0)
        check("then start", e.prompt.contains("start point"), e.prompt)
        pick(e, 5.0, 0.0); pick(e, 0.0, 9.0)
        check("CSE", near(arcOf(e).r, 5.0) && near(sweepDeg(arcOf(e)), 90.0) && e.cmd == null); e.undo()
        e.submit("A"); e.submit("C"); pick(e, 0.0, 0.0); pick(e, 5.0, 0.0); e.submit("A"); e.submit("45")
        check("CSA", near(sweepDeg(arcOf(e)), 45.0)); e.undo()
        e.submit("A"); e.submit("C"); pick(e, 0.0, 0.0); pick(e, 5.0, 0.0); e.submit("L"); e.submit("-5")
        check("CSL negative chord = major arc (360 - 60)", near(sweepDeg(arcOf(e)), 300.0))
    }
    test("ARC command: cancellation, bad option text, units") {
        val e = newEng()
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("C"); pick(e, 5.0, 0.0)
        e.escape()
        check("Esc mid-way adds nothing and no history", e.doc.shapes.isEmpty() && e.cmd == null && !e.doc.undo())
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("X")
        check("unknown option leaves the stage alone", e.prompt.contains("second point"), e.prompt)
        e.escape()
        e.setUnits(Units(LinearFormat.ARCHITECTURAL, 4))
        e.submit("A"); pick(e, 0.0, 0.0); e.submit("E"); pick(e, 24.0, 0.0); e.submit("R"); e.submit("-2'")
        check("radius typed in feet (2' = 24, negative = major arc)", arcOf(e).let { near(it.r, 24.0) && near(sweepDeg(it), 360.0 - 2 * Math.toDegrees(Math.asin(0.5))) })
    }


    // ================= DIMENSIONS =================
    fun dm(kind: DimKind, a: PointD, b: PointD, loc: PointD, p3: PointD? = null, ov: String? = null) = DimS(a, b, loc, kind, null, "0", p3 = p3, textOverride = ov)
    val C0 = PointD(0.0, 0.0)
    val stDef = DimStyle()

    test("linear dimension layout is unchanged by the refactor") {
        val l = dimLayout(dm(DimKind.ALIGNED, PointD(0.0, 0.0), PointD(10.0, 0.0), PointD(5.0, 3.0)), stDef)
        check("2 extension lines + dimension line", l.segs.size == 3 && nearP(l.segs[2].a, PointD(0.0, 3.0)) && nearP(l.segs[2].b, PointD(10.0, 3.0)))
        check("extension line starts at the gap and overshoots", nearP(l.segs[0].a, PointD(0.0, 0.625)) && nearP(l.segs[0].b, PointD(0.0, 4.25)))
        check("arrows point along the line", l.arrows.size == 2 && nearP(l.arrows[0].tip, PointD(0.0, 3.0)) && nearP(l.arrows[0].dir, PointD(1.0, 0.0)) && nearP(l.arrows[1].dir, PointD(-1.0, 0.0)))
        check("text above the line", nearP(l.textPos, PointD(5.0, 3.0 + 2.5 * 0.85)) && l.text == "10" && near(l.value, 10.0) && !l.isAngle && l.arc == null)
        val v = dimLayout(dm(DimKind.VERTICAL, PointD(0.0, 0.0), PointD(4.0, 8.0), PointD(12.0, 3.0)), stDef)
        check("vertical dimension measures dy", near(v.value, 8.0) && v.text == "8")
    }
    test("radius dimension layout") {
        val out = dimLayout(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0)), stDef)
        check("outside: leader from the circle to the text location", out.segs.size == 1 && nearP(out.segs[0].a, PointD(5.0, 0.0)) && nearP(out.segs[0].b, PointD(10.0, 3.0)))
        check("arrow on the circle pointing along the leader", out.arrows.size == 1 && nearP(out.arrows[0].tip, PointD(5.0, 0.0)) && nearP(out.arrows[0].dir, PointD(5.0, 3.0) * (1 / Math.hypot(5.0, 3.0)), 1e-9))
        check("text R5, horizontal, to the right of the leader end", out.text == "R5" && near(out.value, 5.0) && out.textAng == 0.0 && out.textPos.x > 10.0 && near(out.textPos.y, 3.0))
        val left = dimLayout(dm(DimKind.RADIUS, C0, PointD(-5.0, 0.0), PointD(-10.0, 3.0)), stDef)
        check("leader pointing left puts the text on the left", left.textPos.x < -10.0)
        val inn = dimLayout(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(2.0, 1.0)), stDef)
        check("inside: line along the radius, arrow at the circle pointing inward", nearP(inn.segs.single().a, C0) && nearP(inn.segs.single().b, PointD(5.0, 0.0)) && nearP(inn.arrows.single().tip, PointD(5.0, 0.0)) && nearP(inn.arrows.single().dir, PointD(-1.0, 0.0)))
        check("inside: text above the radius line", nearP(inn.textPos, PointD(2.5, 2.125)) && inn.textAng == 0.0)
        val diag = dimLayout(dm(DimKind.RADIUS, C0, PointD(3.0, 4.0), PointD(1.0, 1.0)), stDef)
        check("inside, slanted radius: text follows the line and stays readable", near(diag.textAng, Math.atan2(4.0, 3.0)) && diag.textAng.let { it > -Math.PI / 2 && it <= Math.PI / 2 })
        check("the point on the circle is snapped to the circle", nearP(dimLayout(dm(DimKind.RADIUS, C0, PointD(10.0, 0.0), PointD(30.0, 0.0)), stDef).segs[0].a, PointD(10.0, 0.0)))
    }
    test("diameter dimension layout") {
        val inn = dimLayout(dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(1.0, 1.0)), stDef)
        check("inside: one line across the circle with arrows at both ends", nearP(inn.segs.single().a, PointD(-5.0, 0.0)) && nearP(inn.segs.single().b, PointD(5.0, 0.0)) && inn.arrows.size == 2 &&
            inn.arrows.all { it.dir.x * it.tip.x < 0 })
        check("diameter text with the diameter symbol and 2r", inn.text == "\u00D810" && near(inn.value, 10.0))
        val outL = dimLayout(dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(-12.0, 2.0)), stDef)
        check("outside: the leader attaches to the nearer end", nearP(outL.segs.single().a, PointD(-5.0, 0.0)) && nearP(outL.segs.single().b, PointD(-12.0, 2.0)))
        val outR = dimLayout(dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(12.0, 2.0)), stDef)
        check("outside right", nearP(outR.segs.single().a, PointD(5.0, 0.0)))
    }
    test("dimension text overrides") {
        check("<> inserts the measurement", dimLayout(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0), ov = "<> typ."), stDef).text == "R5 typ.")
        check("text without <> replaces everything", dimLayout(dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(1.0, 1.0), ov = "THRU"), stDef).text == "THRU")
        check("several <>", applyOverride("<> / <>", "5") == "5 / 5" && applyOverride(null, "5") == "5")
        check("override on a linear dimension", dimLayout(dm(DimKind.ALIGNED, C0, PointD(10.0, 0.0), PointD(5.0, 3.0), ov = "<>\u00B10.1"), stDef).text == "10\u00B10.1")
    }
    test("angular dimension layout") {
        val ang = dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0), p3 = PointD(0.0, 10.0))
        val l = dimLayout(ang, stDef)
        val R = Math.hypot(5.0, 5.0)
        check("arc between the rays that contains the location", l.arc != null && nearP(l.arc!!.c, C0) && near(l.arc!!.r, R) && near(Math.toDegrees(l.arc!!.a0), 0.0, 1e-9) && near(Math.toDegrees(l.arc!!.a1), 90.0, 1e-9))
        check("value 90 degrees, shown with the angle format", near(l.value, 90.0) && l.isAngle && l.text == "90\u00B0")
        check("arrows at the arc ends point into the arc", nearP(l.arrows[0].tip, PointD(R, 0.0), 1e-9) && nearP(l.arrows[0].dir, PointD(0.0, 1.0), 1e-9) && nearP(l.arrows[1].tip, PointD(0.0, R), 1e-9) && nearP(l.arrows[1].dir, PointD(1.0, 0.0), 1e-9))
        check("rays longer than the arc need no extension lines", l.segs.isEmpty())
        val far = dimLayout(dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(15.0, 15.0), p3 = PointD(0.0, 10.0)), stDef)
        check("a farther arc location adds extension lines", far.segs.size == 2 && nearP(far.segs[0].a, PointD(10.0 + 0.0, 0.0).let { PointD(it.x + 0.625, 0.0) }, 1e-9))
        check("text outside the arc on the bisector, rotated tangentially", near(Math.atan2(l.textPos.y, l.textPos.x), Math.PI / 4, 1e-9) && near(l.textAng, -Math.PI / 4, 1e-9) && l.textPos.len() > R)
        val reflex = dimLayout(dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(-5.0, -5.0), p3 = PointD(0.0, 10.0)), stDef)
        check("location on the other side gives the reflex angle", near(reflex.value, 270.0) && reflex.text == "270\u00B0")
        val wrap = dimLayout(dm(DimKind.ANGULAR, C0, PointD(Math.cos(Math.toRadians(350.0)) * 10, Math.sin(Math.toRadians(350.0)) * 10), PointD(8.0, 0.1), p3 = PointD(Math.cos(Math.toRadians(10.0)) * 10, Math.sin(Math.toRadians(10.0)) * 10)), stDef)
        check("angle across 0 degrees: 20 degrees", near(wrap.value, 20.0, 1e-6), "${wrap.value}")
        val wrapR = dimLayout(dm(DimKind.ANGULAR, C0, PointD(Math.cos(Math.toRadians(350.0)) * 10, Math.sin(Math.toRadians(350.0)) * 10), PointD(-8.0, 0.1), p3 = PointD(Math.cos(Math.toRadians(10.0)) * 10, Math.sin(Math.toRadians(10.0)) * 10)), stDef)
        check("...and its reflex 340", near(wrapR.value, 340.0, 1e-6))
        val same = dimLayout(dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0), p3 = PointD(20.0, 0.0)), stDef)
        check("coinciding rays: no arc, no crash", same.arc == null && same.segs.isEmpty() && same.arrows.isEmpty() && near(same.value, 0.0))
        check("missing second point: no crash", dimLayout(dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0)), stDef).arc == null)
        check("vertex on a point: no crash", dimLayout(dm(DimKind.ANGULAR, C0, C0, PointD(5.0, 5.0), p3 = PointD(0.0, 10.0)), stDef).arc == null)
    }
    test("dimension style scales every size") {
        val st2 = DimStyle(textHeight = 3.0, arrowSize = 4.0, extGap = 1.0, extOver = 2.0, scale = 2.0)
        check("derived sizes", near(st2.text, 6.0) && near(st2.arrow, 8.0) && near(st2.gap, 2.0) && near(st2.over, 4.0))
        val l = dimLayout(dm(DimKind.ALIGNED, C0, PointD(10.0, 0.0), PointD(5.0, 3.0)), st2)
        check("extension lines and text offset follow the style", nearP(l.segs[0].a, PointD(0.0, 2.0)) && nearP(l.segs[0].b, PointD(0.0, 7.0)) && near(l.textPos.y, 3.0 + 6.0 * 0.85))
        val tall = dimLayout(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0), ov = "ABCDEF"), st2)
        check("outside text is pushed clear of the leader by its size", tall.textPos.x > 10.0 + 6 * 0.3 * 6.0)
    }
    test("dimension style is part of the document") {
        val e = newEng(dm(DimKind.ALIGNED, C0, PointD(10.0, 0.0), PointD(5.0, 3.0)))
        val big = DimStyle(textHeight = 5.0, scale = 2.0)
        e.setDimStyle(big)
        check("applied and used by the shared helpers", e.dimStyle == big && DisplayDimStyle.current == big && near(dimLayout(e.doc.shapes[0] as DimS).textPos.y, 3.0 + 10.0 * 0.85))
        e.undo()
        check("undo restores the style and the display", e.dimStyle == DimStyle() && DisplayDimStyle.current == DimStyle())
        e.redo(); e.doc.load(State(emptyList(), listOf(Layer("0")), "0"))
        check("loading another document resets it", DisplayDimStyle.current == DimStyle())
    }
    test("selection, bounding box and grips of the new dimensions") {
        val ang = dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(15.0, 15.0), p3 = PointD(0.0, 10.0))
        val R = Math.hypot(15.0, 15.0)
        check("tap on the dimension arc selects", hitDist(ang, PointD(R * Math.cos(0.5), R * Math.sin(0.5))) < 0.05)
        check("tap near the text selects", hitDist(ang, dimTextCenter(ang)) < 1e-9)
        check("tap far away does not", hitDist(ang, PointD(100.0, 100.0)) > 50)
        check("bounding box includes the arc", bboxOf(ang).let { it.x1 >= R - 1e-6 && it.y1 >= R - 1e-6 })
        check("5 grips for an angular dimension (vertex, 2 points, arc location, text) + second point", gripPoints(ang).size == 5 && nearP(gripPoints(ang)[4], PointD(0.0, 10.0)))
        check("a linear / radial dimension keeps its 4 grips", gripPoints(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(8.0, 2.0))).size == 4)
        val g4 = applyGrip(ang, 4, PointD(-10.0, 0.0)) as DimS
        check("moving the 5th grip changes the second ray and the measured angle", g4.p3 == PointD(-10.0, 0.0) && near(dimLayout(g4).value.let { if (it > 180) 360 - it else it }, 180.0, 90.0))
        check("grip 3 moves the text", (applyGrip(ang, 3, PointD(7.0, 7.0)) as DimS).textPos == PointD(7.0, 7.0))
    }
    test("transforming dimensions keeps their kind and measurement logic") {
        val rad = dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0), ov = "<> typ").withProps(custom) as DimS
        val r = rad.xf(Xform.rotate(PointD(0.0, 0.0), Math.PI / 2)) as DimS
        check("rotate: still a radius dimension, points follow, override and props kept", r.kind == DimKind.RADIUS && nearP(r.b, PointD(0.0, 5.0), 1e-9) && r.textOverride == "<> typ" && r.props == custom && near(dimLayout(r).value, 5.0))
        val sc = rad.xf(Xform.scale(C0, 2.0)) as DimS
        check("scale 2: radius 10", near(dimLayout(sc).value, 10.0) && dimLayout(sc).text == "R10 typ")
        val ang = dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0), p3 = PointD(0.0, 10.0))
        val mi = ang.xf(Xform.mirror(PointD(0.0, -1.0), PointD(0.0, 1.0))) as DimS
        check("mirror keeps the measured angle", mi.p3 == PointD(0.0, 10.0).let { PointD(it.x * -1 + 0.0, it.y) } && near(dimLayout(mi).value, 90.0))
        val rt = ang.xf(Xform.rotate(PointD(3.0, 3.0), 1.0)) as DimS
        check("rotate keeps the measured angle and moves the third point", near(dimLayout(rt).value, 90.0, 1e-9) && rt.p3 != ang.p3)
        val st = stretchShape(ang, Box(-1.0, 8.0, 12.0, 12.0), PointD(0.0, 5.0)) as DimS
        check("stretch moves the points inside the window, incl. the third", st.p3 == PointD(0.0, 15.0) && st.b == PointD(10.0, 0.0))
    }
    test("LIST describes the new dimensions") {
        val e = newEng(dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0), ov = "<> typ"), dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0), p3 = PointD(0.0, 10.0)), dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(1.0, 1.0)))
        e.sel.addAll(e.doc.shapes.map { it.id }); e.submit("LI")
        val r = e.lastReport
        check("radius", r.contains("DIMENSION (radius)") && r.contains("Center: X=0, Y=0") && r.contains("Measurement = R5") && r.contains("Text override = \"<> typ\"  (shows \"R5 typ\")"), r)
        check("angular", r.contains("DIMENSION (angular)") && r.contains("Vertex") && r.contains("Second point: X=0, Y=10") && r.contains("Measurement = 90\u00B0"), r)
        check("diameter", r.contains("DIMENSION (diameter)") && r.contains("Measurement = \u00D810"), r)
    }
    test("dimensions follow the drawing units") {
        val e = newEng()
        e.setUnits(Units(LinearFormat.ARCHITECTURAL, 4, AngleFormat.DMS, 1))
        check("radius in feet-inches", dimLayout(dm(DimKind.RADIUS, C0, PointD(18.0, 0.0), PointD(30.0, 0.0))).text == "R1'-6\"")
        check("angle in degrees-minutes", dimLayout(dm(DimKind.ANGULAR, C0, PointD(10.0, 0.0), PointD(5.0, 5.0), p3 = PointD(0.0, 10.0))).text == "90\u00B000'")
    }

    // ---- DXF
    test("DXF round trip of radius / diameter / angular dimensions") {
        val rad = DimS(C0, PointD(5.0, 0.0), PointD(10.0, 3.0), DimKind.RADIUS, null, "Walls", props = custom, textOverride = "R=<> | 100%\nTYP")
        val dia = DimS(PointD(20.0, 0.0), PointD(25.0, 0.0), PointD(21.0, 1.0), DimKind.DIAMETER, PointD(22.0, 2.0), "0")
        val ang = DimS(PointD(40.0, 0.0), PointD(50.0, 0.0), PointD(45.0, 5.0), DimKind.ANGULAR, null, "0", p3 = PointD(40.0, 10.0))
        val lin = DimS(PointD(0.0, 20.0), PointD(10.0, 20.0), PointD(5.0, 23.0), DimKind.ALIGNED, null, "0", textOverride = "<> max")
        val st = State(listOf(rad, dia, ang, lin), listOf(Layer("0"), Layer("Walls")), "0")
        val txtDxf = Dxf.write(st)
        check("an ARC entity is written for the angular arc", txtDxf.contains("\nARC\n"))
        val res = DxfReader.parse(txtDxf)
        check("nothing reported", res.skipped.isEmpty(), res.skipped.toString())
        check("exactly 4 dimensions and no stray geometry from their drawing", res.state.shapes.size == 4 && res.state.shapes.all { it is DimS }, res.state.shapes.map { it::class.simpleName }.toString())
        val out = res.state.shapes.filterIsInstance<DimS>()
        fun find(k: DimKind) = out.first { it.kind == k }
        val r = find(DimKind.RADIUS)
        check("radius: points, layer, props, override with | % and newline", r.a == rad.a && r.b == rad.b && r.loc == rad.loc && r.layer == "Walls" && r.props == custom && r.textOverride == "R=<> | 100%\nTYP", r.toString())
        check("diameter keeps a custom text position", find(DimKind.DIAMETER).textPos == PointD(22.0, 2.0))
        val a = find(DimKind.ANGULAR)
        check("angular keeps its third point", a.p3 == PointD(40.0, 10.0) && a.a == ang.a && a.b == ang.b && near(dimLayout(a).value, 90.0))
        check("linear override", find(DimKind.ALIGNED).textOverride == "<> max")
        check("an unchanged dimension has no override", out.none { it.kind == DimKind.DIAMETER && it.textOverride != null })
    }
    test("DXF dimension text, header style and the Oslash symbol") {
        val st = State(listOf(dm(DimKind.DIAMETER, C0, PointD(5.0, 0.0), PointD(1.0, 1.0))), listOf(Layer("0")), "0", 1.0, 1.0, Units(), DimStyle(3.0, 4.0, 0.5, 1.5, 2.0))
        val t = Dxf.write(st)
        check("the diameter symbol is written as %%c", t.contains("%%c10") && !t.contains("\u00D8"))
        check("dimension variables in the header", t.contains("\$DIMTXT") && t.contains("\$DIMSCALE"))
        check("style round trip", DxfReader.parse(t).state.dimStyle == DimStyle(3.0, 4.0, 0.5, 1.5, 2.0))
        check("plain files read as the default style", DxfReader.parse(Dxf.write(State(listOf(line(0.0, 0.0, 1.0, 1.0)), listOf(Layer("0")), "0"))).state.dimStyle == DimStyle())
        val bad = Dxf.write(st).replace(Regex("(\\\$DIMTXT\\s+40\\s+)3(\\.0)?"), "$1-1")
        check("a negative size in a file is ignored", DxfReader.parse(bad).state.dimStyle.textHeight == 2.5)
    }
    test("DXF dimension records: legacy format and corrupted records") {
        val legacy = "0\nSECTION\n2\nENTITIES\n999\nMINICAD-DIM|0|0|10|0|5|3|ALIGNED|-|-|1|0\n0\nLINE\n8\n0\n10\n0\n20\n3\n11\n10\n21\n3\n0\nENDSEC\n0\nEOF\n"
        val l = DxfReader.parse(legacy)
        check("the original record format still imports as a dimension (and its line is not duplicated)", l.state.shapes.size == 1 && (l.state.shapes[0] as DimS).kind == DimKind.ALIGNED, l.state.shapes.toString())
        val broken = "0\nSECTION\n2\nENTITIES\n999\nMINICAD-DIM2|x|0|10|0|5|3|RADIUS|-|-|-|-|-|1|0\n0\nLINE\n8\n0\n10\n0\n20\n3\n11\n10\n21\n3\n0\nENDSEC\n0\nEOF\n"
        val b = DxfReader.parse(broken)
        check("a corrupted record is reported and its geometry is kept as plain lines", b.skipped.keys.any { it.contains("malformed dimension") } && b.state.shapes.single() is LineS, b.skipped.toString())
        val kind = "0\nSECTION\n2\nENTITIES\n999\nMINICAD-DIM2|0|0|10|0|5|3|BOGUS|-|-|-|-|-|1|0\n0\nLINE\n8\n0\n10\n0\n20\n3\n11\n10\n21\n3\n0\nENDSEC\n0\nEOF\n"
        check("an unknown dimension kind is handled the same way", DxfReader.parse(kind).skipped.keys.any { it.contains("malformed") })
    }


    /** Zoomed-in engine: snapping and picking tolerances are tiny, so taps only snap to what they are really on. */
    fun zoomEng(vararg shapes: Shape): Engine { val e = newEng(*shapes); e.viewScale = 100.0; return e }
    // ---- dimension commands
    fun onlyDim(e: Engine) = e.doc.shapes.filterIsInstance<DimS>().single()
    test("DIMRADIUS / DIMDIAMETER commands") {
        val e = zoomEng(circ(0.0, 0.0, 5.0), arc(30.0, 0.0, 4.0, 0.0, 90.0), line(100.0, 0.0, 110.0, 0.0))
        val setup = e.doc.shapes
        e.submit("DRA"); pick(e, 105.0, 0.0)
        check("a line is refused and the command keeps waiting", e.doc.shapes == setup && e.cmd != null && e.history.last().contains("arc or a circle"), e.history.last())
        pick(e, 500.0, 500.0)
        check("empty space is refused too", e.cmd != null && e.doc.shapes == setup)
        pick(e, 5.0, 0.0)
        check("preview at the location stage", e.cmd!!.ghosts(PointD(10.0, 3.0)).single() is DimS)
        pick(e, 10.0, 3.0)
        val d = onlyDim(e)
        check("radius dimension on the circle", d.kind == DimKind.RADIUS && d.a == PointD(0.0, 0.0) && nearP(d.b, PointD(5.0, 0.0), 1e-9) && d.loc == PointD(10.0, 3.0) && dimLayout(d).text == "R5" && e.cmd == null)
        e.undo(); check("one undo step", e.doc.shapes == setup)
        e.submit("DRA"); pick(e, 5.0 * Math.cos(Math.PI / 4), 5.0 * Math.sin(Math.PI / 4)); pick(e, 1.0, 1.0)
        check("the dimension point follows the tapped direction (45 degrees), text inside", onlyDim(e).let { nearP(it.b, PointD(5 * Math.cos(Math.PI / 4), 5 * Math.sin(Math.PI / 4)), 1e-9) && dimLayout(it).segs.single().a == PointD(0.0, 0.0) })
        e.undo()
        e.submit("DDI"); pick(e, 5.0, 0.0); pick(e, 8.0, 2.0)
        check("diameter dimension", onlyDim(e).kind == DimKind.DIAMETER && dimLayout(onlyDim(e)).text == "\u00D810")
        e.undo()
        e.submit("DIMRADIUS"); pick(e, 30.0, 4.0); pick(e, 36.0, 6.0)
        check("arcs are dimensioned by their radius", onlyDim(e).a == PointD(30.0, 0.0) && near(dimLayout(onlyDim(e)).value, 4.0))
        e.undo()
        e.submit("DRA"); pick(e, 5.0, 0.0); e.escape()
        check("Esc adds nothing and no history entry", e.doc.shapes == setup && e.cmd == null && e.doc.undo() && e.doc.shapes.isEmpty())
    }
    test("DIMANGULAR: two lines") {
        val l1 = line(0.0, 0.0, 10.0, 0.0); val l2 = line(0.0, 0.0, 0.0, 10.0); val par = line(0.0, 5.0, 10.0, 5.0)
        val e = zoomEng(l1, l2, par)
        val setup = e.doc.shapes
        e.submit("DAN"); pick(e, 7.0, 0.0)
        check("asks for the second line", e.prompt.contains("second line"), e.prompt)
        pick(e, 7.0, 0.0)
        check("the same line twice is refused", e.history.last().contains("different"), e.history.last())
        pick(e, 5.0, 5.0)
        check("parallel lines are refused with an explanation", e.history.last().contains("parallel") && e.doc.shapes == setup && e.prompt.contains("second line"), e.history.last())
        pick(e, 0.0, 7.0)
        check("then the arc location, with a live preview", e.prompt.contains("arc location") && e.cmd!!.ghosts(PointD(5.0, 5.0)).single() is DimS)
        pick(e, 5.0, 5.0)
        val d = onlyDim(e)
        check("vertex at the intersection, rays towards the picked sides, 90 degrees", d.kind == DimKind.ANGULAR && nearP(d.a, PointD(0.0, 0.0), 1e-9) && nearP(d.b, PointD(10.0, 0.0), 1e-9) && nearP(d.p3!!, PointD(0.0, 10.0), 1e-9) && near(dimLayout(d).value, 90.0))
        e.undo(); check("one undo step", e.doc.shapes == setup)
        e.submit("DAN"); pick(e, 7.0, 0.0); pick(e, 0.0, 7.0); pick(e, -5.0, -5.0)
        check("tapping on the outer side gives the reflex angle", near(dimLayout(onlyDim(e)).value, 270.0))
    }
    test("DIMANGULAR: picking the other half of a line changes the ray") {
        val l1 = line(-10.0, 0.0, 10.0, 0.0); val l2 = line(0.0, -10.0, 0.0, 10.0)
        val e = zoomEng(l1, l2)
        e.submit("DAN"); pick(e, -7.0, 0.0); pick(e, 0.0, 7.0); pick(e, -5.0, 5.0)
        val d = onlyDim(e)
        check("left half of line 1 and top half of line 2: the angle between them is 90, rays (-10,0) and (0,10)", nearP(d.b, PointD(-10.0, 0.0), 1e-9) && nearP(d.p3!!, PointD(0.0, 10.0), 1e-9) && near(dimLayout(d).value, 90.0))
    }
    test("DIMANGULAR: arc, circle and vertex modes") {
        val e = zoomEng(arc(0.0, 0.0, 5.0, 0.0, 60.0))
        e.submit("DAN"); pick(e, 5.0 * Math.cos(Math.toRadians(30.0)), 5.0 * Math.sin(Math.toRadians(30.0))); pick(e, 7.0, 4.0)
        check("an arc is dimensioned by its included angle", near(dimLayout(onlyDim(e)).value, 60.0, 1e-6) && onlyDim(e).a == PointD(0.0, 0.0), onlyDim(e).toString())
        e.undo()
        val c = zoomEng(circ(0.0, 0.0, 5.0))
        c.submit("DAN"); pick(c, 5.0, 0.0)
        check("circle: asks for the second endpoint", c.prompt.contains("second angle endpoint"), c.prompt)
        c.submit("x"); pick(c, 0.0, 0.0)
        check("a point on the centre is refused", c.prompt.contains("second angle endpoint") && c.history.last().contains("away from the center"), c.history.last())
        pick(c, 0.0, 9.0); pick(c, 4.0, 4.0)
        check("circle: the second point is projected onto the circle, 90 degrees", onlyDim(c).let { nearP(it.p3!!, PointD(0.0, 5.0), 1e-9) && near(dimLayout(it).value, 90.0) })
        val v = zoomEng()
        v.submit("DAN"); v.submit("V")
        check("vertex mode prompts", v.prompt.contains("vertex"), v.prompt)
        pick(v, 1.0, 1.0); pick(v, 1.0, 1.0)
        check("an endpoint on the vertex is refused", v.prompt.contains("first angle endpoint") && v.history.last().contains("away from the vertex"), v.history.last())
        pick(v, 11.0, 1.0); pick(v, 1.0, 11.0); pick(v, 6.0, 6.0)
        check("3-point angle", onlyDim(v).let { nearP(it.a, PointD(1.0, 1.0)) && near(dimLayout(it).value, 90.0) })
        v.undo()
        v.submit("DAN"); v.submit("V"); pick(v, 0.0, 0.0); pick(v, 10.0, 0.0); pick(v, 20.0, 0.0); pick(v, 5.0, 5.0)
        check("coinciding rays are refused at the end", v.doc.shapes.isEmpty() && v.cmd != null && v.history.last().contains("coincide"), v.history.last())
        v.escape(); check("Esc cancels", v.doc.shapes.isEmpty() && v.cmd == null)
    }
    test("DIMCENTER") {
        val e = zoomEng(circ(10.0, 20.0, 5.0), line(100.0, 0.0, 110.0, 0.0))
        val setup = e.doc.shapes
        e.submit("DCE"); pick(e, 105.0, 0.0)
        check("a line is refused", e.doc.shapes == setup && e.cmd != null)
        pick(e, 15.0, 20.0)
        val marks = e.doc.shapes.filterIsInstance<LineS>().filter { it.a.x < 50 }
        check("two crossing lines centred on the circle, sized by the arrow size", marks.size == 2 && marks.all { nearP((it.a + it.b) * 0.5, PointD(10.0, 20.0), 1e-9) && near(it.a.dist(it.b), 5.0, 1e-9) } && e.cmd == null)
        e.undo(); check("one undo step", e.doc.shapes == setup)
        e.setDimStyle(DimStyle(arrowSize = 2.0, scale = 3.0))
        e.submit("DCE"); pick(e, 15.0, 20.0)
        check("size follows the dimension style", e.doc.shapes.filterIsInstance<LineS>().filter { it.a.x < 50 }.all { near(it.a.dist(it.b), 12.0, 1e-9) })
    }
    test("DIMSTYLE command") {
        val e = zoomEng(dm(DimKind.ALIGNED, C0, PointD(10.0, 0.0), PointD(5.0, 3.0)))
        e.submit("D")
        check("starts at the text height", e.prompt.contains("Text height"), e.prompt)
        e.enterKey(); check("Enter keeps the value", e.prompt.contains("Arrow size") && e.dimStyle == DimStyle())
        e.submit("0"); e.submit("-1"); e.submit("abc")
        check("non-positive and non-numeric values rejected", e.prompt.contains("Arrow size"), e.prompt)
        e.submit("4"); e.submit("-0.1")
        check("a negative gap is rejected", e.prompt.contains("gap"), e.prompt)
        e.submit("0"); e.submit("1.5")
        check("zero is fine for the gap; overshoot accepted", e.prompt.contains("scale"), e.prompt)
        e.submit("0"); check("scale must be positive", e.prompt.contains("scale"), e.prompt)
        e.submit("2")
        check("applied at the end", e.dimStyle == DimStyle(2.5, 4.0, 0.0, 1.5, 2.0) && e.cmd == null, e.dimStyle.toString())
        check("existing dimensions are redrawn with the new sizes", near(dimLayout(e.doc.shapes[0] as DimS).textPos.y, 3.0 + 5.0 * 0.85))
        e.undo(); check("one undo step", e.dimStyle == DimStyle())
        e.submit("DIMSTYLE"); e.submit("6"); e.submit("Done")
        check("Done applies early and keeps the rest", e.dimStyle == DimStyle(textHeight = 6.0))
        e.submit("DST"); e.submit("9"); e.escape()
        check("Esc discards", e.dimStyle == DimStyle(textHeight = 6.0))
        e.setUnits(Units(LinearFormat.ARCHITECTURAL, 4))
        e.submit("D"); e.submit("1/4\"")
        check("sizes are typed in the drawing units", near(DisplayDimStyle.current.textHeight, 6.0) && e.prompt.contains("Arrow size"), e.prompt)
        e.submit("Done")
        check("1/4 inch text", near(e.dimStyle.textHeight, 0.25))
    }
    test("DDEDIT edits dimension text") {
        val rad = dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0))
        val e = zoomEng(rad)
        val setup = e.doc.shapes
        e.submit("ED"); pick(e, 7.5, 1.5)
        check("prompt shows the current text", e.prompt.contains("dimension text") && e.prompt.contains("R5"), e.prompt)
        e.submit("<> TYP")
        check("override stored and shown", (e.doc.shapes[0] as DimS).textOverride == "<> TYP" && dimLayout(e.doc.shapes[0] as DimS).text == "R5 TYP" && e.cmd == null)
        e.undo(); check("undo", e.doc.shapes == setup)
        e.submit("ED"); pick(e, 7.5, 1.5); e.submit("REPLACED")
        e.submit("ED"); pick(e, 7.5, 1.5); e.submit("<>")
        check("typing <> restores the measurement", (e.doc.shapes[0] as DimS).textOverride == null)
        e.submit("ED"); pick(e, 7.5, 1.5); e.submit("X"); e.submit("ED"); pick(e, 7.5, 1.5); e.enterKey()
        check("Enter keeps the text", (e.doc.shapes[0] as DimS).textOverride == "X")
        e.submit("ED"); pick(e, 7.5, 1.5); e.escape()
        check("Esc keeps the text", (e.doc.shapes[0] as DimS).textOverride == "X")
    }
    test("new dimensions work with the generic editing commands") {
        val d = dm(DimKind.RADIUS, C0, PointD(5.0, 0.0), PointD(10.0, 3.0), ov = "<> typ").withProps(custom) as DimS
        val e = zoomEng(d)
        e.sel.add(d.id)
        e.submit("M"); pick(e, 0.0, 0.0); pick(e, 20.0, 5.0)
        val m = onlyDim(e)
        check("MOVE keeps kind, override, props", m.kind == DimKind.RADIUS && m.a == PointD(20.0, 5.0) && m.textOverride == "<> typ" && m.props == custom)
        e.sel.clear(); e.sel.add(d.id)
        e.submit("CO"); pick(e, 20.0, 5.0); pick(e, 20.0, 40.0); e.escape()
        check("COPY gives a second independent dimension", e.doc.shapes.size == 2 && e.doc.shapes.map { it.id }.toSet().size == 2 && e.doc.shapes.all { it is DimS && it.props == custom })
        e.sel.clear(); e.sel.addAll(e.doc.shapes.map { it.id })
        e.submit("E")
        check("ERASE", e.doc.shapes.isEmpty())
    }


    // ================= SELECTION =================
    val lyr = { sh: Shape -> if (sh.layer == "Walls") Layer("Walls", 1, "Hidden", 0.5) else Layer("0") }
    test("object type filter parsing and classification") {
        check("names and shortcuts", TypeFilter.parse("line") == TypeFilter.LINE && TypeFilter.parse("L") == TypeFilter.LINE && TypeFilter.parse("c") == TypeFilter.CIRCLE &&
            TypeFilter.parse("ar") == TypeFilter.ARC && TypeFilter.parse("pl") == TypeFilter.POLYLINE && TypeFilter.parse("Dimension") == TypeFilter.DIMENSION && TypeFilter.parse("t") == TypeFilter.TEXT && TypeFilter.parse("ALL") == TypeFilter.ALL)
        check("unknown / empty", TypeFilter.parse("x") == null && TypeFilter.parse("") == null && TypeFilter.parse("  ") == null)
        check("every shape class has a type", listOf(line(0.0, 0.0, 1.0, 1.0), circ(0.0, 0.0, 1.0), arc(0.0, 0.0, 1.0, 0.0, 90.0), rectP(1.0, 1.0), txt(0.0, 0.0, "a"), dm(DimKind.ALIGNED, C0, PointD(1.0, 0.0), PointD(0.0, 1.0))).map { typeOf(it) } ==
            listOf(TypeFilter.LINE, TypeFilter.CIRCLE, TypeFilter.ARC, TypeFilter.POLYLINE, TypeFilter.TEXT, TypeFilter.DIMENSION))
    }
    test("QSELECT filters use the resolved (BYLAYER) properties") {
        val plain = line(0.0, 0.0, 1.0, 0.0).copy(layer = "Walls")                  // inherits colour 1 + Hidden from the layer
        val over = line(0.0, 0.0, 1.0, 0.0).copy(layer = "Walls").withProps(Props(color = 3, linetype = "Center"))
        check("colour by layer", SelFilter(color = 1).matches(plain, lyr) && !SelFilter(color = 3).matches(plain, lyr))
        check("colour override", SelFilter(color = 3).matches(over, lyr) && !SelFilter(color = 1).matches(over, lyr))
        check("linetype by layer / override (case-insensitive)", SelFilter(linetype = "hidden").matches(plain, lyr) && SelFilter(linetype = "CENTER").matches(over, lyr) && !SelFilter(linetype = "Hidden").matches(over, lyr))
        check("layer filter is case-insensitive", SelFilter(layer = "walls").matches(plain, lyr) && !SelFilter(layer = "0").matches(plain, lyr))
        check("type + layer combine with AND", SelFilter(TypeFilter.LINE, "Walls").matches(plain, lyr) && !SelFilter(TypeFilter.CIRCLE, "Walls").matches(plain, lyr))
        check("empty filter matches everything", SelFilter().isEmpty && SelFilter().matches(over, lyr) && !SelFilter(color = 1).isEmpty)
    }
    test("select-similar modes") {
        val a = line(0.0, 0.0, 1.0, 0.0)
        val sameAll = line(5.0, 0.0, 6.0, 0.0)
        val otherColour = line(0.0, 1.0, 1.0, 1.0).withProps(Props(color = 3))
        val otherLayer = line(0.0, 2.0, 1.0, 2.0).copy(layer = "Walls")
        val otherScale = line(0.0, 3.0, 1.0, 3.0).withProps(Props(ltscale = 2.0))
        val circle = circ(0.0, 0.0, 1.0)
        val m = { sh: Shape, mode: SimilarMode -> isSimilar(a, sh, mode, lyr) }
        check("TYPE: any line", listOf(sameAll, otherColour, otherLayer, otherScale).all { m(it, SimilarMode.TYPE) } && !m(circle, SimilarMode.TYPE))
        check("LAYER: same layer only", m(sameAll, SimilarMode.LAYER) && m(otherColour, SimilarMode.LAYER) && !m(otherLayer, SimilarMode.LAYER))
        check("ALL: colour, layer and scale must match too", m(sameAll, SimilarMode.ALL) && !m(otherColour, SimilarMode.ALL) && !m(otherLayer, SimilarMode.ALL) && !m(otherScale, SimilarMode.ALL))
        check("a colour override equal to the layer colour counts as the same", isSimilar(a, line(0.0, 0.0, 1.0, 0.0).withProps(Props(color = 7)), SimilarMode.ALL, lyr))
        check("a lineweight override differs", !isSimilar(a, line(0.0, 0.0, 1.0, 0.0).withProps(Props(weight = 1.0)), SimilarMode.ALL, lyr))
        check("mode parsing", SimilarMode.parse("t") == SimilarMode.TYPE && SimilarMode.parse("Layer") == SimilarMode.LAYER && SimilarMode.parse("all") == SimilarMode.ALL && SimilarMode.parse("x") == null)
    }
    test("fence geometry") {
        val fence = listOf(PointD(5.0, -5.0), PointD(5.0, 15.0))
        check("crosses a line", crossesPath(line(0.0, 0.0, 10.0, 0.0), fence))
        check("misses a distant line", !crossesPath(line(20.0, 0.0, 30.0, 0.0), fence))
        check("touching an endpoint counts", crossesPath(line(5.0, 3.0, 9.0, 3.0), fence))
        check("parallel and apart", !crossesPath(line(7.0, 0.0, 7.0, 10.0), fence))
        check("circle crossed twice / missed / fence inside the circle does not select it", crossesPath(circ(5.0, 5.0, 3.0), fence) && !crossesPath(circ(50.0, 5.0, 3.0), fence) && !crossesPath(circ(5.0, 5.0, 30.0), listOf(PointD(5.0, 4.0), PointD(5.0, 6.0))))
        val upperHalf = arc(5.0, 0.0, 3.0, 0.0, 180.0)
        check("an arc is only selected where it really is", crossesPath(upperHalf, listOf(PointD(5.0, -5.0), PointD(5.0, 5.0))) && !crossesPath(upperHalf, listOf(PointD(0.0, -2.0), PointD(10.0, -2.0))))
        check("polyline", crossesPath(rectP(10.0, 10.0), fence) && !crossesPath(rectP(2.0, 2.0), fence))
        check("a multi-segment fence", crossesPath(line(20.0, 0.0, 30.0, 0.0), listOf(PointD(0.0, 5.0), PointD(25.0, 5.0), PointD(25.0, -5.0))) && !crossesPath(line(20.0, 0.0, 30.0, 0.0), listOf(PointD(0.0, 5.0), PointD(25.0, 5.0), PointD(40.0, 5.0))))
        val t = txt(0.0, 0.0, "HELLO WORLD", h = 5.0)
        check("text: crossed outline, or a fence endpoint inside the box", crossesPath(t, listOf(PointD(5.0, -10.0), PointD(5.0, 10.0))) && crossesPath(t, listOf(PointD(5.0, 1.0), PointD(500.0, 500.0))) && !crossesPath(t, listOf(PointD(-5.0, 20.0), PointD(500.0, 20.0))))
        check("dimension", crossesPath(dm(DimKind.ALIGNED, C0, PointD(10.0, 0.0), PointD(5.0, 3.0)), listOf(PointD(5.0, 0.0), PointD(5.0, 10.0))))
        check("degenerate fences select nothing", !crossesPath(line(0.0, 0.0, 10.0, 0.0), listOf(PointD(5.0, 5.0))) && !crossesPath(line(0.0, 0.0, 10.0, 0.0), emptyList()) && !crossesPath(line(0.0, 0.0, 10.0, 0.0), listOf(PointD(5.0, 0.0), PointD(5.0, 0.0))))
    }

    // ---- engine: selection options
    fun selScene(): Engine {
        val e = zoomEng(line(0.0, 0.0, 10.0, 0.0), line(0.0, 10.0, 10.0, 10.0), circ(30.0, 0.0, 5.0))
        e.doc.update { it.copy(layers = it.layers + Layer("Walls", 1)) }
        return e
    }
    fun idsOf(e: Engine) = e.doc.shapes.map { it.id }
    test("SELECT: taps, Enter keeps the selection for the next command (pick-first)") {
        val e = selScene(); val (a, b, c) = idsOf(e)
        e.submit("SEL")
        check("starts in selecting mode, even with nothing selected", e.cmd != null && e.prompt.contains("Select objects"), e.prompt)
        pick(e, 5.0, 0.0); pick(e, 5.0, 10.0)
        check("two objects selected, command still open", e.sel.toSet() == setOf(a, b) && e.cmd != null)
        e.enterKey()
        check("Enter ends the command and KEEPS the selection", e.cmd == null && e.sel.toSet() == setOf(a, b))
        e.submit("M"); pick(e, 0.0, 0.0); pick(e, 0.0, 50.0)
        check("MOVE used the pick-first selection", e.doc.shapes.filterIsInstance<LineS>().all { it.a.y >= 50.0 } && e.sel.isEmpty())
        check("the moved set is remembered as the previous selection", e.prevSel == setOf(a, b))
    }
    test("SELECT: Esc discards, empty Enter ends") {
        val e = selScene()
        e.submit("SELECT"); pick(e, 5.0, 0.0); e.escape()
        check("Esc cancels and clears", e.cmd == null && e.sel.isEmpty())
        e.submit("SELECT"); e.enterKey()
        check("Enter with nothing selected just ends", e.cmd == null && e.sel.isEmpty())
    }
    test("Previous, Last and All options") {
        val e = selScene(); val (a, b, c) = idsOf(e)
        e.sel.add(a); e.sel.add(b)
        e.submit("CO"); pick(e, 0.0, 0.0); pick(e, 0.0, 100.0); e.escape()          // a command that used {a,b}
        check("previous set remembered", e.prevSel == setOf(a, b))
        e.submit("E"); e.submit("P")
        check("P selects the previous set", e.sel.toSet() == setOf(a, b) && e.cmd != null, e.history.last())
        e.enterKey()
        check("and the command used it (copies were not part of it)", e.doc.shapes.none { it.id == a || it.id == b } && e.doc.shapes.size == 3)
        e.submit("E"); e.submit("PREVIOUS")
        check("objects that no longer exist are skipped, with a message", e.sel.isEmpty() && e.history.last().contains("No previous"), e.history.last()); e.escape()
        e.submit("SEL"); e.submit("L"); e.enterKey()
        check("Last = the most recently created object", e.sel.toSet() == setOf(e.doc.shapes.last().id))
        e.escape()
        e.submit("SEL"); e.submit("ALL"); e.enterKey()
        check("All", e.sel.size == e.doc.shapes.size)
    }
    test("All / Last / Previous never select hidden or locked objects") {
        val e = selScene()
        val walls = line(0.0, 20.0, 10.0, 20.0).copy(layer = "Walls")
        e.add(listOf(walls))
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "Walls") l.copy(locked = true) else l }) }
        e.submit("SEL"); e.submit("ALL"); e.enterKey()
        check("locked layer excluded from All", walls.id !in e.sel && e.sel.size == 3)
        e.escape()
        e.submit("SEL"); e.submit("L"); e.enterKey()
        check("Last skips the locked object and takes the one before it", e.sel.toSet() == setOf(idsOf(e)[2]), e.sel.toString())
        e.escape()
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "Walls") l.copy(locked = false, on = false) else l }) }
        e.submit("SEL"); e.submit("ALL"); e.enterKey()
        check("hidden layer excluded too", walls.id !in e.sel)
    }
    test("Remove / Add modes") {
        val e = selScene(); val (a, b, c) = idsOf(e)
        e.submit("SEL")
        check("chips offer Remove", e.selectionChips == listOf("All", "Previous", "Last", "Fence", "Remove"))
        e.submit("ALL"); check("all 3", e.sel.size == 3)
        e.submit("R")
        check("Remove mode is announced and the chip flips to Add", e.selRemove && e.selectionChips.last() == "Add" && e.history.last().contains("Remove mode"))
        pick(e, 5.0, 10.0)
        check("tapping removes", e.sel.toSet() == setOf(a, c))
        e.submit("A"); pick(e, 5.0, 10.0)
        check("Add mode again: tapping adds", e.selRemove.not() && e.sel.toSet() == setOf(a, b, c))
        e.submit("Remove"); e.submit("ALL")
        check("All in remove mode removes everything", e.sel.isEmpty())
        e.enterKey()
        check("the mode does not leak into the next command", !e.selRemove)
    }
    test("fence selection") {
        val e = selScene(); val (a, b, c) = idsOf(e)
        e.submit("SEL"); e.submit("F")
        check("fence mode: chips = Done, prompt text", e.fenceActive && e.selectionChips == listOf("Done"))
        pick(e, 5.0, -5.0)
        check("a point is recorded, nothing selected yet", e.fencePts.size == 1 && e.sel.isEmpty())
        pick(e, 5.0, 15.0)
        e.enterKey()
        check("Enter selects what the fence crosses (not the far circle)", e.sel.toSet() == setOf(a, b) && !e.fenceActive && e.fencePts.isEmpty() && e.cmd != null)
        e.submit("F"); pick(e, 20.0, 0.0); pick(e, 40.0, 0.0); e.submit("Done")
        check("the Done chip finishes it; fences add to the selection", e.sel.toSet() == setOf(a, b, c))
        e.submit("R"); e.submit("F"); pick(e, 5.0, -5.0); pick(e, 5.0, 5.0); e.enterKey()
        check("in Remove mode the fence removes", e.sel.toSet() == setOf(b, c))
        e.escape(); e.escape()
    }
    test("fence edge cases") {
        val e = selScene()
        e.submit("SEL"); e.submit("F"); pick(e, 5.0, -5.0); e.enterKey()
        check("one point is not a fence: message, nothing selected, command still open", e.sel.isEmpty() && !e.fenceActive && e.cmd != null && e.history.last().contains("at least 2"), e.history.last())
        e.submit("F"); pick(e, 5.0, -5.0); pick(e, 5.0, 15.0); e.escape()
        check("Esc cancels only the fence, the command stays", !e.fenceActive && e.fencePts.isEmpty() && e.cmd != null && e.sel.isEmpty())
        e.submit("F"); pick(e, 5.0, -5.0); pick(e, 5.0, 15.0)
        e.submit("M")
        check("other words are ignored while fencing", e.fenceActive)
        e.escape(); e.escape()
        check("second Esc leaves the command", e.cmd == null)
        e.submit("E"); e.submit("F"); pick(e, 5.0, -5.0); pick(e, 5.0, 15.0); e.enterKey(); e.enterKey()
        check("fence works inside a normal command (ERASE) and one undo step restores", e.doc.shapes.size == 1 && e.doc.undo() && e.doc.shapes.size == 3)
    }
    test("fence ignores locked layers") {
        val e = selScene()
        val walls = line(0.0, 20.0, 10.0, 20.0).copy(layer = "Walls")
        e.add(listOf(walls))
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "Walls") l.copy(locked = true) else l }) }
        e.submit("SEL"); e.submit("F"); pick(e, 5.0, -5.0); pick(e, 5.0, 25.0); e.enterKey()
        check("the locked line is not selected", walls.id !in e.sel && e.sel.size == 2)
    }
    test("selecting by overlapping taps cycles through the objects") {
        val under = line(0.0, 0.0, 10.0, 0.0); val over = line(0.0, 0.0, 10.0, 0.0); val far = line(0.0, 50.0, 10.0, 50.0)
        val e = zoomEng(under, over, far)
        pick(e, 5.0, 0.0)
        check("first tap: the top-most object, with a hint", e.sel.toSet() == setOf(over.id) && e.history.last().contains("overlapping"), e.history.last())
        pick(e, 5.0, 0.0)
        check("second tap on the same spot: the next object replaces it", e.sel.toSet() == setOf(under.id) && e.history.last().contains("2 of 2"), e.history.last())
        pick(e, 5.0, 0.0)
        check("third tap wraps around", e.sel.toSet() == setOf(over.id))
        pick(e, 5.0, 50.0)
        check("tapping elsewhere starts over (and replaces nothing it did not add)", e.sel.toSet() == setOf(over.id, far.id))
        e.escape()
        check("Esc clears", e.sel.isEmpty())
    }
    test("cycling does not remove objects that were already selected") {
        val under = line(0.0, 0.0, 10.0, 0.0); val over = line(0.0, 0.0, 10.0, 0.0); val other = line(0.0, 50.0, 10.0, 50.0)
        val e = zoomEng(under, over, other)
        e.sel.add(over.id); e.sel.add(other.id)
        pick(e, 5.0, 0.0)                                   // top-most is already selected: untouched
        check("a tap on an already selected object leaves the selection alone", e.sel.toSet() == setOf(over.id, other.id))
        pick(e, 5.0, 0.0)
        check("cycling moves on to the other one without dropping unrelated objects", other.id in e.sel && under.id in e.sel)
    }
    test("a tap on a single object keeps its toggle behaviour in touch mode") {
        val a = line(0.0, 0.0, 10.0, 0.0)
        val e = zoomEng(a)
        e.touchMode = true
        pick(e, 5.0, 0.0); check("selected", a.id in e.sel)
        pick(e, 5.0, 0.0); check("tapped again: deselected (no overlap, so no cycling)", a.id !in e.sel)
    }
    test("cycling in remove mode removes the next overlapping object") {
        val under = line(0.0, 0.0, 10.0, 0.0); val over = line(0.0, 0.0, 10.0, 0.0)
        val e = zoomEng(under, over)
        e.submit("SEL"); e.submit("ALL"); e.submit("R")
        pick(e, 5.0, 0.0)
        check("first tap removes the top-most", e.sel.toSet() == setOf(under.id))
        pick(e, 5.0, 0.0)
        check("second tap removes the next", e.sel.isEmpty())
    }
    test("window and crossing helper") {
        val e = selScene(); val (a, b, c) = idsOf(e)
        check("window: only whole objects", e.shapesInBox(Box(-1.0, -1.0, 11.0, 11.0), false).map { it.id } == listOf(a, b) && e.shapesInBox(Box(-1.0, -1.0, 5.0, 11.0), false).isEmpty())
        check("crossing: anything touched", e.shapesInBox(Box(-1.0, -1.0, 5.0, 11.0), true).map { it.id } == listOf(a, b) && e.shapesInBox(Box(24.0, -1.0, 26.0, 1.0), true).map { it.id } == listOf(c))
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "0") l.copy(locked = true) else l }) }
        check("locked layer objects are never picked", e.shapesInBox(Box(-100.0, -100.0, 100.0, 100.0), true).isEmpty())
    }

    // ---- SELECTSIMILAR / QSELECT commands
    fun simScene(): Engine {
        val e = zoomEng(line(0.0, 0.0, 10.0, 0.0), line(0.0, 5.0, 10.0, 5.0), line(0.0, 10.0, 10.0, 10.0).withProps(Props(color = 3)) as LineS,
            line(0.0, 15.0, 10.0, 15.0).copy(layer = "Walls"), circ(30.0, 0.0, 5.0))
        e.doc.update { it.copy(layers = it.layers + Layer("Walls", 1, "Hidden")) }
        return e
    }
    test("SELECTSIMILAR with a pre-selection: All / Layer / Type") {
        val e = simScene(); val ids = idsOf(e)
        e.sel.add(ids[0])
        e.submit("SSM")
        check("asks which match to use", e.prompt.contains("Match") && e.prompt.contains("All"), e.prompt)
        e.enterKey()
        check("All: same type, layer, colour, linetype, weight", e.sel.toSet() == setOf(ids[0], ids[1]) && e.cmd == null && e.history.last().contains("1 more"), e.history.last())
        e.sel.clear(); e.sel.add(ids[0])
        e.submit("SSM"); e.submit("L"); e.enterKey()
        check("Layer: also the colour-overridden line", e.sel.toSet() == setOf(ids[0], ids[1], ids[2]))
        check("the choice is remembered", e.similarMode == SimilarMode.LAYER)
        e.sel.clear(); e.sel.add(ids[0])
        e.submit("SSM")
        check("next time it starts with the remembered mode", e.prompt.contains("<Layer>"), e.prompt)
        e.submit("type"); e.submit("Apply")
        check("Type: every line, but not the circle", e.sel.toSet() == setOf(ids[0], ids[1], ids[2], ids[3]))
    }
    test("SELECTSIMILAR without a selection, several references, hidden objects") {
        val e = simScene(); val ids = idsOf(e)
        e.submit("SELECTSIMILAR")
        check("asks for an object", e.prompt.contains("Tap an object"), e.prompt)
        pick(e, 500.0, 500.0)
        check("empty space refused", e.cmd != null && e.sel.isEmpty())
        pick(e, 30.0, 5.0)
        check("tapped a circle: now asks for the mode", e.prompt.contains("Match") && ids[4] in e.sel, e.prompt)
        e.enterKey()
        check("only one circle exists", e.sel.toSet() == setOf(ids[4]) && e.history.last().contains("0 more"), e.history.last())
        e.sel.clear(); e.sel.add(ids[0]); e.sel.add(ids[3])
        e.submit("SSM"); e.enterKey()
        check("several references: the union of their matches", e.sel.toSet() == setOf(ids[0], ids[1], ids[3]))
        e.sel.clear(); e.sel.add(ids[0])
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "0") l.copy(on = true) else l }) }
        val hidden = line(0.0, 30.0, 10.0, 30.0).copy(layer = "Walls")
        e.add(listOf(hidden)); e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "Walls") l.copy(locked = true) else l }) }
        e.sel.clear(); e.sel.add(ids[3]); e.submit("SSM"); e.submit("T"); e.enterKey()
        check("locked objects are never added", hidden.id !in e.sel)
    }
    test("SELECTSIMILAR: Esc leaves the selection as it was") {
        val e = simScene(); val ids = idsOf(e)
        e.sel.add(ids[0]); e.submit("SSM"); e.escape()
        check("nothing added, the command ended", e.cmd == null && e.sel.toSet() == setOf(ids[0]))
    }
    test("QSELECT: type, layer, colour, linetype and how to apply") {
        val e = simScene(); val ids = idsOf(e)
        e.submit("QSE")
        check("starts at the object type", e.prompt.contains("Object type") && e.cmd!!.chips.containsAll(listOf("Line", "Circle", "Dimension")), e.prompt)
        e.submit("Line"); e.enterKey(); e.enterKey(); e.enterKey()
        check("reaches the apply step", e.prompt.contains("Apply"), e.prompt)
        e.submit("Replace")
        check("all 4 lines selected, command ended, selection kept", e.sel.toSet() == setOf(ids[0], ids[1], ids[2], ids[3]) && e.cmd == null && e.history.last().contains("4 object(s) matched"), e.history.last())
        e.submit("QSELECT"); e.enterKey(); e.submit("walls"); e.enterKey(); e.enterKey(); e.submit("R")
        check("layer filter, Replace discards the old selection", e.sel.toSet() == setOf(ids[3]))
        e.submit("QSELECT"); e.enterKey(); e.enterKey(); e.submit("3"); e.enterKey(); e.submit("Add")
        check("colour 3 (the override) is added to the current selection", e.sel.toSet() == setOf(ids[3], ids[2]))
        e.submit("QSELECT"); e.enterKey(); e.enterKey(); e.enterKey(); e.submit("hidden"); e.submit("Remove")
        check("linetype Hidden (inherited from the layer): removed from the selection", e.sel.toSet() == setOf(ids[2]))
        e.submit("QSE"); e.enterKey(); e.enterKey(); e.enterKey(); e.enterKey(); e.enterKey()
        check("an empty filter + Enter (= Replace) selects everything", e.sel.size == 5)
    }
    test("QSELECT: invalid input, Any, Esc, and use of the result") {
        val e = simScene(); val ids = idsOf(e)
        e.submit("QSE"); e.submit("sphere")
        check("unknown type rejected, still asking", e.prompt.contains("Object type"), e.prompt)
        e.submit("c"); e.submit("nolayer")
        check("unknown layer rejected", e.prompt.contains("Layer name"), e.prompt)
        e.submit("*"); e.submit("300"); e.submit("2.5"); e.submit("abc")
        check("bad colours rejected", e.prompt.contains("Colour"), e.prompt)
        e.submit("any"); e.submit("bogus")
        check("unknown linetype rejected", e.prompt.contains("Linetype"), e.prompt)
        e.submit("*"); e.submit("maybe")
        check("bad apply word rejected", e.prompt.contains("Apply"), e.prompt)
        e.submit("Replace")
        check("circle selected after 'Any' resets", e.sel.toSet() == setOf(ids[4]))
        e.sel.clear(); e.submit("QSE"); e.submit("Line"); e.escape()
        check("Esc selects nothing", e.cmd == null && e.sel.isEmpty())
        e.submit("QSE"); e.submit("Line"); e.enterKey(); e.enterKey(); e.enterKey(); e.submit("Replace")
        e.submit("E")
        check("the QSELECT result is used by the next command as its selection (4 lines erased, circle stays)", e.doc.shapes.size == 1 && e.doc.shapes[0] is CircleS)
        e.undo(); check("one undo step", e.doc.shapes.size == 5)
    }
    test("QSELECT never selects hidden or locked objects") {
        val e = simScene()
        e.doc.update { it.copy(layers = it.layers.map { l -> if (l.name == "Walls") l.copy(locked = true) else l }) }
        e.submit("QSE"); e.submit("Line"); e.enterKey(); e.enterKey(); e.enterKey(); e.submit("R")
        check("3 of the 4 lines", e.sel.size == 3 && e.doc.shapes.filter { it.layer == "Walls" }.none { it.id in e.sel })
    }


    // ================= ARC SEGMENTS IN POLYLINES =================
    val T22 = Math.tan(Math.PI / 8)            // bulge of a 90 degree arc
    fun apl(pts: List<PointD>, closed: Boolean = false, b: List<Double>? = null) = PolyS(pts, closed, "0", bulges = b)
    fun P(x: Double, y: Double) = PointD(x, y)

    test("bulge conversions") {
        check("1 = semicircle, 0 = straight, sign = direction", near(bulgeToSweep(1.0), Math.PI) && near(bulgeToSweep(0.0), 0.0) && near(bulgeToSweep(-1.0), -Math.PI) && near(sweepToBulge(Math.PI / 2), T22))
        val rnd = java.util.Random(11)
        repeat(100) { val th = (rnd.nextDouble() - 0.5) * 2 * 6.0; check("round trip $th", near(bulgeToSweep(sweepToBulge(th)), th, 1e-9)) }
    }
    test("bulgeArc: geometry of one segment") {
        val a = bulgeArc(P(0.0, 0.0), P(10.0, 0.0), 1.0)!!
        check("bulge +1: semicircle below the chord (counter-clockwise from the start)", nearP(a.c, P(5.0, 0.0), 1e-9) && near(a.r, 5.0) && near(Math.toDegrees(sweepOf(a.a0, a.a1)), 180.0))
        check("its middle", nearP(segmentMid(P(0.0, 0.0), P(10.0, 0.0), 1.0), P(5.0, -5.0), 1e-9) && nearP(segmentMid(P(0.0, 0.0), P(10.0, 0.0), -1.0), P(5.0, 5.0), 1e-9))
        check("sagitta = bulge x chord / 2", nearP(segmentMid(P(0.0, 0.0), P(10.0, 0.0), 0.1), P(5.0, -0.5), 1e-9))
        check("straight, zero-length and non-finite give no arc", bulgeArc(P(0.0, 0.0), P(10.0, 0.0), 0.0) == null && bulgeArc(P(1.0, 1.0), P(1.0, 1.0), 1.0) == null &&
            bulgeArc(P(0.0, 0.0), P(10.0, 0.0), Double.NaN) == null && bulgeArc(P(0.0, 0.0), P(10.0, 0.0), Double.POSITIVE_INFINITY) == null)
        val rnd = java.util.Random(5)
        repeat(100) {
            val p = P(rnd.nextDouble() * 50, rnd.nextDouble() * 50); val q = P(rnd.nextDouble() * 50, rnd.nextDouble() * 50)
            val b = (rnd.nextDouble() - 0.5) * 6
            val arc = bulgeArc(p, q, b)
            check("arc through both end points", arc != null && hasEnds(arc, p, q, 1e-6))
            check("bulgeOfArc recovers the bulge (and its sign flips from the other end)", arc != null && near(bulgeOfArc(arc, p), b, 1e-6) && near(bulgeOfArc(arc, q), -b, 1e-6))
        }
    }
    test("bulgeThrough: bulge of the arc through 3 points") {
        check("bottom semicircle = +1, top = -1", near(bulgeThrough(P(0.0, 0.0), P(5.0, -5.0), P(10.0, 0.0)), 1.0, 1e-9) && near(bulgeThrough(P(0.0, 0.0), P(5.0, 5.0), P(10.0, 0.0)), -1.0, 1e-9))
        check("collinear points", bulgeThrough(P(0.0, 0.0), P(5.0, 0.0), P(10.0, 0.0)) == 0.0)
        check("a quarter circle", near(bulgeThrough(P(5.0, 0.0), P(5.0 * Math.cos(Math.PI / 4), 5.0 * Math.sin(Math.PI / 4)), P(0.0, 5.0)), T22, 1e-9))
    }
    test("normBulges") {
        check("all zero -> null", normBulges(3, false, listOf(0.0, 0.0, 0.0)) == null && normBulges(3, false, null) == null)
        check("size is fixed up, the unused last value of an open polyline is zeroed", normBulges(3, false, listOf(0.5, 0.2, 0.9)) == listOf(0.5, 0.2, 0.0) && normBulges(3, true, listOf(0.5)) == listOf(0.5, 0.0, 0.0))
        check("closed polylines keep the closing bulge", normBulges(3, true, listOf(0.0, 0.0, 0.7)) == listOf(0.0, 0.0, 0.7))
        check("non-finite values become 0", normBulges(2, true, listOf(Double.NaN, 1.0)) == listOf(0.0, 1.0))
    }
    test("polyline length and area with arc segments") {
        val l = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(1.0, 0.0, 0.0))
        check("semicircle + straight", near(polyLength(l), 5 * Math.PI + 10.0, 1e-9))
        check("straight polylines are unchanged", near(polyLength(apl(listOf(P(0.0, 0.0), P(3.0, 4.0)))), 5.0) && near(polyLength(rectP(10.0, 4.0)), 28.0))
        val circle = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(1.0, 1.0))
        check("two semicircles close up to a circle: area 25 pi, length 10 pi", near(polyArea(circle), 25 * Math.PI, 1e-9) && near(polyLength(circle), 10 * Math.PI, 1e-9))
        val sq = listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0), P(0.0, 10.0))
        check("square with an outward semicircular bump on top", near(polyArea(apl(sq, true, listOf(0.0, 0.0, 1.0, 0.0))), 100 + 25 * Math.PI / 2, 1e-9))
        check("...and with an inward dent", near(polyArea(apl(sq, true, listOf(0.0, 0.0, -1.0, 0.0))), 100 - 25 * Math.PI / 2, 1e-9))
        check("same area whichever way the polyline runs", near(polyArea(reversePoly(apl(sq, true, listOf(0.0, 0.0, 1.0, 0.0)))), 100 + 25 * Math.PI / 2, 1e-9))
        check("a clockwise square: a NEGATIVE bulge on the edge going down bulges outward (to the left of the travel direction)", near(polyArea(apl(sq.reversed(), true, listOf(0.0, -1.0, 0.0, 0.0))), 100 + 25 * Math.PI / 2, 1e-9) && near(polyArea(apl(sq.reversed(), true, listOf(0.0, 1.0, 0.0, 0.0))), 100 - 25 * Math.PI / 2, 1e-9))
    }
    test("polyArea: arcs that are NOT semicircles (the sin term matters)") {
        val seg90 = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(T22, 0.0))
        check("one 90 degree segment: r^2/2 (pi/2 - 1) with r = 5 sqrt 2", near(polyArea(seg90), 25 * (Math.PI / 2 - 1), 1e-9), "${polyArea(seg90)}")
        val lens = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(T22, T22))
        check("a lens made of two 90 degree arcs: 25 pi - 50", near(polyArea(lens), 25 * Math.PI - 50, 1e-9))
        val major = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(Math.tan(3 * Math.PI / 8), 0.0))
        check("a 270 degree arc: the circle minus the minor segment", near(polyArea(major), 50 * Math.PI - 25 * (Math.PI / 2 - 1), 1e-9) && near(polyArea(major), 25 * (3 * Math.PI / 2 + 1), 1e-9))
        check("a 30 degree sliver: r^2/2 (theta - sin theta)", apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(Math.tan(Math.PI / 24), 0.0)).let { pl ->
            val th = Math.PI / 6; val r = 10 / (2 * Math.sin(th / 2)); near(polyArea(pl), r * r / 2 * (th - Math.sin(th)), 1e-9) })
        check("negative bulges give the same segment area", near(polyArea(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), true, listOf(-T22, 0.0))), 25 * (Math.PI / 2 - 1), 1e-9))
        check("a unit square with a 90 degree outward arc on one side", near(polyArea(apl(listOf(P(0.0, 0.0), P(1.0, 0.0), P(1.0, 1.0), P(0.0, 1.0)), true, listOf(0.0, 0.0, T22, 0.0))), 1.0 + 0.25 * (Math.PI / 2 - 1), 1e-9))   // chord 1, 90 degrees: r^2 = 1/2, segment = r^2/2 (pi/2 - 1)
    }
    test("reversePoly") {
        val open = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0), P(0.0, 10.0)), false, listOf(1.0, 0.0, -0.5, 0.0))
        val r = reversePoly(open)
        check("vertices reversed, bulges negated and moved to their new start vertex", r.pts == open.pts.reversed() && r.bulges == listOf(0.5, 0.0, -1.0, 0.0), r.bulges.toString())
        check("same outline: same length, same arc middles", near(polyLength(r), polyLength(open), 1e-9) &&
            polyCurves(open).size == polyCurves(r).size)
        check("reversing twice is the identity", reversePoly(r).let { it.pts == open.pts && it.bulges == open.bulges })
        val closed = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), true, listOf(0.0, 0.4, 0.0))
        val rc = reversePoly(closed)
        check("closed: area and length are preserved, double reversal is the identity", near(polyArea(rc), polyArea(closed), 1e-9) && near(polyLength(rc), polyLength(closed), 1e-9) && reversePoly(rc).let { it.pts == closed.pts && it.bulges == closed.bulges })
        check("straight polylines stay without bulges", reversePoly(rectP(4.0, 4.0)).bulges == null)
    }
    test("end direction and tangent continuity") {
        check("a straight segment", near(polyEndDirection(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)))) ?: 99.0, 0.0))
        check("leaves a CW (top) arc heading down at its end, a CCW (bottom) arc heading up", near(polyEndDirection(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(-1.0, 0.0)))!!, -Math.PI / 2, 1e-9) &&
            near(polyEndDirection(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0)))!!, Math.PI / 2, 1e-9))
        check("undefined for a single point / a zero-length segment", polyEndDirection(apl(listOf(P(0.0, 0.0)))) == null && polyEndDirection(apl(listOf(P(1.0, 1.0), P(1.0, 1.0)))) == null)
        val rnd = java.util.Random(21)
        repeat(200) {
            // an arc built with the tangent rule must leave the start point in exactly the incoming direction
            val s = P(rnd.nextDouble() * 20, rnd.nextDouble() * 20); val dir = rnd.nextDouble() * 360
            val e2 = P(s.x + (rnd.nextDouble() - 0.5) * 30, s.y + (rnd.nextDouble() - 0.5) * 30)
            val arc = ArcBuild.startEndDirection(s, e2, dir, "0").arc
            if (arc != null) {
                val b = bulgeOfArc(arc, s)
                val startDir = angleAt(s, e2) - bulgeToSweep(b) / 2          // tangent of a bulge arc at its start
                val diff = Math.abs(Math.IEEEremainder(startDir - Math.toRadians(dir), 2 * Math.PI))
                check("tangent continuity dir=$dir", diff < 1e-7, "diff=$diff")
            }
        }
    }

    // ---- consumers of the model
    test("selection geometry of arc polylines") {
        val bump = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0))     // semicircle below the chord
        check("curves are real arcs", polyCurves(bump).single() is ArcC)
        check("a tap on the arc selects, a tap on the chord does not", hitDist(bump, P(5.0, -5.0)) < 1e-9 && hitDist(bump, P(5.0, 0.0)) > 4.0)
        check("bounding box includes the bulge", bboxOf(bump).let { near(it.y0, -5.0, 1e-6) && near(it.y1, 0.0, 1e-6) })
        check("window / crossing see the bulge", !insideBox(bump, Box(-1.0, -1.0, 11.0, 1.0)) && insideBox(bump, Box(-1.0, -6.0, 11.0, 1.0)) && crossesBox(bump, Box(4.0, -6.0, 6.0, -4.0)))
        check("fence", crossesPath(bump, listOf(P(5.0, -10.0), P(5.0, -3.0))) && !crossesPath(bump, listOf(P(0.0, 2.0), P(10.0, 2.0))))
    }
    test("transforming arc polylines") {
        val src = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(0.5, -0.3, 0.0)).withProps(custom) as PolyS
        val mv = src.xf(Xform.translate(5.0, 5.0)) as PolyS
        check("move keeps bulges and props", mv.bulges == src.bulges && mv.props == custom && mv.pts[0] == P(5.0, 5.0))
        val rot = src.xf(Xform.rotate(P(0.0, 0.0), 1.0)) as PolyS
        check("rotate keeps bulges and the length", rot.bulges == src.bulges && near(polyLength(rot), polyLength(src), 1e-9))
        val sc = src.xf(Xform.scale(P(0.0, 0.0), 2.0)) as PolyS
        check("scale keeps bulges, doubles the length", sc.bulges == src.bulges && near(polyLength(sc), 2 * polyLength(src), 1e-9))
        val mi = src.xf(Xform.mirror(P(0.0, -1.0), P(0.0, 1.0))) as PolyS
        check("mirror turns every arc the other way", mi.bulges == listOf(-0.5, 0.3, 0.0) && near(polyLength(mi), polyLength(src), 1e-9) && near(segmentMid(mi.pts[0], mi.pts[1], mi.bulges!![0]).x, -segmentMid(src.pts[0], src.pts[1], 0.5).x, 1e-9))
        val st = stretchShape(src, Box(5.0, -1.0, 15.0, 15.0), P(0.0, 3.0)) as PolyS
        check("stretch moves vertices and keeps the bulges", st.bulges == src.bulges && st.pts[1] == P(10.0, 3.0) && st.pts[0] == P(0.0, 0.0))
    }
    test("grips of arc polylines: vertices + one per arc segment") {
        val src = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(1.0, 0.0, 0.0))
        val g = gripPoints(src)
        check("3 vertex grips + 1 arc-middle grip", g.size == 4 && nearP(g[3], P(5.0, -5.0), 1e-9))
        check("straight polylines have only vertex grips", gripPoints(rectP(5.0, 5.0)).size == 4)
        val moved = applyGrip(src, 3, P(5.0, -2.0)) as PolyS
        check("dragging the middle grip reshapes the arc to pass through the new point", near(moved.bulges!![0], bulgeThrough(P(0.0, 0.0), P(5.0, -2.0), P(10.0, 0.0)), 1e-9) && nearP(segmentMid(moved.pts[0], moved.pts[1], moved.bulges!![0]), P(5.0, -2.0), 1e-6))
        check("dragging it onto the chord leaves it unchanged (it would be straight)", applyGrip(src, 3, P(5.0, 0.0)) == src)
        check("dragging a vertex keeps the bulges", (applyGrip(src, 1, P(12.0, 3.0)) as PolyS).let { it.bulges == src.bulges && it.pts[1] == P(12.0, 3.0) })
        check("an index beyond the grips is ignored", applyGrip(src, 9, P(1.0, 1.0)) == src)
    }
    test("explode gives real lines and arcs") {
        val src = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), true, listOf(1.0, 0.0, -0.5)).withProps(custom) as PolyS
        val parts = explodePoly(src)
        check("3 segments (closing one included): arc, line, arc", parts.size == 3 && parts[0] is ArcS && parts[1] is LineS && parts[2] is ArcS)
        check("layer, properties, fresh ids", parts.all { it.props == custom && it.layer == "0" } && parts.map { it.id }.toSet().size == 3 && parts.none { it.id == src.id })
        check("the parts join end to end: total length is preserved", near(parts.sumOf { Measure.length(it) ?: 0.0 }, polyLength(src), 1e-9))
        val e = zoomEng(src)
        e.sel.add(src.id); e.submit("X")
        check("EXPLODE command: lines and arcs, one undo step", e.doc.shapes.size == 3 && e.doc.shapes.count { it is ArcS } == 2 && e.doc.undo() && e.doc.shapes.single() is PolyS, e.doc.shapes.map { it::class.simpleName }.toString())
    }
    test("TRIM, FILLET and OFFSET with arc segments") {
        val under = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0))
        val cutter = line(5.0, -10.0, 5.0, 10.0)
        val e = zoomEng(under, cutter)
        e.submit("TR"); pick(e, 5.0 + 5.0 * Math.cos(Math.toRadians(200.0)), 5.0 * Math.sin(Math.toRadians(200.0))); e.escape()
        val arcs = e.doc.shapes.filterIsInstance<ArcS>()
        check("TRIM cuts the arc segment at the cutter: the right quarter remains", arcs.size == 1 && near(Math.toDegrees(sweepOf(arcs[0].a0, arcs[0].a1)), 90.0, 1e-6) && e.doc.shapes.size == 2, e.doc.shapes.map { it::class.simpleName }.toString())
        e.undo(); check("one undo step restores the polyline", e.doc.shapes.size == 2 && e.doc.shapes[0] is PolyS)

        val corner = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(0.0, T22, 0.0))
        val f = zoomEng(corner)
        f.filletR = 1.0
        val mid = segmentMid(P(10.0, 0.0), P(10.0, 10.0), T22)
        f.submit("F"); pick(f, 5.0, 0.0); pick(f, mid.x, mid.y)
        val fl = f.doc.shapes
        check("FILLET between a line segment and an arc segment: line + arc + fillet arc", fl.size == 3 && fl.count { it is ArcS } == 2 && fl.count { it is LineS } == 1, fl.map { it::class.simpleName }.toString())
        val fa = fl.filterIsInstance<ArcS>().first { near(it.r, 1.0, 1e-9) }
        check("the fillet arc is tangent to both", tangentTo(line(0.0, 0.0, 10.0, 0.0), fa) && fl.filterIsInstance<ArcS>().first { !near(it.r, 1.0, 1e-9) }.let { tangentTo(it, fa) })
        f.escape()

        val o = zoomEng(under)
        o.offDist = 1.0
        o.submit("O"); o.enterKey(); pick(o, 5.0, -5.0); pick(o, 5.0, -9.0)
        val oo = o.doc.shapes.filterIsInstance<PolyS>()
        check("OFFSET of a semicircle polyline outward: new polyline, original kept", oo.size == 2 && o.doc.shapes.size == 2, o.history.lastOrNull() ?: "")
        o.escape()
        val ob = oo.lastOrNull()
        check("the offset semicircle runs (-1,0) to (11,0) with the same bulge (radius 6 about the same centre)", ob != null && nearP(ob.pts[0], P(-1.0, 0.0)) && nearP(ob.pts[1], P(11.0, 0.0)) && near(ob.bulgeAt(0), 1.0), ob?.pts.toString())
    }
    test("OFFSET of polylines with arc segments") {
        fun pl(r: Shape?): PolyS = r as PolyS
        // stadium: bottom line, CCW semicircle on the right, top line, CCW semicircle on the left. L = 10, r = 2
        val st = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 4.0), P(0.0, 4.0)), true, listOf(0.0, 1.0, 0.0, 1.0))
        val out = pl(offsetShape(st, 1.0, P(5.0, -5.0)))
        check("stadium outward: same four vertices moved by 1, bulges unchanged", out.pts.size == 4 && nearP(out.pts[0], P(0.0, -1.0)) && nearP(out.pts[1], P(10.0, -1.0)) && nearP(out.pts[2], P(10.0, 5.0)) && nearP(out.pts[3], P(0.0, 5.0)) && listOf(0.0, 1.0, 0.0, 1.0).indices.all { near(out.bulgeAt(it), listOf(0.0, 1.0, 0.0, 1.0)[it], 1e-12) }, out.pts.toString())
        check("stadium outward: area = 10*6 + pi*3^2", near(polyArea(out), 60.0 + 9 * Math.PI, 1e-9), polyArea(out).toString())
        check("stadium outward: length = 20 + 2*pi*3", near(polyLength(out), 20.0 + 6 * Math.PI, 1e-9))
        val inn = pl(offsetShape(st, 1.0, P(5.0, 2.0)))
        check("stadium inward: area = 10*2 + pi*1^2, length = 20 + 2*pi", near(polyArea(inn), 20.0 + Math.PI, 1e-9) && near(polyLength(inn), 20.0 + 2 * Math.PI, 1e-9), polyArea(inn).toString())
        check("stadium inward by the arc radius collapses the arcs: refused", offsetShape(st, 2.0, P(5.0, 2.0)) == null)
        check("stadium inward by more than the arc radius: refused", offsetShape(st, 3.0, P(5.0, 2.0)) == null)
        check("the offset keeps layer and properties", pl(offsetShape(st.copy(layer = "Walls"), 1.0, P(5.0, -5.0))).layer == "Walls")
        val cw = reversePoly(st)
        val cwOut = pl(offsetShape(cw, 1.0, P(5.0, -5.0)))
        check("a clockwise stadium offsets to the same area and length", near(polyArea(cwOut), 60.0 + 9 * Math.PI, 1e-9) && near(polyLength(cwOut), 20.0 + 6 * Math.PI, 1e-9))
        val cwIn = pl(offsetShape(cw, 1.0, P(5.0, 2.0)))
        check("a clockwise stadium inward too", near(polyArea(cwIn), 20.0 + Math.PI, 1e-9) && near(polyLength(cwIn), 20.0 + 2 * Math.PI, 1e-9))

        // tangent joints stay tangent: line (0,0)-(10,0), then a quarter arc about (10,5) to (15,5)
        val tg = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(15.0, 5.0)), false, listOf(0.0, T22, 0.0))
        val tl = pl(offsetShape(tg, 1.0, P(5.0, 3.0)))
        check("tangent joint, left side: (0,1) (10,1) (14,5), arc radius 4 about (10,5)", tl.pts.size == 3 && nearP(tl.pts[0], P(0.0, 1.0)) && nearP(tl.pts[1], P(10.0, 1.0)) && nearP(tl.pts[2], P(14.0, 5.0)) && near(tl.bulgeAt(1), T22, 1e-9), tl.pts.toString())
        val tr = pl(offsetShape(tg, 1.0, P(5.0, -3.0)))
        check("tangent joint, right side: (0,-1) (10,-1) (16,5), radius 6", tr.pts.size == 3 && nearP(tr.pts[1], P(10.0, -1.0)) && nearP(tr.pts[2], P(16.0, 5.0)) && near(tr.bulgeAt(1), T22, 1e-9), tr.pts.toString())
        check("tangent offset length = 10 + 6*pi/2", near(polyLength(tr), 10.0 + 6 * Math.PI / 2, 1e-9))

        // non-tangent corner: arc with bulge 0.5 from (10,0) to (10,10): sweep 4*atan(.5), r = 6.25, centre (6.25,5)
        val nt = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(0.0, 0.5, 0.0))
        val o1 = pl(offsetShape(nt, 1.0, P(5.0, -3.0)))
        // outside corner: round connector (radius 1, about (10,0)) from (10,-1) to (10.6,-0.8), then the radius-7.25 arc to (10.6,10.8)
        check("outside corner with an arc: line, round connector, arc", o1.pts.size == 4 && nearP(o1.pts[0], P(0.0, -1.0)) && nearP(o1.pts[1], P(10.0, -1.0)) && nearP(o1.pts[2], P(10.6, -0.8)) && nearP(o1.pts[3], P(10.6, 10.8)), o1.pts.toString())
        check("connector bulge = tan(turn/4), arc bulge unchanged", near(o1.bulgeAt(1), Math.tan(Math.atan(0.75) / 4), 1e-9) && near(o1.bulgeAt(2), 0.5, 1e-9) && near(o1.bulgeAt(0), 0.0), o1.bulges.toString())
        val o2 = pl(offsetShape(nt, 1.0, P(5.0, 3.0)))
        val xj = 6.25 + Math.sqrt(5.25 * 5.25 - 16.0)
        check("inside corner with an arc: the offset curves meet at (xj, 1)", o2.pts.size == 3 && nearP(o2.pts[0], P(0.0, 1.0)) && nearP(o2.pts[1], P(xj, 1.0)) && nearP(o2.pts[2], P(9.4, 9.2)), o2.pts.toString())
        val shortened = Math.atan2(0.8, 0.6) - Math.atan2(-4.0, xj - 6.25)
        check("inside corner: the arc keeps its centre and its sweep shrinks to the new end angles", near(o2.bulgeAt(1), Math.tan(shortened / 4), 1e-9), o2.bulges.toString())

        // lens: two 1-unit lines joined by two bulge-0.5 arcs (r = 3.75, centres (0.75,3) and (4.25,3) 3.5 apart). Inward by d the
        // line sits at y = d between the offset circles of radius 3.75-d, so its length is 2*sqrt((3.75-d)^2-(3-d)^2) - 3.5:
        // 0.2749 for d = 1, negative (the straight segments flip) for d = 2, while the arcs themselves are still fine
        val lens = apl(listOf(P(2.0, 0.0), P(3.0, 0.0), P(3.0, 6.0), P(2.0, 6.0)), true, listOf(0.0, 0.5, 0.0, 0.5))
        val lensOk = pl(offsetShape(lens, 1.0, P(2.5, 3.0)))
        val want = 2 * Math.sqrt(2.75 * 2.75 - 4.0) - 3.5
        check("lens inward by 1: each line shrinks from 1 to 2*sqrt(2.75^2-4)-3.5", near(lensOk.pts[1].dist(lensOk.pts[0]), want, 1e-9) && near(lensOk.pts[3].dist(lensOk.pts[2]), want, 1e-9), lensOk.pts.toString())
        check("lens inward by 2: the straight segments would flip, refused", offsetShape(lens, 2.0, P(2.5, 3.0)) == null)

        // refusals
        check("zero and NaN distances are still refused for arc polylines", offsetShape(st, 0.0, P(5.0, -5.0)) == null && offsetShape(st, Double.NaN, P(5.0, -5.0)) == null)

        // property: random stadiums, any rotation, both directions, both sides
        val rnd = java.util.Random(13)
        var bad = 0
        for (k in 0 until 300) {
            val L = 1.0 + rnd.nextDouble() * 30
            val r = 0.5 + rnd.nextDouble() * 10
            val th = rnd.nextDouble() * 2 * Math.PI
            val ox = rnd.nextDouble() * 100 - 50; val oy = rnd.nextDouble() * 100 - 50
            fun rot(x: Double, y: Double) = P(ox + x * Math.cos(th) - y * Math.sin(th), oy + x * Math.sin(th) + y * Math.cos(th))
            var s0: PolyS = apl(listOf(rot(0.0, 0.0), rot(L, 0.0), rot(L, 2 * r), rot(0.0, 2 * r)), true, listOf(0.0, 1.0, 0.0, 1.0))
            if (rnd.nextBoolean()) s0 = reversePoly(s0)
            val inward = rnd.nextBoolean()
            val dd = 0.1 + rnd.nextDouble() * 8
            val side = if (inward) rot(L / 2, r) else rot(L / 2, -3.0 * r - 20)
            val res = offsetShape(s0, dd, side) as? PolyS
            if (inward && dd >= r - 1e-6) { if (res != null) bad++; continue }
            if (inward && 2 * r - 2 * dd < 1e-6) { if (res != null) bad++; continue }
            val rr = if (inward) r - dd else r + dd
            if (res == null) { bad++; continue }
            val wantA = L * 2 * rr + Math.PI * rr * rr
            val wantP = 2 * L + 2 * Math.PI * rr
            if (!near(polyArea(res), wantA, 1e-6 * wantA) || !near(polyLength(res), wantP, 1e-6 * wantP)) bad++
        }
        check("300 random stadiums: area and length match the closed form, collapse refused", bad == 0, "bad=$bad")
    }
    test("arc polylines in LIST and AREA") {
        val d = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0), P(0.0, 10.0)), true, listOf(0.0, 0.0, 1.0, 0.0))
        val txt0 = Measure.describe(d)
        check("LIST: arc segment count, perimeter and area include the arc", txt0.contains("1 arc segment") && txt0.contains("Perimeter = ${Measure.num(30 + 5 * Math.PI)}") && txt0.contains("Area = ${Measure.num(100 + 25 * Math.PI / 2)}"), txt0)
        check("AREA text", Measure.areaText(d)!!.contains("Area = ${Measure.num(100 + 25 * Math.PI / 2)}"))
        check("an open arc polyline has length but no area", Measure.area(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0))) == null && near(Measure.length(apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0)))!!, 5 * Math.PI))
        check("a straight polyline reads as before", !Measure.describe(rectP(2.0, 2.0)).contains("arc segment"))
    }

    // ---- DXF
    test("DXF: arc polylines round-trip with their bulges") {
        val open = PolyS(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, "Walls", props = custom, bulges = listOf(0.4142135623730951, -1.0, 0.0))
        val closed = PolyS(listOf(P(20.0, 0.0), P(30.0, 0.0), P(30.0, 10.0)), true, "0", bulges = listOf(0.0, 0.5, 0.25))
        val plain = rectP(3.0, 3.0)
        val st = State(listOf(open, closed, plain), listOf(Layer("0"), Layer("Walls")), "0")
        val t = Dxf.write(st)
        check("group 42 is written for arc vertices only", t.split("\n42\n").size - 1 == 4, "count=${t.split("\n42\n").size - 1}")
        val res = DxfReader.parse(t)
        check("nothing is reported or straightened", res.skipped.isEmpty(), res.skipped.toString())
        val out = res.state.shapes.filterIsInstance<PolyS>()
        check("3 polylines", out.size == 3)
        val o = out.first { it.layer == "Walls" }
        check("open: points, bulges, props", o.pts == open.pts && o.bulges!!.zip(open.bulges!!).all { (x, y) -> near(x, y, 1e-9) } && o.props == custom && !o.closed)
        val c = out.first { it.closed && it.pts[0] == P(20.0, 0.0) }
        check("closed: the closing segment's bulge survives", c.bulges!![2] == 0.25 && c.bulges!![1] == 0.5)
        check("plain polylines still have no bulges", out.first { it.pts.size == 4 }.bulges == null)
    }
    test("DXF: reading LWPOLYLINE and VERTEX bulges") {
        val lw = "0\nSECTION\n2\nENTITIES\n0\nLWPOLYLINE\n8\n0\n90\n3\n70\n1\n10\n0.0\n20\n0.0\n42\n1.0\n10\n10.0\n20\n0.0\n10\n10.0\n20\n10.0\n42\n-0.5\n0\nENDSEC\n0\nEOF\n"
        val r = DxfReader.parse(lw)
        val p = r.state.shapes.single() as PolyS
        check("LWPOLYLINE: the 42 after a vertex belongs to that vertex, including the closing one", p.closed && p.bulges == listOf(1.0, 0.0, -0.5) && r.skipped.isEmpty(), "${p.bulges} ${r.skipped}")
        val vx = "0\nSECTION\n2\nENTITIES\n0\nPOLYLINE\n8\n0\n66\n1\n70\n0\n0\nVERTEX\n8\n0\n10\n0\n20\n0\n42\n1\n0\nVERTEX\n8\n0\n10\n10\n20\n0\n42\n0.5\n0\nSEQEND\n0\nENDSEC\n0\nEOF\n"
        val q = DxfReader.parse(vx).state.shapes.single() as PolyS
        check("POLYLINE / VERTEX: bulges per vertex, the unused last one of an open polyline is dropped", q.pts.size == 2 && q.bulges == listOf(1.0, 0.0) && !q.closed)
        val bad = lw.replace("\n42\n1.0\n", "\n42\nnan\n")
        check("a non-numeric bulge is treated as straight", (DxfReader.parse(bad).state.shapes.single() as PolyS).bulges == listOf(0.0, 0.0, -0.5))
        val zero = lw.replace("\n42\n1.0\n", "\n42\n0\n").replace("\n42\n-0.5\n", "\n")
        check("all-zero bulges give an ordinary polyline", (DxfReader.parse(zero).state.shapes.single() as PolyS).bulges == null)
    }

    // ---- JOIN
    test("join: lines + arcs + polylines keep their arcs") {
        val ln = line(0.0, 0.0, 10.0, 0.0)
        val bottom = ArcS(P(15.0, 0.0), 5.0, Math.PI, 2 * Math.PI, "0")            // (10,0) -> (20,0) through the bottom, counter-clockwise
        val r = joinShapes(listOf(ln, bottom))!!
        val j = r.second.single() as PolyS
        check("line + arc -> one open polyline with the arc as a bulge", j.pts == listOf(P(0.0, 0.0), P(10.0, 0.0), P(20.0, 0.0)) || j.pts.map { it.x.toInt() } == listOf(0, 10, 20))
        check("bulge +1 (counter-clockwise semicircle)", near(j.bulges!![1], 1.0, 1e-9) && j.bulges!![0] == 0.0 && j.bulges!![2] == 0.0)
        check("the joined ids are reported, length is preserved", r.first == setOf(ln.id, bottom.id) && near(polyLength(j), 10 + 5 * Math.PI, 1e-9))
        val top = ArcS(P(15.0, 0.0), 5.0, 0.0, Math.PI, "0")                        // (20,0) -> (10,0) through the top
        val r2 = joinShapes(listOf(ln, top))!!.second.single() as PolyS
        check("an arc stored the other way round is reversed correctly (negative bulge, same outline)", near(r2.bulges!![1], -1.0, 1e-9) && near(polyLength(r2), 10 + 5 * Math.PI, 1e-9) && nearP(segmentMid(r2.pts[1], r2.pts[2], r2.bulges!![1]), P(15.0, 5.0), 1e-9))
        val a = ArcS(P(5.0, 0.0), 5.0, Math.PI, 2 * Math.PI, "0"); val b = ArcS(P(5.0, 0.0), 5.0, 0.0, Math.PI, "0")
        val circ2 = joinShapes(listOf(a, b))!!.second.single() as PolyS
        check("two semicircles join into a closed 2-vertex polyline = circle", circ2.closed && circ2.pts.size == 2 && near(polyArea(circ2), 25 * Math.PI, 1e-9) && near(polyLength(circ2), 10 * Math.PI, 1e-9))
        val pa = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)), false, listOf(1.0, 0.0)); val pb = apl(listOf(P(10.0, 0.0), P(10.0, 10.0), P(20.0, 10.0)), false, listOf(-0.4, 0.0, 0.0))
        val pj = joinShapes(listOf(pb, pa))!!.second.single() as PolyS
        check("polylines with arcs on both sides, given in the 'wrong' order", pj.pts.size == 4 && near(polyLength(pj), polyLength(pa) + polyLength(pb), 1e-9) && pj.bulges!!.count { Math.abs(it) > 1e-9 } == 2)
        check("separate objects stay separate; nothing touching -> null", joinShapes(listOf(line(0.0, 0.0, 1.0, 0.0), line(50.0, 0.0, 51.0, 0.0))) == null && joinShapes(listOf(a)) == null)
        val tri = joinShapes(listOf(line(0.0, 0.0, 10.0, 0.0), line(10.0, 0.0, 10.0, 10.0), line(10.0, 10.0, 0.0, 0.0)))!!.second.single() as PolyS
        check("three lines still close into a triangle (as before)", tri.closed && tri.pts.size == 3 && tri.bulges == null)
        check("a closed polyline is not joinable", joinShapes(listOf(rectP(2.0, 2.0), line(2.0, 0.0, 5.0, 0.0))) == null)
        val e = zoomEng(ln, bottom)
        e.sel.addAll(e.doc.shapes.map { it.id }); e.submit("J")
        check("JOIN command", e.doc.shapes.size == 1 && (e.doc.shapes[0] as PolyS).hasArcs, e.history.last())
    }

    // ---- PLINE with arcs
    fun plineOf(e: Engine) = e.doc.shapes.filterIsInstance<PolyS>().single()
    fun plineOf2(e: Engine) = e.doc.shapes.filterIsInstance<PolyS>().singleOrNull()
    test("PLINE: straight segments are unchanged") {
        val e = zoomEng()
        e.submit("PL"); pick(e, 0.0, 0.0); pick(e, 10.0, 0.0); pick(e, 10.0, 10.0); e.enterKey()
        val p = plineOf(e)
        check("3 vertices, no bulges, open", p.pts.size == 3 && p.bulges == null && !p.closed && e.cmd == null)
        e.undo(); check("one undo step", e.doc.shapes.isEmpty())
        e.submit("PL"); pick(e, 0.0, 0.0); pick(e, 10.0, 0.0); pick(e, 10.0, 10.0); e.submit("C")
        check("Close in line mode: closed, straight", plineOf(e).closed && plineOf(e).bulges == null && e.cmd == null)
    }
    test("PLINE arc: tangent to the previous segment (default)") {
        val e = zoomEng()
        e.submit("PL"); pick(e, 0.0, 0.0); pick(e, 10.0, 0.0); e.submit("A")
        check("arc prompt with the options", e.prompt.contains("tangent") && e.prompt.contains("CEnter") && e.cmd!!.chips.containsAll(listOf("Angle", "Center", "Direction", "Line", "Radius", "Second")), e.prompt)
        check("preview is a polyline with the arc", (e.cmd!!.ghosts(P(20.0, 10.0)).single() as PolyS).bulges != null)
        pick(e, 20.0, 10.0); e.enterKey()
        val p = plineOf(e)
        check("heading east then a left turn to (20,10): quarter circle, bulge tan(22.5)", p.pts.size == 3 && p.bulges != null && near(p.bulges!![1], T22, 1e-9) && p.bulges!![0] == 0.0, p.bulges.toString())
        check("the arc really is tangent to the first segment at (10,0)", near(bulgeToSweep(p.bulges!![1]) / 2, Math.atan2(10.0, 10.0), 1e-9))
        val e2 = zoomEng()
        e2.submit("PL"); pick(e2, 0.0, 0.0); e2.submit("A"); pick(e2, 10.0, 10.0); e2.enterKey()
        check("an arc as the FIRST segment starts heading east", near(plineOf(e2).bulges!![0], T22, 1e-9))
        val e3 = zoomEng()
        e3.submit("PL"); pick(e3, 0.0, 0.0); pick(e3, 10.0, 0.0); e3.submit("A"); pick(e3, 20.0, 10.0); pick(e3, 30.0, 20.0)
        e3.enterKey()
        // the first arc ends heading NORTH; from (20,10) to (30,20) the chord is 45 degrees: a clockwise quarter circle
        check("an arc after an arc continues tangent to it: a right turn of 90 degrees = bulge -tan(22.5)", plineOf(e3).pts.size == 4 && near(plineOf(e3).bulges!![1], T22, 1e-9) && near(plineOf(e3).bulges!![2], -T22, 1e-9), plineOf(e3).bulges.toString())
        val e4 = zoomEng()
        e4.submit("PL"); pick(e4, 0.0, 0.0); pick(e4, 10.0, 0.0); e4.submit("A"); pick(e4, 20.0, 10.0); e4.submit("L"); pick(e4, 30.0, 10.0); e4.enterKey()
        check("L returns to straight segments", plineOf(e4).bulges!!.let { it[2] == 0.0 && it[1] != 0.0 } && plineOf(e4).pts.size == 4)
        val e5 = zoomEng()
        e5.submit("PL"); pick(e5, 0.0, 0.0); pick(e5, 10.0, 0.0); e5.submit("A"); pick(e5, 30.0, 0.0)
        check("straight ahead along the tangent is refused with a message, nothing added", plineOf2(e5) == null && e5.history.last().contains("PLINE"), e5.history.last())
    }
    test("PLINE arc: Second point, Angle, Radius, Direction, CEnter") {
        fun run(setup: (Engine) -> Unit): PolyS { val e = zoomEng(); setup(e); e.enterKey(); return plineOf(e) }
        val second = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("S"); pick(e, 5.0, -5.0); pick(e, 10.0, 0.0) }
        check("Second point: 3-point arc (bottom semicircle = +1)", near(second.bulges!![0], 1.0, 1e-9))
        val a90 = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("A"); e.submit("90"); pick(e, 10.0, 0.0) }
        check("Angle +90", near(a90.bulges!![0], T22, 1e-9))
        val am = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("A"); e.submit("-90"); pick(e, 10.0, 0.0) }
        check("Angle -90 (clockwise)", near(am.bulges!![0], -T22, 1e-9))
        val r = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("R"); e.submit("7.0710678118654755"); pick(e, 10.0, 0.0) }
        check("Radius 5 sqrt 2: a 90 degree arc", near(r.bulges!![0], T22, 1e-9))
        val rn = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("R"); e.submit("-7.0710678118654755"); pick(e, 10.0, 0.0) }
        check("negative radius: the major arc (270 degrees)", near(rn.bulges!![0], Math.tan(3 * Math.PI / 8), 1e-9))
        val dTap = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("D"); pick(e, 0.0, 10.0); pick(e, 10.0, 0.0) }
        check("Direction by tapping (up): a clockwise semicircle", near(dTap.bulges!![0], -1.0, 1e-9))
        val dTyped = run { e -> e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("D"); e.submit("90"); pick(e, 10.0, 0.0) }
        check("Direction typed", near(dTyped.bulges!![0], -1.0, 1e-9))
        val ce = run { e -> e.submit("PL"); pick(e, 5.0, 0.0); e.submit("A"); e.submit("CE"); pick(e, 0.0, 0.0); pick(e, 0.0, 5.0) }
        check("CEnter: counter-clockwise quarter about the centre", near(ce.bulges!![0], T22, 1e-9))
        val cea = run { e -> e.submit("PL"); pick(e, 5.0, 0.0); e.submit("A"); e.submit("CEnter"); pick(e, 0.0, 0.0); pick(e, 0.0, 5.0); e.submit("L"); pick(e, 0.0, 15.0) }
        check("the option resets after each arc (next arc is tangent again, Line mode works)", cea.pts.size == 3 && cea.bulges!![1] == 0.0)
    }
    test("PLINE arc: validation, undo, close, cancel") {
        val e = zoomEng()
        e.submit("PL"); pick(e, 0.0, 0.0); e.submit("A"); e.submit("A"); e.submit("abc")
        check("non-numeric angle rejected, still asking", e.prompt.contains("included angle"), e.prompt)
        e.submit("0"); pick(e, 10.0, 0.0)
        check("angle 0 is refused when the end point is tapped, nothing added", e.doc.shapes.isEmpty() && e.history.last().contains("angle"), e.history.last())
        e.submit("U")
        check("U cancels the pending option and returns to the arc prompt", e.prompt.contains("tangent") && e.cmd != null, e.prompt)
        e.submit("R"); e.submit("0")
        check("radius 0 rejected", e.prompt.contains("radius"), e.prompt)
        e.enterKey()
        check("Enter inside an option returns to the arc prompt without finishing", e.cmd != null && e.prompt.contains("tangent"), e.prompt)
        e.submit("C")
        check("a bare C in arc mode is ambiguous (CE / CL)", e.history.last().contains("ambiguous"), e.history.last())
        e.submit("CL")
        check("closing needs 3 points", e.history.last().contains("at least 3") && e.cmd != null, e.history.last())
        e.escape()
        check("Esc with a single point creates nothing", e.doc.shapes.isEmpty() && e.cmd == null)

        val u = zoomEng()
        u.submit("PL"); pick(u, 0.0, 0.0); pick(u, 10.0, 0.0); u.submit("A"); pick(u, 20.0, 10.0)
        u.submit("U")
        check("U removes the last (arc) segment with its bulge: the preview is back to the two straight-segment polyline", (u.cmd!!.ghosts(P(10.0, 0.0)).singleOrNull() as? PolyS)?.let { it.pts.size == 2 && !it.hasArcs } != false)
        pick(u, 20.0, 5.0); u.enterKey()
        check("the replacement segment is a fresh arc", plineOf(u).pts.size == 3 && plineOf(u).bulges!![1] != 0.0)
        u.undo(); check("one undo step for the whole polyline", u.doc.shapes.isEmpty())

        val c = zoomEng()
        c.submit("PL"); pick(c, 0.0, 0.0); pick(c, 10.0, 0.0); pick(c, 10.0, 10.0); c.submit("A"); c.submit("CL")
        val cp = plineOf(c)
        check("CLose with an arc: closed polyline, closing segment is the tangent arc (heading north then 270 degrees round)", cp.closed && cp.pts.size == 3 && near(cp.bulges!![2], Math.tan(3 * Math.PI / 8), 1e-9) && c.cmd == null, cp.bulges.toString())

        val esc = zoomEng()
        esc.submit("PL"); pick(esc, 0.0, 0.0); pick(esc, 10.0, 0.0); esc.submit("A"); pick(esc, 20.0, 10.0); esc.escape()
        check("Esc keeps what was drawn, including the arc", plineOf(esc).hasArcs && esc.cmd == null)

        val typed = zoomEng()
        typed.submit("PL"); pick(typed, 0.0, 0.0); typed.submit("A"); typed.submit("20,10"); typed.enterKey()
        check("a typed coordinate ends an arc too", plineOf(typed).pts[1] == P(20.0, 10.0) && plineOf(typed).hasArcs)
    }

    // ---- PEDIT
    test("PEDIT: close, open, reverse, undo, one undo step") {
        val src = apl(listOf(P(0.0, 0.0), P(10.0, 0.0), P(10.0, 10.0)), false, listOf(0.0, T22, 0.0)).withProps(custom) as PolyS
        val e = zoomEng(src)
        val setup = e.doc.shapes
        e.submit("PE"); pick(e, 5.0, 0.0)
        check("options prompt (Close offered for an open polyline)", e.prompt.contains("Close/Join/Reverse") && e.cmd!!.chips.first() == "Close", e.prompt)
        e.submit("C")
        val c = e.doc.shapes[0] as PolyS
        check("closed: same identity, props and points; bulges kept", c.closed && c.id == src.id && c.props == custom && c.pts == src.pts && c.bulges!![1] == T22 && e.cmd!!.chips.first() == "Open")
        e.submit("C"); check("already closed message", e.history.last().contains("already closed"), e.history.last())
        e.submit("O"); check("opened again", !(e.doc.shapes[0] as PolyS).closed)
        e.submit("O"); check("already open message", e.history.last().contains("already open"), e.history.last())
        e.submit("R")
        val r = e.doc.shapes[0] as PolyS
        check("reversed", r.pts == src.pts.reversed() && r.bulges == listOf(-T22, 0.0, 0.0) && near(polyLength(r), polyLength(src), 1e-9), r.bulges.toString())
        e.submit("U"); e.submit("U"); e.submit("U")
        check("Undo steps back through the edits", e.doc.shapes[0] == src)
        e.submit("U"); check("nothing more to undo", e.history.last().contains("nothing to undo"), e.history.last())
        e.submit("R"); e.enterKey()
        check("Enter ends the command", e.cmd == null && (e.doc.shapes[0] as PolyS).pts == src.pts.reversed())
        e.undo(); check("the whole PEDIT session is one undo step", e.doc.shapes == setup)
    }
    test("PEDIT: refuses what it cannot do") {
        val two = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)))
        val e = zoomEng(two, circ(50.0, 0.0, 5.0))
        e.submit("PE"); pick(e, 500.0, 500.0)
        check("empty space", e.cmd != null && e.history.last().contains("Nothing there"))
        pick(e, 55.0, 0.0)
        check("a circle", e.cmd != null && e.history.last().contains("select a polyline, a line or an arc"), e.history.last())
        pick(e, 5.0, 0.0); e.submit("C")
        check("closing a 2-vertex polyline", !(e.doc.shapes[0] as PolyS).closed && e.history.last().contains("at least 3"), e.history.last())
        e.submit("X"); check("unknown options are ignored", e.cmd != null)
        e.escape(); check("Esc ends", e.cmd == null)
    }
    test("PEDIT: turning a line or an arc into a polyline") {
        val ln = line(0.0, 0.0, 10.0, 0.0).withProps(custom) as LineS
        val e = zoomEng(ln)
        e.submit("PE"); pick(e, 5.0, 0.0)
        check("asks to convert", e.prompt.contains("Turn it into one") && e.cmd!!.chips == listOf("Yes", "No"), e.prompt)
        e.submit("maybe"); check("bad answer rejected", e.prompt.contains("Turn it into one"))
        e.submit("Y")
        val p = e.doc.shapes.single() as PolyS
        check("converted, same identity / layer / props", p.id == ln.id && p.pts == listOf(P(0.0, 0.0), P(10.0, 0.0)) && p.props == custom && p.bulges == null && e.prompt.contains("Option"))
        e.submit("R"); e.enterKey()
        check("and editable", (e.doc.shapes.single() as PolyS).pts == listOf(P(10.0, 0.0), P(0.0, 0.0)))
        val n = zoomEng(line(0.0, 0.0, 10.0, 0.0))
        n.submit("PE"); pick(n, 5.0, 0.0); n.submit("N")
        check("No leaves the line alone and ends", n.doc.shapes.single() is LineS && n.cmd == null)
        val ar = ArcS(P(5.0, 0.0), 5.0, Math.PI, 2 * Math.PI, "0")
        val a = zoomEng(ar)
        a.submit("PE"); pick(a, 5.0, -5.0); a.enterKey()
        val ap = a.doc.shapes.single() as PolyS
        check("an arc becomes a 2-vertex polyline with its bulge (Enter = Yes)", ap.pts.size == 2 && near(ap.bulges!![0], 1.0, 1e-9) && near(polyLength(ap), 5 * Math.PI, 1e-9))
    }
    test("PEDIT: join") {
        val poly = apl(listOf(P(0.0, 0.0), P(10.0, 0.0)))
        val ln = line(10.0, 0.0, 10.0, 10.0)
        val arc = ArcS(P(15.0, 10.0), 5.0, Math.PI / 2, Math.PI, "0")                  // (15,15) -> (10,10)?  quarter touching the line end
        val far = line(100.0, 100.0, 110.0, 100.0)
        val e = zoomEng(poly, ln, arc, far)
        val setup = e.doc.shapes
        e.submit("PE"); pick(e, 5.0, 0.0); e.submit("J")
        check("join prompt", e.prompt.contains("touching its ends") && e.cmd!!.chips == listOf("Done"), e.prompt)
        pick(e, 10.0, 5.0)
        check("tapped objects are counted", e.prompt.contains("1 selected"), e.prompt)
        pick(e, 10.0, 5.0)
        check("tapping again deselects", e.prompt.contains("0 selected"), e.prompt)
        pick(e, 10.0, 5.0); pick(e, 105.0, 100.0)
        e.enterKey()
        val polys = e.doc.shapes.filterIsInstance<PolyS>()
        check("the touching line is joined; the far line is left alone", polys.size == 1 && polys[0].pts.size == 3 && e.doc.shapes.contains(far) && e.doc.shapes.size == 3 && e.cmd == null, e.doc.shapes.map { it::class.simpleName }.toString())
        e.undo(); check("one undo step restores everything", e.doc.shapes == setup)
        val e2 = zoomEng(poly, far)
        e2.submit("PE"); pick(e2, 5.0, 0.0); e2.submit("J"); pick(e2, 105.0, 100.0); e2.enterKey()
        check("nothing touching: message, nothing changed, still in PEDIT", e2.doc.shapes.size == 2 && e2.cmd != null && e2.history.last().contains("nothing touches"), e2.history.last())
        e2.escape()
        val e3 = zoomEng(rectP(5.0, 5.0))
        e3.submit("PE"); pick(e3, 2.5, 0.0); e3.submit("J")
        check("a closed polyline has no ends to join", e3.history.last().contains("closed polyline has no free ends") && e3.cmd != null)
        val e4 = zoomEng(poly, circ(100.0, 100.0, 3.0))
        e4.submit("PE"); pick(e4, 5.0, 0.0); e4.submit("J"); pick(e4, 103.0, 100.0)
        check("only lines, arcs and open polylines can be joined", e4.history.last().contains("only lines, arcs"), e4.history.last())
        val e5 = zoomEng(poly, ln)
        e5.submit("PE"); pick(e5, 5.0, 0.0); e5.submit("J"); pick(e5, 10.0, 5.0); e5.submit("Done")
        check("the Done chip also finishes", e5.doc.shapes.size == 1 && e5.cmd == null)
    }

    test("POINT, RAY and XLINE: geometry, selection, snaps") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val pt = PointS(q(3.0, 4.0), "0")
        val ray = RayS(q(0.0, 0.0), q(1.0, 0.0), "0")
        val xl = XLineS(q(0.0, 0.0), q(1.0, 0.0), "0")
        check("point: hit distance is the distance to it", near(hitDist(pt, q(0.0, 0.0)), 5.0))
        check("ray: beside it, the distance is perpendicular", near(hitDist(ray, q(7.0, 3.0)), 3.0))
        check("ray: behind its start, the distance is to the start", near(hitDist(ray, q(-4.0, 3.0)), 5.0))
        check("xline: behind the base point it is still perpendicular", near(hitDist(xl, q(-4.0, 3.0)), 3.0))
        check("ray runs one way only; xline both ways", (curvesOf(ray).single() as SegC).let { it.a == q(0.0, 0.0) && it.b.x == XREACH } && (curvesOf(xl).single() as SegC).let { it.a.x == -XREACH && it.b.x == XREACH })
        check("a point has no curves; its box is itself; a ray's box is its start", curvesOf(pt).isEmpty() && bboxOf(pt) == Box(3.0, 4.0, 3.0, 4.0) && bboxOf(ray) == Box(0.0, 0.0, 0.0, 0.0))
        val huge = Box(-1e6, -1e6, 1e6, 1e6)
        check("a window never contains a ray or xline, however big; it contains a point", !insideBox(ray, huge) && !insideBox(xl, huge) && insideBox(pt, huge))
        check("crossing: ray ahead yes, behind no, base point inside yes", crossesBox(ray, Box(3.0, -1.0, 5.0, 1.0)) && !crossesBox(ray, Box(-5.0, -1.0, -3.0, 1.0)) && crossesBox(ray, Box(-1.0, -1.0, 1.0, 1.0)))
        check("crossing: xline both ways; point only inside", crossesBox(xl, Box(-5.0, -1.0, -3.0, 1.0)) && crossesBox(pt, Box(2.0, 3.0, 4.0, 5.0)) && !crossesBox(pt, Box(4.1, 3.0, 5.0, 5.0)))
        check("fence: through a point, across a ray; not beside / behind", crossesPath(pt, listOf(q(3.0, 0.0), q(3.0, 9.0))) && !crossesPath(pt, listOf(q(3.5, 0.0), q(3.5, 9.0))) && crossesPath(ray, listOf(q(5.0, -1.0), q(5.0, 1.0))) && !crossesPath(ray, listOf(q(-5.0, -1.0), q(-5.0, 1.0))))
        check("types", typeOf(pt) == TypeFilter.POINT && typeOf(ray) == TypeFilter.RAY && typeOf(xl) == TypeFilter.XLINE && TypeFilter.parse("xl") == TypeFilter.XLINE && TypeFilter.parse("po") == TypeFilter.POINT && TypeFilter.parse("ray") == TypeFilter.RAY)
        val ln = LineS(q(0.0, 0.0), q(5.0, 5.0), "0")
        val h2 = XLineS(q(-9.0, 2.0), q(1.0, 0.0), "0")
        val hi = intersect(curvesOf(h2).single(), curvesOf(ln).single())
        check("xline y=2 crosses the diagonal at (2,2) although its base point is far away", hi.size == 1 && nearP(hi[0], q(2.0, 2.0), 1e-6), hi.toString())
        val wall = LineS(q(-5.0, -5.0), q(-5.0, 5.0), "0")
        check("a ray does not reach a wall behind it; an xline does", intersect(curvesOf(ray).single(), curvesOf(wall).single()).isEmpty() && intersect(curvesOf(xl).single(), curvesOf(wall).single()).single().let { nearP(it, q(-5.0, 0.0), 1e-6) })
        val all = SnapType.values().toSet()
        check("snap: NODE on a point", findOsnap(q(3.1, 4.0), 0.5, listOf(pt), all, null)?.let { it.type == SnapType.NOD && it.p == q(3.0, 4.0) } == true)
        check("snap: a ray's start is an endpoint", findOsnap(q(0.1, 0.1), 0.5, listOf(ray), setOf(SnapType.END), null)?.let { it.type == SnapType.END && it.p == q(0.0, 0.0) } == true)
        check("snap: a ray has no midpoint and no far end; an xline has no end or midpoint at all", findOsnap(q(5e6, 0.0), 1.0, listOf(ray), setOf(SnapType.END, SnapType.MID), null) == null && findOsnap(q(0.0, 0.1), 0.5, listOf(xl), setOf(SnapType.END, SnapType.MID), null) == null)
        check("snap: nearest works far from the base point of an xline (no bounding-box shortcut)", findOsnap(q(500.0, 0.2), 0.5, listOf(xl), setOf(SnapType.NEA), null)?.let { nearP(it.p, q(500.0, 0.0), 1e-6) } == true)
        check("snap: intersection of an xline and a line", findOsnap(q(2.1, 2.1), 0.5, listOf(h2, ln), setOf(SnapType.INT), null)?.let { nearP(it.p, q(2.0, 2.0), 1e-6) } == true)
    }
    test("POINT, RAY and XLINE: modify, grips, LIST, extents") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val ray = RayS(q(1.0, 1.0), q(1.0, 0.0), "0")
        val r90 = ray.xf(Xform.rotate(q(0.0, 0.0), Math.PI / 2)) as RayS
        check("rotate 90 degrees about the origin: start (-1,1), direction (0,1)", nearP(r90.o, q(-1.0, 1.0)) && nearP(r90.d, q(0.0, 1.0)))
        val diag = XLineS(q(0.0, 0.0), q(1.0, 1.0).unit(), "0")
        val mir = diag.xf(Xform.mirror(q(0.0, 0.0), q(1.0, 0.0))) as XLineS
        check("mirror about the x axis flips the direction's y", nearP(mir.d, q(Math.sqrt(0.5), -Math.sqrt(0.5))) && near(mir.d.len(), 1.0))
        val sc = ray.xf(Xform.scale(q(0.0, 0.0), 3.0)) as RayS
        check("scale keeps the direction a unit vector and moves the start", nearP(sc.o, q(3.0, 3.0)) && nearP(sc.d, q(1.0, 0.0)))
        check("the transformed shapes keep layer, props and id", r90.id == ray.id && r90.layer == "0")
        check("point moves with the transform", (PointS(q(1.0, 2.0), "0").xf(Xform.translate(5.0, -1.0)) as PointS).p == q(6.0, 1.0))
        val h = XLineS(q(0.0, 0.0), q(1.0, 0.0), "0")
        check("offset of an xline: a parallel one, on the side that was tapped", (offsetShape(h, 3.0, q(5.0, 9.0)) as XLineS).let { nearP(it.o, q(0.0, 3.0)) && it.d == h.d && it.id != h.id } && (offsetShape(h, 3.0, q(5.0, -9.0)) as XLineS).o.y == -3.0)
        check("offset of a ray keeps its direction", (offsetShape(RayS(q(2.0, 2.0), q(0.0, 1.0), "0"), 1.5, q(10.0, 0.0)) as RayS).let { nearP(it.o, q(3.5, 2.0)) && nearP(it.d, q(0.0, 1.0)) })
        check("a point cannot be offset", offsetShape(PointS(q(0.0, 0.0), "0"), 1.0, q(1.0, 1.0)) == null)
        check("stretch: only a base point inside the window moves", (stretchShape(ray, Box(0.0, 0.0, 2.0, 2.0), q(5.0, 0.0)) as RayS).o == q(6.0, 1.0) && (stretchShape(ray, Box(5.0, 5.0, 6.0, 6.0), q(5.0, 0.0)) as RayS).o == q(1.0, 1.0))
        check("grips: one for each, and it moves the base point", gripPoints(ray) == listOf(q(1.0, 1.0)) && gripPoints(PointS(q(2.0, 3.0), "0")) == listOf(q(2.0, 3.0)) && (applyGrip(h, 0, q(4.0, 4.0)) as XLineS).o == q(4.0, 4.0) && (applyGrip(PointS(q(0.0, 0.0), "0"), 0, q(7.0, 8.0)) as PointS).p == q(7.0, 8.0))
        val d45 = Measure.describe(RayS(q(1.0, 2.0), q(1.0, 1.0).unit(), "Walls"))
        check("LIST of a ray: name, layer, start point, angle", d45.startsWith("RAY") && d45.contains("Walls") && d45.contains("Start point") && d45.contains("45"), d45)
        check("LIST of an xline and a point", Measure.describe(h).startsWith("XLINE") && Measure.describe(PointS(q(1.0, 2.0), "0")).contains("Location"))
        check("no length or area for them", Measure.length(h) == null && Measure.length(ray) == null && Measure.length(PointS(q(0.0, 0.0), "0")) == null)
        val e = zoomEng(XLineS(q(3.0, 4.0), q(1.0, 0.0), "0"), PointS(q(-1.0, 0.0), "0"))
        check("zoom extents only sees the base point of an xline plus the point", e.bounds() == Box(-1.0, 0.0, 3.0, 4.0), e.bounds().toString())
        val e1 = zoomEng(XLineS(q(3.0, 4.0), q(1.0, 0.0), "0"))
        check("zoom extents of just an xline is its base point (no infinity)", e1.bounds() == Box(3.0, 4.0, 3.0, 4.0))
        val a = polarArray(listOf(ray), q(0.0, 0.0), 4, 360.0, true)
        check("polar array of a ray: four rays 90 degrees apart", a.error == null && a.items.size == 3 && (a.items[0] as RayS).let { nearP(it.d, q(0.0, 1.0)) } && (a.items[2] as RayS).let { nearP(it.d, q(0.0, -1.0)) })
    }
    test("POINT, RAY and XLINE in DXF") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val pt = PointS(q(1.5, -2.5), "Walls", props = Props(color = 3))
        val ray = RayS(q(0.0, 0.0), q(0.6, 0.8), "0", props = Props(linetype = "Center"))
        val xl = XLineS(q(10.0, 10.0), q(0.0, 1.0), "Walls")
        val st = State(listOf(pt, ray, xl), listOf(Layer("0"), Layer("Walls")), "0")
        val txt = Dxf.write(st)
        check("written as POINT / RAY / XLINE with the unit direction in group 11", txt.contains("\nPOINT\n") && txt.contains("\nRAY\n") && txt.contains("\nXLINE\n") && txt.contains("\n11\n0.6"), txt.take(0))
        val res = DxfReader.parse(txt)
        check("round trip: nothing skipped, three shapes", res.skipped.isEmpty() && res.state.shapes.size == 3, res.skipped.toString())
        val rp = res.state.shapes.filterIsInstance<PointS>().single()
        val rr = res.state.shapes.filterIsInstance<RayS>().single()
        val rx = res.state.shapes.filterIsInstance<XLineS>().single()
        check("point survives with layer and colour", nearP(rp.p, q(1.5, -2.5)) && rp.layer == "Walls" && rp.props.color == 3)
        check("ray survives with start, direction and linetype", nearP(rr.o, q(0.0, 0.0)) && nearP(rr.d, q(0.6, 0.8), 1e-9) && rr.props.linetype == "Center")
        check("xline survives", nearP(rx.o, q(10.0, 10.0)) && nearP(rx.d, q(0.0, 1.0)) && rx.layer == "Walls")
        fun doc(body: String) = "0\nSECTION\n2\nENTITIES\n" + body + "0\nENDSEC\n0\nEOF\n"
        val big = DxfReader.parse(doc("0\nXLINE\n8\n0\n10\n1\n20\n1\n11\n3\n21\n4\n"))
        check("a non-unit direction in the file is normalised to (0.6, 0.8)", nearP((big.state.shapes.single() as XLineS).d, q(0.6, 0.8), 1e-12))
        val zero = DxfReader.parse(doc("0\nRAY\n8\n0\n10\n1\n20\n1\n11\n0\n21\n0\n"))
        check("a ray with a zero direction is skipped and reported", zero.state.shapes.isEmpty() && zero.skipped.keys.any { it.contains("RAY") }, zero.skipped.toString())
        val nan = DxfReader.parse(doc("0\nXLINE\n8\n0\n10\n1\n20\n1\n11\nNaN\n21\n1\n"))
        check("a NaN direction is skipped", nan.state.shapes.isEmpty() && nan.skipped.isNotEmpty())
        val inf = DxfReader.parse(doc("0\nPOINT\n8\n0\n10\nInfinity\n20\n1\n0\nPOINT\n8\n0\n10\n2\n20\n3\n"))
        check("a point at infinity is skipped, the good one is kept", inf.state.shapes.size == 1 && nearP((inf.state.shapes.single() as PointS).p, q(2.0, 3.0)) && inf.skipped.isNotEmpty())
    }
    test("POINT, RAY and XLINE commands") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val p = zoomEng()
        p.submit("PO"); pick(p, 1.0, 2.0); pick(p, 3.0, 4.0)
        check("POINT: every tap makes a point and the command keeps going", p.doc.shapes.filterIsInstance<PointS>().map { it.p } == listOf(q(1.0, 2.0), q(3.0, 4.0)) && p.cmd != null)
        p.submit("U")
        check("POINT: U inside the command removes the last point only, the command goes on", p.doc.shapes.size == 1 && (p.doc.shapes[0] as PointS).p == q(1.0, 2.0) && p.cmd != null)
        pick(p, 5.0, 6.0)
        p.escape()
        check("POINT: Esc ends it, the points stay", p.cmd == null && p.doc.shapes.size == 2)
        p.undo()
        check("POINT: afterwards one undo takes back the whole command (like LINE)", p.doc.shapes.isEmpty())

        val r = zoomEng()
        r.submit("RAY"); pick(r, 0.0, 0.0); pick(r, 3.0, 4.0); pick(r, 0.0, 5.0)
        val rays = r.doc.shapes.filterIsInstance<RayS>()
        check("RAY: start, then each through point makes a ray from the start", rays.size == 2 && nearP(rays[0].d, q(0.6, 0.8)) && nearP(rays[1].d, q(0.0, 1.0)) && rays.all { it.o == q(0.0, 0.0) })
        check("RAY: ghost follows the cursor", (r.cmd!!.ghosts(q(5.0, 0.0)).single() as RayS).d == q(1.0, 0.0))
        r.submit("U")
        check("RAY: U removes the last ray", r.doc.shapes.filterIsInstance<RayS>().size == 1 && r.cmd != null)
        r.submit("U"); r.submit("U")
        check("RAY: U again removes the other ray, then forgets the start point (asks for it again)", r.doc.shapes.isEmpty() && r.prompt.contains("start point"), r.prompt)
        r.escape()

        val x = zoomEng()
        x.submit("XL"); pick(x, 1.0, 1.0); pick(x, 4.0, 5.0)
        check("XLINE: a point, then a through point", (x.doc.shapes.single() as XLineS).let { nearP(it.o, q(1.0, 1.0)) && nearP(it.d, q(0.6, 0.8)) })
        x.submit("U")
        check("XLINE: U removes it", x.doc.shapes.isEmpty() && x.cmd != null)
        x.submit("U")
        check("XLINE: U again forgets the first point, so the option chips are back", x.cmd!!.chips == listOf("Hor", "Ver", "Ang", "Bisect"), x.cmd!!.chips.toString())
        x.escape()
        val hh = zoomEng()
        hh.submit("XL"); hh.submit("H"); pick(hh, 2.0, 3.0); pick(hh, -4.0, 7.0)
        check("XLINE Hor: horizontal through each tap", hh.doc.shapes.filterIsInstance<XLineS>().map { it.o to it.d } == listOf(q(2.0, 3.0) to q(1.0, 0.0), q(-4.0, 7.0) to q(1.0, 0.0)))
        hh.escape()
        val vv = zoomEng()
        vv.submit("XL"); vv.submit("V"); pick(vv, 2.0, 3.0)
        check("XLINE Ver", (vv.doc.shapes.single() as XLineS).d == q(0.0, 1.0))
        vv.escape()
        val aa = zoomEng()
        aa.submit("XL"); aa.submit("A")
        check("XLINE Ang asks for the angle", aa.prompt.contains("angle"), aa.prompt)
        aa.submit("30"); pick(aa, 0.0, 0.0)
        check("XLINE Ang 30: direction (cos 30, sin 30)", (aa.doc.shapes.single() as XLineS).let { nearP(it.d, q(Math.cos(Math.PI / 6), Math.sin(Math.PI / 6)), 1e-12) })
        aa.escape()
        val bb = zoomEng()
        bb.submit("XL"); bb.submit("B"); pick(bb, 0.0, 0.0); pick(bb, 10.0, 0.0); pick(bb, 0.0, 10.0)
        check("XLINE Bisect of the 90 degree corner: 45 degrees through the vertex", (bb.doc.shapes.single() as XLineS).let { nearP(it.o, q(0.0, 0.0)) && nearP(it.d, q(Math.sqrt(0.5), Math.sqrt(0.5)), 1e-12) })
        pick(bb, 5.0, 5.0)
        check("XLINE Bisect: more second points, more bisectors", bb.doc.shapes.size == 2)
        pick(bb, -10.0, 0.0)
        check("XLINE Bisect: exactly opposite sides are refused with a message, nothing added", bb.doc.shapes.size == 2 && bb.history.last().contains("XLINE"), bb.history.last())
        bb.escape()
        check("XLINE chips offer the four options at the start only", XlineCmd(zoomEng()).chips == listOf("Hor", "Ver", "Ang", "Bisect"))

        val xe = XLineS(q(0.0, 0.0), q(1.0, 0.0), "0")
        val vert = line(0.0, -5.0, 0.0, 5.0)
        val t = zoomEng(xe, vert)
        t.submit("TR"); pick(t, 0.0, 3.0)
        val rest = t.doc.shapes.filterIsInstance<LineS>().single()
        check("TRIM: an xline is a cutting edge (the upper half of the line goes)", nearP(rest.a, q(0.0, -5.0)) && nearP(rest.b, q(0.0, 0.0), 1e-6), "${rest.a} ${rest.b}")
        pick(t, 20.0, 0.0)
        check("TRIM: the xline itself is refused with a message and stays", t.doc.shapes.filterIsInstance<XLineS>().size == 1 && t.history.last().contains("cannot be trimmed"), t.history.last())
        t.escape()
        val ex = zoomEng(RayS(q(0.0, 0.0), q(0.0, 1.0), "0"), line(-5.0, 2.0, -1.0, 2.0))
        ex.submit("EX"); pick(ex, -1.0, 2.0)
        check("EXTEND: a ray is a boundary - the line grows to x = 0", ex.doc.shapes.filterIsInstance<LineS>().single().let { nearP(it.b, q(0.0, 2.0), 1e-6) })
        ex.escape()
        val o = zoomEng(XLineS(q(0.0, 0.0), q(1.0, 0.0), "0"))
        o.offDist = 2.0
        o.submit("O"); o.enterKey(); pick(o, 5.0, 0.0); pick(o, 5.0, 9.0)
        check("OFFSET command on an xline: a second xline at y = 2", o.doc.shapes.filterIsInstance<XLineS>().size == 2 && o.doc.shapes.filterIsInstance<XLineS>().any { near(it.o.y, 2.0) })
        o.escape()
    }
    test("RAY / XLINE intersections agree with analytic line intersections (random)") {
        val rnd = java.util.Random(15)
        var bad = 0; var checked = 0
        for (k in 0 until 400) {
            fun r(s: Double) = (rnd.nextDouble() - 0.5) * s
            val o = PointD(r(200.0), r(200.0))
            val ang = rnd.nextDouble() * 2 * Math.PI
            val d = PointD(Math.cos(ang), Math.sin(ang))
            val a = PointD(r(200.0), r(200.0)); val b = PointD(r(200.0), r(200.0))
            if (a.dist(b) < 1.0) continue
            val ip = lineInter(o, d, a, b - a) ?: continue
            val ab = b - a
            val t = (ip - a).dot(ab) / ab.dot(ab)
            val along = (ip - o).dot(d)
            if (abs(t) < 1e-6 || abs(t - 1) < 1e-6 || abs(along) < 1e-6) continue
            checked++
            val seg = SegC(a, b)
            val hx = intersect(curvesOf(XLineS(o, d, "0")).single(), seg)
            val hr = intersect(curvesOf(RayS(o, d, "0")).single(), seg)
            val inSeg = t in 0.0..1.0
            val okX = if (inSeg) hx.size == 1 && hx[0].dist(ip) < 1e-6 else hx.isEmpty()
            val okR = if (inSeg && along > 0) hr.size == 1 && hr[0].dist(ip) < 1e-6 else hr.isEmpty()
            if (!okX || !okR) bad++
        }
        check("400 random cases: xline and ray hit exactly where the analytic intersection says (ray only ahead)", bad == 0 && checked > 300, "bad=$bad checked=$checked")
    }
    test("ELLIPSE: maths") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val e = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.0, 0.0, "0")
        val f = ellFrame(e)
        check("axes: P(0) = (5,0), P(pi/2) = (0,3)", nearP(f.point(0.0), q(5.0, 0.0)) && nearP(f.point(Math.PI / 2), q(0.0, 3.0)) && near(f.B, 3.0))
        val v = EllipseS(q(0.0, 0.0), q(0.0, 5.0), 0.6, 0.0, 0.0, "0")
        check("a vertical major axis: P(0) = (0,5), P(pi/2) = (-3,0)", nearP(ellFrame(v).point(0.0), q(0.0, 5.0)) && nearP(ellFrame(v).point(Math.PI / 2), q(-3.0, 0.0)))
        check("a full ellipse is recognised however it is stored", e.isFull() && e.copy(t0 = 1.0, t1 = 1.0).isFull() && e.copy(t0 = 0.0, t1 = TAU).isFull() && !e.copy(t0 = 0.0, t1 = 3.0).isFull())
        check("length of the 5x3 ellipse (independent value 25.526998863399992)", near(ellipseLength(e), 25.526998863399992, 1e-9), ellipseLength(e).toString())
        check("quarter arc 6.381749715849435 and arc t=1..2.5 7.016423081276353", near(ellipseLength(e.copy(t0 = 0.0, t1 = Math.PI / 2)), 6.381749715849435, 1e-9) && near(ellipseLength(e.copy(t0 = 1.0, t1 = 2.5)), 7.016423081276353, 1e-9))
        check("a circle: length 4*pi, area 4*pi", near(ellipseLength(EllipseS(q(1.0, 1.0), q(2.0, 0.0), 1.0, 0.0, 0.0, "0")), 4 * Math.PI, 1e-10) && near(ellipseArea(EllipseS(q(1.0, 1.0), q(2.0, 0.0), 1.0, 0.0, 0.0, "0"))!!, 4 * Math.PI, 1e-10))
        check("area of 5x3 = 15 pi; an arc has none", near(ellipseArea(e)!!, 15 * Math.PI, 1e-10) && ellipseArea(e.copy(t0 = 0.0, t1 = 1.0)) == null && Measure.area(e) != null && Measure.area(e.copy(t0 = 0.0, t1 = 1.0)) == null)
        // exact bounding box vs a dense sample, for a tilted ellipse and arcs
        val tilt = EllipseS(q(3.0, -2.0), q(5.0 * Math.cos(0.5), 5.0 * Math.sin(0.5)), 0.6, 0.0, 0.0, "0")
        for (ee in listOf(tilt, tilt.copy(t0 = 0.3, t1 = 2.0), tilt.copy(t0 = 4.0, t1 = 1.0))) {
            val fr = ellFrame(ee); val sw = ee.sweep()
            val pts = (0..200000).map { fr.point(ee.t0 + sw * it / 200000) }
            val b = bboxOf(ee)
            check("exact box of a tilted ellipse / arc matches a dense sample", near(b.x0, pts.minOf { it.x }, 1e-8) && near(b.x1, pts.maxOf { it.x }, 1e-8) && near(b.y0, pts.minOf { it.y }, 1e-8) && near(b.y1, pts.maxOf { it.y }, 1e-8), b.toString())
        }
        check("nearest point: outside on the major axis, outside above, inside the centre", nearP(nearestOn(curvesOf(e).single(), q(8.0, 0.0)), q(5.0, 0.0), 1e-7) && nearP(nearestOn(curvesOf(e).single(), q(0.0, 10.0)), q(0.0, 3.0), 1e-7) && near(hitDist(e, q(0.0, 0.0)), 3.0, 1e-7))
        val arc = e.copy(t0 = 0.0, t1 = Math.PI / 2)
        check("nearest on an arc beyond its end is the end point", nearP(nearestOn(curvesOf(arc).single(), q(-9.0, -9.0)), q(5.0, 0.0), 1e-6) || nearP(nearestOn(curvesOf(arc).single(), q(-9.0, -9.0)), q(0.0, 3.0), 1e-6))
        check("nearest on an arc from the fourth quadrant is the start point (5,0)", nearP(nearestOn(curvesOf(arc).single(), q(9.0, -9.0)), q(5.0, 0.0), 1e-6))
        val rnd = java.util.Random(16)
        var badN = 0
        for (k in 0 until 200) {
            val ee = EllipseS(q(rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10), q((rnd.nextDouble() * 2 - 1) * 8 + 0.5, (rnd.nextDouble() * 2 - 1) * 8), 0.1 + 0.9 * rnd.nextDouble(), 0.0, 0.0, "0")
            val p = q(rnd.nextDouble() * 40 - 20, rnd.nextDouble() * 40 - 20)
            val fr = ellFrame(ee)
            val brute = (0 until 100000).minOf { fr.point(TAU * it / 100000).dist(p) }
            if (abs(hitDist(ee, p) - brute) > 1e-5) badN++
        }
        check("200 random ellipses / points: nearest distance equals a 100000-point brute force", badN == 0, "bad=$badN")
        val sampled = (0 until 200).count { k ->
            val ee = EllipseS(q(0.0, 0.0), q(2.0 + k * 0.05, 0.0), 0.05 + 0.0045 * k, 0.0, 0.0, "0")
            val fr = ellFrame(ee)
            var s = 0.0; val n = 200000
            var prev = fr.point(0.0)
            for (i in 1..n) { val pp = fr.point(TAU * i / n); s += pp.dist(prev); prev = pp }
            abs(s - ellipseLength(ee)) < 1e-6 * s
        }
        check("200 ellipses of every elongation: Simpson length equals a 200000-chord polyline", sampled == 200, "ok=$sampled")
    }
    test("ELLIPSE: intersections") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val e = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.0, 0.0, "0")
        val ec = curvesOf(e).single()
        fun xs(c: Curve) = intersect(ec, c).sortedWith(compareBy({ it.x }, { it.y }))
        val h = xs(SegC(q(-9.0, 0.0), q(9.0, 0.0)))
        check("the x axis cuts it at (-5,0) and (5,0)", h.size == 2 && nearP(h[0], q(-5.0, 0.0), 1e-9) && nearP(h[1], q(5.0, 0.0), 1e-9), h.toString())
        val vtx = xs(SegC(q(3.0, -9.0), q(3.0, 9.0)))
        check("x = 3 cuts it at (3, +-2.4)", vtx.size == 2 && nearP(vtx[0], q(3.0, -2.4), 1e-9) && nearP(vtx[1], q(3.0, 2.4), 1e-9), vtx.toString())
        check("x = 5 touches it once, x = 6 misses", xs(SegC(q(5.0, -9.0), q(5.0, 9.0))).let { it.size == 1 && nearP(it[0], q(5.0, 0.0), 1e-6) } && xs(SegC(q(6.0, -9.0), q(6.0, 9.0))).isEmpty())
        check("a segment that stops at the centre meets it once", xs(SegC(q(0.0, -10.0), q(0.0, 0.0))).let { it.size == 1 && nearP(it[0], q(0.0, -3.0), 1e-9) })
        check("a segment wholly inside meets nothing", xs(SegC(q(-1.0, 0.0), q(1.0, 0.0))).isEmpty())
        val xl = intersect(curvesOf(XLineS(q(100.0, 1.0), q(1.0, 0.0), "0")).single(), ec).sortedBy { it.x }
        check("an xline y = 1 (base point far away, 1e7 long) cuts at x = +-4.714045207910317", xl.size == 2 && near(xl[0].x, -4.714045207910317, 1e-6) && near(xl[1].x, 4.714045207910317, 1e-6) && near(xl[0].y, 1.0, 1e-6))
        val q1 = e.copy(t0 = 0.0, t1 = Math.PI / 2)
        val ar = intersect(curvesOf(q1).single(), SegC(q(3.0, -9.0), q(3.0, 9.0)))
        check("the first-quadrant arc is cut only at (3, 2.4)", ar.size == 1 && nearP(ar[0], q(3.0, 2.4), 1e-9), ar.toString())
        val c4 = xs(CircC(q(0.0, 0.0), 4.0))
        check("circle r = 4: four points x = +-3.307189138830738, y = +-2.25", c4.size == 4 && c4.all { near(abs(it.x), 3.307189138830738, 1e-9) && near(abs(it.y), 2.25, 1e-9) }, c4.toString())
        val c3 = xs(CircC(q(0.0, 0.0), 3.0))
        check("circle r = 3 touches at (0, +-3): found although the sign never changes", c3.size == 2 && c3.all { near(it.x, 0.0, 1e-6) && near(abs(it.y), 3.0, 1e-9) }, c3.toString())
        val c5 = xs(CircC(q(0.0, 0.0), 5.0))
        check("circle r = 5 touches at (+-5, 0)", c5.size == 2 && c5.all { near(abs(it.x), 5.0, 1e-9) && near(it.y, 0.0, 1e-6) }, c5.toString())
        check("a far circle misses; a tiny circle inside misses", xs(CircC(q(30.0, 0.0), 4.0)).isEmpty() && xs(CircC(q(0.0, 0.0), 1.0)).isEmpty())
        check("an arc of the circle restricts the hits to the first quadrant: (3.307..., 2.25)", intersect(curvesOf(q1).single(), ArcC(q(0.0, 0.0), 4.0, 0.0, Math.PI / 2)).let { it.size == 1 && nearP(it[0], q(3.307189138830738, 2.25), 1e-9) })
        val e2 = EllipseS(q(0.0, 0.0), q(0.0, 5.0), 0.6, 0.0, 0.0, "0")
        val ee = intersect(ec, curvesOf(e2).single())
        check("two crossed ellipses (5x3 and 3x5): four points |x| = |y| = 2.5724787771376323", ee.size == 4 && ee.all { near(abs(it.x), 2.5724787771376323, 1e-9) && near(abs(abs(it.x) - abs(it.y)), 0.0, 1e-9) }, ee.toString())
        val rnd = java.util.Random(17)
        var bad = 0; var tested = 0
        for (k in 0 until 300) {
            val el = EllipseS(q(rnd.nextDouble() * 10 - 5, rnd.nextDouble() * 10 - 5), q((rnd.nextDouble() * 2 - 1) * 6 + 0.3, (rnd.nextDouble() * 2 - 1) * 6), 0.15 + 0.85 * rnd.nextDouble(), 0.0, 0.0, "0")
            val a = q(rnd.nextDouble() * 24 - 12, rnd.nextDouble() * 24 - 12); val b = q(rnd.nextDouble() * 24 - 12, rnd.nextDouble() * 24 - 12)
            if (a.dist(b) < 2.0) continue
            val fr = ellFrame(el)
            // independent count: sign changes of the line's signed distance along the ellipse, hits kept only if they lie inside the segment
            val ab = b - a; val nrm = PointD(-ab.y, ab.x).unit()
            val n = 20000
            var expect = 0; var risky = false
            var prev = fr.point(0.0)
            for (i in 1..n) {
                val cur2 = fr.point(TAU * i / n)
                val s0 = (prev - a).dot(nrm); val s1 = (cur2 - a).dot(nrm)
                if (abs(s0) < 1e-3 || abs(s1) < 1e-3) risky = true
                if (s0 * s1 < 0) { val tt = s0 / (s0 - s1); val pp = prev + (cur2 - prev) * tt; val u = (pp - a).dot(ab) / ab.dot(ab); if (u in 0.0..1.0) expect++; if (abs(u) < 1e-3 || abs(u - 1) < 1e-3) risky = true }
                prev = cur2
            }
            if (risky) continue
            tested++
            val got = intersect(curvesOf(el).single(), SegC(a, b))
            val onBoth = got.all { p -> abs(fr.local(p).let { Math.hypot(it.x, it.y) } - 1) < 1e-9 && distTo(SegC(a, b), p) < 1e-9 }
            if (got.size != expect || !onBoth) bad++
        }
        check("300 random ellipse / segment pairs: hit count equals the independent sign-change count and every hit lies on both", bad == 0 && tested > 100, "bad=$bad tested=$tested")
        var bad2 = 0; var tested2 = 0
        for (k in 0 until 300) {
            val el = EllipseS(q(rnd.nextDouble() * 6 - 3, rnd.nextDouble() * 6 - 3), q((rnd.nextDouble() * 2 - 1) * 6 + 0.3, (rnd.nextDouble() * 2 - 1) * 6), 0.15 + 0.85 * rnd.nextDouble(), 0.0, 0.0, "0")
            val cc = CircC(q(rnd.nextDouble() * 12 - 6, rnd.nextDouble() * 12 - 6), 0.5 + rnd.nextDouble() * 7)
            val fr = ellFrame(el)
            var expect = 0; var risky = false
            val n = 40000
            var prev = fr.point(0.0).dist(cc.c) - cc.r
            for (i in 1..n) { val cur2 = fr.point(TAU * i / n).dist(cc.c) - cc.r; if (abs(cur2) < 1e-3) risky = true; if (prev * cur2 < 0) expect++; prev = cur2 }
            if (risky) continue
            tested2++
            val got = intersect(curvesOf(el).single(), cc)
            val onBoth = got.all { p -> abs(fr.local(p).let { Math.hypot(it.x, it.y) } - 1) < 1e-9 && abs(p.dist(cc.c) - cc.r) < 1e-9 }
            if (got.size != expect || !onBoth) bad2++
        }
        check("300 random ellipse / circle pairs: hit count equals the independent count and every hit lies on both", bad2 == 0 && tested2 > 100, "bad=$bad2 tested=$tested2")
    }
    test("ELLIPSE: tangent contact is found even between scan samples") {
        fun q(a: Double, b: Double) = PointD(a, b)
        // the same full ellipse, but sampled from t0 = 0.123, so the touch points (t = pi/2 and 0) are NOT sample points
        val e = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.123, 0.123, "0")
        val ec = curvesOf(e).single()
        val inner = intersect(ec, CircC(q(0.0, 0.0), 3.0)).sortedBy { it.y }
        check("circle r = 3 about the centre touches the minor vertices (0,-3) and (0,3)", inner.size == 2 && nearP(inner[0], q(0.0, -3.0), 1e-6) && nearP(inner[1], q(0.0, 3.0), 1e-6), inner.toString())
        val outer = intersect(ec, CircC(q(7.0, 0.0), 2.0))
        check("circle r = 2 at (7,0) touches the major vertex (5,0) from outside", outer.size == 1 && nearP(outer[0], q(5.0, 0.0), 1e-6), outer.toString())
        val rnd = java.util.Random(19)
        var bad = 0; var info = ""
        for (k in 0 until 200) {
            val el = EllipseS(q(rnd.nextDouble() * 10 - 5, rnd.nextDouble() * 10 - 5), q((rnd.nextDouble() * 2 - 1) * 6 + 0.3, (rnd.nextDouble() * 2 - 1) * 6), 0.2 + 0.8 * rnd.nextDouble(), 0.0, 0.0, "0")
            val tt = rnd.nextDouble() * TAU
            val fr = ellFrame(el)
            val pTouch = fr.point(tt)
            val nOut = (fr.u * (Math.cos(tt) / fr.A) + fr.v * (Math.sin(tt) / fr.B)).unit()
            val rad = 0.5 + rnd.nextDouble() * 6
            val circle = CircC(pTouch + nOut * rad, rad)                  // outside the ellipse, touching it at exactly one point
            val hits = intersect(curvesOf(el.copy(t0 = rnd.nextDouble() * TAU).let { it.copy(t1 = it.t0) }).single(), circle)
            if (hits.size != 1 || hits[0].dist(pTouch) > 1e-5) { bad++; if (info.isEmpty()) info = "k=$k ratio=${el.ratio} A=${fr.A} rad=$rad hits=${hits.size} " + hits.joinToString { "%.9f".format(it.dist(pTouch)) } }
        }
        check("200 random externally tangent circles: exactly one hit, at the touch point", bad == 0, "bad=$bad $info")
    }
    test("ELLIPSE: transforms, grips, selection, snaps, LIST, DXF") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val e = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.0, 0.0, "0")
        val rot = e.xf(Xform.rotate(q(0.0, 0.0), Math.PI / 2)) as EllipseS
        check("rotate 90: the major axis points up, the shape is the same", nearP(rot.a, q(0.0, 5.0)) && near(rot.ratio, 0.6) && nearP(ellFrame(rot).point(Math.PI / 2), q(-3.0, 0.0)))
        val big = e.xf(Xform.scale(q(0.0, 0.0), 2.0)) as EllipseS
        check("scale 2: 10 x 6", nearP(big.a, q(10.0, 0.0)) && near(ellFrame(big).B, 6.0) && near(ellipseLength(big), 2 * ellipseLength(e), 1e-8))
        val arc = e.copy(t0 = 0.0, t1 = Math.PI / 2)
        val m = arc.xf(Xform.mirror(q(0.0, 0.0), q(1.0, 0.0))) as EllipseS
        check("mirror an arc about the x axis: it now runs (0,-3) -> (5,0), counter-clockwise", nearP(m.startPoint(), q(0.0, -3.0), 1e-9) && nearP(m.endPoint(), q(5.0, 0.0), 1e-9) && near(m.sweep(), Math.PI / 2, 1e-9))
        val rnd = java.util.Random(18)
        var bad = 0
        for (k in 0 until 300) {
            val el = EllipseS(q(rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10), q((rnd.nextDouble() * 2 - 1) * 6 + 0.3, (rnd.nextDouble() * 2 - 1) * 6), 0.1 + 0.9 * rnd.nextDouble(), rnd.nextDouble() * TAU, rnd.nextDouble() * TAU, "0")
            val base = Xform.rotate(q(rnd.nextDouble() * 5, rnd.nextDouble() * 5), rnd.nextDouble() * TAU)
            val t = when (k % 4) { 0 -> base; 1 -> Xform.mirror(q(0.0, 0.0), q(rnd.nextDouble() + 0.1, rnd.nextDouble() - 0.5)); 2 -> Xform.scale(q(1.0, 1.0), 0.3 + rnd.nextDouble() * 3); else -> Xform.translate(5.0, -3.0) }
            val ne = el.xf(t) as EllipseS
            val fr = ellFrame(el); val sw = el.sweep()
            val nc = curvesOf(ne).single()
            val onArc = (0..6).all { i -> distTo(nc, t.ap(fr.point(el.t0 + sw * i / 6))) < 1e-8 * Math.max(1.0, t.k * 10) }
            val ends = if (t.det < 0) nearP(ne.startPoint(), t.ap(el.endPoint()), 1e-8 * t.k * 10) && nearP(ne.endPoint(), t.ap(el.startPoint()), 1e-8 * t.k * 10)
                       else nearP(ne.startPoint(), t.ap(el.startPoint()), 1e-8 * t.k * 10) && nearP(ne.endPoint(), t.ap(el.endPoint()), 1e-8 * t.k * 10)
            if (!onArc || !ends || near(ne.sweep(), sw, 1e-8).not()) bad++
        }
        check("300 random arcs under random rotate / mirror / scale / translate: points, ends and sweep follow the transform", bad == 0, "bad=$bad")
        check("grips: 3 for an ellipse, 5 for an arc", gripPoints(e).size == 3 && gripPoints(arc).size == 5 && gripPoints(e)[1] == q(5.0, 0.0) && nearP(gripPoints(e)[2], q(0.0, 3.0)))
        check("grip 1 sets the major axis (ratio kept): (8,0) -> 8 x 4.8", (applyGrip(e, 1, q(8.0, 0.0)) as EllipseS).let { nearP(it.a, q(8.0, 0.0)) && near(ellFrame(it).B, 4.8) })
        check("grip 2 sets the ratio: (0,2) -> 0.4, and a far pull stops at 1", near((applyGrip(e, 2, q(0.0, 2.0)) as EllipseS).ratio, 0.4) && near((applyGrip(e, 2, q(0.0, 50.0)) as EllipseS).ratio, 1.0))
        check("grips 3 / 4 move the arc ends to the parameter under the tap", (applyGrip(arc, 4, q(-5.0, 0.0)) as EllipseS).let { near(it.t1, Math.PI, 1e-9) } && (applyGrip(arc, 3, q(0.0, -3.0)) as EllipseS).let { near(it.t0, 3 * Math.PI / 2, 1e-9) })
        check("grip 0 moves the centre", (applyGrip(e, 0, q(4.0, 4.0)) as EllipseS).c == q(4.0, 4.0))
        check("stretch moves the centre only when it is in the window", (stretchShape(e, Box(-1.0, -1.0, 1.0, 1.0), q(2.0, 0.0)) as EllipseS).c == q(2.0, 0.0) && (stretchShape(e, Box(4.0, 4.0, 6.0, 6.0), q(2.0, 0.0)) as EllipseS).c == q(0.0, 0.0))
        check("offset is refused", offsetShape(e, 1.0, q(9.0, 9.0)) == null)
        check("types", typeOf(e) == TypeFilter.ELLIPSE && TypeFilter.parse("el") == TypeFilter.ELLIPSE && TypeFilter.parse("ellipse") == TypeFilter.ELLIPSE)
        val all = SnapType.values().toSet()
        check("snap: centre, and the axis ends as quadrants", findOsnap(q(0.1, 0.1), 0.5, listOf(e), all, null)?.let { it.type == SnapType.CEN } == true && findOsnap(q(5.1, 0.1), 0.5, listOf(e), setOf(SnapType.QUA), null)?.let { nearP(it.p, q(5.0, 0.0)) } == true && findOsnap(q(0.1, 3.1), 0.5, listOf(e), setOf(SnapType.QUA), null)?.let { nearP(it.p, q(0.0, 3.0)) } == true)
        check("snap: an arc offers its ends and midpoint; a full ellipse does not", findOsnap(q(5.1, 0.1), 0.5, listOf(arc), setOf(SnapType.END), null)?.let { nearP(it.p, q(5.0, 0.0)) } == true && findOsnap(q(5.1, 0.1), 0.5, listOf(e), setOf(SnapType.END), null) == null && findOsnap(ellFrame(arc).point(Math.PI / 4).let { q(it.x + 0.05, it.y + 0.05) }, 0.5, listOf(arc), setOf(SnapType.MID), null)?.let { nearP(it.p, ellFrame(arc).point(Math.PI / 4), 1e-9) } == true)
        check("snap: intersection with a line", findOsnap(q(3.05, 2.45), 0.5, listOf(e, LineS(q(3.0, -9.0), q(3.0, 9.0), "0")), setOf(SnapType.INT), null)?.let { nearP(it.p, q(3.0, 2.4), 1e-9) } == true)
        check("snap: nearest on the curve", findOsnap(q(8.0, 0.0), 4.0, listOf(e), setOf(SnapType.NEA), null)?.let { nearP(it.p, q(5.0, 0.0), 1e-6) } == true)
        val d = Measure.describe(e)
        check("LIST of an ellipse", d.startsWith("ELLIPSE") && d.contains("Major radius = 5") && d.contains("Minor radius = 3") && d.contains("Area = 47.1"), d)
        val da = Measure.describe(arc)
        check("LIST of an elliptical arc lists its ends and has no area", da.startsWith("ELLIPSE ARC") && da.contains("Start point") && da.contains("End point") && !da.contains("Area"), da)
        check("length for the measuring tools", near(Measure.length(e)!!, 25.526998863399992, 1e-9))
        // DXF
        val tilt = EllipseS(q(1.5, -2.5), q(3.0, 4.0), 0.4, 0.0, 0.0, "Walls", props = Props(color = 3))
        val tarc = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 1.0, 2.5, "0", props = Props(linetype = "Center"))
        val txt = Dxf.write(State(listOf(tilt, tarc), listOf(Layer("0"), Layer("Walls")), "0"))
        check("written as ELLIPSE with centre, major axis endpoint (relative), ratio, start and end parameter", txt.contains("\nELLIPSE\n") && txt.contains("\n40\n0.4") && txt.contains("\n41\n1.000000000000\n") && txt.contains("\n42\n2.500000000000\n"), "")
        val res = DxfReader.parse(txt)
        val rs = res.state.shapes.filterIsInstance<EllipseS>()
        check("round trip: nothing skipped, two ellipses", res.skipped.isEmpty() && rs.size == 2, res.skipped.toString())
        val r1 = rs.first { it.layer == "Walls" }; val r2 = rs.first { it.layer == "0" }
        check("full ellipse survives (centre, axis, ratio, colour, full)", nearP(r1.c, q(1.5, -2.5)) && nearP(r1.a, q(3.0, 4.0)) && near(r1.ratio, 0.4) && r1.props.color == 3 && r1.isFull(), "${r1.c} ${r1.a} ${r1.ratio} ${r1.props} ${r1.t0} ${r1.t1}")
        check("arc survives (parameters 1.0 .. 2.5, linetype)", near(r2.t0, 1.0, 1e-9) && near(r2.t1, 2.5, 1e-9) && r2.props.linetype == "Center" && !r2.isFull())
        fun doc(body: String) = "0\nSECTION\n2\nENTITIES\n" + body + "0\nENDSEC\n0\nEOF\n"
        fun ell(ratio: String, ax: String = "5", s0: String = "0", s1: String = "6.283185307179586") = doc("0\nELLIPSE\n8\n0\n10\n0\n20\n0\n11\n$ax\n21\n0\n40\n$ratio\n41\n$s0\n42\n$s1\n")
        check("ratio 0, negative, above 1, NaN, a zero axis: all skipped and reported", listOf(ell("0"), ell("-0.5"), ell("1.5"), ell("NaN"), ell("0.5", "0")).all { val r = DxfReader.parse(it); r.state.shapes.isEmpty() && r.skipped.keys.any { k -> k.contains("ELLIPSE") } })
        check("2*pi written with only 6 decimals (other programs) still means a full ellipse", (DxfReader.parse(ell("0.5", "5", "0", "6.283185")).state.shapes.single() as EllipseS).isFull() && !(DxfReader.parse(ell("0.5", "5", "0", "6.28")).state.shapes.single() as EllipseS).isFull())
        check("start = end, and 0 .. 2*pi: both full", listOf(ell("0.5", "5", "1", "1"), ell("0.5")).all { (DxfReader.parse(it).state.shapes.single() as EllipseS).isFull() })
        check("a missing ratio / parameters means a circle-like full ellipse of ratio 1", (DxfReader.parse(doc("0\nELLIPSE\n8\n0\n10\n0\n20\n0\n11\n5\n21\n0\n")).state.shapes.single() as EllipseS).let { near(it.ratio, 1.0) && it.isFull() })
    }
    test("ELLIPSE: command, TRIM and refusals") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val c = zoomEng()
        c.submit("EL"); pick(c, -5.0, 0.0); pick(c, 5.0, 0.0)
        check("ELLIPSE: after the axis the prompt asks for the other radius", c.prompt.contains("other axis"), c.prompt)
        pick(c, 0.0, 3.0)
        val e1 = c.doc.shapes.single() as EllipseS
        check("ELLIPSE by axis endpoints (-5,0) (5,0) and a tap at (0,3): centre origin, 5 x 3", nearP(e1.c, q(0.0, 0.0)) && nearP(e1.a, q(5.0, 0.0)) && near(e1.ratio, 0.6) && e1.isFull() && c.cmd == null)
        val c2 = zoomEng()
        c2.submit("EL"); c2.submit("C"); pick(c2, 1.0, 1.0); pick(c2, 6.0, 1.0); pick(c2, 1.0, 4.0)
        check("ELLIPSE Center: centre (1,1), axis end (6,1), tap (1,4)", (c2.doc.shapes.single() as EllipseS).let { nearP(it.c, q(1.0, 1.0)) && nearP(it.a, q(5.0, 0.0)) && near(it.ratio, 0.6) })
        val c3 = zoomEng()
        c3.submit("EL"); pick(c3, -5.0, 0.0); pick(c3, 5.0, 0.0); c3.submit("2")
        check("ELLIPSE: a typed distance sets the other radius (2 -> ratio 0.4)", near((c3.doc.shapes.single() as EllipseS).ratio, 0.4))
        val c4 = zoomEng()
        c4.submit("EL"); pick(c4, -3.0, 0.0); pick(c4, 3.0, 0.0); pick(c4, 0.0, 5.0)
        check("ELLIPSE: pulling the other radius past the first axis makes it the major axis (3 x 5 -> vertical, ratio 0.6)", (c4.doc.shapes.single() as EllipseS).let { nearP(it.a, q(0.0, 5.0)) && near(it.ratio, 0.6) })
        val c5 = zoomEng()
        c5.submit("EL"); pick(c5, -5.0, 0.0); pick(c5, 5.0, 0.0); c5.submit("R"); c5.submit("95")
        check("ELLIPSE Rotation: 95 is refused with a message and the command waits", c5.doc.shapes.isEmpty() && c5.cmd != null && c5.history.last().contains("0 and 89.9"), c5.history.last())
        c5.submit("60")
        check("ELLIPSE Rotation 60: ratio cos 60 = 0.5", near((c5.doc.shapes.single() as EllipseS).ratio, 0.5, 1e-12))
        val c6 = zoomEng()
        c6.submit("EL"); pick(c6, -5.0, 0.0); pick(c6, 5.0, 0.0); pick(c6, 2.0, 0.0)
        check("ELLIPSE: a tap on the axis (zero other radius) is refused, nothing is made", c6.doc.shapes.isEmpty() && c6.cmd != null && c6.history.last().contains("ELLIPSE"), c6.history.last())
        c6.submit("U")
        check("ELLIPSE: U steps back to the second axis endpoint, then to the first", c6.prompt.contains("other endpoint"), c6.prompt)
        c6.submit("U"); check("ELLIPSE: and again to the start", c6.prompt.contains("axis endpoint or [Center]"), c6.prompt)
        c6.escape()
        val gh = EllipseCmd(zoomEng()).also { it.point(q(-5.0, 0.0)); it.point(q(5.0, 0.0)) }.ghosts(q(0.0, 3.0))
        check("ELLIPSE: the ghost is the ellipse that a tap would make", (gh.single() as EllipseS).let { near(it.ratio, 0.6) })

        // TRIM
        val full = EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.0, 0.0, "0")
        val wall = LineS(q(0.0, -10.0), q(0.0, 10.0), "0")
        val t = zoomEng(full, wall)
        t.submit("TR"); pick(t, 5.0, 0.0)
        val half = t.doc.shapes.filterIsInstance<EllipseS>().single()
        check("TRIM a full ellipse at a wall: the half on the tapped side goes, the left half stays (arc (0,3) -> (0,-3))", !half.isFull() && nearP(half.startPoint(), q(0.0, 3.0), 1e-9) && nearP(half.endPoint(), q(0.0, -3.0), 1e-9) && near(ellipseLength(half), ellipseLength(full) / 2, 1e-8), "${half.startPoint()} ${half.endPoint()}")
        t.escape()
        val arc = full.copy(t0 = 0.0, t1 = Math.PI)
        val cut = LineS(q(3.0, -10.0), q(3.0, 10.0), "0")
        val ta = zoomEng(arc, cut)
        ta.submit("TR"); pick(ta, 5.0, 0.0)
        val rest = ta.doc.shapes.filterIsInstance<EllipseS>().single()
        check("TRIM an elliptical arc: the part before the cut (t < acos 0.6) goes, the rest stays", near(rest.t0, Math.acos(0.6), 1e-9) && near(rest.t1, Math.PI, 1e-9), "${rest.t0} ${rest.t1}")
        ta.escape()
        val tb = zoomEng(arc, cut)
        tb.submit("TR"); pick(tb, ellFrame(arc).point(2.0).x, ellFrame(arc).point(2.0).y)
        val rest2 = tb.doc.shapes.filterIsInstance<EllipseS>().single()
        check("TRIM the other side of the cut keeps t = 0 .. acos 0.6", near(rest2.t0, 0.0, 1e-9) && near(rest2.t1, Math.acos(0.6), 1e-9), "${rest2.t0} ${rest2.t1}")
        tb.escape()
        val tl = zoomEng(full, LineS(q(-10.0, 0.0), q(10.0, 0.0), "0"))
        tl.submit("TR"); pick(tl, 7.0, 0.0)
        check("an ellipse is a cutting edge: the line is cut at x = 5", tl.doc.shapes.filterIsInstance<LineS>().single().let { nearP(it.a, q(-10.0, 0.0)) && nearP(it.b, q(5.0, 0.0), 1e-9) })
        tl.escape()
        val ex = zoomEng(full)
        ex.submit("EX"); pick(ex, 5.0, 0.0)
        check("EXTEND of an ellipse is refused with a message", ex.doc.shapes.size == 1 && ex.history.last().contains("cannot be extended"), ex.history.last())
        ex.escape()
        val of = zoomEng(full)
        of.offDist = 1.0
        of.submit("O"); of.enterKey(); pick(of, 5.0, 0.0)
        check("OFFSET of an ellipse is refused with a message", of.doc.shapes.size == 1 && of.history.last().contains("not an ellipse"), of.history.last())
        of.escape()
        val fi = zoomEng(full, LineS(q(-9.0, -9.0), q(9.0, -9.0), "0"))
        fi.filletR = 1.0
        fi.submit("F"); pick(fi, 5.0, 0.0)
        check("FILLET refuses an ellipse", fi.doc.shapes.size == 2 && fi.history.last().isNotEmpty())
        fi.escape()
        val rot = zoomEng(full)
        rot.submit("RO"); pick(rot, 5.0, 0.0); rot.enterKey(); pick(rot, 0.0, 0.0); pick(rot, 0.0, 10.0)
        check("ROTATE through the command: the ellipse's major axis now points up", rot.doc.shapes.filterIsInstance<EllipseS>().single().let { nearP(it.a, q(0.0, 5.0), 1e-9) }, rot.doc.shapes.toString())
    }
    test("HATCH: pattern lines, area, containment") {
        fun q(a: Double, b: Double) = PointD(a, b)
        fun sq(x0: Double, y0: Double, x1: Double, y1: Double) = HatchLoop(listOf(q(x0, y0), q(x1, y0), q(x1, y1), q(x0, y1)), listOf(0.0, 0.0, 0.0, 0.0))
        fun total(l: List<SegC>) = l.sumOf { it.a.dist(it.b) }
        val ring = HatchS(listOf(sq(0.0, 0.0, 10.0, 10.0), sq(3.0, 3.0, 7.0, 7.0)), HATCH_LINES, 0.0, 1.0, q(0.0, 0.5), "0")
        val rl = hatchLines(ring)!!
        check("10x10 with a 4x4 hole, horizontal lines 1 apart (y = 0.5 .. 9.5): 6 full lines + 4 lines cut in two = 14 pieces, total length 84", rl.size == 14 && near(total(rl), 84.0, 1e-9), "${rl.size} ${total(rl)}")
        check("area is even-odd: 100 - 16 = 84", near(hatchArea(ring), 84.0, 1e-9))
        val nest = HatchS(listOf(sq(0.0, 0.0, 30.0, 30.0), sq(5.0, 5.0, 25.0, 25.0), sq(10.0, 10.0, 20.0, 20.0)), HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0")
        check("three nested squares: 900 - 400 + 100 = 600", near(hatchArea(nest), 600.0, 1e-9), hatchArea(nest).toString())
        check("containment is even-odd (ring yes, hole no, outside no)", hatchContains(ring, q(1.0, 1.0)) && !hatchContains(ring, q(5.0, 5.0)) && !hatchContains(ring, q(11.0, 5.0)) && hatchContains(nest, q(15.0, 15.0)) && !hatchContains(nest, q(7.0, 7.0)))
        val diamond = HatchS(listOf(HatchLoop(listOf(q(5.0, 0.0), q(0.0, 5.0), q(-5.0, 0.0), q(0.0, -5.0)), listOf(0.0, 0.0, 0.0, 0.0))), HATCH_LINES, 0.0, 1.0, q(0.0, 0.0), "0")
        val dl = hatchLines(diamond)!!
        check("horizontal lines through the vertices of a diamond (parity must survive): lengths 2*(5-|y|), total 50, nine lines", dl.size == 9 && near(total(dl), 50.0, 1e-9), "${dl.size} ${total(dl)}")
        val cross = hatchLines(diamond.copy(pattern = HATCH_CROSS))!!
        check("CROSS adds the perpendicular family (vertical lines give the same 50 again)", near(total(cross), 100.0, 1e-9), total(cross).toString())
        val circ = HatchS(hatchLoopsOf(CircleS(q(0.0, 0.0), 2.0, "0"))!!, HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0")
        check("a circle loop is two semicircle bulges: area 4*pi exactly, perimeter 4*pi", near(hatchArea(circ), 4 * Math.PI, 1e-12) && near(hatchPerimeter(circ), 4 * Math.PI, 1e-12))
        val holeC = HatchS(listOf(sq(-5.0, -5.0, 5.0, 5.0)) + hatchLoopsOf(CircleS(q(0.0, 0.0), 2.0, "0"))!!, HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0")
        check("square with a round hole: 100 - 4*pi", near(hatchArea(holeC), 100 - 4 * Math.PI, 1e-12))
        check("a spacing so small the lines would exceed the limit gives null; a solid has no lines", hatchLines(ring.copy(spacing = 0.0001)) == null && hatchLines(nest)!!.isEmpty())
        check("hit distance: inside is 'tol' away, outside is the outline distance (+ half tol)", near(hatchHitDist(ring, q(1.0, 1.0), 0.2), 0.198, 1e-9) && near(hatchHitDist(ring, q(11.0, 5.0), 0.2), 1.1, 1e-9))
        check("bounding box; crossing window inside the region counts; a window beside it does not", bboxOf(ring) == Box(0.0, 0.0, 10.0, 10.0) && crossesBox(ring, Box(1.0, 1.0, 2.0, 2.0)) && !crossesBox(ring, Box(20.0, 20.0, 30.0, 30.0)) && crossesBox(ring, Box(9.0, 4.0, 12.0, 6.0)) && insideBox(ring, Box(-1.0, -1.0, 11.0, 11.0)))
        check("a hatch offers no snaps and is no cutting edge", curvesOf(ring).isEmpty() && findOsnap(q(0.1, 0.1), 0.5, listOf(ring), SnapType.values().toSet(), null) == null)
        check("types", typeOf(ring) == TypeFilter.HATCH && TypeFilter.parse("ha") == TypeFilter.HATCH)
        // a hatch moved / rotated / mirrored / scaled is the same picture: the pattern lines move with it, so their total length scales by k
        val rnd = java.util.Random(21)
        var bad = 0
        for (k in 0 until 200) {
            val n = 3 + rnd.nextInt(7)
            val R = 3 + rnd.nextDouble() * 10
            val c0 = q(rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10)
            val rot0 = rnd.nextDouble() * TAU
            val outer = HatchLoop(List(n) { q(c0.x + R * Math.cos(rot0 + TAU * it / n), c0.y + R * Math.sin(rot0 + TAU * it / n)) }, List(n) { 0.0 })
            val inner = HatchLoop(List(n) { q(c0.x + 0.4 * R * Math.cos(rot0 + TAU * it / n), c0.y + 0.4 * R * Math.sin(rot0 + TAU * it / n)) }, List(n) { 0.0 })
            val h = HatchS(listOf(outer, inner), if (k % 3 == 0) HATCH_CROSS else HATCH_LINES, rnd.nextDouble() * Math.PI, 0.3 + rnd.nextDouble(), q(rnd.nextDouble() * 5, rnd.nextDouble() * 5), "0")
            val t = when (k % 4) { 0 -> Xform.rotate(q(rnd.nextDouble() * 5, rnd.nextDouble() * 5), rnd.nextDouble() * TAU); 1 -> Xform.mirror(q(0.0, 0.0), q(rnd.nextDouble() + 0.2, rnd.nextDouble() - 0.5)); 2 -> Xform.scale(q(1.0, -2.0), 0.5 + rnd.nextDouble() * 2); else -> Xform.translate(7.0, -4.0) }
            val l0 = total(hatchLines(h) ?: continue)
            val h2 = h.xf(t) as HatchS
            val l1 = total(hatchLines(h2) ?: continue)
            if (abs(l1 - t.k * l0) > 1e-7 * Math.max(1.0, l1) || abs(hatchArea(h2) - t.k * t.k * hatchArea(h)) > 1e-7 * Math.max(1.0, hatchArea(h2))) bad++
        }
        check("200 random hatches with a hole under random rotate / mirror / scale / translate: pattern length scales by k, area by k^2", bad == 0, "bad=$bad")
        val mir = HatchS(hatchLoopsOf(CircleS(q(3.0, 1.0), 2.0, "0"))!!, HATCH_LINES, 0.3, 1.0, q(0.0, 0.0), "0").xf(Xform.mirror(q(0.0, 0.0), q(1.0, 0.0))) as HatchS
        check("mirror keeps a circular loop a circle (bulges flip with the direction): area 4*pi", near(hatchArea(mir), 4 * Math.PI, 1e-12) && near(mir.angle, -0.3, 1e-12))
        check("stretch moves only the vertices in the window; the grip moves the whole hatch", (stretchShape(ring, Box(-1.0, -1.0, 1.0, 1.0), q(2.0, 0.0)) as HatchS).loops[0].pts[0] == q(2.0, 0.0) && (stretchShape(ring, Box(-1.0, -1.0, 1.0, 1.0), q(2.0, 0.0)) as HatchS).loops[0].pts[1] == q(10.0, 0.0) && (applyGrip(ring, 0, q(15.0, 5.0)) as HatchS).let { nearP(hatchBox(it).let { b -> q((b.x0 + b.x1) / 2, (b.y0 + b.y1) / 2) }, q(15.0, 5.0)) })
        check("offset is refused", offsetShape(ring, 1.0, q(20.0, 20.0)) == null)
        val d = Measure.describe(ring)
        check("LIST: pattern, angle, spacing, loops, area", d.startsWith("HATCH") && d.contains("LINES") && d.contains("Loops: 2") && d.contains("Area = 84"), d)
        check("area and length for the measuring tools", near(Measure.area(ring)!!, 84.0, 1e-9) && near(Measure.length(ring)!!, 56.0, 1e-9))
    }
    test("HATCH: boundary found from a tapped point") {
        fun q(a: Double, b: Double) = PointD(a, b)
        fun rect(x0: Double, y0: Double, x1: Double, y1: Double): List<Shape> = listOf(line(x0, y0, x1, y0), line(x1, y0, x1, y1), line(x1, y1, x0, y1), line(x0, y1, x0, y0))
        fun area(r: HatchBoundary) = hatchArea(HatchS(r.loops!!, HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0"))
        val r1 = findHatchBoundary(rect(0.0, 0.0, 10.0, 6.0), q(5.0, 3.0))
        check("four lines: one loop of four corners, area 60", r1.loops != null && r1.loops!!.size == 1 && r1.loops!![0].pts.toSet() == setOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 6.0), q(0.0, 6.0)) && near(area(r1), 60.0, 1e-9), r1.error ?: r1.loops!![0].pts.toString())
        check("outside: not enclosed", findHatchBoundary(rect(0.0, 0.0, 10.0, 6.0), q(20.0, 3.0)).let { it.loops == null && it.error!!.contains("not enclosed") })
        check("a gap in the outline: not enclosed", findHatchBoundary(rect(0.0, 0.0, 10.0, 6.0).drop(1), q(5.0, 3.0)).loops == null)
        check("an empty drawing and a tiny segment limit give clear errors", findHatchBoundary(emptyList(), q(0.0, 0.0)).error!!.contains("nothing to hatch") && findHatchBoundary(rect(0.0, 0.0, 10.0, 6.0), q(5.0, 3.0), maxSegs = 3).error!!.contains("too many"))
        val two = rect(0.0, 0.0, 10.0, 10.0) + rect(5.0, 5.0, 15.0, 15.0)
        val ov = findHatchBoundary(two, q(7.0, 7.0))
        check("two overlapping squares, tap in the overlap: the 5x5 corner, area 25", ov.loops != null && near(area(ov), 25.0, 1e-9) && ov.loops!![0].pts.size == 4, ov.error ?: area(ov).toString())
        val lA = findHatchBoundary(two, q(2.0, 2.0))
        check("tap in the first square only: the L shape with its six corners, area 75", lA.loops != null && lA.loops!![0].pts.size == 6 && near(area(lA), 75.0, 1e-9) && lA.loops!![0].pts.toSet() == setOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 5.0), q(5.0, 5.0), q(5.0, 10.0), q(0.0, 10.0)), lA.loops?.get(0)?.pts.toString())
        check("tap in the second square only: area 75", near(area(findHatchBoundary(two, q(13.0, 13.0))), 75.0, 1e-9))
        val spike = rect(0.0, 0.0, 10.0, 10.0) + line(0.0, 5.0, 5.0, 5.0)
        val sp = findHatchBoundary(spike, q(5.0, 8.0))
        check("a line dangling inside from the edge leaves no spike: four corners, area 100", sp.loops != null && sp.loops!![0].pts.size == 4 && near(area(sp), 100.0, 1e-9), sp.loops?.get(0)?.pts.toString())
        val chord = rect(0.0, 0.0, 10.0, 10.0) + line(0.0, 0.0, 10.0, 10.0)
        check("a diagonal splits the square: either half has area 50 and three corners", listOf(q(8.0, 2.0), q(2.0, 8.0)).all { findHatchBoundary(chord, it).let { r -> r.loops != null && r.loops!![0].pts.size == 3 && near(area(r), 50.0, 1e-9) } })
        val plus = rect(0.0, 0.0, 10.0, 10.0) + line(5.0, 0.0, 5.0, 10.0) + line(0.0, 5.0, 10.0, 5.0)
        check("a cross through the square: each quarter is 25", listOf(q(2.0, 2.0), q(8.0, 2.0), q(2.0, 8.0), q(8.0, 8.0)).all { near(area(findHatchBoundary(plus, it)), 25.0, 1e-9) })
        val overlap = listOf(line(0.0, 0.0, 7.0, 0.0), line(3.0, 0.0, 10.0, 0.0), line(10.0, 0.0, 10.0, 10.0), line(10.0, 10.0, 0.0, 10.0), line(0.0, 10.0, 0.0, 0.0))
        val ol = findHatchBoundary(overlap, q(5.0, 5.0))
        check("two lines overlapping along one edge: still four corners, area 100", ol.loops != null && ol.loops!![0].pts.size == 4 && near(area(ol), 100.0, 1e-9), ol.error ?: ol.loops!![0].pts.toString())
        val seg = findHatchBoundary(listOf(CircleS(q(0.0, 0.0), 5.0, "0"), line(3.0, -10.0, 3.0, 10.0)), q(4.0, 0.0))
        val segArea = 25 * Math.acos(0.6) - 3 * 4
        check("circle r=5 cut by x=3, tap in the small piece: the circular segment, area ${'$'}segArea", seg.loops != null && abs(area(seg) - segArea) < 2e-3 * segArea, seg.error ?: area(seg).toString())
        val island = findHatchBoundary(rect(-10.0, -10.0, 10.0, 10.0) + CircleS(q(0.0, 0.0), 3.0, "0"), q(8.0, 8.0))
        check("a circle inside a square: the square plus the circle as an island, area 400 - 9*pi", island.loops != null && island.loops!!.size == 2 && abs(area(island) - (400 - 9 * Math.PI)) < 1e-3 * 400, island.error ?: area(island).toString())
        val inside = findHatchBoundary(rect(-10.0, -10.0, 10.0, 10.0) + CircleS(q(0.0, 0.0), 3.0, "0"), q(0.0, 0.0))
        check("tap inside that circle: just the circle, area 9*pi", inside.loops != null && inside.loops!!.size == 1 && abs(area(inside) - 9 * Math.PI) < 1e-3 * 9 * Math.PI)
        val nested = rect(0.0, 0.0, 30.0, 30.0) + rect(5.0, 5.0, 25.0, 25.0) + rect(10.0, 10.0, 20.0, 20.0)
        val ringHit = findHatchBoundary(nested, q(2.0, 2.0))
        check("three nested squares, tap in the outer ring: outer + the middle square as the island (the inner one is not re-hatched), area 500", ringHit.loops != null && ringHit.loops!!.size == 2 && near(area(ringHit), 500.0, 1e-9), ringHit.error ?: area(ringHit).toString())
        check("tap in the middle ring (7,7): middle + inner as the island, area 400 - 100 = 300", findHatchBoundary(nested, q(7.0, 7.0)).let { it.loops != null && it.loops!!.size == 2 && near(area(it), 300.0, 1e-9) })
        check("tap in the innermost: one loop, area 100", findHatchBoundary(nested, q(15.0, 15.0)).let { it.loops!!.size == 1 && near(area(it), 100.0, 1e-9) })
        val ell = findHatchBoundary(listOf(EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.0, 0.0, "0")), q(1.0, 1.0))
        check("an ellipse: area 15*pi within the flattening tolerance", ell.loops != null && abs(area(ell) - 15 * Math.PI) < 1e-3 * 15 * Math.PI)
        val stadium = PolyS(listOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 4.0), q(0.0, 4.0)), true, "0", bulges = listOf(0.0, 1.0, 0.0, 1.0))
        val sd = findHatchBoundary(listOf(stadium), q(5.0, 2.0))
        check("a polyline with arcs: area 40 + 4*pi", sd.loops != null && abs(area(sd) - (40 + 4 * Math.PI)) < 1e-3 * 52, sd.error ?: area(sd).toString())
        val arcs = findHatchBoundary(listOf(ArcS(q(0.0, 0.0), 5.0, 0.0, Math.PI, "0"), line(-5.0, 0.0, 5.0, 0.0)), q(0.0, 2.0))
        check("a half-circle arc closed by its chord: area 25*pi/2", arcs.loops != null && abs(area(arcs) - 25 * Math.PI / 2) < 1e-3 * 40, arcs.error ?: area(arcs).toString())
        val lineHatch = HatchS(r1.loops!!, HATCH_LINES, Math.PI / 4, 1.0, q(0.0, 0.0), "0")
        check("a hatch made from a found boundary draws lines", hatchLines(lineHatch)!!.size > 8)
        // randomised: a grid of rectangles, tap in each cell -> the cell's area (stress for splitting, nodes and the face walk)
        val rnd = java.util.Random(22)
        var bad = 0
        for (k in 0 until 40) {
            val nx = 2 + rnd.nextInt(4); val ny = 2 + rnd.nextInt(4)
            val xs = (0..nx).map { it * 4.0 + (if (it in 1 until nx) rnd.nextDouble() - 0.5 else 0.0) }; val ys = (0..ny).map { it * 3.0 + (if (it in 1 until ny) rnd.nextDouble() - 0.5 else 0.0) }
            val shapes = ArrayList<Shape>()
            for (x in xs) shapes += line(x, ys.first(), x, ys.last())
            for (y in ys) shapes += line(xs.first(), y, xs.last(), y)
            shapes.shuffle(rnd)
            for (i in 0 until nx) for (j in 0 until ny) {
                val r = findHatchBoundary(shapes, q((xs[i] + xs[i + 1]) / 2, (ys[j] + ys[j + 1]) / 2))
                val want = (xs[i + 1] - xs[i]) * (ys[j + 1] - ys[j])
                if (r.loops == null || r.loops!!.size != 1 || r.loops!![0].pts.size != 4 || abs(area(r) - want) > 1e-9) bad++
            }
        }
        check("40 random grids of crossing lines (shuffled, T-junctions everywhere): every cell is found with 4 corners and its exact area", bad == 0, "bad=$bad")
    }
    test("HATCH: DXF") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val ring = HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 10.0), q(0.0, 10.0)), listOf(0.0, 0.0, 0.0, 0.0)), HatchLoop(listOf(q(3.0, 5.0), q(7.0, 5.0)), listOf(1.0, 1.0))), HATCH_CROSS, 0.5, 1.25, q(0.3, 0.7), "Walls", props = Props(color = 3))
        val solid = HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(4.0, 0.0), q(0.0, 3.0)), listOf(0.0, 0.0, 0.0))), HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0")
        val lines = HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(4.0, 0.0), q(0.0, 3.0)), listOf(0.0, 0.0, 0.0))), HATCH_LINES, Math.PI / 3, 2.0, q(1.0, 1.0), "0")
        val txt = Dxf.write(State(listOf(ring, solid, lines), listOf(Layer("0"), Layer("Walls")), "0"))
        check("written as HATCH with boundary paths, pattern and a definition line per family", txt.contains("\nHATCH\n5\n") && txt.contains("\n100\nAcDbEntity\n") && txt.contains("\n100\nAcDbHatch\n") && txt.contains("\n91\n2\n") && txt.contains("\n78\n2\n") && txt.contains("\n2\nSOLID\n"))
        val res = DxfReader.parse(txt)
        val hs = res.state.shapes.filterIsInstance<HatchS>()
        check("round trip: nothing skipped, three hatches", res.skipped.isEmpty() && hs.size == 3, res.skipped.toString())
        val a = hs.first { it.layer == "Walls" }
        check("cross hatch with a round hole: pattern, angle, spacing, origin, colour, area", a.pattern == HATCH_CROSS && near(a.angle, 0.5, 1e-9) && near(a.spacing, 1.25, 1e-9) && nearP(a.origin, q(0.3, 0.7), 1e-9) && a.props.color == 3 && near(hatchArea(a), hatchArea(ring), 1e-9) && a.loops.size == 2, "${a.pattern} ${a.angle} ${a.spacing} ${a.origin}")
        check("the island's bulges survive (two semicircles)", a.loops[1].bulges.all { near(it, 1.0, 1e-9) })
        check("solid survives; line hatch keeps its angle", hs.any { it.pattern == HATCH_SOLID && near(hatchArea(it), 6.0, 1e-9) } && hs.any { it.pattern == HATCH_LINES && near(it.angle, Math.PI / 3, 1e-9) && near(it.spacing, 2.0, 1e-9) })
        fun doc(body: String) = "0\nSECTION\n2\nENTITIES\n" + body + "0\nENDSEC\n0\nEOF\n"
        val head = "0\nHATCH\n8\n0\n10\n0\n20\n0\n30\n0\n210\n0\n220\n0\n230\n1\n2\nANSI31\n70\n0\n71\n0\n91\n1\n92\n1\n93\n4\n"
        val tail = "97\n0\n75\n0\n76\n1\n52\n0\n41\n1\n77\n0\n78\n1\n53\n45\n43\n0\n44\n0\n45\n-2.245\n46\n2.245\n79\n0\n98\n0\n"
        // an AutoCAD style hatch: boundary of edges (line, ARC, line, line) = 10x10 square plus a half disc of radius 5 on the right; the top line is stored reversed
        val edges = "72\n1\n10\n0\n20\n0\n11\n10\n21\n0\n" + "72\n2\n10\n10\n20\n5\n40\n5\n50\n270\n51\n90\n73\n1\n" + "72\n1\n10\n0\n20\n10\n11\n10\n21\n10\n" + "72\n1\n10\n0\n20\n10\n11\n0\n21\n0\n"
        val er = DxfReader.parse(doc(head.replace("93\n4\n", "93\n4\n") + edges + tail))
        val eh = er.state.shapes.filterIsInstance<HatchS>().singleOrNull()
        check("edge-type boundary (line, arc, reversed line, line) is chained into one loop of exact area 100 + 25*pi/2", eh != null && near(hatchArea(eh), 100 + 25 * Math.PI / 2, 1e-9), er.skipped.toString() + " " + (eh?.let { hatchArea(it) }))
        check("predefined pattern: the first line family gives angle 45 and spacing 3.175", eh != null && eh.pattern == HATCH_LINES && near(eh.angle, Math.PI / 4, 1e-9) && near(eh.spacing, 3.175, 1e-3), "${eh?.angle} ${eh?.spacing}")
        // the same shape, but the arc is stored clockwise from (10,10) down to (10,0): the chain must reverse it (its bulge changes sign)
        val edgesCw = "72\n1\n10\n0\n20\n0\n11\n10\n21\n0\n" + "72\n2\n10\n10\n20\n5\n40\n5\n50\n90\n51\n270\n73\n0\n" + "72\n1\n10\n0\n20\n10\n11\n10\n21\n10\n" + "72\n1\n10\n0\n20\n10\n11\n0\n21\n0\n"
        val ec = DxfReader.parse(doc(head + edgesCw + tail)).state.shapes.filterIsInstance<HatchS>().singleOrNull()
        check("the same boundary with the arc stored clockwise and reversed: still area 100 + 25*pi/2 (the half disc bulges outwards)", ec != null && near(hatchArea(ec), 100 + 25 * Math.PI / 2, 1e-9) && ec.loops[0].bulges.any { it > 0.99 }, ec?.loops?.get(0)?.bulges.toString())
        val fc = DxfReader.parse(doc("0\nHATCH\n8\n0\n2\nSOLID\n70\n1\n91\n1\n92\n1\n93\n1\n72\n2\n10\n0\n20\n0\n40\n3\n50\n0\n51\n360\n73\n1\n97\n0\n75\n0\n76\n1\n98\n0\n"))
        check("a full-circle edge becomes a circle loop (area 9*pi), solid", (fc.state.shapes.single() as HatchS).let { it.pattern == HATCH_SOLID && near(hatchArea(it), 9 * Math.PI, 1e-9) })
        val user = DxfReader.parse(doc("0\nHATCH\n8\n0\n2\n_USER\n70\n0\n91\n1\n92\n3\n72\n0\n73\n1\n93\n3\n10\n0\n20\n0\n10\n4\n20\n0\n10\n0\n20\n3\n97\n0\n75\n0\n76\n0\n52\n30\n41\n2\n77\n1\n78\n2\n53\n30\n43\n1\n44\n2\n45\n-1\n46\n1.7\n79\n0\n53\n120\n43\n1\n44\n2\n45\n-1.7\n46\n-1\n79\n0\n98\n0\n"))
        check("user-defined double hatch: cross, angle 30, spacing 2, origin (1,2)", (user.state.shapes.single() as HatchS).let { it.pattern == HATCH_CROSS && near(it.angle, Math.toRadians(30.0), 1e-9) && near(it.spacing, 2.0, 1e-9) && nearP(it.origin, q(1.0, 2.0), 1e-9) })
        val bads = listOf(
            "0\nHATCH\n8\n0\n2\nSOLID\n70\n1\n",                                            // no boundary data
            "0\nHATCH\n8\n0\n70\n1\n91\n0\n",                                                // no loops
            head.replace("91\n1", "91\n3") + "10\n0\n20\n0\n",                                 // cut off
            head.replace("93\n4", "93\n1") + "10\n0\n20\n0\n" + tail,                          // one-vertex path
            head + "10\n0\n20\n0\n10\nNaN\n20\n0\n10\n1\n20\n1\n10\n0\n20\n1\n" + tail, // NaN vertex
            "0\nHATCH\n8\n0\n2\nX\n70\n0\n91\n1\n92\n0\n93\n1\n72\n3\n10\n0\n20\n0\n",  // ellipse edge: not supported
            head + "10\n0\n20\n0\n10\n4\n20\n0\n10\n4\n20\n3\n10\n0\n20\n3\n97\n0\n75\n0\n76\n1\n52\n0\n41\n1\n77\n0\n78\n1\n53\n45\n43\n0\n44\n0\n45\n0\n46\n0\n79\n0\n98\n0\n")  // zero spacing
        val ok = bads.all { val r = DxfReader.parse(doc(it)); r.state.shapes.none { s -> s is HatchS } && r.skipped.isNotEmpty() }
        check("seven damaged hatches (no data, no loops, cut off, one vertex, NaN, ellipse edge, zero spacing): none becomes an object, each is reported", ok, bads.map { DxfReader.parse(doc(it)).let { r -> r.state.shapes.size to r.skipped.keys.toString() } }.toString())
    }
    test("HATCH: command") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val box = listOf(line(0.0, 0.0, 10.0, 0.0), line(10.0, 0.0, 10.0, 6.0), line(10.0, 6.0, 0.0, 6.0), line(0.0, 6.0, 0.0, 0.0))
        val c = zoomEng(*box.toTypedArray())
        c.submit("H")
        check("HATCH: the prompt names the settings", c.prompt.contains("Lines") && c.prompt.contains("spacing"), c.prompt)
        pick(c, 5.0, 3.0)
        val h = c.doc.shapes.filterIsInstance<HatchS>().single()
        check("a tap inside the rectangle makes a hatch with the current settings (lines, 45 degrees, spacing 5), area 60", h.pattern == HATCH_LINES && near(h.angle, Math.PI / 4, 1e-12) && near(h.spacing, 5.0) && near(hatchArea(h), 60.0, 1e-9) && c.cmd != null)
        pick(c, 50.0, 50.0)
        check("a tap outside any outline: a message, nothing added, the command goes on", c.doc.shapes.filterIsInstance<HatchS>().size == 1 && c.history.last().contains("not enclosed") && c.cmd != null, c.history.last())
        c.submit("U")
        check("U removes the last hatch", c.doc.shapes.none { it is HatchS } && c.cmd != null)
        c.submit("Solid"); pick(c, 5.0, 3.0)
        check("Solid: a solid hatch", (c.doc.shapes.filterIsInstance<HatchS>().single()).pattern == HATCH_SOLID && c.hatchPattern == HATCH_SOLID)
        c.submit("Cross"); c.submit("Angle")
        check("Angle asks for the angle", c.prompt.contains("angle"), c.prompt)
        c.submit("30"); c.submit("Spacing"); c.submit("-2")
        check("a negative spacing is refused with a message and still asks", c.history.last().contains("positive") && c.prompt.contains("distance between"), c.history.last())
        c.submit("2"); pick(c, 5.0, 3.0)
        val h2 = c.doc.shapes.filterIsInstance<HatchS>().last()
        check("Cross, 30 degrees, spacing 2 are remembered for the next hatch", h2.pattern == HATCH_CROSS && near(h2.angle, Math.toRadians(30.0), 1e-12) && near(h2.spacing, 2.0) && c.hatchAngle == 30.0)
        c.submit("Spacing"); c.submit("0.0001"); pick(c, 5.0, 3.0)
        check("a spacing that would need more than 20000 lines is refused with a message; no hatch added", c.doc.shapes.filterIsInstance<HatchS>().size == 2 && c.history.last().contains("too small"), c.history.last())
        c.escape()
        check("Esc ends the command, the hatches stay", c.cmd == null && c.doc.shapes.filterIsInstance<HatchS>().size == 2)
        val sel = zoomEng(CircleS(q(0.0, 0.0), 3.0, "0"), line(10.0, 0.0, 20.0, 0.0))
        sel.submit("H"); sel.submit("Select"); pick(sel, 3.0, 0.0)
        check("Select: the circle is chosen (nothing made yet)", sel.doc.shapes.none { it is HatchS } && sel.prompt.contains("1 chosen"), sel.prompt)
        pick(sel, 15.0, 0.0)
        check("Select: an open line is refused with a message", sel.history.last().contains("closed polyline"), sel.history.last())
        sel.enterKey()
        check("Enter makes one hatch from the chosen objects: area 9*pi, command over", (sel.doc.shapes.filterIsInstance<HatchS>().single()).let { near(hatchArea(it), 9 * Math.PI, 1e-9) } && sel.cmd == null)
        val tap = zoomEng(HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 10.0), q(0.0, 10.0)), listOf(0.0, 0.0, 0.0, 0.0))), HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0"), line(5.0, 0.0, 5.0, 10.0))
        check("selecting by tap: near the line inside the hatch picks the line; elsewhere inside picks the hatch; outside picks nothing", tap.pickShape(q(5.05, 3.0)) is LineS && tap.pickShape(q(2.0, 3.0)) is HatchS && tap.pickShape(q(30.0, 30.0)) == null)
        val tr = zoomEng(HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 10.0), q(0.0, 10.0)), listOf(0.0, 0.0, 0.0, 0.0))), HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0"), line(-5.0, 5.0, 15.0, 5.0))
        tr.submit("TR"); pick(tr, 2.0, 2.0)
        check("TRIM refuses a hatch with a message", tr.history.last().contains("hatches cannot be trimmed"), tr.history.last())
        tr.escape()
        val of = zoomEng(tr.doc.shapes.filterIsInstance<HatchS>().single())
        of.offDist = 1.0
        of.submit("O"); of.enterKey(); pick(of, 2.0, 2.0)
        check("OFFSET refuses a hatch with a message", of.doc.shapes.size == 1 && of.history.last().contains("hatches cannot be offset"), of.history.last())
        of.escape()
        val mv = zoomEng(HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(10.0, 0.0), q(10.0, 10.0), q(0.0, 10.0)), listOf(0.0, 0.0, 0.0, 0.0))), HATCH_LINES, 0.0, 1.0, q(0.0, 0.0), "0"))
        mv.submit("M"); pick(mv, 2.0, 2.0); mv.enterKey(); pick(mv, 0.0, 0.0); pick(mv, 5.0, 7.0)
        val moved = mv.doc.shapes.filterIsInstance<HatchS>().single()
        check("MOVE through the command: the loops and the pattern origin move together", moved.loops[0].pts[0] == q(5.0, 7.0) && moved.origin == q(5.0, 7.0), "${moved.loops[0].pts[0]} ${moved.origin}")
    }
    test("SPLINE: evaluation, interpolation, flattening") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val clamped3 = listOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0)
        val bez = SplineData(3, listOf(q(0.0, 0.0), q(1.0, 2.0), q(3.0, 2.0), q(4.0, 0.0)), null, clamped3)
        check("a cubic Bezier: ends are the end control points, u = 0.5 gives (P0+3P1+3P2+P3)/8 = (2, 1.5)", nearP(bez.eval(0.0), q(0.0, 0.0)) && nearP(bez.eval(1.0), q(4.0, 0.0)) && nearP(bez.eval(0.5), q(2.0, 1.5), 1e-12))
        check("u = 0.25 gives (58/64, 72/64)", nearP(bez.eval(0.25), q(58.0 / 64, 72.0 / 64), 1e-12))
        check("parameters outside the domain are clamped", nearP(bez.eval(-3.0), q(0.0, 0.0)) && nearP(bez.eval(9.0), q(4.0, 0.0)))
        val w = Math.sqrt(0.5)
        val quarter = SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0)), listOf(1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        check("NURBS quarter circle: every point is on the unit circle, u = 0.5 is (sqrt(.5), sqrt(.5))", (0..100).all { near(quarter.eval(it / 100.0).len(), 1.0, 1e-12) } && nearP(quarter.eval(0.5), q(w, w), 1e-12))
        val full = SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0), q(-1.0, 1.0), q(-1.0, 0.0), q(-1.0, -1.0), q(0.0, -1.0), q(1.0, -1.0), q(1.0, 0.0)), listOf(1.0, w, 1.0, w, 1.0, w, 1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 4.0, 4.0, 4.0))
        val rnd = java.util.Random(23)
        check("NURBS full circle (9 points, 12 knots): on the unit circle for 300 random parameters, closed", (0 until 300).all { near(full.eval(rnd.nextDouble() * 4).len(), 1.0, 1e-12) } && nearP(full.eval(0.0), full.eval(4.0), 1e-12))
        check("... and its length is 2*pi to 2e-5 (flattening tolerance)", abs(full.length() - 2 * Math.PI) < 2e-5 * 2 * Math.PI, full.length().toString())
        check("valid data have no problem", bez.problem() == null && quarter.problem() == null && full.problem() == null)
        val badOnes = listOf(
            SplineData(0, bez.ctrl, null, clamped3), SplineData(3, bez.ctrl.take(3), null, clamped3), SplineData(3, bez.ctrl, null, clamped3.drop(1)),
            SplineData(3, bez.ctrl, null, listOf(0.0, 0.0, 0.0, 0.0, 1.0, 0.5, 1.0, 1.0)), SplineData(3, bez.ctrl, null, List(8) { 0.0 }),
            SplineData(3, bez.ctrl, listOf(1.0, 1.0, 0.0, 1.0), clamped3), SplineData(3, bez.ctrl, listOf(1.0, 1.0, 1.0), clamped3),
            SplineData(3, listOf(q(0.0, 0.0), q(Double.NaN, 1.0), q(3.0, 2.0), q(4.0, 0.0)), null, clamped3), SplineData(11, List(12) { q(it.toDouble(), 0.0) }, null, List(12) { 0.0 } + List(12) { 1.0 }))
        check("nine broken splines (degree 0 / 11, too few points, wrong knot count, decreasing knots, empty range, zero weight, wrong weight count, NaN) are all reported", badOnes.all { it.problem() != null }, badOnes.map { it.problem() }.toString())
        val cv = splineFromCV(listOf(q(0.0, 0.0), q(1.0, 2.0), q(3.0, 2.0), q(4.0, 0.0)))!!
        check("control vertices (4 points): the cubic Bezier above", cv.deg == 3 && nearP(cv.eval(0.5), q(2.0, 1.5), 1e-12))
        val cv6 = splineFromCV(listOf(q(0.0, 0.0), q(1.0, 3.0), q(2.0, -3.0), q(3.0, 3.0), q(4.0, -3.0), q(5.0, 0.0)))!!
        check("control vertices (6 points): clamped, starts and ends at the end points, 10 knots", nearP(cv6.start(), q(0.0, 0.0)) && nearP(cv6.end(), q(5.0, 0.0)) && cv6.knots.size == 10 && cv6.problem() == null)
        check("fewer points lower the degree: 2 points a line (degree 1), 3 points degree 2", splineFromCV(listOf(q(0.0, 0.0), q(1.0, 1.0)))!!.deg == 1 && splineFromCV(listOf(q(0.0, 0.0), q(1.0, 1.0), q(2.0, 0.0)))!!.deg == 2 && splineFromCV(listOf(q(1.0, 1.0), q(1.0, 1.0))) == null)
        var bad = 0
        for (k in 0 until 100) {
            val m = 2 + rnd.nextInt(10)
            val fit = List(m) { q(rnd.nextDouble() * 40 - 20, rnd.nextDouble() * 40 - 20) }
            val sd = splineThrough(fit) ?: continue
            if (!fit.all { f -> distTo(SplC(sd), f) < 1e-9 * Math.max(1.0, sd.size) }) bad++
            if (!nearP(sd.start(), fit.first(), 1e-9) || !nearP(sd.end(), fit.last(), 1e-9)) bad++
        }
        check("100 random fit sets (2 to 11 points): the spline passes through every fit point and starts / ends at the first / last", bad == 0, "bad=$bad")
        val circ = List(16) { q(5 * Math.cos(TAU * it / 15 * 0.9), 5 * Math.sin(TAU * it / 15 * 0.9)) }
        val ci = splineThrough(circ)!!
        val dev = (0..2000).maxOf { Math.abs(ci.eval(ci.u0 + (ci.u1 - ci.u0) * it / 2000).len() - 5.0) }
        check("16 points on a 324-degree arc of radius 5: the interpolant stays within 0.02 of the circle", dev < 0.02, "dev=$dev")
        val straight = splineThrough(listOf(q(0.0, 0.0), q(1.0, 1.0), q(3.0, 3.0), q(7.0, 7.0), q(8.0, 8.0)))!!
        val kn = splineThrough(listOf(q(0.0, 0.0), q(1.0, 0.0), q(3.0, 0.0), q(6.0, 0.0), q(10.0, 0.0)))!!
        check("knot vector of the interpolant (chord length t = 0, .1, .3, .6, 1; one inner knot = (.1 + .3 + .6) / 3 = 1/3)", kn.deg == 3 && kn.knots.size == 9 && near(kn.knots[4], 1.0 / 3, 1e-12) && kn.knots.take(4).all { it == 0.0 } && kn.knots.takeLast(4).all { it == 1.0 }, kn.knots.toString())
        check("collinear fit points give a straight curve", (0..200).all { val p = straight.eval(straight.u0 + (straight.u1 - straight.u0) * it / 200); near(p.x, p.y, 1e-9) })
        check("fewer than two distinct points, and more than 400, give null", splineThrough(listOf(q(1.0, 1.0), q(1.0, 1.0))) == null && splineThrough(List(401) { q(it.toDouble(), (it % 7).toDouble()) }) == null)
        var badF = 0; var badN = 0; var badL = 0
        for (k in 0 until 60) {
            val sd = splineThrough(List(4 + rnd.nextInt(6)) { q(rnd.nextDouble() * 40 - 20, rnd.nextDouble() * 40 - 20) }) ?: continue
            val fl = sd.flat
            for (i in 0 until fl.size - 1) { val um = (fl[i].first + fl[i + 1].first) / 2; val pm = sd.eval(um); val a = fl[i].second; val b = fl[i + 1].second; val dd = (b - a); if (dd.len() > 0 && Math.abs((pm - a).cross(dd)) / dd.len() > 1e-5 * sd.size) badF++ }
            val p = q(rnd.nextDouble() * 50 - 25, rnd.nextDouble() * 50 - 25)
            val brute = (0..20000).minOf { sd.eval(sd.u0 + (sd.u1 - sd.u0) * it / 20000).dist(p) }
            if (Math.abs(hitDist(SplineS(sd, null, "0"), p) - brute) > 2e-6 * sd.size) badN++
            var dense = 0.0; var prev = sd.start()
            for (i in 1..100000) { val pp = sd.eval(sd.u0 + (sd.u1 - sd.u0) * i / 100000); dense += pp.dist(prev); prev = pp }
            if (Math.abs(dense - sd.length()) > 1e-5 * dense) badL++
        }
        check("60 random splines: every flattened chord is within 1e-5 of the curve", badF == 0, "bad=$badF")
        check("60 random splines / points: nearest distance equals a 20001-sample brute force", badN == 0, "bad=$badN")
        check("60 random splines: length equals a 100000-chord polyline to 1e-5", badL == 0, "bad=$badL")
    }
    test("SPLINE: intersections and snaps") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val parab = SplineData(2, listOf(q(0.0, 0.0), q(2.0, 4.0), q(4.0, 0.0)), null, listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))      // y = 2x - x^2/2
        val pc = SplC(parab)
        fun xs(c: Curve) = intersect(pc, c).sortedBy { it.x }
        val h1 = xs(SegC(q(-1.0, 1.0), q(5.0, 1.0)))
        check("the parabola y = 2x - x^2/2 meets y = 1 at x = 2 -+ sqrt 2", h1.size == 2 && nearP(h1[0], q(2 - Math.sqrt(2.0), 1.0), 1e-9) && nearP(h1[1], q(2 + Math.sqrt(2.0), 1.0), 1e-9), h1.toString())
        check("x = 2 meets it at the apex (2,2); y = 3 misses; y = 2 touches once", xs(SegC(q(2.0, -1.0), q(2.0, 5.0))).let { it.size == 1 && nearP(it[0], q(2.0, 2.0), 1e-9) } && xs(SegC(q(-1.0, 3.0), q(5.0, 3.0))).isEmpty() && xs(SegC(q(-1.0, 2.0), q(5.0, 2.0))).let { it.size == 1 && nearP(it[0], q(2.0, 2.0), 1e-6) })
        check("a segment that ends before the curve: nothing; one that starts inside: one hit", xs(SegC(q(-1.0, 1.0), q(0.2, 1.0))).isEmpty() && xs(SegC(q(1.0, 1.0), q(5.0, 1.0))).let { it.size == 1 && near(it[0].x, 2 + Math.sqrt(2.0), 1e-9) })
        val l1 = SplC(SplineData(3, listOf(q(0.0, 0.0), q(1.0, 1.0), q(2.0, 2.0), q(3.0, 3.0)), null, listOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0)))
        val l2 = SplC(SplineData(3, listOf(q(0.0, 3.0), q(1.0, 2.0), q(2.0, 1.0), q(3.0, 0.0)), null, listOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0)))
        check("two straight cubics y = x and y = 3 - x cross at (1.5, 1.5)", intersect(l1, l2).let { it.size == 1 && nearP(it[0], q(1.5, 1.5), 1e-9) })
        val parab2 = SplC(SplineData(2, listOf(q(0.0, 3.0), q(2.0, -1.0), q(4.0, 3.0)), null, listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)))     // y = 3 - 2x + x^2/2
        val pp = intersect(pc, parab2).sortedBy { it.x }
        check("two parabolas cross at (1, 1.5) and (3, 1.5) (Newton on both curves)", pp.size == 2 && nearP(pp[0], q(1.0, 1.5), 1e-9) && nearP(pp[1], q(3.0, 1.5), 1e-9), pp.toString())
        val shifted = SplC(SplineData(2, listOf(q(0.0, 3.2), q(2.0, -0.8), q(4.0, 3.2)), null, listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)))     // y = 3.2 - 2x + x^2/2
        val sh = intersect(pc, shifted).sortedBy { it.x }
        val s8 = Math.sqrt(0.8)
        check("shifted parabola: crossings at x = 2 -+ sqrt(0.8), y = 1.6, NOT at flattening samples, still exact to 1e-9", sh.size == 2 && nearP(sh[0], q(2 - s8, 1.6), 1e-9) && nearP(sh[1], q(2 + s8, 1.6), 1e-9), sh.toString())
        var badSS = 0; var anyHit = 0
        val rr = java.util.Random(26)
        for (k in 0 until 200) {
            val a = splineThrough(List(4 + rr.nextInt(4)) { q(rr.nextDouble() * 20 - 10, rr.nextDouble() * 20 - 10) }) ?: continue
            val b = splineThrough(List(4 + rr.nextInt(4)) { q(rr.nextDouble() * 20 - 10, rr.nextDouble() * 20 - 10) }) ?: continue
            for (p in intersect(SplC(a), SplC(b))) { anyHit++; if (distTo(SplC(a), p) > 1e-8 || distTo(SplC(b), p) > 1e-8) badSS++ }
        }
        check("200 random spline pairs: every hit lies on BOTH curves to 1e-8 (and there were hits)", badSS == 0 && anyHit > 100, "bad=$badSS hits=$anyHit")
        val flatLine = SplC(SplineData(3, listOf(q(-5.0, 0.0), q(-2.0, 0.0), q(2.0, 0.0), q(5.0, 0.0)), null, listOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0)))
        val cc = intersect(flatLine, CircC(q(0.0, 0.0), 1.0)).sortedBy { it.x }
        check("a straight spline through a unit circle: (-1,0) and (1,0)", cc.size == 2 && nearP(cc[0], q(-1.0, 0.0), 1e-9) && nearP(cc[1], q(1.0, 0.0), 1e-9), cc.toString())
        check("... restricted to the upper half arc: nothing (they are on the x axis ends: angles 180 and 0 are in range)", intersect(flatLine, ArcC(q(0.0, 0.0), 1.0, 0.0, Math.PI)).size == 2 && intersect(flatLine, ArcC(q(0.0, 0.0), 1.0, 0.5, 2.0)).isEmpty())
        val ee = intersect(flatLine, curvesOf(EllipseS(q(0.0, 0.0), q(4.0, 0.0), 0.5, 0.0, 0.0, "0")).single()).sortedBy { it.x }
        check("... and through an ellipse 4 x 2: (-4,0) and (4,0)", ee.size == 2 && nearP(ee[0], q(-4.0, 0.0), 1e-9) && nearP(ee[1], q(4.0, 0.0), 1e-9))
        check("tangent circle: radius 1 about (2,3) touches the apex (2,2) from above and nothing else", intersect(pc, CircC(q(2.0, 3.0), 1.0)).let { it.size == 1 && nearP(it[0], q(2.0, 2.0), 1e-6) })
        val rnd = java.util.Random(24)
        var bad = 0; var tested = 0; var badC = 0; var testedC = 0
        for (k in 0 until 700) {
            val sd = splineThrough(List(4 + rnd.nextInt(5)) { q(rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10) }) ?: continue
            val a = q(rnd.nextDouble() * 24 - 12, rnd.nextDouble() * 24 - 12); val b = q(rnd.nextDouble() * 24 - 12, rnd.nextDouble() * 24 - 12)
            if (a.dist(b) < 2.0) continue
            val ab = b - a; val nrm = PointD(-ab.y, ab.x).unit()
            val n = 30000
            var expect = 0; var risky = false
            var prev = sd.eval(sd.u0)
            for (i in 1..n) {
                val cur = sd.eval(sd.u0 + (sd.u1 - sd.u0) * i / n)
                val s0 = (prev - a).dot(nrm); val s1 = (cur - a).dot(nrm)
                if (Math.abs(s0) < 2e-5 || Math.abs(s1) < 2e-5) risky = true
                if (s0 * s1 < 0) { val tt = s0 / (s0 - s1); val p = prev + (cur - prev) * tt; val u = (p - a).dot(ab) / ab.dot(ab); if (u in 0.0..1.0) expect++; if (Math.abs(u) < 1e-3 || Math.abs(u - 1) < 1e-3) risky = true }
                prev = cur
            }
            if (!risky) {
                tested++
                val got = intersect(SplC(sd), SegC(a, b))
                if (got.size != expect || !got.all { p -> distTo(SegC(a, b), p) < 1e-8 && distTo(SplC(sd), p) < 1e-8 }) bad++
            }
            val ci = CircC(q(rnd.nextDouble() * 16 - 8, rnd.nextDouble() * 16 - 8), 1.0 + rnd.nextDouble() * 9)
            var expC = 0; var riskyC = false
            var pv = sd.eval(sd.u0).dist(ci.c) - ci.r
            for (i in 1..n) { val cu = sd.eval(sd.u0 + (sd.u1 - sd.u0) * i / n).dist(ci.c) - ci.r; if (Math.abs(cu) < 2e-5) riskyC = true; if (pv * cu < 0) expC++; pv = cu }
            if (!riskyC) { testedC++; val got = intersect(SplC(sd), ci); if (got.size != expC || !got.all { p -> Math.abs(p.dist(ci.c) - ci.r) < 1e-8 && distTo(SplC(sd), p) < 1e-8 }) badC++ }
        }
        check("700 random splines / segments: hit count equals the independent sign-change count and every hit lies on both", bad == 0 && tested > 100, "bad=$bad tested=$tested")
        check("700 random splines / circles: the same", badC == 0 && testedC > 100, "bad=$badC tested=$testedC")
        // tangent contact between samples: the line through the curve's global maximum in a random direction touches it at exactly one point
        var badT = 0; var testedT = 0
        for (k in 0 until 150) {
            val sd = splineThrough(List(5 + rnd.nextInt(5)) { q(rnd.nextDouble() * 20 - 10, rnd.nextDouble() * 20 - 10) }) ?: continue
            val ang = rnd.nextDouble() * TAU; val nv = q(Math.cos(ang), Math.sin(ang)); val tv = q(-nv.y, nv.x)
            var bi = 0; var bv = -Double.MAX_VALUE
            val m = 20000
            for (i in 0..m) { val v = sd.eval(sd.u0 + (sd.u1 - sd.u0) * i / m).dot(nv); if (v > bv) { bv = v; bi = i } }
            if (bi < 50 || bi > m - 50) continue                     // the maximum is at an end of the curve: a crossing, not a touch
            var lo = sd.u0 + (sd.u1 - sd.u0) * (bi - 1) / m; var hi = sd.u0 + (sd.u1 - sd.u0) * (bi + 1) / m
            repeat(80) { val a1 = hi - 0.618 * (hi - lo); val a2 = lo + 0.618 * (hi - lo); if (sd.eval(a1).dot(nv) > sd.eval(a2).dot(nv)) hi = a2 else lo = a1 }
            val top = sd.eval((lo + hi) / 2)
            testedT++
            val hits = intersect(SplC(sd), SegC(top - tv * 30.0, top + tv * 30.0))
            if (hits.size != 1 || hits[0].dist(top) > 1e-5) badT++
        }
        check("150 random splines: the line through the global maximum in a random direction touches the curve exactly once, at that point (touch between samples)", badT == 0 && testedT > 80, "bad=$badT tested=$testedT")
        val sp = SplineS(parab, null, "0")
        val all = SnapType.values().toSet()
        check("snap: the ends of a spline are endpoints; nothing else offered by END", findOsnap(q(0.1, 0.1), 0.5, listOf(sp), setOf(SnapType.END), null)?.let { nearP(it.p, q(0.0, 0.0)) } == true && findOsnap(q(2.0, 2.0), 0.3, listOf(sp), setOf(SnapType.END), null) == null)
        check("snap: nearest on the curve, intersection with a line", findOsnap(q(2.0, 2.4), 1.0, listOf(sp), setOf(SnapType.NEA), null)?.let { nearP(it.p, q(2.0, 2.0), 1e-6) } == true && findOsnap(q(3.45, 1.05), 0.5, listOf(sp, line(-1.0, 1.0, 5.0, 1.0)), setOf(SnapType.INT), null)?.let { nearP(it.p, q(2 + Math.sqrt(2.0), 1.0), 1e-9) } == true)
        check("window / crossing / fence", insideBox(sp, Box(-1.0, -1.0, 5.0, 3.0)) && !insideBox(sp, Box(-1.0, -1.0, 5.0, 1.5)) && crossesBox(sp, Box(1.5, 1.5, 2.5, 2.5)) && !crossesBox(sp, Box(1.0, 2.2, 3.0, 3.0)) && crossesPath(sp, listOf(q(2.0, -1.0), q(2.0, 5.0))) && !crossesPath(sp, listOf(q(-5.0, 3.0), q(6.0, 3.0))))
        check("a spline is a cutting edge: TRIM of a line against it", run {
            val t = zoomEng(sp, line(2.0, -1.0, 2.0, 5.0))
            t.submit("TR"); pick(t, 2.0, 4.0)
            t.doc.shapes.filterIsInstance<LineS>().single().let { nearP(it.a, q(2.0, -1.0)) && nearP(it.b, q(2.0, 2.0), 1e-9) }
        })
    }
    test("SPLINE: shape operations, command, DXF") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val rnd = java.util.Random(25)
        val fitSp = SplineS(splineThrough(listOf(q(0.0, 0.0), q(2.0, 3.0), q(5.0, 1.0), q(8.0, 4.0)))!!, listOf(q(0.0, 0.0), q(2.0, 3.0), q(5.0, 1.0), q(8.0, 4.0)), "0")
        val cvSp = SplineS(splineFromCV(listOf(q(0.0, 0.0), q(1.0, 3.0), q(4.0, -2.0), q(6.0, 2.0), q(9.0, 0.0)))!!, null, "0")
        val w = Math.sqrt(0.5)
        val nurbs = SplineS(SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0)), listOf(1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)), null, "0")
        var bad = 0
        for (k in 0 until 200) {
            val s = listOf(fitSp, cvSp, nurbs)[k % 3]
            val t = when (k % 4) { 0 -> Xform.rotate(q(rnd.nextDouble() * 5, rnd.nextDouble() * 5), rnd.nextDouble() * TAU); 1 -> Xform.mirror(q(0.0, 0.0), q(rnd.nextDouble() + 0.1, rnd.nextDouble() - 0.5)); 2 -> Xform.scale(q(1.0, 1.0), 0.3 + rnd.nextDouble() * 3); else -> Xform.translate(5.0, -3.0) }
            val ns = s.xf(t) as SplineS
            if (!(0..8).all { i -> val u = s.sp.u0 + (s.sp.u1 - s.sp.u0) * i / 8; nearP(ns.sp.eval(u), t.ap(s.sp.eval(u)), 1e-9 * Math.max(1.0, t.k * 10)) }) bad++
            if (s.fit != null && ns.fit!!.indices.any { !nearP(ns.fit!![it], t.ap(s.fit!![it]), 1e-9) }) bad++
        }
        check("200 random rotate / mirror / scale / translate of fit, CV and NURBS splines: every point follows the transform (weights and knots unchanged)", bad == 0, "bad=$bad")
        check("grips: fit points for a fit spline, control points for a CV spline", gripPoints(fitSp).size == 4 && gripPoints(cvSp).size == 5 && gripPoints(fitSp)[1] == q(2.0, 3.0))
        val moved = applyGrip(fitSp, 1, q(2.0, 6.0)) as SplineS
        check("dragging a fit grip re-interpolates: the curve passes through the new point and the old one is gone", distTo(SplC(moved.sp), q(2.0, 6.0)) < 1e-9 && distTo(SplC(moved.sp), q(2.0, 3.0)) > 0.5 && moved.fit!![1] == q(2.0, 6.0))
        val movedCv = applyGrip(cvSp, 2, q(4.0, -5.0)) as SplineS
        check("dragging a control grip moves that control point only", movedCv.sp.ctrl[2] == q(4.0, -5.0) && movedCv.sp.ctrl[1] == cvSp.sp.ctrl[1] && movedCv.fit == null)
        check("stretch moves the points inside the window (fit spline stays an interpolant)", (stretchShape(fitSp, Box(7.0, 3.0, 9.0, 5.0), q(0.0, 2.0)) as SplineS).let { distTo(SplC(it.sp), q(8.0, 6.0)) < 1e-9 && it.fit!![3] == q(8.0, 6.0) })
        check("types and LIST", typeOf(fitSp) == TypeFilter.SPLINE && TypeFilter.parse("spl") == TypeFilter.SPLINE && Measure.describe(fitSp).let { it.startsWith("SPLINE") && it.contains("Degree 3") && it.contains("4 fit points") && it.contains("Length") } && Measure.describe(nurbs).contains("rational"))
        check("length for the measuring tools", near(Measure.length(nurbs)!!, Math.PI / 2, 1e-5))
        // command
        val c = zoomEng()
        c.submit("SPL")
        check("SPLINE: the prompt says fit points", c.prompt.contains("fit points"), c.prompt)
        pick(c, 0.0, 0.0); pick(c, 2.0, 3.0); pick(c, 5.0, 1.0); pick(c, 8.0, 4.0)
        check("SPLINE: the ghost is the spline that Enter would make", (c.cmd!!.ghosts(q(10.0, 0.0)).single() as SplineS).fit!!.size == 5)
        c.enterKey()
        val made = c.doc.shapes.filterIsInstance<SplineS>().single()
        check("SPLINE Fit: four taps and Enter: a cubic through the four points", made.sp.deg == 3 && made.fit == listOf(q(0.0, 0.0), q(2.0, 3.0), q(5.0, 1.0), q(8.0, 4.0)) && listOf(q(2.0, 3.0), q(5.0, 1.0)).all { distTo(SplC(made.sp), it) < 1e-9 } && c.cmd == null)
        val c2 = zoomEng()
        c2.submit("SPL"); c2.submit("CV"); pick(c2, 0.0, 0.0); pick(c2, 1.0, 3.0); pick(c2, 4.0, -2.0); pick(c2, 6.0, 2.0); c2.enterKey()
        check("SPLINE CV: a B-spline with the tapped control points and no fit points", (c2.doc.shapes.single() as SplineS).let { it.fit == null && it.sp.ctrl == listOf(q(0.0, 0.0), q(1.0, 3.0), q(4.0, -2.0), q(6.0, 2.0)) })
        val c3 = zoomEng()
        c3.submit("SPL"); pick(c3, 0.0, 0.0); c3.enterKey()
        check("SPLINE: Enter with one point is refused with a message and the command waits", c3.doc.shapes.isEmpty() && c3.cmd != null && c3.history.last().contains("at least two"), c3.history.last())
        pick(c3, 3.0, 1.0); pick(c3, 6.0, 0.0); c3.submit("U"); c3.enterKey()
        check("SPLINE: U removes the last point (2 left -> a straight line of degree 1 through (0,0) and (3,1))", (c3.doc.shapes.single() as SplineS).let { it.sp.deg == 1 && it.fit == listOf(q(0.0, 0.0), q(3.0, 1.0)) })
        val onCurve = fitSp.sp.eval(0.4)
        val c4 = zoomEng(fitSp)
        c4.submit("EX"); pick(c4, onCurve.x, onCurve.y)
        check("EXTEND refuses a spline target with a message", c4.history.last().contains("splines cannot be extended"), c4.history.last())
        c4.escape()
        // DXF
        val txt = Dxf.write(State(listOf(fitSp, cvSp, nurbs), listOf(Layer("0")), "0"))
        check("written as SPLINE with degree, knot / control / fit counts and the AcDbSpline marker", txt.contains("\nSPLINE\n5\n") && txt.contains("\n100\nAcDbEntity\n") && txt.contains("\n100\nAcDbSpline\n") && txt.contains("\n71\n3\n") && txt.contains("\n74\n4\n"))
        val res = DxfReader.parse(txt)
        val rs = res.state.shapes.filterIsInstance<SplineS>()
        check("round trip: nothing skipped, three splines", res.skipped.isEmpty() && rs.size == 3, res.skipped.toString())
        fun same(a: SplineS, b: SplineS) = a.sp.deg == b.sp.deg && (0..20).all { i -> nearP(a.sp.eval(a.sp.u0 + (a.sp.u1 - a.sp.u0) * i / 20), b.sp.eval(b.sp.u0 + (b.sp.u1 - b.sp.u0) * i / 20), 1e-9) }
        check("each survives: same degree and the same 21 points along the curve (NURBS weights included)", rs.any { same(it, fitSp) && it.fit?.size == 4 } && rs.any { same(it, cvSp) && it.fit == null } && rs.any { same(it, nurbs) && it.sp.weights != null })
        fun doc(body: String) = "0\nSECTION\n2\nENTITIES\n" + body + "0\nENDSEC\n0\nEOF\n"
        val onlyFit = DxfReader.parse(doc("0\nSPLINE\n8\n0\n70\n1032\n71\n3\n72\n0\n73\n0\n74\n4\n11\n0\n21\n0\n11\n2\n21\n3\n11\n5\n21\n1\n11\n8\n21\n4\n"))
        check("a spline given by fit points only is interpolated", (onlyFit.state.shapes.single() as SplineS).let { s -> s.fit!!.size == 4 && listOf(q(2.0, 3.0), q(5.0, 1.0)).all { distTo(SplC(s.sp), it) < 1e-9 } })
        val head = "0\nSPLINE\n8\n0\n70\n8\n71\n3\n72\n8\n73\n4\n74\n0\n"
        val knots = "40\n0\n40\n0\n40\n0\n40\n0\n40\n1\n40\n1\n40\n1\n40\n1\n"
        val pts4 = "10\n0\n20\n0\n10\n1\n20\n2\n10\n3\n20\n2\n10\n4\n20\n0\n"
        val good = DxfReader.parse(doc(head + knots + pts4))
        check("an AutoCAD-style record (flags 8, degree 3, 8 knots, 4 control points) reads as the Bezier above", (good.state.shapes.single() as SplineS).let { nearP(it.sp.eval(0.5), q(2.0, 1.5), 1e-12) })
        val bads = listOf(
            head + knots.replace("40\n1\n40\n1\n40\n1\n40\n1\n", "40\n1\n40\n0.5\n40\n1\n40\n1\n") + pts4,        // decreasing knots
            head + knots.take(knots.length - 8) + pts4,                                                                         // 7 knots for 4 points
            head.replace("71\n3", "71\n0") + knots + pts4,                                                                    // degree 0
            head + knots + pts4.replace("20\n2\n10\n3", "20\nNaN\n10\n3"),                                                // NaN
            head + knots + pts4 + "41\n1\n41\n1\n41\n0\n41\n1\n",                                                       // zero weight
            head + knots + pts4 + "41\n1\n41\n1\n",                                                                         // two weights for four points
            "0\nSPLINE\n8\n0\n70\n8\n71\n3\n",                                                                          // nothing at all
            head + knots + "10\n0\n20\n0\n10\n1\n")                                                                       // dangling x
        val allBad = bads.all { val r = DxfReader.parse(doc(it)); r.state.shapes.none { s -> s is SplineS } && r.skipped.isNotEmpty() }
        check("eight damaged splines (decreasing knots, wrong knot count, degree 0, NaN, zero weight, wrong weight count, empty, dangling coordinate): none becomes an object, each is reported", allBad, bads.map { DxfReader.parse(doc(it)).let { r -> r.state.shapes.size to r.skipped.keys.toString() } }.toString())
        val hole = findHatchBoundary(listOf(SplineS(SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0), q(-1.0, 1.0), q(-1.0, 0.0), q(-1.0, -1.0), q(0.0, -1.0), q(1.0, -1.0), q(1.0, 0.0)), listOf(1.0, w, 1.0, w, 1.0, w, 1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 4.0, 4.0, 4.0)), null, "0")), q(0.0, 0.0))
        check("a closed spline bounds a hatch: the NURBS circle's area is pi within the flattening tolerance", hole.loops != null && abs(hatchArea(HatchS(hole.loops!!, HATCH_SOLID, 0.0, 1.0, q(0.0, 0.0), "0")) - Math.PI) < 1e-3, hole.error ?: "")
    }
    test("DXF: R2000 file (handles, owners, tables, blocks) and the automatic choice") {
        fun q(a: Double, b: Double) = PointD(a, b)
        fun pairs(txt: String): List<Pair<Int, String>> { val l = txt.split("\n"); return (0 until l.size / 2).map { l[2 * it].trim().toInt() to l[2 * it + 1].trim() } }
        val lineOnly = State(listOf(line(0.0, 0.0, 1.0, 1.0), CircleS(q(1.0, 1.0), 2.0, "0"), PointS(q(3.0, 3.0), "0")), listOf(Layer("0")), "0")
        val r12 = Dxf.write(lineOnly)
        check("only R12 entities (line, circle, point): the old small file, AC1009, no handles or markers", r12.contains("\nAC1009\n") && !r12.contains("AcDb") && !r12.contains("BLOCK_RECORD") && pairs(r12).none { it.first == 5 })
        val w = Math.sqrt(0.5)
        val shapesNew = listOf<Shape>(RayS(q(0.0, 0.0), q(1.0, 0.0), "0"), XLineS(q(1.0, 1.0), q(0.0, 1.0), "0"), EllipseS(q(0.0, 0.0), q(5.0, 0.0), 0.6, 0.5, 2.5, "0"),
            HatchS(listOf(HatchLoop(listOf(q(0.0, 0.0), q(4.0, 0.0), q(0.0, 3.0)), listOf(0.0, 0.0, 0.0))), HATCH_LINES, 0.5, 1.0, q(0.0, 0.0), "0"),
            SplineS(SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0)), listOf(1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)), null, "0"), TextS(q(0.0, 0.0), "one\ntwo", 2.5, 0.0, 0, "0"))
        check("each of ray, xline, ellipse, hatch, spline and multi-line text alone switches the file to AC1015", shapesNew.all { Dxf.write(State(listOf(it), listOf(Layer("0")), "0")).contains("\nAC1015\n") })
        check("forcing: 2000 on a plain drawing gives AC1015; 1009 on a spline drawing gives AC1009 (no markers) and still reads back", Dxf.write(lineOnly, 2000).contains("\nAC1015\n") && Dxf.write(State(listOf(shapesNew[4]), listOf(Layer("0")), "0"), 1009).let { it.contains("\nAC1009\n") && !it.contains("AcDb") && DxfReader.parse(it).state.shapes.single() is SplineS })
        val mixed = State(listOf(line(0.0, 0.0, 10.5, 2.25).copy(layer = "Walls").withProps(Props(color = 2, linetype = "Dashed")), CircleS(q(3.0, 4.0), 2.5, "Walls", props = Props(color = 2)),
            ArcS(q(1.0, 1.0), 3.0, 0.5, 2.0, "0", props = Props(weight = 0.35)),
            PolyS(listOf(q(0.0, 0.0), q(4.0, 0.0), q(4.0, 3.0), q(0.0, 3.0)), true, "Walls", props = Props(linetype = "Center", ltscale = 0.5), bulges = listOf(0.0, 0.5, 0.0, -0.25)),
            PolyS(listOf(q(5.0, 5.0), q(6.0, 7.0), q(9.0, 7.5)), false, "0"), TextS(q(2.0, 2.0), "note", 2.5, 0.3, 1, "0"), PointS(q(1.5, -2.5), "0"),
            DimS(q(0.0, 0.0), q(10.0, 0.0), q(0.0, 5.0), DimKind.ALIGNED, null, "0")) + shapesNew, listOf(Layer("0"), Layer("Walls", 1, "Dashed", 0.5)), "0", 1.5, 0.25)
        val t12 = Dxf.write(mixed, 1009); val t20 = Dxf.write(mixed, 2000)
        val a = DxfReader.parse(t12); val b = DxfReader.parse(t20)
        fun sig(s: Shape) = s.toString().replace(Regex("id=\\d+"), "id")
        check("the mixed drawing (all object types, props, layers) is read back from R2000 with nothing skipped", b.skipped.isEmpty() && b.state.shapes.size == a.state.shapes.size && b.state.shapes.size >= 13, b.skipped.toString() + " " + b.state.shapes.size)
        check("... exactly as from the R12 file: same 14 shapes (compared with ids removed), same layers, same header values", b.state.shapes.map(::sig) == a.state.shapes.map(::sig) && b.state.layers == a.state.layers && b.state.ltscale == a.state.ltscale && b.state.celtscale == a.state.celtscale && b.state.units == a.state.units, b.state.shapes.map(::sig).filter { it !in a.state.shapes.map(::sig) }.toString().take(300))
        val p = pairs(t20)
        val sections = p.withIndex().filter { it.value.first == 0 && it.value.second == "SECTION" }.map { p[it.index + 1].second }
        check("sections in order: HEADER, CLASSES, TABLES, BLOCKS, ENTITIES, OBJECTS", sections == listOf("HEADER", "CLASSES", "TABLES", "BLOCKS", "ENTITIES", "OBJECTS"), sections.toString())
        val tables = p.withIndex().filter { it.value.first == 0 && it.value.second == "TABLE" }.map { p[it.index + 1].second }
        check("the nine standard tables", tables == listOf("VPORT", "LTYPE", "LAYER", "STYLE", "VIEW", "UCS", "APPID", "DIMSTYLE", "BLOCK_RECORD"), tables.toString())
        val afterHeader = p.drop(p.indexOfFirst { it.first == 2 && it.second == "CLASSES" })
        val handles = afterHeader.filter { it.first == 5 || it.first == 105 }.map { it.second }
        check("every handle is hex and unique (more than 40 of them)", handles.size > 40 && handles.toSet().size == handles.size && handles.all { it.toLongOrNull(16) != null })
        val owners = afterHeader.filter { it.first == 330 }.map { it.second }
        check("every owner (330) points at an existing handle (or 0)", owners.all { it == "0" || it in handles }, owners.filter { it != "0" && it !in handles }.toString())
        val seed = p.first { it.first == 5 && it.second.length > 3 }.second.toLong(16)
        check("HANDSEED is above every handle in use", handles.all { it.toLong(16) < seed })
        val entStart = p.indexOfFirst { it.first == 2 && it.second == "ENTITIES" }
        val entEnd = p.indexOfFirst { it.first == 0 && it.second == "ENDSEC" && p.indexOf(it) > entStart }.let { i -> (entStart until p.size).first { p[it].first == 0 && p[it].second == "ENDSEC" } }
        val ents = ArrayList<List<Pair<Int, String>>>()
        var cur: ArrayList<Pair<Int, String>>? = null
        for (i in entStart + 1 until entEnd) { if (p[i].first == 0) { cur = ArrayList(); ents += cur }; cur?.add(p[i]) }
        val real = ents.filter { it[0].second != "999" }
        check("every entity record carries a handle, the model space owner 1F and AcDbEntity right after them", real.all { e -> e.any { it.first == 5 } && e.any { it.first == 330 && it.second == "1F" } && e.any { it.first == 100 && it.second == "AcDbEntity" } }, real.filterNot { e -> e.any { it.first == 5 } }.map { it[0].second }.toString())
        val names = real.map { it[0].second }
        check("polylines are LWPOLYLINE (no POLYLINE / VERTEX / SEQEND) and the types are all there", "POLYLINE" !in names && "VERTEX" !in names && "SEQEND" !in names && names.count { it == "LWPOLYLINE" } == 2 && listOf("LINE", "CIRCLE", "ARC", "TEXT", "MTEXT", "POINT", "RAY", "XLINE", "ELLIPSE", "HATCH", "SPLINE", "SOLID").all { it in names }, names.distinct().toString())
        val sub = mapOf("LINE" to "AcDbLine", "CIRCLE" to "AcDbCircle", "ARC" to "AcDbArc", "LWPOLYLINE" to "AcDbPolyline", "TEXT" to "AcDbText", "MTEXT" to "AcDbMText", "POINT" to "AcDbPoint", "RAY" to "AcDbRay", "XLINE" to "AcDbXline", "ELLIPSE" to "AcDbEllipse", "HATCH" to "AcDbHatch", "SPLINE" to "AcDbSpline", "SOLID" to "AcDbTrace")
        check("each type has its own subclass marker", real.all { e -> e.any { it.first == 100 && it.second == sub[e[0].second] } })
        val layerNames = run { val i = tables.indexOf("LAYER"); val s0 = p.indexOfFirst { it.first == 2 && it.second == "LAYER" }; val e0 = (s0 until p.size).first { p[it].first == 0 && p[it].second == "ENDTAB" }; (s0 until e0).filter { p[it].first == 0 && p[it].second == "LAYER" }.map { p[it + 5].second } }
        check("the LAYER table lists the layers (2 + none missing) and entities only use listed layers", layerNames.toSet() == setOf("0", "Walls") && real.all { e -> e.filter { it.first == 8 }.all { it.second in layerNames } }, layerNames.toString())
        val noZero = Dxf.write(State(listOf(shapesNew[0].withLayer("Walls")), listOf(Layer("Walls", 1, "Dashed", 0.5)), "Walls"))
        check("a drawing without layer 0 still gets one (R2000 requires it)", pairs(noZero).count { it.first == 2 && it.second == "0" } >= 1 && DxfReader.parse(noZero).state.shapes.size == 1)
        val ltIdx = pairs(t20).let { pp -> val s0 = pp.indexOfFirst { it.first == 2 && it.second == "LTYPE" }; val e0 = (s0 until pp.size).first { pp[it].first == 0 && pp[it].second == "ENDTAB" }; (s0 until e0).filter { pp[it].first == 0 && pp[it].second == "LTYPE" }.map { pp[it + 5].second.uppercase() } }
        check("the LTYPE table starts with ByBlock, ByLayer, Continuous and holds every linetype that entities and layers use", ltIdx.take(3) == listOf("BYBLOCK", "BYLAYER", "CONTINUOUS") && real.all { e -> e.filter { it.first == 6 }.all { it.second.uppercase() in ltIdx } }, ltIdx.toString())
    }
    test("SPLINE: exact splitting, TRIM, BREAK, OFFSET") {
        fun q(a: Double, b: Double) = PointD(a, b)
        val rnd = java.util.Random(27)
        val w = Math.sqrt(0.5)
        val circle = SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0), q(-1.0, 1.0), q(-1.0, 0.0), q(-1.0, -1.0), q(0.0, -1.0), q(1.0, -1.0), q(1.0, 0.0)), listOf(1.0, w, 1.0, w, 1.0, w, 1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 4.0, 4.0, 4.0))
        var bad = 0
        for (k in 0 until 150) {
            val sd = when (k % 3) { 0 -> splineThrough(List(4 + rnd.nextInt(6)) { q(rnd.nextDouble() * 30 - 15, rnd.nextDouble() * 30 - 15) }); 1 -> splineFromCV(List(4 + rnd.nextInt(6)) { q(rnd.nextDouble() * 30 - 15, rnd.nextDouble() * 30 - 15) }); else -> circle } ?: continue
            val u = sd.u0 + (sd.u1 - sd.u0) * (0.02 + 0.96 * rnd.nextDouble())
            val (l, r) = splitSpline(sd, u) ?: run { bad++; null to null }
            if (l == null || r == null) continue
            val tol = 1e-10 * Math.max(1.0, sd.size)
            val onL = (0..10).all { i -> val uu = l.u0 + (l.u1 - l.u0) * i / 10; nearP(l.eval(uu), sd.eval(uu), tol) }
            val onR = (0..10).all { i -> val uu = r.u0 + (r.u1 - r.u0) * i / 10; nearP(r.eval(uu), sd.eval(uu), tol) }
            val ends = nearP(l.end(), sd.eval(u), tol) && nearP(r.start(), sd.eval(u), tol) && nearP(l.start(), sd.start(), tol) && nearP(r.end(), sd.end(), tol)
            val len = Math.abs(l.length() + r.length() - sd.length()) < 2e-5 * sd.length()
            if (!(onL && onR && ends && len && l.problem() == null && r.problem() == null && near(l.u1, u, 1e-12) && near(r.u0, u, 1e-12))) bad++
        }
        check("150 random fit / CV / NURBS-circle splines split at a random parameter: both halves are exact (same points on the same parameters), meet at the split point, lengths add up", bad == 0, "bad=$bad")
        val (cl, cr) = splitSpline(circle, 1.3)!!
        check("the rational circle split at u = 1.3: both pieces stay exactly on the unit circle (weights split correctly)", (0..100).all { near(cl.eval(cl.u0 + (cl.u1 - cl.u0) * it / 100).len(), 1.0, 1e-12) && near(cr.eval(cr.u0 + (cr.u1 - cr.u0) * it / 100).len(), 1.0, 1e-12) } && cl.weights != null && cr.weights != null)
        check("splitting at or beyond the ends gives null; at an existing knot works", splitSpline(circle, 0.0) == null && splitSpline(circle, 4.0) == null && splitSpline(circle, 5.0) == null && splitSpline(circle, 2.0) != null)
        val sub = subSpline(circle, 0.7, 2.9)!!
        check("subSpline(0.7, 2.9) is the same curve on that range", (0..20).all { i -> val uu = 0.7 + 2.2 * i / 20; nearP(sub.eval(uu), circle.eval(uu), 1e-12) } && near(sub.u0, 0.7, 1e-12) && near(sub.u1, 2.9, 1e-12))
        var badP = 0
        for (k in 0 until 100) { val sd = splineThrough(List(5) { q(rnd.nextDouble() * 30 - 15, rnd.nextDouble() * 30 - 15) })!!; val u = sd.u0 + (sd.u1 - sd.u0) * rnd.nextDouble(); if (!nearP(sd.eval(splParam(sd, sd.eval(u))), sd.eval(u), 1e-8)) badP++ }
        check("splParam finds the parameter of a point on the curve (100 random)", badP == 0, "bad=$badP")
        // the parabola y = 2x - x^2/2, x = 0..4; arc length from a to b by Simpson (independent of the spline code)
        val parab = SplineData(2, listOf(q(0.0, 0.0), q(2.0, 4.0), q(4.0, 0.0)), null, listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        fun parLen(a: Double, b: Double): Double {
            val n = 200000
            val h = (b - a) / n
            fun f(x: Double): Double = Math.sqrt(1 + (2 - x) * (2 - x))
            var s = f(a) + f(b)
            for (i in 1 until n) {
                val wgt = if (i % 2 == 1) 4 else 2
                s += f(a + h * i) * wgt
            }
            return s * h / 3
        }
        fun yOf(x: Double) = 2 * x - x * x / 2
        val pS = SplineS(parab, null, "0")
        val t1 = zoomEng(pS, line(1.0, -1.0, 1.0, 5.0))
        t1.submit("TR"); pick(t1, 0.5, yOf(0.5))
        val r1 = t1.doc.shapes.filterIsInstance<SplineS>().single()
        check("TRIM the left of the parabola at x = 1: one spline from (1,1.5) to (4,0), length = integral of sqrt(1+(2-x)^2) from 1 to 4", nearP(r1.sp.start(), q(1.0, 1.5), 1e-9) && nearP(r1.sp.end(), q(4.0, 0.0), 1e-9) && abs(r1.sp.length() - parLen(1.0, 4.0)) < 2e-5 * parLen(1.0, 4.0) && r1.fit == null, "${r1.sp.start()} ${r1.sp.end()} ${r1.sp.length()} ${parLen(1.0, 4.0)}")
        check("... and the remainder is still exactly the parabola (20 points within 1e-9)", (0..20).all { i -> val p = r1.sp.eval(r1.sp.u0 + (r1.sp.u1 - r1.sp.u0) * i / 20); Math.abs(p.y - yOf(p.x)) < 1e-9 })
        val t2 = zoomEng(pS, line(1.0, -1.0, 1.0, 5.0), line(3.0, -1.0, 3.0, 5.0))
        t2.submit("TR"); pick(t2, 2.0, 2.0)
        val r2 = t2.doc.shapes.filterIsInstance<SplineS>().sortedBy { it.sp.start().x }
        check("TRIM the middle between two cuts: two pieces, x 0..1 and x 3..4, with the integral lengths", r2.size == 2 && nearP(r2[0].sp.start(), q(0.0, 0.0), 1e-9) && nearP(r2[0].sp.end(), q(1.0, 1.5), 1e-9) && nearP(r2[1].sp.start(), q(3.0, 1.5), 1e-9) && nearP(r2[1].sp.end(), q(4.0, 0.0), 1e-9) && abs(r2[0].sp.length() - parLen(0.0, 1.0)) < 2e-5 * parLen(0.0, 1.0) && abs(r2[1].sp.length() - parLen(3.0, 4.0)) < 2e-5 * parLen(3.0, 4.0), r2.map { it.sp.start().toString() }.toString())
        val t3 = zoomEng(pS, line(3.0, -1.0, 3.0, 5.0))
        t3.submit("TR"); pick(t3, 3.5, yOf(3.5))
        check("TRIM the right of a single cut at x = 3: the left part x 0..3 stays", t3.doc.shapes.filterIsInstance<SplineS>().single().sp.let { nearP(it.start(), q(0.0, 0.0), 1e-9) && nearP(it.end(), q(3.0, 1.5), 1e-9) })
        val t4 = zoomEng(SplineS(circle, null, "0"), line(-2.0, 0.5, 2.0, 0.5))
        t4.submit("TR"); pick(t4, 1.0, 0.0)
        check("TRIM refuses a closed spline with a message", t4.doc.shapes.size == 2 && t4.history.last().contains("closed splines cannot be trimmed"), t4.history.last())
        t4.escape()
        val b = breakShape(pS, q(1.0, 1.5), q(3.0, 1.5))!!.filterIsInstance<SplineS>()
        check("BREAK between (1,1.5) and (3,1.5): two splines, x 0..1 and x 3..4", b.size == 2 && nearP(b[0].sp.end(), q(1.0, 1.5), 1e-9) && nearP(b[1].sp.start(), q(3.0, 1.5), 1e-9) && nearP(b[0].sp.start(), q(0.0, 0.0)) && nearP(b[1].sp.end(), q(4.0, 0.0)))
        check("BREAK at one end leaves one piece; at a single point or a closed spline: refused", breakShape(pS, q(-1.0, -3.0), q(1.0, 1.5))!!.size == 1 && breakShape(pS, q(1.0, 1.5), q(1.0, 1.5)) == null && breakShape(SplineS(circle, null, "0"), q(1.0, 0.0), q(0.0, 1.0)) == null)
        // OFFSET
        val up = offsetShape(pS, 0.5, q(2.0, 6.0)) as SplineS
        check("OFFSET of the parabola by 0.5 to the upper side: every point of the result is 0.5 from the original (400 samples within 1e-4), it starts at (0,0) + 0.5 * left normal", (0..400).all { i -> abs(distTo(SplC(parab), up.sp.eval(up.sp.u0 + (up.sp.u1 - up.sp.u0) * i / 400)) - 0.5) < 1e-4 } && nearP(up.sp.start(), q(-0.5 * 2 / Math.sqrt(5.0), 0.5 / Math.sqrt(5.0)), 1e-9) && nearP(up.sp.eval((up.sp.u0 + up.sp.u1) / 2), q(2.0, 2.5), 1e-4), up.sp.start().toString())
        val inn = offsetShape(pS, 0.9, q(2.0, 0.0)) as SplineS
        check("OFFSET to the inner side by 0.9 (curvature radius at the apex is 1): fine; by 1.5: folds over itself, refused", (0..400).all { i -> abs(distTo(SplC(parab), inn.sp.eval(inn.sp.u0 + (inn.sp.u1 - inn.sp.u0) * i / 400)) - 0.9) < 1e-4 } && offsetShape(pS, 1.5, q(2.0, 0.0)) == null)
        val quarter = SplineS(SplineData(2, listOf(q(1.0, 0.0), q(1.0, 1.0), q(0.0, 1.0)), listOf(1.0, w, 1.0), listOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)), null, "0")
        val o1 = offsetShape(quarter, 0.5, q(2.0, 2.0)) as SplineS
        val o2 = offsetShape(quarter, 0.5, q(0.2, 0.2)) as SplineS
        check("OFFSET of the NURBS quarter circle by 0.5: radius 1.5 outside, radius 0.5 inside (to 3e-5); inside by 1.5: refused", (0..200).all { i -> near(o1.sp.eval(o1.sp.u0 + (o1.sp.u1 - o1.sp.u0) * i / 200).len(), 1.5, 3e-5) && near(o2.sp.eval(o2.sp.u0 + (o2.sp.u1 - o2.sp.u0) * i / 200).len(), 0.5, 3e-5) } && offsetShape(quarter, 1.5, q(0.2, 0.2)) == null)
        check("OFFSET of a closed spline is refused; zero / NaN distance too", offsetShape(SplineS(circle, null, "0"), 0.5, q(3.0, 3.0)) == null && offsetShape(pS, 0.0, q(2.0, 6.0)) == null && offsetShape(pS, Double.NaN, q(2.0, 6.0)) == null)
        var acc = 0; var badO = 0; var tried = 0
        for (k in 0 until 100) {
            val ph = rnd.nextDouble() * 6; val cnt = 5 + rnd.nextInt(5)
            val sd = splineThrough(List(cnt) { i -> q(4.0 * i + rnd.nextDouble() - 0.5, 6.0 * Math.sin(0.5 * i + ph) + rnd.nextDouble() - 0.5) }) ?: continue
            // the offset distance must stay below the tightest bend (radius of curvature estimated from the flattened curve), else the offset folds over itself
            var minR = Double.MAX_VALUE
            val fp = sd.flat
            for (i in 1 until fp.size - 1) { val a1 = fp[i - 1].second; val b1 = fp[i].second; val c1 = fp[i + 1].second; val ab = b1 - a1; val bc = c1 - b1; val cr = ab.cross(bc); val den = ab.len() * bc.len() * (c1 - a1).len(); if (den > 0 && Math.abs(cr) > 1e-12) minR = Math.min(minR, den / (2 * Math.abs(cr))) }
            val dd = Math.min(0.03 * sd.size, 0.3 * minR)
            tried++
            val res = offsetShape(SplineS(sd, null, "0"), dd, sd.eval(sd.u0 + (sd.u1 - sd.u0) * rnd.nextDouble()) + q(rnd.nextDouble() * 4 - 2, rnd.nextDouble() * 4 - 2)) as? SplineS ?: continue
            acc++
            if (!(0..300).all { i -> abs(distTo(SplC(sd), res.sp.eval(res.sp.u0 + (res.sp.u1 - res.sp.u0) * i / 300)) - dd) < 2e-4 * dd + 2e-6 * sd.size }) badO++
        }
        check("100 random gently curving fit splines (sine-like with jitter) offset by 30% of their tightest bend radius (or 3% of size): at least 90 accepted, all of them within 2e-4 of the offset distance everywhere", badO == 0 && acc >= 90, "accepted=$acc of $tried bad=$badO")
        val c5 = zoomEng(pS)
        c5.offDist = 0.5; c5.submit("O"); c5.enterKey(); pick(c5, 2.0, 2.0); pick(c5, 2.0, 6.0)
        check("OFFSET through the command: the original stays, a second spline appears 0.5 above", c5.doc.shapes.filterIsInstance<SplineS>().size == 2 && c5.doc.shapes.filterIsInstance<SplineS>().any { s -> nearP(s.sp.eval((s.sp.u0 + s.sp.u1) / 2), q(2.0, 2.5), 1e-4) })
        c5.escape()
        val c6 = zoomEng(pS)
        c6.offDist = 1.5; c6.submit("O"); c6.enterKey(); pick(c6, 2.0, 2.0); pick(c6, 2.0, 0.0)
        check("OFFSET by too much (folds): a message, nothing added", c6.doc.shapes.size == 1 && c6.history.last().contains("Cannot offset"), c6.history.last())
        c6.escape()
    }
    println("passed=$passed failed=$failed")
    failures.forEach { println(it) }
    if (failed > 0) System.exit(1)
}
