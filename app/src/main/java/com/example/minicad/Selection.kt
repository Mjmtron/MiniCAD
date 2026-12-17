package com.example.minicad

/** Object classes used by QSELECT / SELECTSIMILAR. */
enum class TypeFilter(val label: String) {
    ALL("All"), LINE("Line"), CIRCLE("Circle"), ARC("Arc"), POLYLINE("Polyline"), TEXT("Text"), DIMENSION("Dimension"), POINT("Point"), RAY("Ray"), XLINE("Xline"), ELLIPSE("Ellipse"), HATCH("Hatch"), SPLINE("Spline");

    companion object {
        /** Accepts the full name or a unique prefix, case-insensitive ("l" is ambiguous between Line only -> LINE). */
        fun parse(t: String): TypeFilter? {
            val u = t.trim().uppercase()
            if (u.isEmpty()) return null
            return when (u) {
                "A" -> ALL; "L" -> LINE; "C" -> CIRCLE; "AR" -> ARC; "P", "PL" -> POLYLINE; "T" -> TEXT; "D" -> DIMENSION; "PO", "PT" -> POINT; "R" -> RAY; "XL" -> XLINE; "EL" -> ELLIPSE; "HA" -> HATCH; "SPL" -> SPLINE
                else -> entries.firstOrNull { it.label.uppercase() == u }
            }
        }
    }
}

fun typeOf(s: Shape): TypeFilter = when (s) {
    is LineS -> TypeFilter.LINE
    is CircleS -> TypeFilter.CIRCLE
    is ArcS -> TypeFilter.ARC
    is PolyS -> TypeFilter.POLYLINE
    is TextS -> TypeFilter.TEXT
    is DimS -> TypeFilter.DIMENSION
    is PointS -> TypeFilter.POINT
    is RayS -> TypeFilter.RAY
    is XLineS -> TypeFilter.XLINE
    is EllipseS -> TypeFilter.ELLIPSE
    is HatchS -> TypeFilter.HATCH
    is SplineS -> TypeFilter.SPLINE
}

/** QSELECT criteria; a null value means "any". Colour / linetype / weight are compared AFTER BYLAYER resolution. */
data class SelFilter(
    val type: TypeFilter = TypeFilter.ALL,
    val layer: String? = null,
    val color: Int? = null,
    val linetype: String? = null
) {
    val isEmpty: Boolean get() = type == TypeFilter.ALL && layer == null && color == null && linetype == null

    fun matches(s: Shape, layerOf: (Shape) -> Layer?): Boolean {
        if (type != TypeFilter.ALL && typeOf(s) != type) return false
        if (layer != null && !s.layer.equals(layer, true)) return false
        val l = layerOf(s)
        if (color != null && Eff.aci(s, l) != color) return false
        if (linetype != null && !Eff.linetype(s, l).equals(linetype, true)) return false
        return true
    }
}

/** How strictly SELECTSIMILAR compares objects. */
enum class SimilarMode(val label: String) { TYPE("Type"), LAYER("Layer"), ALL("All");
    companion object { fun parse(t: String): SimilarMode? = when (t.trim().uppercase()) { "T", "TYPE" -> TYPE; "L", "LAYER" -> LAYER; "A", "ALL" -> ALL; else -> null } }
}

/**
 * Is [other] similar to [ref]? TYPE: same kind of object. LAYER: also the same layer.
 * ALL: also the same effective colour, linetype and lineweight (and linetype scale), like AutoCAD's default.
 */
fun isSimilar(ref: Shape, other: Shape, mode: SimilarMode, layerOf: (Shape) -> Layer?): Boolean {
    if (typeOf(ref) != typeOf(other)) return false
    if (mode == SimilarMode.TYPE) return true
    if (!ref.layer.equals(other.layer, true)) return false
    if (mode == SimilarMode.LAYER) return true
    val a = layerOf(ref); val b = layerOf(other)
    return Eff.aci(ref, a) == Eff.aci(other, b) &&
        Eff.linetype(ref, a).equals(Eff.linetype(other, b), true) &&
        kotlin.math.abs(Eff.weight(ref, a) - Eff.weight(other, b)) < 1e-9 &&
        ref.props.ltscale == other.props.ltscale
}
