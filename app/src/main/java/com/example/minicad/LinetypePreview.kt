package com.example.minicad

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View

/** Tiny horizontal sample of a linetype (layer manager). Pattern units are drawn at [UNIT_DP] dp per world unit. */
class LinetypePreview(ctx: Context, private val linetype: String, private val color: Int) : View(ctx) {
    private val dp = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp }

    override fun onDraw(c: Canvas) {
        paint.color = color
        val pat = Ltype.pattern(linetype)
        paint.pathEffect = if (pat == null) null else DashPathEffect(FloatArray(pat.size) { (pat[it] * UNIT_DP * dp).toFloat().coerceAtLeast(1f) }, 0f)
        val y = height / 2f
        c.drawLine(2f * dp, y, width - 2f * dp, y, paint)
    }

    companion object { const val UNIT_DP = 0.45 }
}
