package com.example.minicad

import kotlin.math.hypot

data class PointD(val x: Double, val y: Double) {
    operator fun plus(o: PointD) = PointD(x + o.x, y + o.y)
    operator fun minus(o: PointD) = PointD(x - o.x, y - o.y)
    operator fun times(k: Double) = PointD(x * k, y * k)
    fun dot(o: PointD) = x * o.x + y * o.y
    fun cross(o: PointD) = x * o.y - y * o.x
    fun len() = hypot(x, y)
    fun dist(o: PointD) = hypot(x - o.x, y - o.y)
    fun unit(): PointD {
        val l = len()
        return if (l < 1e-15) PointD(1.0, 0.0) else PointD(x / l, y / l)
    }
}

object Ids {
    private var n = 0L
    fun next(): Long { n += 1; return n }
}

enum class DimKind { ALIGNED, HORIZONTAL, VERTICAL, RADIUS, DIAMETER, ANGULAR }

/**
 * Per-object property overrides. Defaults mean BYLAYER (colour 256, linetype "BYLAYER", weight -1) and scale 1.
 * BYBLOCK (colour 0) is accepted but behaves like BYLAYER until blocks exist.
 */
data class Props(
    val color: Int = BYLAYER_COLOR,
    val linetype: String = BYLAYER,
    val weight: Double = BYLAYER_WEIGHT,
    val ltscale: Double = 1.0
) {
    val isDefault: Boolean get() = this == DEFAULT
    companion object {
        const val BYLAYER_COLOR = 256
        const val BYBLOCK_COLOR = 0
        const val BYLAYER = "BYLAYER"
        const val BYLAYER_WEIGHT = -1.0
        val DEFAULT = Props()
    }
}

sealed class Shape {
    abstract val layer: String
    abstract val id: Long
    abstract val props: Props
}

data class LineS(val a: PointD, val b: PointD, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
data class CircleS(val c: PointD, val r: Double, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** Arc runs COUNTER-clockwise from a0 to a1 (radians). */
data class ArcS(val c: PointD, val r: Double, val a0: Double, val a1: Double, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** A POINT object (a node). */
data class PointS(val p: PointD, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** RAY: starts at [o] and runs forever along the UNIT direction [d]. */
data class RayS(val o: PointD, val d: PointD, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** XLINE (construction line): runs forever both ways through [o] along the UNIT direction [d]. */
data class XLineS(val o: PointD, val d: PointD, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/**
 * ELLIPSE (full or an arc of one), see Ellipse.kt. [a] = vector from the centre to the end of the major axis, [ratio] = minor / major in (0, 1].
 * The arc runs counter-clockwise in the PARAMETER t from [t0] to [t1] (P(t) = c + a cos t + rot90(a) ratio sin t); t0 == t1 = the full ellipse.
 */
data class EllipseS(val c: PointD, val a: PointD, val ratio: Double, val t0: Double, val t1: Double, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/**
 * SPLINE, see Spline.kt: a B-spline / NURBS [sp]; [fit] = the fit points it was interpolated through (null for a control-vertex spline).
 * Editing a fit point re-interpolates the spline.
 */
data class SplineS(val sp: SplineData, val fit: List<PointD>?, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** One closed boundary loop of a hatch: vertices and bulges (arc segments); the last vertex joins back to the first. */
data class HatchLoop(val pts: List<PointD>, val bulges: List<Double>)
/**
 * HATCH, see Hatch.kt: [loops] filled even-odd with [pattern] (SOLID / LINES / CROSS); [angle] in radians, [spacing] between pattern lines in
 * drawing units, lines anchored at [origin]. Not associative.
 */
data class HatchS(val loops: List<HatchLoop>, val pattern: String, val angle: Double, val spacing: Double, val origin: PointD, override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT) : Shape()
/** [bulges]: arc segments, see PolyBulge.kt (null = every segment straight). */
data class PolyS(
    val pts: List<PointD>, val closed: Boolean, override val layer: String, override val id: Long = Ids.next(),
    override val props: Props = Props.DEFAULT, val bulges: List<Double>? = null
) : Shape()
/**
 * Text. [pos] = baseline anchor of the FIRST line; extra lines (separated by '\n') go downwards. [rot] = radians CCW.
 * [align]: 0 left, 1 centre, 2 right (horizontal, about [pos]). [height] = capital-letter height.
 */
data class TextS(
    val pos: PointD, val text: String, val height: Double, val rot: Double, val align: Int,
    override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT
) : Shape()

/**
 * a,b = measured points; loc = a point on the dimension line; textPos = custom text centre (null = automatic).
 * RADIUS / DIAMETER: a = centre, b = point on the circle, loc = text location.
 * ANGULAR: a = vertex, b and p3 = points on the two rays, loc = point on the dimension arc.
 * textOverride: shown instead of the measurement; `<>` stands for the measurement.
 */
data class DimS(
    val a: PointD, val b: PointD, val loc: PointD, val kind: DimKind, val textPos: PointD?,
    override val layer: String, override val id: Long = Ids.next(), override val props: Props = Props.DEFAULT,
    val p3: PointD? = null, val textOverride: String? = null
) : Shape()

fun Shape.withLayer(l: String): Shape = when (this) {
    is LineS -> copy(layer = l)
    is CircleS -> copy(layer = l)
    is ArcS -> copy(layer = l)
    is PolyS -> copy(layer = l)
    is DimS -> copy(layer = l)
    is TextS -> copy(layer = l)
    is PointS -> copy(layer = l)
    is RayS -> copy(layer = l)
    is XLineS -> copy(layer = l)
    is EllipseS -> copy(layer = l)
    is HatchS -> copy(layer = l)
    is SplineS -> copy(layer = l)
}

fun Shape.withProps(p: Props): Shape = when (this) {
    is LineS -> copy(props = p)
    is CircleS -> copy(props = p)
    is ArcS -> copy(props = p)
    is PolyS -> copy(props = p)
    is DimS -> copy(props = p)
    is TextS -> copy(props = p)
    is PointS -> copy(props = p)
    is RayS -> copy(props = p)
    is XLineS -> copy(props = p)
    is EllipseS -> copy(props = p)
    is HatchS -> copy(props = p)
    is SplineS -> copy(props = p)
}

/** Same geometry, brand-new identity (used by COPY / ARRAY / MIRROR-keep). Properties are kept. */
fun Shape.fresh(): Shape = when (this) {
    is LineS -> copy(id = Ids.next())
    is CircleS -> copy(id = Ids.next())
    is ArcS -> copy(id = Ids.next())
    is PolyS -> copy(id = Ids.next())
    is DimS -> copy(id = Ids.next())
    is TextS -> copy(id = Ids.next())
    is PointS -> copy(id = Ids.next())
    is RayS -> copy(id = Ids.next())
    is XLineS -> copy(id = Ids.next())
    is EllipseS -> copy(id = Ids.next())
    is HatchS -> copy(id = Ids.next())
    is SplineS -> copy(id = Ids.next())
}

// ---------------------------------------------------------------- layers

data class Layer(
    val name: String,
    val aci: Int = 7,
    val linetype: String = "Continuous",
    val weight: Double = 0.25,
    val on: Boolean = true,
    val frozen: Boolean = false,
    val locked: Boolean = false
) {
    val visible: Boolean get() = on && !frozen
}

object Aci {
    /** AutoCAD Color Index -> ARGB (the common ones). */
    val palette: List<Pair<Int, Int>> = listOf(
        1 to 0xFFFF0000.toInt(), 2 to 0xFFFFFF00.toInt(), 3 to 0xFF00FF00.toInt(),
        4 to 0xFF00FFFF.toInt(), 5 to 0xFF4C6BFF.toInt(), 6 to 0xFFFF00FF.toInt(),
        7 to 0xFFFFFFFF.toInt(), 8 to 0xFF808080.toInt(), 9 to 0xFFC0C0C0.toInt(),
        30 to 0xFFFF7F00.toInt(), 40 to 0xFFFFBF00.toInt(), 94 to 0xFF7FFF00.toInt(),
        140 to 0xFF00BFFF.toInt(), 190 to 0xFF9F7FFF.toInt(), 210 to 0xFFFF7FBF.toInt(),
        252 to 0xFF4D4D4D.toInt()
    )

    fun rgb(aci: Int): Int {
        palette.firstOrNull { it.first == aci }?.let { return it.second }
        return when {
            aci in 10..249 -> {
                // AutoCAD ACI layout: 24 hues x 10 shades
                val hue = ((aci - 10) / 10) * 15.0
                val sub = (aci - 10) % 10
                val sat = if (sub % 2 == 0) 1.0 else 0.5
                val v = doubleArrayOf(1.0, 1.0, 0.65, 0.65, 0.5, 0.5, 0.3, 0.3, 0.15, 0.15)[sub]
                hsv(hue, sat, v)
            }
            aci in 250..255 -> { val g = (51 + (aci - 250) * 41).coerceAtMost(255); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
            else -> 0xFFFFFFFF.toInt()
        }
    }

    private fun hsv(h: Double, s: Double, v: Double): Int {
        val c = v * s
        val x = c * (1 - kotlin.math.abs((h / 60.0) % 2 - 1))
        val m = v - c
        val (r, g, b) = when {
            h < 60 -> Triple(c, x, 0.0)
            h < 120 -> Triple(x, c, 0.0)
            h < 180 -> Triple(0.0, c, x)
            h < 240 -> Triple(0.0, x, c)
            h < 300 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        fun ch(d: Double) = ((d + m) * 255).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }
}

object Ltype {
    val names = listOf("Continuous", "Dashed", "Hidden", "Center", "Phantom", "DashDot", "Dot", "Divide", "Border")
    /** Pattern in world units at scale 1: dash, gap, dash, gap ... (null = continuous). */
    fun pattern(name: String): DoubleArray? = when (canonical(name)) {
        "Dashed" -> doubleArrayOf(12.0, 6.0)
        "Hidden" -> doubleArrayOf(6.0, 3.0)
        "Center" -> doubleArrayOf(24.0, 5.0, 6.0, 5.0)
        "Phantom" -> doubleArrayOf(24.0, 5.0, 6.0, 5.0, 6.0, 5.0)
        "DashDot" -> doubleArrayOf(12.0, 6.0, 1.0, 6.0)
        "Dot" -> doubleArrayOf(1.0, 5.0)
        "Divide" -> doubleArrayOf(12.0, 5.0, 1.0, 5.0, 1.0, 5.0)
        "Border" -> doubleArrayOf(12.0, 6.0, 12.0, 6.0, 1.0, 6.0)
        else -> null
    }
    /** Pattern multiplied by [scale] (global LTSCALE x object scale). Non-positive scales fall back to 1. */
    fun pattern(name: String, scale: Double): DoubleArray? {
        val p = pattern(name) ?: return null
        val k = if (scale > 0 && scale.isFinite()) scale else 1.0
        return DoubleArray(p.size) { p[it] * k }
    }
    /** Case-insensitive lookup of a built-in name; also common DXF aliases (HIDDEN2, CENTERX2 ...). Null if unknown. */
    fun canonical(name: String?): String? {
        if (name == null) return null
        names.firstOrNull { it.equals(name, true) }?.let { return it }
        val u = name.uppercase()
        val base = u.removeSuffix("X2").removeSuffix("2").removeSuffix("X2")
        return names.firstOrNull { it.uppercase() == base && base != u }
    }
    /** Standard AutoCAD lineweights (mm) offered when changing object lineweight. */
    val standardWeights = listOf(0.0, 0.05, 0.09, 0.13, 0.15, 0.18, 0.20, 0.25, 0.30, 0.35, 0.40, 0.50, 0.53,
        0.60, 0.70, 0.80, 0.90, 1.00, 1.06, 1.20, 1.40, 1.58, 2.00, 2.11)
    fun nearestStandardWeight(w: Double): Double = standardWeights.minByOrNull { kotlin.math.abs(it - w) } ?: 0.25
    /** Short list used by the layer manager's tap-to-cycle chip. */
    val weights = listOf(0.13, 0.25, 0.35, 0.50, 0.70, 1.00)
}

/** Effective (BYLAYER-resolved) properties of a shape. Used by the renderer, so layer edits propagate automatically. */
object Eff {
    fun aci(s: Shape, l: Layer?): Int =
        if (s.props.color == Props.BYLAYER_COLOR || s.props.color == Props.BYBLOCK_COLOR) (l?.aci ?: 7) else s.props.color
    fun linetype(s: Shape, l: Layer?): String =
        if (s.props.linetype.equals(Props.BYLAYER, true)) (l?.linetype ?: "Continuous") else s.props.linetype
    fun weight(s: Shape, l: Layer?): Double =
        if (s.props.weight < 0) (l?.weight ?: 0.25) else s.props.weight
    /** Final world-unit dash pattern for a shape: base pattern x global LTSCALE x object scale. */
    fun pattern(s: Shape, l: Layer?, globalScale: Double): DoubleArray? =
        Ltype.pattern(linetype(s, l), globalScale * s.props.ltscale)
}

// ---------------------------------------------------------------- document

/** [ltscale] = LTSCALE (global linetype scale), [celtscale] = CELTSCALE (scale given to newly drawn objects). */
data class State(val shapes: List<Shape>, val layers: List<Layer>, val current: String, val ltscale: Double = 1.0, val celtscale: Double = 1.0, val units: Units = Units(), val dimStyle: DimStyle = DimStyle())

class Drawing {
    var st = State(emptyList(), listOf(Layer("0")), "0")
        private set(v) { field = v; DisplayUnits.current = v.units; DisplayDimStyle.current = v.dimStyle }
    init { DisplayUnits.current = st.units; DisplayDimStyle.current = st.dimStyle }
    private val undoS = ArrayDeque<State>()
    private val redoS = ArrayDeque<State>()
    private var group = false
    private var pushed = false

    val shapes: List<Shape> get() = st.shapes
    val layers: List<Layer> get() = st.layers
    val current: String get() = st.current
    val ltscale: Double get() = st.ltscale
    val celtscale: Double get() = st.celtscale
    val units: Units get() = st.units
    val dimStyle: DimStyle get() = st.dimStyle

    fun layerOf(n: String): Layer? = st.layers.firstOrNull { it.name == n }
    fun shapeById(id: Long): Shape? = st.shapes.firstOrNull { it.id == id }

    /** Everything done between begin/end becomes ONE undo step. */
    fun beginGroup() { group = true; pushed = false }
    fun endGroup() { group = false; pushed = false }

    fun update(f: (State) -> State) {
        val n = f(st)
        if (!group || !pushed) {
            undoS.addLast(st)
            if (undoS.size > 300) undoS.removeFirst()
            pushed = true
        }
        redoS.clear()
        st = n
    }

    /** Replace the whole document (File > Open / New): history is cleared. */
    fun load(n: State) { undoS.clear(); redoS.clear(); group = false; pushed = false; st = n }

    val canUndo: Boolean get() = undoS.isNotEmpty()
    val canRedo: Boolean get() = redoS.isNotEmpty()

    fun undo(): Boolean {
        val p = undoS.removeLastOrNull() ?: return false
        redoS.addLast(st); st = p; return true
    }

    fun redo(): Boolean {
        val n = redoS.removeLastOrNull() ?: return false
        undoS.addLast(st); st = n; return true
    }
}
