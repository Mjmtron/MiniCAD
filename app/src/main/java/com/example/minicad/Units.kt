package com.example.minicad

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToLong

enum class LinearFormat(val label: String) { DECIMAL("Decimal"), ENGINEERING("Engineering"), ARCHITECTURAL("Architectural"), FRACTIONAL("Fractional") }
enum class AngleFormat(val label: String) { DEGREES("Degrees"), DMS("Deg/min/sec"), RADIANS("Radians") }

/**
 * Drawing units: how numbers are SHOWN and how typed numbers are READ. Stored geometry is never rounded.
 * Engineering / architectural / fractional formats treat one drawing unit as one inch (like AutoCAD).
 * [precision]: decimal places (0-8) for decimal / engineering; for architectural / fractional the denominator is 2^precision.
 * [insUnits]: DXF $INSUNITS (0 unitless, 1 inches, 2 feet, 4 mm, 5 cm, 6 m); descriptive only, it does not scale anything.
 */
data class Units(
    val linear: LinearFormat = LinearFormat.DECIMAL,
    val precision: Int = 4,
    val angle: AngleFormat = AngleFormat.DEGREES,
    val anglePrecision: Int = 2,
    val insUnits: Int = 0
) {
    private val p: Int get() = precision.coerceIn(0, 8)
    private val ap: Int get() = anglePrecision.coerceIn(0, 8)

    // ---------------------------------------------------------------- formatting

    /** Compact: decimal zeros are trimmed ("12.5"). */
    fun length(v: Double): String = fmtLength(v, trim = true)

    /** Fixed number of decimals (status-bar coordinates, so the text does not jitter). */
    fun lengthFixed(v: Double): String = fmtLength(v, trim = false)

    /** Status-bar coordinate: fixed decimals (at most 3, so the readout stays short and steady) or the feet-inch format. */
    fun coord(v: Double): String =
        if (linear == LinearFormat.DECIMAL && v.isFinite()) decimal(v, minOf(p, 3), false) else length(v)

    /** Area in square drawing units, always decimal. */
    fun area(v: Double): String = if (v.isFinite()) decimal(v, p, true) else "?"

    private fun fmtLength(v: Double, trim: Boolean): String {
        if (!v.isFinite()) return "?"
        val text = when (linear) {
            LinearFormat.DECIMAL -> return decimal(v, p, trim)
            LinearFormat.FRACTIONAL -> fractionalInches(abs(v))
            LinearFormat.ARCHITECTURAL -> feetInches(abs(v), fractional = true)
            LinearFormat.ENGINEERING -> feetInches(abs(v), fractional = false)
        }
        val zero = text == "0" || text == "0\""
        return if (v < 0 && !zero) "-$text" else text
    }

    private fun decimal(v: Double, places: Int, trim: Boolean): String {
        var s = String.format(Locale.US, "%.${places}f", v)
        if (trim && s.contains('.')) s = s.trimEnd('0').trimEnd('.')
        return if (s == "-0" || s.matches(Regex("-0\\.0+"))) s.removePrefix("-") else s
    }

    private fun gcd(a: Long, b: Long): Long { var x = a; var y = b; while (y != 0L) { val t = x % y; x = y; y = t }; return abs(x) }

    /** "62 1/2" style (no feet). */
    private fun fractionalInches(a: Double): String {
        val den = 1L shl p
        val n = (a * den).roundToLong()
        val whole = n / den
        var rem = n % den
        if (rem == 0L) return whole.toString()
        val g = gcd(rem, den); rem /= g; val d = den / g
        return if (whole == 0L) "$rem/$d" else "$whole $rem/$d"
    }

    private fun feetInches(a: Double, fractional: Boolean): String {
        if (fractional) {
            val den = 1L shl p
            val n = (a * den).roundToLong()
            val wholeIn = n / den
            var rem = n % den
            val feet = wholeIn / 12
            val inch = wholeIn % 12
            val inchText = if (rem == 0L) "$inch" else {
                val g = gcd(rem, den); rem /= g
                val d = den / g
                if (inch == 0L && feet == 0L) "$rem/$d" else "$inch $rem/$d"
            }
            return if (feet > 0) "$feet'-$inchText\"" else "$inchText\""
        }
        val scale = 10.0.pow(p)
        val r = (a * scale).roundToLong() / scale
        val feet = floor((r + 1e-9) / 12).toLong()
        val inch = r - feet * 12
        val inchText = decimal(if (inch < 0) 0.0 else inch, p, true)
        return if (feet > 0) "$feet'-$inchText\"" else "$inchText\""
    }

    /** Angle in the current angular format; the unit symbol is included ("53.13\u00B0", "53\u00B007'48\"", "0.9273r"). */
    fun angle(deg: Double): String {
        if (!deg.isFinite()) return "?"
        return when (angle) {
            AngleFormat.DEGREES -> decimal(deg, ap, true) + "\u00B0"
            AngleFormat.RADIANS -> decimal(Math.toRadians(deg), ap, true) + "r"
            AngleFormat.DMS -> dms(deg)
        }
    }

    private fun dms(deg: Double): String {
        val a = abs(deg)
        val text = when {
            ap <= 0 -> "${a.roundToLong()}\u00B0"
            ap == 1 -> { val tm = (a * 60).roundToLong(); String.format(Locale.US, "%d\u00B0%02d'", tm / 60, tm % 60) }
            ap == 2 -> { val ts = (a * 3600).roundToLong(); String.format(Locale.US, "%d\u00B0%02d'%02d\"", ts / 3600, (ts % 3600) / 60, ts % 60) }
            else -> {
                val dec = ap - 2
                val unit = 10.0.pow(dec).toLong()
                val n = (a * 3600 * unit).roundToLong()
                val ts = n / unit
                val fr = n % unit
                String.format(Locale.US, "%d\u00B0%02d'%02d.%0${dec}d\"", ts / 3600, (ts % 3600) / 60, ts % 60, fr)
            }
        }
        val zero = text.all { it == '0' || !it.isDigit() }
        return if (deg < 0 && !zero) "-$text" else text
    }

    // ---------------------------------------------------------------- parsing

    /**
     * Typed length -> drawing units. Decimal format: a plain number. Other formats: feet and inches, e.g.
     * `62.5`, `5'`, `5'-2 1/2"`, `5'2.5`, `1/2`, `-3-1/4"` (a plain number is inches).
     */
    fun parseLength(text: String): Double? {
        val s = text.trim()
        if (s.isEmpty()) return null
        if (linear == LinearFormat.DECIMAL) return s.toNum()
        var t = s
        var neg = false
        if (t.startsWith("-")) { neg = true; t = t.drop(1).trim() } else if (t.startsWith("+")) t = t.drop(1).trim()
        var feet = 0.0
        val q = t.indexOf('\'')
        if (q >= 0) {
            val fs = t.substring(0, q).trim()
            feet = fs.toNum() ?: return null
            t = t.substring(q + 1).trim()
            if (t.startsWith("-")) t = t.drop(1).trim()
        }
        t = t.removeSuffix("\"").trim()
        val inches = if (t.isEmpty()) { if (q < 0) return null else 0.0 } else parseInches(t) ?: return null
        val total = feet * 12 + inches
        return if (neg) -total else total
    }

    private val INCH_FORM = Regex("^(?:(\\d+(?:\\.\\d+)?)(?:[\\s-]+(\\d+)\\s*/\\s*(\\d+))?|(\\d+)\\s*/\\s*(\\d+))$")

    private fun parseInches(t: String): Double? {
        val m = INCH_FORM.matchEntire(t) ?: return null
        val g = m.groupValues
        return if (g[1].isNotEmpty()) {
            val base = g[1].toDoubleOrNull() ?: return null
            if (g[2].isNotEmpty()) {
                val den = g[3].toDouble()
                if (den == 0.0) return null
                base + g[2].toDouble() / den
            } else base
        } else {
            val den = g[5].toDouble()
            if (den == 0.0) null else g[4].toDouble() / den
        }
    }

    private val DMS_FORM = Regex("^([+-])?(\\d+(?:\\.\\d+)?)[d\u00B0](?:(\\d+(?:\\.\\d+)?)')?(?:(\\d+(?:\\.\\d+)?)\")?$", RegexOption.IGNORE_CASE)

    /**
     * Typed angle -> DEGREES. Accepts `45`, `45.5`, `0.785r` (radians), `45d`, `45d30'`, `45d30'15"`, `-12d`.
     * A plain number is read in the drawing's angular format (radians when the format is Radians).
     */
    fun parseAngle(text: String): Double? {
        val s = text.trim()
        if (s.isEmpty()) return null
        if (s.endsWith("r", true)) return s.dropLast(1).toNum()?.let { Math.toDegrees(it) }
        DMS_FORM.matchEntire(s)?.let { m ->
            val g = m.groupValues
            val d = g[2].toDoubleOrNull() ?: return null
            val mi = if (g[3].isNotEmpty()) g[3].toDoubleOrNull() ?: return null else 0.0
            val se = if (g[4].isNotEmpty()) g[4].toDoubleOrNull() ?: return null else 0.0
            val v = d + mi / 60 + se / 3600
            return if (g[1] == "-") -v else v
        }
        val n = s.toNum() ?: return null
        return if (angle == AngleFormat.RADIANS) Math.toDegrees(n) else n
    }

    fun summary(): String =
        "Length: ${linear.label}, ${if (linear == LinearFormat.ARCHITECTURAL || linear == LinearFormat.FRACTIONAL) "1/${1 shl p} precision" else "$p decimal place(s)"}.  " +
        "Angles: ${angle.label}, ${ap} place(s).  Drawing units: ${insName(insUnits)}"

    companion object {
        val insNames = linkedMapOf(0 to "Unitless", 1 to "Inches", 2 to "Feet", 4 to "Millimeters", 5 to "Centimeters", 6 to "Meters")
        fun insName(code: Int): String = insNames[code] ?: "Unitless"
    }
}

/**
 * The units used by the global [fmt] / [fmtAng] helpers. It mirrors the open document's units and is updated ONLY by
 * [Drawing] whenever its state changes (single-document app, UI thread).
 */
object DisplayUnits {
    @Volatile var current: Units = Units()
}
