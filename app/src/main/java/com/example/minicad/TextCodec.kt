package com.example.minicad

import kotlin.math.cos
import kotlin.math.sin

/** Pure helpers for DXF TEXT / MTEXT: escape codes in both directions and the placement rules (no UI, no document). */
object TextCodec {
    // ---------------------------------------------------------------- escape codes

    /** TEXT / MTEXT special characters: %%d degree, %%p plus-minus, %%c diameter, %%nnn char code; %%u %%o %%k are dropped. */
    fun decodeCodes(s: String): String {
        if (!s.contains("%%")) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '%' && i + 2 < s.length + 0 && s[i + 1] == '%') {
                val c = s[i + 2]
                when {
                    c == 'd' || c == 'D' -> { sb.append('\u00B0'); i += 3; continue }
                    c == 'p' || c == 'P' -> { sb.append('\u00B1'); i += 3; continue }
                    c == 'c' || c == 'C' -> { sb.append('\u2300'); i += 3; continue }
                    c == '%' -> { sb.append('%'); i += 3; continue }
                    c == 'u' || c == 'U' || c == 'o' || c == 'O' || c == 'k' || c == 'K' -> { i += 3; continue }
                    c.isDigit() && i + 4 < s.length + 0 + 1 && s.substring(i + 2).take(3).all { it.isDigit() } && s.substring(i + 2).length >= 3 -> {
                        val code = s.substring(i + 2, i + 5).toInt()
                        if (code in 32..255) sb.append(code.toChar())
                        i += 5; continue
                    }
                }
            }
            sb.append(s[i]); i++
        }
        return sb.toString()
    }

    /** The inverse for the three common symbols, so plain-ASCII DXF readers show them. */
    fun encodeCodes(s: String): String =
        s.replace("\u00B0", "%%d").replace("\u00B1", "%%p").replace("\u2300", "%%c").replace("\u00D8", "%%c")

    /** Lines -> MTEXT string (\P between lines; backslashes and braces escaped). */
    fun encodeMText(lines: List<String>): String =
        lines.joinToString("\\P") { encodeCodes(it).replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}") }

    /** MTEXT string -> plain text with '\n' between paragraphs; formatting codes (fonts, colours, heights, stacking) removed. */
    fun decodeMText(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val n = raw[i + 1]
                when (n) {
                    'P' -> { sb.append('\n'); i += 2 }
                    '\\', '{', '}' -> { sb.append(n); i += 2 }
                    '~' -> { sb.append(' '); i += 2 }
                    'L', 'l', 'O', 'o', 'K', 'k' -> i += 2
                    'S' -> {
                        val j = raw.indexOf(';', i)
                        if (j < 0) { i += 2 } else { sb.append(raw.substring(i + 2, j).replace('#', '/').replace('^', '/')); i = j + 1 }
                    }
                    'U' -> {
                        val hex = if (i + 7 <= raw.length && raw[i + 2] == '+') raw.substring(i + 3, i + 7) else ""
                        val code = hex.toIntOrNull(16)
                        if (code != null) { sb.append(code.toChar()); i += 7 } else i += 2
                    }
                    'f', 'F', 'H', 'h', 'C', 'c', 'T', 't', 'Q', 'q', 'W', 'w', 'A', 'a' -> {
                        val j = raw.indexOf(';', i)
                        i = if (j < 0) i + 2 else j + 1
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else if (ch == '{' || ch == '}') i++
            else { sb.append(ch); i++ }
        }
        return decodeCodes(sb.toString())
    }

    // ---------------------------------------------------------------- placement

    private fun up(rot: Double) = PointD(-sin(rot), cos(rot))

    /**
     * DXF TEXT -> TextS. [h72] horizontal justification (0 left, 1 centre, 2 right, 3 aligned, 4 middle, 5 fit),
     * [h73] vertical (0 baseline, 1 bottom, 2 middle, 3 top); non-left justifications are anchored at [alignPt].
     * Returns the text and whether the justification had to be approximated (aligned / fit).
     */
    fun fromText(pos: PointD, alignPt: PointD?, text: String, height: Double, rot: Double, h72: Int, h73: Int, layer: String, props: Props): Pair<TextS, Boolean> {
        val anchor = if ((h72 != 0 || h73 != 0) && alignPt != null) alignPt else pos
        val align = when (h72) { 1, 4 -> 1; 2 -> 2; else -> 0 }
        val u = up(rot)
        val v = if (h72 == 4 && h73 == 0) 2 else h73
        val base = when (v) {
            1 -> anchor + u * (0.2 * textFont(height))
            2 -> anchor - u * (height / 2)
            3 -> anchor - u * height
            else -> anchor
        }
        return TextS(base, decodeCodes(text), height, rot, align, layer, props = props) to (h72 == 3 || h72 == 5)
    }

    /** DXF MTEXT -> TextS. [attach] = group 71 (1..9: top/middle/bottom x left/centre/right). Word wrap is not applied. */
    fun fromMText(ins: PointD, raw: String, height: Double, rot: Double, attach: Int, layer: String, props: Props): TextS {
        val text = decodeMText(raw)
        val n = text.split('\n').size
        val a = if (attach in 1..9) attach else 1
        val align = (a - 1) % 3
        val row = (a - 1) / 3
        val u = up(rot)
        val step = textStep(height)
        val base = when (row) {
            0 -> ins - u * height
            1 -> ins + u * ((height + (n - 1) * step) / 2 - height)
            else -> ins + u * ((n - 1) * step)
        }
        return TextS(base, text, height, rot, align, layer, props = props)
    }

    /** Top-of-first-line insertion point and attachment code (1 / 2 / 3 = top left / centre / right) for writing MTEXT. */
    fun mtextInsertion(t: TextS): Pair<PointD, Int> = (t.pos + up(t.rot) * t.height) to (1 + t.align)
}
