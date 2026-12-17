package com.example.minicad

import kotlin.math.*

class Guide(val o: PointD, val dir: PointD, val fwd: Boolean, val fromTrack: Boolean = false)
class Resolved(val point: PointD, val snap: SnapPt?, val guides: List<Guide>, val tip: String?)
class Grip(val id: Long, val idx: Int, val p: PointD)

/** "10<45", "5,3", "@5,3", "#5,3", "<30", "10" (direct distance along the cursor direction). */
fun parsePoint(t0: String, base: PointD?, cur: PointD, relDefault: Boolean, u: Units = DisplayUnits.current): PointD? {
    var t = t0.trim()
    if (t.isEmpty()) return null
    var isAbs = false
    var isRel = false
    if (t[0] == '#') { isAbs = true; t = t.substring(1) } else if (t[0] == '@') { isRel = true; t = t.substring(1) }
    val relative = base != null && !isAbs && (isRel || relDefault)
    if (t.startsWith("<")) {
        val a = Math.toRadians(u.parseAngle(t.substring(1)) ?: return null)
        val b = base ?: return null
        val dir = PointD(cos(a), sin(a))
        return b + dir * max(0.0, (cur - b).dot(dir))
    }
    if (t.contains('<')) {
        val i = t.indexOf('<')
        val l = u.parseLength(t.substring(0, i)) ?: return null
        val a = Math.toRadians(u.parseAngle(t.substring(i + 1)) ?: return null)
        val v = PointD(l * cos(a), l * sin(a))
        return if (relative) base!! + v else v
    }
    if (t.contains(',')) {
        val ps = t.split(',')
        if (ps.size != 2) return null
        val x = u.parseLength(ps[0]) ?: return null
        val y = u.parseLength(ps[1]) ?: return null
        val v = PointD(x, y)
        return if (relative) base!! + v else v
    }
    val l = u.parseLength(t) ?: return null
    val b = base ?: return null
    val dir = cur - b
    if (dir.len() < 1e-12) return null
    return b + dir.unit() * l
}

class Engine {
    val doc = Drawing()
    val sel = LinkedHashSet<Long>()
    var cmd: Command? = null
    var lastCmd: String? = null

    // status-bar modes
    var dynOn = true
    var osnapOn = true
    var otrackOn = true
    var polarOn = false
    var orthoOn = false
    var gridSnapOn = false
    var gridOn = true
    var lwtOn = false
    var polarIncr = 45.0
    val osnapTypes = mutableSetOf(SnapType.END, SnapType.MID, SnapType.CEN, SnapType.QUA, SnapType.INT, SnapType.NOD)

    // remembered command settings
    var filletR = 0.0
    var filletTrim = true
    var polySides = 4
    var textHeight = 2.5
    var textAlign = 0
    var polyInscribed = true
    var chamD1 = 5.0
    var chamD2 = 5.0
    var chamAngle = 45.0
    var chamByAngle = false
    var offDist = 10.0
    /** HATCH settings: SOLID / LINES / CROSS, pattern angle in degrees, line spacing in drawing units. */
    var hatchPattern = HATCH_LINES
    var hatchAngle = 45.0
    var hatchSpacing = 5.0
    var lenDelta = 10.0

    // view info (set by the view)
    var viewScale = 4.0
    var dp = 2.0
    var touchMode = false
    /** Touch aiming: the crosshair floats above the finger (and a magnifier shows the snap point). */
    var aimOffset = true

    // pointer state
    var raw = PointD(0.0, 0.0)
    var cur = Resolved(PointD(0.0, 0.0), null, emptyList(), null)
    val tracked = ArrayList<PointD>()
    var trackCandidate: PointD? = null
    var typed = ""
    // dynamic-input fields (Length/Angle, Width/Height): Tab locks a field and moves to the next
    var dynIdx = 0
    val dynText = arrayOf("", "")
    val dynLock = booleanArrayOf(false, false)
    var hotGrip: Grip? = null
    var windowA: PointD? = null
    var windowB: PointD? = null
    val history = ArrayList<String>()

    private var downRaw: PointD? = null
    private var moved = false
    private var dragCand = false
    private var gripPressed = false

    var onChange: () -> Unit = {}
    var onZoomExtents: () -> Unit = {}
    var onPan: () -> Unit = {}
    var onLayers: () -> Unit = {}
    /** Long text output (LIST). The UI shows it in a dialog; headless callers can read [lastReport]. */
    var onReport: (String) -> Unit = {}
    var lastReport: String = ""
    fun report(text: String) { lastReport = text; onReport(text) }

    private var isoBackup: Map<String, Boolean>? = null

    // ------------------------------------------------------------ dynamic input fields
    fun resetDyn() { dynIdx = 0; dynText[0] = ""; dynText[1] = ""; dynLock[0] = false; dynLock[1] = false }

    fun updateTyped(s: String) {
        if (s == typed) return
        typed = s
        cur = resolve(raw)
        onChange()
    }

    private fun dynValues(c: Command): List<Double?> {
        val n = c.dynNames.size
        return List(n) { i ->
            val t = if (i == dynIdx && typed.isNotBlank()) typed else if (dynLock[i]) dynText[i] else ""
            parseDyn(c.dynNames[i], t)
        }
    }

    /** Tab: lock the field being typed and jump to the next one (Length -> Angle -> Length ...). */
    fun dynTab(): Boolean {
        val c = cmd ?: return false
        val n = c.dynNames.size
        if (!dynOn || n == 0 || c.selecting || !c.wantsPoint) return false
        val t = typed.trim()
        if (parseDyn(c.dynNames[dynIdx], t) != null) { dynText[dynIdx] = t; dynLock[dynIdx] = true }
        else if (t.isEmpty()) dynLock[dynIdx] = false
        dynIdx = (dynIdx + 1) % n
        typed = if (dynLock[dynIdx]) dynText[dynIdx] else ""
        cur = resolve(raw)
        onChange()
        return true
    }

    // ------------------------------------------------------------ helpers
    fun msg(s: String) { history.add(s); while (history.size > 40) history.removeAt(0); onChange() }

    fun layerOf(s: Shape): Layer? = doc.layerOf(s.layer)
    fun isVisible(s: Shape) = layerOf(s)?.visible ?: true
    /** Subset of [ids] that may be modified (layer visible and not locked). */
    fun editableIds(ids: Set<Long>): Set<Long> = ids.filter { id -> doc.shapeById(id)?.let { isSelectable(it) } == true }.toSet()

    fun isSelectable(s: Shape) = layerOf(s)?.let { it.visible && !it.locked } ?: true
    fun visibleShapes(): List<Shape> = doc.shapes.filter { isVisible(it) }
    fun selectedShapes(): List<Shape> = doc.shapes.filter { it.id in sel }

    val prompt: String
        get() = cmd?.prompt ?: (if (hotGrip != null) "** STRETCH **  Specify stretch point:" else "Command:  type L, M, TR ... or pick objects")

    fun gridStep(): Double {
        val minPx = 14.0 * dp
        val decade = 10.0.pow(floor(log10(minPx / viewScale)))
        for (m in doubleArrayOf(1.0, 2.0, 5.0, 10.0)) if (decade * m * viewScale >= minPx) return decade * m
        return decade * 10
    }

    /** Every object within the pick tolerance of [p], nearest first (the top-most one first among equals). */
    fun pickAll(p: PointD, selectableOnly: Boolean = true): List<Shape> {
        val tol = (if (touchMode) 16.0 else 10.0) * dp / viewScale
        return doc.shapes.asReversed()
            .filter { isVisible(it) && (!selectableOnly || isSelectable(it)) }
            .map { it to hitDist(it, p, tol) }
            .filter { it.second < tol }
            .sortedBy { it.second }          // stable: ties keep the top-most object first
            .map { it.first }
    }

    fun pickShape(p: PointD, selectableOnly: Boolean = true): Shape? = pickAll(p, selectableOnly).firstOrNull()

    // ------------------------------------------------------------ selection state
    /** The selection made by the last editing command ("Previous" option). */
    var prevSel: Set<Long> = emptySet()
    /** While true, selection actions (taps, windows, fence, All, Previous, Last) REMOVE from the selection. */
    var selRemove = false
    val fencePts = ArrayList<PointD>()
    var fenceActive = false
    var similarMode = SimilarMode.ALL
    private var lastTapAt: PointD? = null
    private var lastTapIds: List<Long> = emptyList()
    private var cycleIdx = 0
    private var cycleAdded: Long? = null

    /** Chips offered by the UI while a command asks for objects. */
    val selectionChips: List<String> get() =
        if (fenceActive) listOf("Done") else listOf("All", "Previous", "Last", "Fence", if (selRemove) "Add" else "Remove")

    private fun applySel(ids: Collection<Long>) { if (selRemove) sel.removeAll(ids.toSet()) else sel.addAll(ids) }

    private fun selectable(s: Shape) = isVisible(s) && isSelectable(s)

    /** Objects whose window (fully inside) or crossing (touching) test against [box] succeeds. */
    fun shapesInBox(box: Box, crossing: Boolean): List<Shape> =
        doc.shapes.filter { selectable(it) && (if (crossing) crossesBox(it, box) else insideBox(it, box)) }

    fun finishFence() {
        val pts = fencePts.toList()
        fenceActive = false; fencePts.clear()
        if (pts.size < 2) { msg("Fence needs at least 2 points - cancelled."); onChange(); return }
        val hits = doc.shapes.filter { selectable(it) && crossesPath(it, pts) }
        applySel(hits.map { it.id })
        msg("Fence: ${hits.size} object(s) ${if (selRemove) "removed from" else "added to"} the selection")
        onChange()
    }

    /** Selection options typed (or tapped as chips) while a command asks for objects. Returns true if handled. */
    private fun selectionOption(t: String): Boolean {
        val u = t.trim().uppercase()
        if (fenceActive) { if (u == "DONE") { finishFence(); return true }; return false }
        when (u) {
            "ALL" -> selectAll()
            "P", "PREVIOUS" -> {
                val ids = prevSel.filter { id -> doc.shapeById(id)?.let { selectable(it) } == true }
                if (ids.isEmpty()) msg("No previous selection (or those objects are gone, hidden or locked).")
                else { applySel(ids); msg("Previous: ${ids.size} object(s) ${if (selRemove) "removed" else "selected"}") }
            }
            "L", "LAST" -> {
                val s = doc.shapes.lastOrNull { selectable(it) }
                if (s == null) msg("Nothing to select.") else { applySel(listOf(s.id)); msg("Last object ${if (selRemove) "removed" else "selected"}") }
            }
            "F", "FENCE" -> { fenceActive = true; fencePts.clear(); msg("Fence: tap points along the fence line, Enter / Done to select what it crosses (Esc cancels the fence).") }
            "R", "REMOVE" -> { selRemove = true; msg("Remove mode: tap or drag objects to take them OUT of the selection. Tap Add to switch back.") }
            "A", "ADD" -> { selRemove = false; msg("Add mode.") }
            else -> return false
        }
        onChange()
        return true
    }

    fun bounds(): Box? {
        val bs = visibleShapes().map { bboxOf(it) }
        if (bs.isEmpty()) return null
        return Box(bs.minOf { it.x0 }, bs.minOf { it.y0 }, bs.maxOf { it.x1 }, bs.maxOf { it.y1 })
    }

    // ------------------------------------------------------------ document edits
    fun add(list: List<Shape>) {
        if (list.isEmpty()) return
        doc.update { it.copy(shapes = it.shapes + list) }
        onChange()
    }

    /** Adds freshly DRAWN objects (not copies): they get the current CELTSCALE. */
    fun addNew(list: List<Shape>) {
        val k = doc.celtscale
        add(if (k == 1.0) list else list.map { it.withProps(it.props.copy(ltscale = k)) })
    }

    /** LTSCALE / CELTSCALE. One undo step. Returns an error text or null. */
    /** Drawing units for display and typed input (one undo step). */
    fun setUnits(u: Units) { doc.update { it.copy(units = u) }; onChange() }

    val units: Units get() = doc.units
    val dimStyle: DimStyle get() = doc.dimStyle

    /** Dimension style (text height, arrow size, extension gaps, overall scale); one undo step. */
    fun setDimStyle(ds: DimStyle) { doc.update { it.copy(dimStyle = ds) }; onChange() }

    /** Typed value of a dynamic-input field: Angle -> degrees, Scale -> plain number, everything else -> a length. */
    private fun parseDyn(name: String, t: String): Double? = when (name) {
        "Angle" -> units.parseAngle(t)
        "Scale" -> t.trim().toNum()
        else -> units.parseLength(t)
    }

    fun setLtScale(v: Double, entityDefault: Boolean): String? {
        if (!(v > 0) || !v.isFinite()) return "Scale must be a positive number."
        doc.update { if (entityDefault) it.copy(celtscale = v) else it.copy(ltscale = v) }
        onChange()
        return null
    }

    fun mapShapes(ids: Set<Long>, f: (Shape) -> Shape) {
        doc.update { st -> st.copy(shapes = st.shapes.map { if (it.id in ids) f(it) else it }) }
        onChange()
    }

    fun replaceShapes(remove: Set<Long>, addList: List<Shape>) {
        doc.update { st -> st.copy(shapes = st.shapes.filter { it.id !in remove } + addList) }
        onChange()
    }

    fun erase(ids: Set<Long>) { replaceShapes(ids, emptyList()); sel.removeAll(ids) }

    fun eraseSelected() { if (sel.isNotEmpty()) erase(sel.toSet()) }

    fun transformSelected(t: Xform, copy: Boolean) {
        val sh = selectedShapes()
        if (copy) add(sh.map { it.xf(t).fresh() })
        else mapShapes(sh.map { it.id }.toSet()) { it.xf(t) }
    }

    fun explodeSelected(): Int {
        val polys = selectedShapes().filterIsInstance<PolyS>()
        if (polys.isEmpty()) return 0
        replaceShapes(polys.map { it.id }.toSet(), polys.flatMap { explodePoly(it) })
        return polys.size
    }

    fun joinSelected(): Boolean {
        val r = joinShapes(selectedShapes()) ?: return false
        replaceShapes(r.first, r.second)
        return true
    }

    /** A single editable object: for a polyline, ONE of its segments; [siblings] are the other segments. Nothing is modified. */
    class EditTarget(val work: Shape, val sourceId: Long, val siblings: List<Shape>)

    /** Resolves what TRIM / EXTEND / BREAK should work on WITHOUT touching the drawing (polylines -> nearest segment). */
    fun resolveTarget(s: Shape, rawPt: PointD): EditTarget? {
        if (s is DimS) return null
        if (s !is PolyS) return EditTarget(s, s.id, emptyList())
        val lines = explodePoly(s)
        if (lines.isEmpty()) return null
        val w = lines.minByOrNull { hitDist(it, rawPt) } ?: return null
        return EditTarget(w, s.id, lines.filter { it.id != w.id })
    }

    /** The one place a resolved target is written back: source removed, untouched siblings + results added. */
    fun commitEdit(t: EditTarget, results: List<Shape>) = replaceShapes(setOf(t.sourceId), t.siblings + results)

    // ------------------------------------------------------------ layers
    fun purgeSelection() {
        sel.retainAll { id -> doc.shapeById(id)?.let { isSelectable(it) } ?: false }
    }

    fun layerNew(): String {
        var i = 1
        while (doc.layerOf("Layer$i") != null) i++
        val n = "Layer$i"
        doc.update { it.copy(layers = it.layers + Layer(n)) }
        onChange()
        return n
    }

    fun layerUpdate(name: String, f: (Layer) -> Layer): String? {
        val old = doc.layerOf(name) ?: return "No such layer"
        val nw = f(old)
        if (nw.frozen && name == doc.current) return "Cannot freeze the current layer"
        doc.update { st -> st.copy(layers = st.layers.map { if (it.name == name) nw else it }) }
        purgeSelection()
        onChange()
        return null
    }

    fun layerDelete(name: String): String? {
        if (name == "0") return "Layer 0 cannot be deleted"
        if (name == doc.current) return "The current layer cannot be deleted"
        if (doc.shapes.any { it.layer == name }) return "Layer \"$name\" contains objects and cannot be deleted"
        doc.update { st -> st.copy(layers = st.layers.filter { it.name != name }) }
        onChange()
        return null
    }

    fun layerRename(old: String, nw0: String): String? {
        val nw = nw0.trim()
        if (old == "0") return "Layer 0 cannot be renamed"
        if (nw.isEmpty()) return "Name cannot be empty"
        if (doc.layers.any { it.name.equals(nw, true) && it.name != old }) return "A layer named \"$nw\" already exists"
        doc.update { st ->
            st.copy(
                layers = st.layers.map { if (it.name == old) it.copy(name = nw) else it },
                shapes = st.shapes.map { if (it.layer == old) it.withLayer(nw) else it },
                current = if (st.current == old) nw else st.current
            )
        }
        onChange()
        return null
    }

    fun setCurrentLayer(name: String): String? {
        val l = doc.layerOf(name) ?: return "No such layer"
        if (l.frozen) return "Cannot set a frozen layer current"
        doc.update { it.copy(current = name) }
        onChange()
        return null
    }

    fun changeLayerOfSelection(name: String) {
        val ids = sel.toSet()
        if (ids.isEmpty()) return
        mapShapes(ids) { it.withLayer(name) }
        purgeSelection()
    }

    fun layIso() {
        val keep = selectedShapes().map { it.layer }.toSet().ifEmpty { setOf(doc.current) }
        isoBackup = doc.layers.associate { it.name to it.on }
        doc.update { st -> st.copy(layers = st.layers.map { if (it.name in keep) it.copy(on = true) else it.copy(on = false) }) }
        purgeSelection()
        msg("LAYISO: isolated ${keep.joinToString()}")
    }

    fun layUniso() {
        val b = isoBackup
        doc.update { st -> st.copy(layers = st.layers.map { it.copy(on = b?.get(it.name) ?: true) }) }
        isoBackup = null
        msg("LAYUNISO: layers restored")
    }

    // ------------------------------------------------------------ commands
    fun runAlias(raw0: String): Boolean {
        val n = raw0.trim().uppercase()
        if (n.isEmpty()) return false
        when (n) {
            "U", "UNDO" -> { undo(); return true }
            "REDO" -> { redo(); return true }
            "ZE", "ZOOM", "Z", "ZOOME" -> { onZoomExtents(); return true }
            "P", "PAN" -> { onPan(); return true }
            "LA", "LAYER" -> { onLayers(); return true }
            "LAYISO" -> { layIso(); return true }
            "LTS", "LTSCALE" -> { begin(ScaleSettingCmd(this, false)); lastCmd = n; return true }
            "CELTSCALE" -> { begin(ScaleSettingCmd(this, true)); lastCmd = n; return true }
            "LAYUNISO" -> { layUniso(); return true }
        }
        val c: Command = when (n) {
            "L", "LINE" -> LineCmd(this)
            "PO", "POINT" -> PointCmd(this)
            "EL", "ELLIPSE" -> EllipseCmd(this)
            "H", "HATCH" -> HatchCmd(this)
            "SPL", "SPLINE" -> SplineCmd(this)
            "RAY" -> RayCmd(this)
            "XL", "XLINE" -> XlineCmd(this)
            "PL", "PLINE", "POLYLINE" -> PlineCmd(this)
            "REC", "RECT", "RECTANG", "RECTANGLE" -> RectCmd(this)
            "C", "CIRCLE" -> CircleCmd(this)
            "A", "ARC" -> ArcCmd(this)
            "DLI", "DIMLINEAR" -> DimCmd(this, false)
            "DAL", "DIMALIGNED" -> DimCmd(this, true)
            "E", "ERASE" -> EraseCmd(this)
            "M", "MOVE" -> MoveCmd(this)
            "CO", "CP", "COPY" -> CopyCmd(this)
            "RO", "ROTATE" -> RotateCmd(this)
            "SC", "SCALE" -> ScaleCmd(this)
            "MI", "MIRROR" -> MirrorCmd(this)
            "O", "OFFSET" -> OffsetCmd(this)
            "TR", "TRIM" -> TrimCmd(this, false)
            "EX", "EXTEND" -> TrimCmd(this, true)
            "F", "FILLET" -> FilletCmd(this, false)
            "CHA", "CHAMFER" -> FilletCmd(this, true)
            "S", "STRETCH" -> StretchCmd(this)
            "AR", "ARRAY" -> ArrayCmd(this)
            "X", "EXPLODE" -> ExplodeCmd(this)
            "BR", "BREAK" -> BreakCmd(this)
            "J", "JOIN" -> JoinCmd(this)
            "LEN", "LENGTHEN" -> LengthenCmd(this)
            "CHPROP" -> ChPropCmd(this)
            "MA", "MATCHPROP" -> MatchPropCmd(this)
            "PE", "PEDIT" -> PeditCmd(this)
            "SEL", "SELECT" -> SelectCmd(this)
            "QSE", "QSELECT" -> QSelectCmd(this)
            "SSM", "SELECTSIMILAR" -> SelectSimilarCmd(this)
            "UN", "UNITS" -> UnitsCmd(this)
            "DRA", "DIMRAD", "DIMRADIUS" -> DimRadialCmd(this, false)
            "DDI", "DIMDIA", "DIMDIAMETER" -> DimRadialCmd(this, true)
            "DAN", "DIMANG", "DIMANGULAR" -> DimAngularCmd(this)
            "DCE", "DIMCENTER" -> DimCenterCmd(this)
            "D", "DST", "DIMSTYLE" -> DimStyleCmd(this)
            "DT", "TEXT" -> TextCmd(this, false)
            "T", "MT", "MTEXT" -> TextCmd(this, true)
            "ED", "DDEDIT" -> TextEditCmd(this)
            "DI", "DIST" -> DistCmd(this)
            "ID" -> IdCmd(this)
            "AA", "AREA" -> AreaCmd(this)
            "LI", "LS", "LIST" -> ListCmd(this)
            "POL", "POLYGON" -> PolygonCmd(this)
            else -> return false
        }
        lastCmd = n
        begin(c)
        return true
    }

    private fun begin(c: Command) {
        val old = cmd
        if (old != null) { old.cancel(); finish() }
        hotGrip = null
        selRemove = false; fenceActive = false; fencePts.clear()
        typed = ""; resetDyn()
        doc.beginGroup()
        cmd = c
        c.start()
        cur = resolve(raw)
        onChange()
    }

    fun finish() {
        val c = cmd
        cmd = null
        selRemove = false; fenceActive = false; fencePts.clear()
        if (c is SelCommand) {
            if (sel.isNotEmpty()) prevSel = LinkedHashSet(sel)      // "Previous" in the next selection
            if (!c.keepSelection) sel.clear()
        }
        doc.endGroup()
        tracked.clear(); trackCandidate = null
        typed = ""; resetDyn(); hotGrip = null; windowA = null; windowB = null
        cur = resolve(raw)
        onChange()
    }

    fun escape() {
        if (fenceActive) { fenceActive = false; fencePts.clear(); msg("Fence cancelled."); typed = ""; resetDyn(); onChange(); return }
        val c = cmd
        if (c != null) { c.cancel(); finish() }
        else if (hotGrip != null) hotGrip = null
        else sel.clear()
        typed = ""; resetDyn()
        onChange()
    }

    /** Undo is available when a command can step back (e.g. LINE's Undo) or the history has a completed operation. */
    val canUndo: Boolean get() = cmd != null || doc.canUndo
    val canRedo: Boolean get() = cmd == null && doc.canRedo

    fun undo() {
        val c = cmd
        if (c != null) {
            // inside a command: step back within it (LINE/PLINE) or cancel it - never also undo the previous completed operation
            if (c.text("U")) { onChange(); return }
            c.cancel(); finish()
            msg("Command cancelled")
            return
        }
        if (doc.undo()) { sel.clear(); hotGrip = null; msg("Undo") }
        else msg("Nothing to undo")
    }

    fun redo() {
        if (doc.redo()) { sel.clear(); hotGrip = null; msg("Redo") } else msg("Nothing to redo")
    }

    /** File > Open / New. */
    fun openDocument(st: State) {
        cmd = null
        sel.clear(); tracked.clear(); trackCandidate = null
        hotGrip = null; windowA = null; windowB = null
        typed = ""; resetDyn(); isoBackup = null
        doc.load(st)
        cur = resolve(raw)
        onChange()
    }

    fun newDrawing() = openDocument(State(emptyList(), listOf(Layer("0")), "0"))

    val hasContent: Boolean get() = doc.shapes.isNotEmpty() || doc.layers.size > 1

    fun selectAll() {
        applySel(doc.shapes.filter { selectable(it) }.map { it.id })
        onChange()
    }

    /** Enter / Space / right-click. */
    fun enterKey() = submit("")

    fun submit(text: String) {
        val t = text.trim()
        typed = ""
        val c = cmd
        if (c == null) {
            if (t.isEmpty()) {
                if (hotGrip != null) { applyHotGrip(); return }
                val l = lastCmd
                if (l != null) runAlias(l) else onChange()
                return
            }
            if (!runAlias(t)) msg("Unknown command \"$t\".  Try L, PL, REC, C, A, M, CO, RO, SC, MI, O, TR, EX, F, CHA, S, AR, X, BR, J, LEN, DLI, DAL, LA")
            return
        }
        if (t.isEmpty()) { if (fenceActive) { finishFence(); return }; c.enter(); onChange(); return }
        if (c is SelCommand && c.selecting && selectionOption(t)) return
        if (c.text(t)) { resetDyn(); onChange(); return }
        // object-snap tracking: a plain number places the point that far from the acquired point, along the tracking path
        val tg = cur.guides.singleOrNull()
        val tdist = units.parseLength(t)
        if (tg != null && tg.fromTrack && tdist != null && c.wantsPoint && !c.selecting) {
            val sgn = if (tg.fwd || (cur.point - tg.o).dot(tg.dir) >= 0) 1.0 else -1.0
            val pt = tg.o + tg.dir * (tdist * sgn)
            resetDyn(); raw = pt
            c.point(pt)
            tracked.clear(); trackCandidate = null
            onChange()
            return
        }
        // dynamic-input fields: locked Length/Angle (or Width/Height) build the point
        if (c.wantsPoint && dynOn && c.dynNames.isNotEmpty() && t.none { it == '<' || it == ',' || it == '@' || it == '#' }) {
            val tv = parseDyn(c.dynNames[dynIdx], t)
            if (t.isEmpty() || tv != null) {
                if (tv != null) { dynText[dynIdx] = t; dynLock[dynIdx] = true }
                val vals = List(c.dynNames.size) { i -> if (dynLock[i]) parseDyn(c.dynNames[i], dynText[i]) else null }
                if (vals.any { it != null }) {
                    val pt = c.dynApply(vals, cur.point)
                    if (pt != null) {
                        resetDyn()
                        raw = pt
                        c.point(pt)
                        tracked.clear(); trackCandidate = null
                        onChange()
                        return
                    }
                }
            }
        }
        if (c.wantsPoint) {
            val pt = parsePoint(t, c.base, cur.point, dynOn)
            if (pt != null) {
                resetDyn()
                raw = pt
                c.point(pt)
                tracked.clear(); trackCandidate = null
                onChange()
                return
            }
        }
        msg("Invalid input: $t")
    }

    // ------------------------------------------------------------ pointer input
    fun hover(p: PointD) { raw = p; cur = resolve(p); onChange() }

    fun cancelPointer() { downRaw = null; moved = false; dragCand = false; gripPressed = false; windowA = null; windowB = null; onChange() }

    fun pointerDown(p: PointD) {
        hover(p)
        downRaw = p; moved = false; dragCand = false; gripPressed = false
        if (cmd == null && hotGrip == null) {
            val g = gripAt(p)
            if (g != null) { hotGrip = g; gripPressed = true; cur = resolve(p); onChange(); return }
        }
        val c = cmd
        val canSelect = (c == null && hotGrip == null) || (c != null && c.selecting)
        if (canSelect && pickShape(p) == null) dragCand = true
    }

    fun pointerMove(p: PointD) {
        hover(p)
        val d0 = downRaw ?: return
        if (!moved && p.dist(d0) * viewScale > 8.0 * dp) moved = true
        if (moved && dragCand) { windowA = d0; windowB = p; onChange() }
    }

    fun pointerUp(p: PointD, shift: Boolean) {
        hover(p)
        downRaw = null
        val wa = windowA
        windowA = null; windowB = null
        if (wa != null && moved) { finishWindow(wa, p, shift); moved = false; dragCand = false; onChange(); return }
        if (gripPressed) {
            gripPressed = false
            if (!moved) { onChange(); return }
            applyHotGrip(); return
        }
        moved = false; dragCand = false
        click(shift)
    }

    fun click(shift: Boolean) {
        if (hotGrip != null) { applyHotGrip(); return }
        val c = cmd
        if (c == null || c.selecting) { selectClick(shift); onChange(); return }
        c.point(cur.point)
        typed = ""; resetDyn()
        tracked.clear(); trackCandidate = null
        onChange()
    }

    private fun selectClick(shift: Boolean) {
        val c = cmd
        if (c is StretchCmd) { msg("Drag a crossing window (right-to-left) to pick objects to stretch."); return }
        if (fenceActive) { fencePts += raw; msg("Fence: ${fencePts.size} point(s) - tap more points, Enter / Done to select what the fence crosses"); return }
        val cands = pickAll(raw)
        if (cands.isEmpty()) { lastTapAt = null; if (!shift && c == null && !selRemove) sel.clear(); return }
        val ids = cands.map { it.id }
        val sameSpot = lastTapAt?.let { it.dist(raw) * viewScale <= 6.0 * dp } == true && ids == lastTapIds
        if (cands.size >= 2 && sameSpot) {
            // tapping the same spot again steps through the overlapping objects
            cycleIdx = (cycleIdx + 1) % cands.size
            val pick = cands[cycleIdx]
            if (selRemove) sel.remove(pick.id)
            else { cycleAdded?.let { sel.remove(it) }; sel.add(pick.id); cycleAdded = pick.id }
            msg("Overlapping objects: ${cycleIdx + 1} of ${cands.size} - tap again for the next")
            return
        }
        lastTapAt = raw; lastTapIds = ids; cycleIdx = 0; cycleAdded = null
        val s = cands[0]
        if (selRemove) sel.remove(s.id)
        else if (s.id in sel) { if (shift || touchMode) sel.remove(s.id) }
        else { sel.add(s.id); cycleAdded = s.id }
        if (cands.size >= 2) msg("${cands.size} overlapping objects here - tap the same spot again to cycle through them")
    }

    private fun finishWindow(a: PointD, b: PointD, shift: Boolean) {
        val box = boxOf(a, b)
        val c = cmd
        val crossing = b.x < a.x || c is StretchCmd
        val hits = shapesInBox(box, crossing)
        if (c is StretchCmd) { c.window(box, hits); return }
        if (shift || selRemove) hits.forEach { sel.remove(it.id) } else hits.forEach { sel.add(it.id) }
    }

    // ------------------------------------------------------------ grips
    fun gripAt(p: PointD): Grip? {
        val tol = (if (touchMode) 16.0 else 10.0) * dp / viewScale
        for (s in selectedShapes()) {
            gripPoints(s).forEachIndexed { i, gp -> if (gp.dist(p) < tol) return Grip(s.id, i, gp) }
        }
        return null
    }

    fun gripGhost(): Shape? {
        val g = hotGrip ?: return null
        val s = doc.shapeById(g.id) ?: return null
        return applyGrip(s, g.idx, cur.point)
    }

    private fun applyHotGrip() {
        val g = hotGrip ?: return
        hotGrip = null
        val np = cur.point
        mapShapes(setOf(g.id)) { applyGrip(it, g.idx, np) }
        tracked.clear(); trackCandidate = null
        onChange()
    }

    // ------------------------------------------------------------ snapping / tracking
    /** Dwell on a trackable snap: acquires it; dwelling on an already acquired point releases it (like AutoCAD). */
    fun toggleTrack(p: PointD): Boolean {
        val i = tracked.indexOfFirst { it.dist(p) < 1e-9 }
        val added = i < 0
        if (added) { tracked.add(p); while (tracked.size > 7) tracked.removeAt(0) } else tracked.removeAt(i)
        cur = resolve(raw)
        onChange()
        return added
    }

    private fun trackTip(o: PointD, p: PointD) = "Track: ${fmt(o.dist(p))} < ${fmtAng(angDeg(o, p))}"

    private class Cand(val o: PointD, val dir: PointD, val fwd: Boolean, val perp: Double, val polar: Boolean)

    private fun okDir(c: Cand, p: PointD) = !c.fwd || (p - c.o).dot(c.dir) > 0

    fun resolve(rawPt: PointD): Resolved {
        val r = resolveBase(rawPt)
        val c = cmd
        if (c != null && dynOn && !c.selecting && c.wantsPoint && c.dynNames.isNotEmpty()) {
            val vals = dynValues(c)
            if (vals.any { it != null }) {
                val p = c.dynApply(vals, r.point)
                if (p != null) { trackCandidate = null; return Resolved(p, null, emptyList(), "Locked input") }
            }
        }
        return r
    }

    private fun resolveBase(rawPt: PointD): Resolved {
        val c = cmd
        val active = (c != null && !c.selecting) || hotGrip != null
        trackCandidate = null
        if (!active) return Resolved(rawPt, null, emptyList(), null)
        val tol = (if (touchMode) 22.0 else 12.0) * dp / viewScale
        val last: PointD? = c?.base ?: hotGrip?.p

        if (osnapOn) {
            val s = findOsnap(rawPt, tol, visibleShapes(), osnapTypes, last)
            if (s != null) {
                if (s.type.trackable) trackCandidate = s.p
                return Resolved(s.p, s, emptyList(), null)
            }
        }
        if (orthoOn && last != null) {
            val d = rawPt - last
            val horiz = abs(d.x) >= abs(d.y)
            var p = if (horiz) PointD(rawPt.x, last.y) else PointD(last.x, rawPt.y)
            val guides = ArrayList<Guide>()
            var tip: String? = null
            if (otrackOn && osnapOn && tracked.isNotEmpty()) {
                // an acquired point's perpendicular tracking line crossing the ortho line
                val tdir = if (horiz) PointD(0.0, 1.0) else PointD(1.0, 0.0)
                val ttol0 = 10.0 * dp / viewScale
                var bestT: PointD? = null; var bestIp = p; var bd = ttol0
                for (t in tracked) {
                    val ip = if (horiz) PointD(t.x, last.y) else PointD(last.x, t.y)
                    val dd = ip.dist(p)
                    if (dd < bd) { bd = dd; bestT = t; bestIp = ip }
                }
                if (bestT != null) {
                    p = bestIp
                    guides += Guide(bestT, tdir, false, true)
                    tip = trackTip(bestT, p)
                }
            }
            return Resolved(p, null, guides, tip)
        }

        val ttol = 10.0 * dp / viewScale
        val cands = ArrayList<Cand>()
        val n = max(1, (360.0 / polarIncr).roundToInt())
        val polarDirs = (0 until n).map { val a = Math.toRadians(it * polarIncr); PointD(cos(a), sin(a)) }
        val axisDirs = listOf(PointD(1.0, 0.0), PointD(0.0, 1.0))
        fun consider(o: PointD, dir: PointD, fwd: Boolean, polar: Boolean) {
            val v = rawPt - o
            val perp = abs(v.cross(dir))
            if (perp < ttol && (!fwd || v.dot(dir) > 0)) cands += Cand(o, dir, fwd, perp, polar)
        }
        if (polarOn && last != null) for (d in polarDirs) consider(last, d, true, true)
        if (otrackOn && osnapOn) for (t in tracked) for (d in (if (polarOn) polarDirs else axisDirs)) consider(t, d, false, false)

        var p = rawPt
        val guides = ArrayList<Guide>()
        var tip: String? = null
        if (cands.isNotEmpty()) {
            cands.sortBy { it.perp }
            val best = cands[0]
            val other = cands.firstOrNull { abs(it.dir.cross(best.dir)) > 0.02 }
            val ip = other?.let { lineInter(best.o, best.dir, it.o, it.dir) }
            if (other != null && ip != null && ip.dist(rawPt) < 4 * ttol && okDir(best, ip) && okDir(other, ip)) {
                p = ip
                guides += Guide(best.o, best.dir, best.fwd, !best.polar); guides += Guide(other.o, other.dir, other.fwd, !other.polar)
                tip = "Tracking intersection"
            } else {
                val proj = best.o + best.dir * (rawPt - best.o).dot(best.dir)
                p = proj
                guides += Guide(best.o, best.dir, best.fwd, !best.polar)
                val ang = angDeg(best.o, proj)
                tip = if (best.polar) "Polar: ${fmt(best.o.dist(proj))} < ${fmtAng(ang)}" else trackTip(best.o, proj)
            }
        } else if (gridSnapOn) {
            val g = gridStep()
            p = PointD(round(rawPt.x / g) * g, round(rawPt.y / g) * g)
        }
        return Resolved(p, null, guides, tip)
    }

    /** True while a point is being placed (command running or grip picked): touch aiming applies. */
    val placingPoint: Boolean get() { val c = cmd; return (c != null && !c.selecting) || hotGrip != null }

    // ------------------------------------------------------------ rendering support
    fun ghosts(): List<Shape> {
        val c = cmd
        if (c != null && !c.selecting) return c.ghosts(cur.point)
        val g = gripGhost()
        return if (g != null) listOf(g) else emptyList()
    }

    fun tooltipLines(): List<String> {
        val out = ArrayList<String>()
        cur.snap?.let { out += it.type.label }
        cur.tip?.let { out += it }
        if (cur.guides.size == 1 && cur.guides[0].fromTrack && typed.isBlank()) out += "Type a distance to place along path"
        val c = cmd
        if (dynOn && c != null && !c.selecting) {
            val names = c.dynNames
            if (names.isNotEmpty()) {
                val meas = c.dynMeasure(cur.point)
                for (i in names.indices) {
                    val locked = dynLock[i]
                    val live = i == dynIdx && typed.isNotBlank()
                    val v = when {
                        live -> typed
                        locked -> dynText[i]
                        names[i] == "Angle" -> fmtAng(meas.getOrElse(i) { 0.0 })
                        names[i] == "Scale" -> fmtNum(meas.getOrElse(i) { 0.0 })
                        else -> fmt(meas.getOrElse(i) { 0.0 })
                    }
                    val unit = if (names[i] == "Angle" && (live || locked) && DisplayUnits.current.angle == AngleFormat.DEGREES) "\u00B0" else ""
                    out += (if (i == dynIdx) "> " else "  ") + names[i] + ": " + v + unit + (if (locked && !live) "  [locked]" else "")
                }
                if (typed.isBlank() && !dynLock[0] && !dynLock[1]) out += "Tab = next field"
            } else {
                out += c.dyn(cur.point)
                if (typed.isNotEmpty()) out += "> $typed"
            }
        } else if (dynOn && hotGrip != null) {
            val b = hotGrip!!.p
            out += listOf("Length ${fmt(b.dist(cur.point))}", "Angle ${fmtAng(angDeg(b, cur.point))}")
        }
        return out
    }
}
