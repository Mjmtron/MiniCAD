package com.example.minicad

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Same workflow on phone, tablet, Chromebook or DeX:
 *  - AutoCAD command aliases + Enter/Space/Esc/F-keys work with a hardware keyboard
 *  - every alias/key is also printed as a small label on its button, so touch users learn them too
 *  - the command line and dynamic-input tooltip are shared by mouse, touch and keyboard
 */
class MainActivity : Activity() {

    private val eng = Engine()
    private lateinit var cad: CadView
    private lateinit var edit: EditText
    private lateinit var promptTv: TextView
    private lateinit var historyTv: TextView
    private lateinit var coordsTv: TextView
    private lateinit var chipRow: LinearLayout
    private lateinit var layerBtn: TextView
    private lateinit var polarIncrTv: TextView
    private lateinit var panBtn: View
    private lateinit var undoBtn: TextView
    private lateinit var redoBtn: TextView

    private val REQ_OPEN = 101
    private val REQ_SAVE = 102
    private var fileName: String? = null

    private val ribbon = HashMap<String, View>()
    private val refreshers = ArrayList<() -> Unit>()
    private var lastChips: List<String> = emptyList()

    private val BG = 0xFF1B1B1F.toInt()
    private val PANEL = 0xFF263238.toInt()
    private val BTN = 0xFF37474F.toInt()
    private val ACTIVE = 0xFF3F51B5.toInt()
    private val KEYC = 0xFF90A4AE.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cad = CadView(this, eng)
        cad.onModeChanged = { refreshUi() }
        cad.changeListener = { refreshUi() }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        root.addView(buildRibbon())
        root.addView(cad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(buildCommandPanel())
        root.addView(buildStatusBar())
        setContentView(root)

        eng.onZoomExtents = { cad.zoomExtents() }
        eng.onPan = { cad.panMode = !cad.panMode }
        eng.onLayers = { showLayerManager() }
        eng.onReport = { text -> showReport(text) }
        eng.msg("MiniCAD ready.  Type a command (L, PL, REC, C, M, CO, TR, ...) or use the ribbon.  Right-click / Space / Enter = Enter, Esc = cancel.")
        refreshUi()
        handleViewIntent(intent, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent, true)
    }

    override fun onResume() { super.onResume(); edit.requestFocus() }

    // ------------------------------------------------------------ small UI helpers
    private fun round(color: Int, r: Int = 6) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun label(t: String, sp: Float, color: Int, mono: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color); gravity = Gravity.CENTER
        if (mono) typeface = Typeface.MONOSPACE
    }

    private fun margins(v: View, l: Int = 2, t: Int = 2, r: Int = 2, b: Int = 2) {
        v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }
    }

    // ------------------------------------------------------------ top bar
    // Row 1: Undo / Redo / current layer / Pan / Fit / menu (always visible)
    // Row 2: category tabs (tap the active tab to collapse the tool strip)
    // Row 3: tools of the selected category only (no long horizontal hunting)

    private val tabNames = listOf("Draw", "Modify", "Edit", "Annot", "Select", "Info")
    private val tabTitles = ArrayList<TextView>()
    private val strips = ArrayList<View>()
    private val ribbonTab = HashMap<String, Int>()
    private lateinit var stripHost: LinearLayout
    private var currentTab = 0
    private var stripOpen = true
    private var lastActiveCmd: String? = null

    /** One tool button: >= 48 dp tall, name + keyboard alias. [cmdName] lets the active command be highlighted. */
    private fun toolBtn(text: String, key: String, tab: Int, cmdName: String? = null, onClick: () -> Unit): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4)); minimumWidth = dp(64); minimumHeight = dp(48)
            background = round(BTN)
            contentDescription = "$text ($key)"
        }
        v.addView(label(text, 13f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD })
        v.addView(label(key, 9f, KEYC, true))
        v.setOnClickListener { onClick(); edit.requestFocus() }
        margins(v, 3, 4, 3, 4)
        if (cmdName != null) { ribbon[cmdName] = v; ribbonTab[cmdName] = tab }
        return v
    }

    private fun cmdTool(text: String, key: String, cmdName: String, tab: Int) =
        toolBtn(text, key, tab, cmdName) { eng.runAlias(key.split("/")[0]) }

    private fun strip(vararg items: View): View = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(PANEL)
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), 0, dp(4), 0)
            items.forEach { addView(it) }
        })
    }

    /** Compact top-row button (>= 44 dp touch target). */
    private fun topBtn(text: String, desc: String, wDp: Int = 48, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text; textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        minWidth = dp(wDp); minHeight = dp(44)
        background = round(BTN)
        contentDescription = desc; tooltipText = desc
        isClickable = true; isFocusable = false
        setOnClickListener { onClick(); edit.requestFocus() }
        layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(44)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
    }

    private fun buildRibbon(): View {
        stripOpen = resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE

        // ---- row 1
        undoBtn = historyBtn("\u21B6", "Undo (Ctrl+Z, U)") { eng.undo() }
        redoBtn = historyBtn("\u21B7", "Redo (Ctrl+Y, REDO)") { eng.redo() }
        layerBtn = TextView(this).apply {
            textSize = 13f; gravity = Gravity.CENTER_VERTICAL; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), 0, dp(10), 0); background = round(BTN)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = "Current layer"
            setOnClickListener { showLayerDropdown() }
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(4), dp(2), dp(2), dp(2)) }
        }
        panBtn = topBtn("Pan", "Pan the view") { cad.panMode = !cad.panMode }
        val fitBtn = topBtn("Fit", "Zoom to extents") { cad.zoomExtents() }
        lateinit var moreBtn: TextView
        moreBtn = topBtn("\u22EE", "File and layer menu", 44) { showMoreMenu(moreBtn) }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(2), dp(2), dp(0)) }
        row1.addView(undoBtn); row1.addView(redoBtn)
        row1.addView(layerBtn); row1.addView(panBtn); row1.addView(fitBtn); row1.addView(moreBtn)

        // ---- row 2: tabs
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(2), dp(4), dp(2)) }
        tabNames.forEachIndexed { i, n ->
            val t = TextView(this).apply {
                textSize = 12f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(40); minWidth = 0; setPadding(0, 0, 0, 0); maxLines = 1
                contentDescription = "$n tools"
                setOnClickListener {
                    if (i == currentTab) { stripOpen = !stripOpen; selectTab(i, false) } else selectTab(i, true)
                    edit.requestFocus()
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
            tabTitles += t
            tabs.addView(t)
        }

        // ---- row 3: one strip per tab
        strips += strip(
            cmdTool("Line", "L", "LINE", 0), cmdTool("Polyline", "PL", "PLINE", 0), cmdTool("Rect", "REC", "RECTANGLE", 0),
            cmdTool("Polygon", "POL", "POLYGON", 0), cmdTool("Circle", "C", "CIRCLE", 0), cmdTool("Arc", "A", "ARC", 0),
            cmdTool("Point", "PO", "POINT", 0), cmdTool("Ray", "RAY", "RAY", 0), cmdTool("Xline", "XL", "XLINE", 0), cmdTool("Ellipse", "EL", "ELLIPSE", 0), cmdTool("Hatch", "H", "HATCH", 0), cmdTool("Spline", "SPL", "SPLINE", 0))
        strips += strip(
            cmdTool("Move", "M", "MOVE", 1), cmdTool("Copy", "CO", "COPY", 1), cmdTool("Rotate", "RO", "ROTATE", 1),
            cmdTool("Scale", "SC", "SCALE", 1), cmdTool("Mirror", "MI", "MIRROR", 1), cmdTool("Offset", "O", "OFFSET", 1),
            cmdTool("Array", "AR", "ARRAY", 1), cmdTool("Stretch", "S", "STRETCH", 1), cmdTool("Erase", "E", "ERASE", 1))
        strips += strip(
            cmdTool("Trim", "TR", "TRIM", 2), cmdTool("Extend", "EX", "EXTEND", 2), cmdTool("Fillet", "F", "FILLET", 2),
            cmdTool("Chamfer", "CHA", "CHAMFER", 2), cmdTool("Break", "BR", "BREAK", 2), cmdTool("Join", "J", "JOIN", 2),
            cmdTool("Lengthen", "LEN", "LENGTHEN", 2), cmdTool("Explode", "X", "EXPLODE", 2), cmdTool("PEdit", "PE", "PEDIT", 2))
        strips += strip(
            cmdTool("Text", "DT", "TEXT", 3), cmdTool("MText", "T", "MTEXT", 3), cmdTool("Edit text", "ED", "DDEDIT", 3),
            cmdTool("Linear", "DLI", "DIMLINEAR", 3), cmdTool("Aligned", "DAL", "DIMALIGNED", 3),
            cmdTool("Radius", "DRA", "DIMRADIUS", 3), cmdTool("Diameter", "DDI", "DIMDIAMETER", 3),
            cmdTool("Angular", "DAN", "DIMANGULAR", 3), cmdTool("Center", "DCE", "DIMCENTER", 3),
            toolBtn("Dim style", "D", 3) { eng.runAlias("D") })
        strips += strip(
            cmdTool("Select", "SEL", "SELECT", 4), cmdTool("QSelect", "QSE", "QSELECT", 4), cmdTool("Similar", "SSM", "SELECTSIMILAR", 4),
            cmdTool("Change", "CHPROP", "CHPROP", 4), cmdTool("Match", "MA", "MATCHPROP", 4), cmdTool("LT Scale", "LTS", "LTSCALE", 4))
        strips += strip(
            cmdTool("Distance", "DI", "DIST", 5), cmdTool("Area", "AA", "AREA", 5),
            cmdTool("ID", "ID", "ID", 5), cmdTool("List", "LI", "LIST", 5))
        stripHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        strips.forEach { stripHost.addView(it) }

        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(PANEL) }
        bar.addView(row1)
        bar.addView(tabs)
        bar.addView(stripHost)
        selectTab(0, false)
        return bar
    }

    private fun selectTab(i: Int, open: Boolean) {
        currentTab = i
        if (open) stripOpen = true
        strips.forEachIndexed { k, s -> s.visibility = if (k == i) View.VISIBLE else View.GONE }
        stripHost.visibility = if (stripOpen) View.VISIBLE else View.GONE
        tabTitles.forEachIndexed { k, t ->
            val sel = k == i
            t.text = tabNames[k] + if (sel) (if (stripOpen) " \u25B4" else " \u25BE") else ""
            t.setTextColor(if (sel) Color.WHITE else KEYC)
            t.background = if (sel) round(0xFF455A64.toInt(), 6) else null
        }
    }

    /** LIST output: scrollable monospace text with a Copy button (the history strip only shows two lines). */
    private fun showReport(text: String) {
        val tv = TextView(this).apply {
            this.text = text; textSize = 12f; typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE); setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true)
        }
        val sv = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this).setTitle("Object list").setView(sv)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("MiniCAD list", text))
                eng.msg("Copied to clipboard")
            }.show()
    }

    private fun showMoreMenu(anchor: View) {
        val items = listOf<Pair<String, () -> Unit>>(
            "New drawing" to { confirmDiscard { newDrawing() } },
            "Open DXF\u2026" to { openPicker() },
            "Save DXF\u2026" to { savePicker() },
            "Units\u2026" to { eng.runAlias("UN") },
            "Layer manager" to { eng.runAlias("LA") },
            "Isolate layer" to { eng.runAlias("LAYISO") },
            "Unisolate layers" to { eng.runAlias("LAYUNISO") })
        val m = android.widget.PopupMenu(this, anchor)
        items.forEachIndexed { i, p -> m.menu.add(0, i, i, p.first) }
        m.setOnMenuItemClickListener { items[it.itemId].second(); true }
        m.show()
    }

    private fun historyBtn(glyph: String, desc: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = glyph; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        minWidth = dp(48); minHeight = dp(48)       // Material minimum touch target
        background = round(BTN)
        contentDescription = desc
        tooltipText = desc
        isClickable = true; isFocusable = false     // keep keyboard focus in the command line
        setOnClickListener { onClick(); edit.requestFocus() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
    }

    private fun syncHistoryButtons() {
        for ((b, on) in listOf(undoBtn to eng.canUndo, redoBtn to eng.canRedo)) {
            b.isEnabled = on
            b.alpha = if (on) 1f else 0.35f
        }
    }

    // ------------------------------------------------------------ command line
    private fun buildCommandPanel(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF15191C.toInt()); setPadding(dp(8), dp(4), dp(8), dp(2)) }
        historyTv = label("", 11f, KEYC, true).apply { gravity = Gravity.START; maxLines = 2 }
        promptTv = label("", 13f, Color.WHITE, true).apply { gravity = Gravity.START; maxLines = 2 }
        col.addView(historyTv)
        col.addView(promptTv)

        edit = EditText(this).apply {
            setSingleLine(true)
            hint = "type command or value..."
            setHintTextColor(0xFF607D8B.toInt())
            setTextColor(0xFFFFEB3B.toInt())
            typeface = Typeface.MONOSPACE
            textSize = 15f
            setBackgroundColor(0xFF10151A.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(6))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            showSoftInputOnFocus = false      // hardware keyboard: no pop-up; tap the field to open the soft keyboard
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_UP) {
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, 0)
                }
                false
            }
            setOnEditorActionListener { _, _, _ -> submit(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { eng.updateTyped(s?.toString() ?: "") }
            })
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(smallBtn("Tab \u21E5") { tabField() })
        for (ch in listOf("<", ",", "@")) row.addView(smallBtn(ch) { edit.append(ch) })
        row.addView(smallBtn("Enter") { submit() })
        row.addView(smallBtn("Esc") { edit.setText(""); eng.escape() })
        col.addView(row)

        chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) })
        return col
    }

    private fun smallBtn(t: String, onClick: () -> Unit): View {
        val v = label(t, 12f, Color.WHITE).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8)); background = round(BTN); minWidth = dp(34)
            setOnClickListener { onClick(); edit.requestFocus() }
        }
        margins(v, 3, 2, 3, 2)
        return v
    }

    /** Tab = jump to the next dynamic-input field (Length -> Angle), exactly like AutoCAD. */
    private fun tabField() {
        if (eng.dynTab()) syncEdit() else edit.append("<")
    }

    private fun syncEdit() {
        if (edit.text.toString() != eng.typed) { edit.setText(eng.typed); edit.setSelection(edit.text.length) }
    }

    private fun submit() {
        val t = edit.text.toString()
        edit.setText("")
        eng.submit(t)
    }

    // ------------------------------------------------------------ status bar
    private fun toggle(name: String, key: String, get: () -> Boolean, set: (Boolean) -> Unit, long: (() -> Unit)? = null): View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(9), dp(3), dp(9), dp(2)); background = round(BTN, 4)
        }
        v.addView(label(name, 11f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD })
        v.addView(label(key, 8f, KEYC, true))
        v.setOnClickListener { set(!get()); eng.onChange(); edit.requestFocus() }
        if (long != null) v.setOnLongClickListener { long(); true }
        margins(v, 2, 2, 2, 2)
        refreshers += { (v.background as GradientDrawable).setColor(if (get()) ACTIVE else BTN) }
        return v
    }

    private fun buildStatusBar(): View {
        coordsTv = label("", 12f, Color.WHITE, true).apply { minWidth = dp(150); setPadding(dp(8), 0, dp(8), 0) }
        polarIncrTv = label("45\u00B0", 11f, Color.WHITE).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8)); background = round(BTN, 4)
            setOnClickListener { cyclePolar() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(2), dp(4), dp(2)) }
        row.addView(coordsTv)
        row.addView(toggle("DYN", "F12", { eng.dynOn }, { eng.dynOn = it }))
        row.addView(toggle("OSNAP", "F3 \u2022 hold", { eng.osnapOn }, { eng.osnapOn = it }, { showOsnapDialog() }))
        row.addView(toggle("AIM", "touch offset", { eng.aimOffset }, { eng.aimOffset = it }))
        row.addView(toggle("OTRACK", "F11", { eng.otrackOn }, { eng.otrackOn = it }))
        row.addView(toggle("POLAR", "F10", { eng.polarOn }, { eng.polarOn = it; if (it) eng.orthoOn = false }, { cyclePolar() }))
        row.addView(polarIncrTv); margins(polarIncrTv, 0, 2, 4, 2)
        row.addView(toggle("ORTHO", "F8", { eng.orthoOn }, { eng.orthoOn = it; if (it) eng.polarOn = false }))
        row.addView(toggle("SNAP", "F9", { eng.gridSnapOn }, { eng.gridSnapOn = it }))
        row.addView(toggle("GRID", "F7", { eng.gridOn }, { eng.gridOn = it }))
        row.addView(toggle("LWT", "weights", { eng.lwtOn }, { eng.lwtOn = it }))
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(PANEL)
            addView(row)
        }
    }

    private fun cyclePolar() {
        val opts = listOf(5.0, 10.0, 15.0, 22.5, 30.0, 45.0, 90.0)
        val i = opts.indexOf(eng.polarIncr)
        eng.polarIncr = opts[(i + 1) % opts.size]
        eng.polarOn = true; eng.orthoOn = false
        eng.onChange()
    }

    private fun showOsnapDialog() {
        val all = SnapType.values()
        val checked = BooleanArray(all.size) { all[it] in eng.osnapTypes }
        AlertDialog.Builder(this)
            .setTitle("Object snap modes")
            .setMultiChoiceItems(all.map { it.label }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("OK") { _, _ ->
                eng.osnapTypes.clear()
                all.forEachIndexed { i, t -> if (checked[i]) eng.osnapTypes.add(t) }
                eng.onChange()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------ refresh
    private fun refreshUi() {
        promptTv.text = eng.prompt
        historyTv.text = eng.history.takeLast(2).joinToString("\n")
        val p = eng.cur.point
        coordsTv.text = "X ${DisplayUnits.current.coord(p.x)}  Y ${DisplayUnits.current.coord(p.y)}"
        polarIncrTv.text = (if (eng.polarIncr % 1.0 == 0.0) eng.polarIncr.toInt().toString() else eng.polarIncr.toString()) + "\u00B0"
        syncEdit()
        val chips = (eng.cmd?.chips ?: emptyList()) + (if (eng.cmd?.selecting == true) eng.selectionChips else emptyList())
        if (chips != lastChips) {
            lastChips = chips
            chipRow.removeAllViews()
            for (c in chips) chipRow.addView(smallBtn(c) {
                eng.cmd?.let { cmd ->
                    // selection options (All / Previous / Last / Fence / Remove / Add / Done) are handled by the engine
                    if (cmd.selecting && c in eng.selectionChips) eng.submit(c)
                    else if (!cmd.text(c)) cmd.enter()
                    eng.onChange()
                    // the chip now waits for a typed value (e.g. Radius): bring up the keyboard
                    if (eng.cmd === cmd && !cmd.wantsPoint && !cmd.selecting)
                        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(edit, 0)
                }
            })
        }
        for (r in refreshers) r()
        syncHistoryButtons()
        val active = eng.cmd?.name
        if (active != lastActiveCmd) {      // a command just started (button OR typed alias): show its tab
            lastActiveCmd = active
            active?.let { ribbonTab[it] }?.let { if (it != currentTab) selectTab(it, false) }
        }
        for ((k, v) in ribbon) (v.background as GradientDrawable).setColor(if (k == active) ACTIVE else BTN)
        (panBtn.background as GradientDrawable).setColor(if (cad.panMode) ACTIVE else BTN)
        val cl = eng.doc.layerOf(eng.doc.current)
        layerBtn.text = "\u25A0 ${eng.doc.current}  \u25BE"
        layerBtn.setTextColor(Aci.rgb(cl?.aci ?: 7))
    }

    // ------------------------------------------------------------ keyboard (desktop parity)
    override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        if (ev.action == KeyEvent.ACTION_DOWN) {
            val ctrl = ev.isCtrlPressed
            when (ev.keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> { edit.setText(""); eng.escape(); return true }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { submit(); return true }
                KeyEvent.KEYCODE_SPACE -> if (!ctrl) { submit(); return true }
                KeyEvent.KEYCODE_TAB -> { tabField(); return true }
                KeyEvent.KEYCODE_FORWARD_DEL -> if (edit.text.isEmpty() && eng.cmd == null) { eng.eraseSelected(); return true }
                KeyEvent.KEYCODE_DEL -> if (edit.text.isEmpty() && eng.cmd == null && eng.sel.isNotEmpty()) { eng.eraseSelected(); return true }
                KeyEvent.KEYCODE_F3 -> { eng.osnapOn = !eng.osnapOn; eng.onChange(); return true }
                KeyEvent.KEYCODE_F7 -> { eng.gridOn = !eng.gridOn; eng.onChange(); return true }
                KeyEvent.KEYCODE_F8 -> { eng.orthoOn = !eng.orthoOn; if (eng.orthoOn) eng.polarOn = false; eng.onChange(); return true }
                KeyEvent.KEYCODE_F9 -> { eng.gridSnapOn = !eng.gridSnapOn; eng.onChange(); return true }
                KeyEvent.KEYCODE_F10 -> { eng.polarOn = !eng.polarOn; if (eng.polarOn) eng.orthoOn = false; eng.onChange(); return true }
                KeyEvent.KEYCODE_F11 -> { eng.otrackOn = !eng.otrackOn; eng.onChange(); return true }
                KeyEvent.KEYCODE_F12 -> { eng.dynOn = !eng.dynOn; eng.onChange(); return true }
            }
            if (ctrl) when (ev.keyCode) {
                KeyEvent.KEYCODE_Z -> { eng.undo(); return true }
                KeyEvent.KEYCODE_Y -> { eng.redo(); return true }
                KeyEvent.KEYCODE_A -> { eng.selectAll(); return true }
                KeyEvent.KEYCODE_S -> { savePicker(); return true }
                KeyEvent.KEYCODE_O -> { openPicker(); return true }
                KeyEvent.KEYCODE_N -> { confirmDiscard { newDrawing() }; return true }
            }
            if (!edit.hasFocus()) edit.requestFocus()
        }
        return super.dispatchKeyEvent(ev)
    }

    // ------------------------------------------------------------ layers
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun showLayerDropdown() {
        val ls = eng.doc.layers
        val names = ls.map {
            it.name + (if (it.name == eng.doc.current) "   (current)" else "") +
                (if (!it.on) "  off" else "") + (if (it.frozen) "  frozen" else "") + (if (it.locked) "  locked" else "")
        }.toTypedArray()
        val forSel = eng.cmd == null && eng.sel.isNotEmpty()
        AlertDialog.Builder(this)
            .setTitle(if (forSel) "Move ${eng.sel.size} selected object(s) to layer" else "Set current layer")
            .setItems(names) { _, i ->
                val n = ls[i].name
                if (forSel) eng.changeLayerOfSelection(n) else eng.setCurrentLayer(n)?.let { toast(it) }
                eng.onChange()
            }.show()
    }

    private fun chip(t: String, bg: Int, w: Int, fg: Int = Color.WHITE, onClick: () -> Unit): TextView =
        label(t, 11f, fg).apply {
            background = round(bg, 4); setPadding(dp(2), dp(9), dp(2), dp(9))
            layoutParams = LinearLayout.LayoutParams(dp(w), ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            setOnClickListener { onClick() }
        }

    private fun showLayerManager() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        var rebuild: () -> Unit = {}

        fun header(): View {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(label("Name  (tap = set current, hold = rename/delete)", 10f, KEYC).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for ((t, w) in listOf("On" to 44, "Freeze" to 44, "Lock" to 44, "Color" to 44, "Linetype" to 66, "Weight" to 44)) {
                r.addView(label(t, 9f, KEYC).apply { layoutParams = LinearLayout.LayoutParams(dp(w), ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(2), 0, dp(2), 0) } })
            }
            return r
        }

        fun row(l: Layer): View {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val cur = l.name == eng.doc.current
            val nm = TextView(this).apply {
                text = (if (cur) "\u25B6 " else "   ") + l.name
                textSize = 14f; setTextColor(if (cur) 0xFFFFEB3B.toInt() else Color.WHITE)
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { eng.setCurrentLayer(l.name)?.let { toast(it) }; rebuild() }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle(l.name)
                        .setItems(arrayOf("Rename", "Delete")) { _, w ->
                            if (w == 0) askText("Rename layer", l.name) { n -> eng.layerRename(l.name, n)?.let { toast(it) }; rebuild() }
                            else { eng.layerDelete(l.name)?.let { toast(it) }; rebuild() }
                        }.show()
                    true
                }
            }
            r.addView(nm, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(chip(if (l.on) "On" else "Off", if (l.on) 0xFF2E7D32.toInt() else 0xFF616161.toInt(), 44) {
                eng.layerUpdate(l.name) { it.copy(on = !it.on) }?.let { toast(it) }; rebuild()
            })
            r.addView(chip(if (l.frozen) "Frz" else "Thaw", if (l.frozen) 0xFF0277BD.toInt() else BTN, 44) {
                eng.layerUpdate(l.name) { it.copy(frozen = !it.frozen) }?.let { toast(it) }; rebuild()
            })
            r.addView(chip(if (l.locked) "Lock" else "Unlk", if (l.locked) 0xFFC62828.toInt() else BTN, 44) {
                eng.layerUpdate(l.name) { it.copy(locked = !it.locked) }?.let { toast(it) }; rebuild()
            })
            val col = Aci.rgb(l.aci)
            val lum = (Color.red(col) * 3 + Color.green(col) * 5 + Color.blue(col)) / 9
            r.addView(chip("${l.aci}", col, 44, if (lum > 130) Color.BLACK else Color.WHITE) {
                pickColor { aci -> eng.layerUpdate(l.name) { it.copy(aci = aci) }; rebuild() }
            })
            val ltCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            ltCol.addView(chip(l.linetype, BTN, 66) {
                AlertDialog.Builder(this).setTitle("Linetype").setItems(Ltype.names.toTypedArray()) { _, i ->
                    eng.layerUpdate(l.name) { it.copy(linetype = Ltype.names[i]) }; rebuild()
                }.show()
            })
            ltCol.addView(LinetypePreview(this, l.linetype, col), LinearLayout.LayoutParams(dp(70), dp(8)))
            r.addView(ltCol)
            r.addView(chip(fmt(l.weight), BTN, 44) {
                val ws = Ltype.weights
                val nx = ws[(ws.indexOfFirst { it >= l.weight - 1e-9 } + 1) % ws.size]
                eng.layerUpdate(l.name) { it.copy(weight = nx) }; rebuild()
            })
            return r
        }

        rebuild = {
            box.removeAllViews()
            box.addView(chip("+  New layer", ACTIVE, 130) { eng.layerNew(); rebuild() })
            box.addView(header())
            for (l in eng.doc.layers) box.addView(row(l))
        }
        rebuild()
        val sv = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("Layer Properties Manager")
            .setView(sv)
            .setPositiveButton("Close", null)
            .setOnDismissListener { eng.onChange(); edit.requestFocus() }
            .show()
    }

    private fun pickColor(onPick: (Int) -> Unit) {
        val grid = GridLayout(this).apply { columnCount = 4; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        lateinit var dlg: AlertDialog
        for ((aci, col) in Aci.palette) {
            val lum = (Color.red(col) * 3 + Color.green(col) * 5 + Color.blue(col)) / 9
            val b = label("$aci", 12f, if (lum > 130) Color.BLACK else Color.WHITE).apply {
                background = round(col, 4); setPadding(0, dp(14), 0, dp(14))
                setOnClickListener { onPick(aci); dlg.dismiss() }
            }
            grid.addView(b, GridLayout.LayoutParams().apply { width = dp(64); height = GridLayout.LayoutParams.WRAP_CONTENT; setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        dlg = AlertDialog.Builder(this).setTitle("Layer color (ACI)").setView(grid).create()
        dlg.show()
    }

    private fun askText(title: String, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply { setText(initial); setSingleLine(true) }
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ -> onOk(et.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------ files (open / save from device storage)
    private fun confirmDiscard(then: () -> Unit) {
        if (!eng.hasContent) { then(); return }
        AlertDialog.Builder(this)
            .setTitle("Replace current drawing?")
            .setMessage("Unsaved changes will be lost. Use Save first if you want to keep them.")
            .setPositiveButton("Continue") { _, _ -> then() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun newDrawing() {
        eng.newDrawing(); fileName = null
        cad.zoomExtents()
        eng.msg("New drawing.")
    }

    private fun openPicker() {
        confirmDiscard {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "application/dxf", "image/vnd.dxf", "image/x-dxf", "application/x-dxf",
                    "application/acad", "application/x-autocad", "application/octet-stream", "text/plain"))
            }
            startActivityForResult(i, REQ_OPEN)
        }
    }

    private fun savePicker() {
        val base = (fileName ?: "drawing").substringBeforeLast('.')
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "$base.dxf")
        }
        startActivityForResult(i, REQ_SAVE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_OPEN -> loadUri(uri)
            REQ_SAVE -> saveUri(uri)
        }
    }

    private fun handleViewIntent(i: Intent?, ask: Boolean) {
        val uri = i?.data ?: return
        if (i.action != Intent.ACTION_VIEW) return
        if (ask) confirmDiscard { loadUri(uri) } else loadUri(uri)
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) { null } ?: uri.lastPathSegment

    private fun decode(bytes: ByteArray): String {
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val t = try { dec.decode(ByteBuffer.wrap(bytes)).toString() } catch (e: CharacterCodingException) { String(bytes, Charsets.ISO_8859_1) }
        return t.removePrefix("\uFEFF")
    }

    private fun loadUri(uri: Uri) {
        val name = displayName(uri)
        toast("Opening ${name ?: "file"} ...")
        Thread {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("Cannot read file")
                val res = DxfReader.parse(decode(bytes))
                runOnUiThread {
                    eng.openDocument(res.state)
                    fileName = name
                    cad.zoomExtents()
                    val sk = if (res.skipped.isEmpty()) "" else
                        "  Skipped: " + res.skipped.entries.joinToString(", ") { "${it.value} ${it.key}" }
                    eng.msg("Opened ${name ?: "file"}: ${res.imported} objects, ${res.state.layers.size} layers.$sk")
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Could not open: ${e.message}") }
            }
        }.start()
    }

    private fun saveUri(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(Dxf.write(eng.doc.st).toByteArray(Charsets.UTF_8)) }
            fileName = displayName(uri)
            toast("Saved ${fileName ?: ""}")
            eng.msg("Saved ${fileName ?: "drawing"} (DXF).")
        } catch (e: Exception) {
            toast("Save failed: ${e.message}")
        }
    }
}
