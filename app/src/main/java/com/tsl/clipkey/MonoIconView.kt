package com.tsl.clipkey

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

class MonoIconView(
    context: Context,
    var iconName: String,
    var iconColor: Int = Color.WHITE
) : View(context) {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = minOf(w, h) * 0.78f
        val cx = w / 2f
        val cy = h / 2f
        val r = s / 2f
        val sw = (s * 0.115f).coerceAtLeast(3.0f)
        stroke.color = iconColor
        stroke.strokeWidth = sw
        fill.color = iconColor
        textPaint.color = iconColor

        when (iconName) {
            "grid" -> {
                val gap = s * 0.14f
                val box = (s - gap) / 2f
                val cr = box * 0.24f
                canvas.drawRoundRect(cx - r, cy - r, cx - r + box, cy - r + box, cr, cr, stroke)
                canvas.drawRoundRect(cx + r - box, cy - r, cx + r, cy - r + box, cr, cr, stroke)
                canvas.drawRoundRect(cx - r, cy + r - box, cx - r + box, cy + r, cr, cr, stroke)
                canvas.drawRoundRect(cx + r - box, cy + r - box, cx + r, cy + r, cr, cr, stroke)
            }
            "close" -> {
                val d = r * 0.78f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, stroke)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, stroke)
            }
            "back" -> {
                canvas.drawLine(cx + r * 0.75f, cy, cx - r * 0.7f, cy, stroke)
                val p = Path().apply {
                    moveTo(cx - r * 0.12f, cy - r * 0.62f)
                    lineTo(cx - r * 0.72f, cy)
                    lineTo(cx - r * 0.12f, cy + r * 0.62f)
                }
                canvas.drawPath(p, stroke)
            }
            "plus" -> {
                val d = r * 0.8f
                canvas.drawLine(cx - d, cy, cx + d, cy, stroke)
                canvas.drawLine(cx, cy - d, cx, cy + d, stroke)
            }
            "sync" -> {
                val oval = RectF(cx - r * 0.82f, cy - r * 0.82f, cx + r * 0.82f, cy + r * 0.82f)
                canvas.drawArc(oval, -50f, 290f, false, stroke)
                val ax = cx + r * 0.56f
                val ay = cy - r * 0.62f
                val p = Path().apply {
                    moveTo(ax, ay - r * 0.30f)
                    lineTo(ax + r * 0.18f, ay + r * 0.16f)
                    lineTo(ax - r * 0.28f, ay + r * 0.08f)
                }
                canvas.drawPath(p, stroke)
            }
            "clipboard" -> {
                canvas.drawRoundRect(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.92f, r * 0.2f, r * 0.2f, stroke)
                canvas.drawRoundRect(cx - r * 0.34f, cy - r * 0.95f, cx + r * 0.34f, cy - r * 0.54f, r * 0.15f, r * 0.15f, fill)
                canvas.drawLine(cx - r * 0.4f, cy - r * 0.12f, cx + r * 0.4f, cy - r * 0.12f, stroke)
                canvas.drawLine(cx - r * 0.4f, cy + r * 0.32f, cx + r * 0.25f, cy + r * 0.32f, stroke)
            }
            "settings" -> {
                canvas.drawCircle(cx, cy, r * 0.38f, stroke)
                canvas.drawCircle(cx, cy, r * 0.72f, stroke)
                for (i in 0 until 8) {
                    val ang = Math.toRadians(i * 45.0)
                    val x1 = (cx + Math.cos(ang) * r * 0.72f).toFloat()
                    val y1 = (cy + Math.sin(ang) * r * 0.72f).toFloat()
                    val x2 = (cx + Math.cos(ang) * r * 0.96f).toFloat()
                    val y2 = (cy + Math.sin(ang) * r * 0.96f).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, stroke)
                }
            }
            "editing" -> {
                canvas.drawLine(cx, cy - r * 0.75f, cx, cy + r * 0.75f, stroke)
                canvas.drawLine(cx - r * 0.22f, cy - r * 0.75f, cx + r * 0.22f, cy - r * 0.75f, stroke)
                canvas.drawLine(cx - r * 0.22f, cy + r * 0.75f, cx + r * 0.22f, cy + r * 0.75f, stroke)
                val pl = Path().apply {
                    moveTo(cx - r * 0.45f, cy - r * 0.32f)
                    lineTo(cx - r * 0.85f, cy)
                    lineTo(cx - r * 0.45f, cy + r * 0.32f)
                }
                val pr = Path().apply {
                    moveTo(cx + r * 0.45f, cy - r * 0.32f)
                    lineTo(cx + r * 0.85f, cy)
                    lineTo(cx + r * 0.45f, cy + r * 0.32f)
                }
                canvas.drawPath(pl, stroke)
                canvas.drawPath(pr, stroke)
            }
            "translate" -> {
                textPaint.textSize = s * 0.68f
                val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText("文A", cx, y, textPaint)
            }
            "theme" -> {
                val oval = RectF(cx - r * 0.9f, cy - r * 0.82f, cx + r * 0.9f, cy + r * 0.82f)
                canvas.drawArc(oval, 0f, 360f, false, stroke)
                canvas.drawCircle(cx - r * 0.36f, cy - r * 0.22f, r * 0.14f, fill)
                canvas.drawCircle(cx + r * 0.02f, cy - r * 0.40f, r * 0.14f, fill)
                canvas.drawCircle(cx + r * 0.42f, cy - r * 0.16f, r * 0.14f, fill)
                canvas.drawCircle(cx - r * 0.18f, cy + r * 0.28f, r * 0.16f, fill)
            }
            "undo" -> {
                val oval = RectF(cx - r * 0.72f, cy - r * 0.35f, cx + r * 0.82f, cy + r * 0.9f)
                canvas.drawArc(oval, -165f, 185f, false, stroke)
                val p = Path().apply {
                    moveTo(cx - r * 0.72f, cy - r * 0.35f)
                    lineTo(cx - r * 0.72f, cy + r * 0.18f)
                    lineTo(cx - r * 0.18f, cy + r * 0.06f)
                }
                canvas.drawPath(p, stroke)
            }
            "autofill" -> {
                canvas.drawCircle(cx - r * 0.42f, cy, r * 0.38f, stroke)
                canvas.drawLine(cx - r * 0.04f, cy, cx + r * 0.88f, cy, stroke)
                canvas.drawLine(cx + r * 0.52f, cy, cx + r * 0.52f, cy + r * 0.36f, stroke)
                canvas.drawLine(cx + r * 0.82f, cy, cx + r * 0.82f, cy + r * 0.36f, stroke)
            }
            "tts" -> {
                val p = Path().apply {
                    moveTo(cx - r * 0.82f, cy - r * 0.30f)
                    lineTo(cx - r * 0.44f, cy - r * 0.30f)
                    lineTo(cx - r * 0.05f, cy - r * 0.68f)
                    lineTo(cx - r * 0.05f, cy + r * 0.68f)
                    lineTo(cx - r * 0.44f, cy + r * 0.30f)
                    lineTo(cx - r * 0.82f, cy + r * 0.30f)
                    close()
                }
                canvas.drawPath(p, stroke)
                val wave1 = RectF(cx - r * 0.1f, cy - r * 0.4f, cx + r * 0.42f, cy + r * 0.4f)
                val wave2 = RectF(cx - r * 0.02f, cy - r * 0.72f, cx + r * 0.78f, cy + r * 0.72f)
                canvas.drawArc(wave1, -55f, 110f, false, stroke)
                canvas.drawArc(wave2, -55f, 110f, false, stroke)
            }
            "onehanded" -> {
                canvas.drawRoundRect(cx - r * 0.78f, cy - r * 0.85f, cx + r * 0.78f, cy + r * 0.85f, r * 0.2f, r * 0.2f, stroke)
                canvas.drawRoundRect(cx - r * 0.12f, cy - r * 0.42f, cx + r * 0.56f, cy + r * 0.62f, r * 0.1f, r * 0.1f, stroke)
            }
            "floating" -> {
                canvas.drawRoundRect(cx - r * 0.85f, cy - r * 0.68f, cx + r * 0.55f, cy + r * 0.45f, r * 0.18f, r * 0.18f, stroke)
                canvas.drawRoundRect(cx - r * 0.32f, cy - r * 0.15f, cx + r * 0.88f, cy + r * 0.76f, r * 0.18f, r * 0.18f, fill)
            }
            "resize" -> {
                canvas.drawLine(cx - r * 0.62f, cy - r * 0.85f, cx + r * 0.62f, cy - r * 0.85f, stroke)
                canvas.drawLine(cx - r * 0.62f, cy + r * 0.85f, cx + r * 0.62f, cy + r * 0.85f, stroke)
                canvas.drawLine(cx, cy - r * 0.52f, cx, cy + r * 0.52f, stroke)
                val top = Path().apply { moveTo(cx - r * 0.28f, cy - r * 0.28f); lineTo(cx, cy - r * 0.56f); lineTo(cx + r * 0.28f, cy - r * 0.28f) }
                val bot = Path().apply { moveTo(cx - r * 0.28f, cy + r * 0.28f); lineTo(cx, cy + r * 0.56f); lineTo(cx + r * 0.28f, cy + r * 0.28f) }
                canvas.drawPath(top, stroke)
                canvas.drawPath(bot, stroke)
            }
            "mic" -> {
                canvas.drawRoundRect(cx - r * 0.30f, cy - r * 0.90f, cx + r * 0.30f, cy + r * 0.18f, r * 0.30f, r * 0.30f, fill)
                val arc = RectF(cx - r * 0.60f, cy - r * 0.32f, cx + r * 0.60f, cy + r * 0.54f)
                canvas.drawArc(arc, 0f, 180f, false, stroke)
                canvas.drawLine(cx, cy + r * 0.54f, cx, cy + r * 0.88f, stroke)
                canvas.drawLine(cx - r * 0.34f, cy + r * 0.88f, cx + r * 0.34f, cy + r * 0.88f, stroke)
            }
            "emoji" -> {
                canvas.drawCircle(cx, cy, r * 0.86f, stroke)
                canvas.drawCircle(cx - r * 0.30f, cy - r * 0.22f, r * 0.10f, fill)
                canvas.drawCircle(cx + r * 0.30f, cy - r * 0.22f, r * 0.10f, fill)
                val smile = RectF(cx - r * 0.45f, cy - r * 0.15f, cx + r * 0.45f, cy + r * 0.50f)
                canvas.drawArc(smile, 18f, 144f, false, stroke)
            }
            "globe" -> {
                canvas.drawCircle(cx, cy, r * 0.84f, stroke)
                val inner = RectF(cx - r * 0.40f, cy - r * 0.84f, cx + r * 0.40f, cy + r * 0.84f)
                canvas.drawOval(inner, stroke)
                canvas.drawLine(cx - r * 0.82f, cy, cx + r * 0.82f, cy, stroke)
            }
            "gif" -> {
                canvas.drawRoundRect(cx - r * 0.92f, cy - r * 0.58f, cx + r * 0.92f, cy + r * 0.58f, r * 0.22f, r * 0.22f, stroke)
                textPaint.textSize = s * 0.48f
                val y = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText("GIF", cx, y, textPaint)
            }
            "sticker" -> {
                canvas.drawRoundRect(cx - r * 0.78f, cy - r * 0.78f, cx + r * 0.78f, cy + r * 0.78f, r * 0.26f, r * 0.26f, stroke)
                val fold = Path().apply {
                    moveTo(cx + r * 0.15f, cy + r * 0.78f)
                    lineTo(cx + r * 0.15f, cy + r * 0.22f)
                    lineTo(cx + r * 0.78f, cy + r * 0.22f)
                }
                canvas.drawPath(fold, stroke)
            }
            "backspace" -> {
                val p = Path().apply {
                    moveTo(cx - r * 0.88f, cy)
                    lineTo(cx - r * 0.36f, cy - r * 0.56f)
                    lineTo(cx + r * 0.84f, cy - r * 0.56f)
                    lineTo(cx + r * 0.84f, cy + r * 0.56f)
                    lineTo(cx - r * 0.36f, cy + r * 0.56f)
                    close()
                }
                canvas.drawPath(p, stroke)
                val xCx = cx + r * 0.22f
                val d = r * 0.24f
                canvas.drawLine(xCx - d, cy - d, xCx + d, cy + d, stroke)
                canvas.drawLine(xCx + d, cy - d, xCx - d, cy + d, stroke)
            }
            "dock" -> {
                canvas.drawLine(cx - r * 0.72f, cy + r * 0.72f, cx + r * 0.72f, cy + r * 0.72f, stroke)
                canvas.drawLine(cx, cy - r * 0.68f, cx, cy + r * 0.34f, stroke)
                val p = Path().apply {
                    moveTo(cx - r * 0.38f, cy - r * 0.02f)
                    lineTo(cx, cy + r * 0.36f)
                    lineTo(cx + r * 0.38f, cy - r * 0.02f)
                }
                canvas.drawPath(p, stroke)
            }
            "enter" -> {
                val p = Path().apply {
                    moveTo(cx + r * 0.72f, cy - r * 0.52f)
                    lineTo(cx + r * 0.72f, cy + r * 0.14f)
                    lineTo(cx - r * 0.64f, cy + r * 0.14f)
                }
                canvas.drawPath(p, stroke)
                val head = Path().apply {
                    moveTo(cx - r * 0.22f, cy - r * 0.24f)
                    lineTo(cx - r * 0.68f, cy + r * 0.14f)
                    lineTo(cx - r * 0.22f, cy + r * 0.52f)
                }
                canvas.drawPath(head, stroke)
            }
            "search" -> {
                canvas.drawCircle(cx - r * 0.18f, cy - r * 0.18f, r * 0.54f, stroke)
                canvas.drawLine(cx + r * 0.22f, cy + r * 0.22f, cx + r * 0.82f, cy + r * 0.82f, stroke)
            }
            "send" -> {
                val p = Path().apply {
                    moveTo(cx - r * 0.76f, cy - r * 0.70f)
                    lineTo(cx + r * 0.82f, cy)
                    lineTo(cx - r * 0.76f, cy + r * 0.70f)
                    lineTo(cx - r * 0.40f, cy)
                    close()
                }
                canvas.drawPath(p, fill)
            }
            "next" -> {
                canvas.drawLine(cx - r * 0.68f, cy, cx + r * 0.64f, cy, stroke)
                val head = Path().apply {
                    moveTo(cx + r * 0.16f, cy - r * 0.46f)
                    lineTo(cx + r * 0.68f, cy)
                    lineTo(cx + r * 0.16f, cy + r * 0.46f)
                }
                canvas.drawPath(head, stroke)
            }
            "done" -> {
                val p = Path().apply {
                    moveTo(cx - r * 0.62f, cy + r * 0.04f)
                    lineTo(cx - r * 0.16f, cy + r * 0.50f)
                    lineTo(cx + r * 0.68f, cy - r * 0.44f)
                }
                canvas.drawPath(p, stroke)
            }
            "keyboard" -> {
                val rect = RectF(cx - r * 0.85f, cy - r * 0.56f, cx + r * 0.85f, cy + r * 0.56f)
                canvas.drawRoundRect(rect, r * 0.16f, r * 0.16f, stroke)
                val kw = r * 0.18f
                val kh = r * 0.14f
                for (row in 0..1) {
                    val y = cy - r * 0.24f + row * r * 0.26f
                    for (col in -2..2) {
                        val x = cx + col * r * 0.30f
                        canvas.drawRoundRect(RectF(x - kw / 2f, y - kh / 2f, x + kw / 2f, y + kh / 2f), kw * 0.2f, kw * 0.2f, fill)
                    }
                }
                canvas.drawRoundRect(RectF(cx - r * 0.42f, cy + r * 0.20f, cx + r * 0.42f, cy + r * 0.34f), r * 0.06f, r * 0.06f, fill)
            }
            else -> {
                canvas.drawCircle(cx, cy, r * 0.35f, fill)
            }
        }
    }
}
