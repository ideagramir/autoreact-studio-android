package com.ideagram.autoreact.engine

import android.graphics.*
import com.ideagram.autoreact.model.*
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

data class BoxRect(val x: Int, val y: Int, val w: Int, val h: Int)

object OverlayGenerator {

    fun getLayoutBoxes(preset: LayoutPreset, W: Int, H: Int): Pair<BoxRect, BoxRect> {
        fun pct(x: Double, y: Double, w: Double, h: Double): BoxRect {
            val rx = ((x / 100.0) * W).roundToInt() and 0xFFFE
            val ry = ((y / 100.0) * H).roundToInt() and 0xFFFE
            val rw = maxOf(64, ((w / 100.0) * W).roundToInt() and 0xFFFE)
            val rh = maxOf(64, ((h / 100.0) * H).roundToInt() and 0xFFFE)
            return BoxRect(rx, ry, rw, rh)
        }
        return when (preset) {
            LayoutPreset.SPLIT_LEFT ->
                pct(1.5, 8.5, 63.5, 88.5) to pct(66.2, 8.5, 32.3, 88.5)
            LayoutPreset.SPLIT_RIGHT ->
                pct(35.0, 8.5, 63.5, 88.5) to pct(1.5, 8.5, 32.3, 88.5)
            LayoutPreset.EQUAL_SPLIT ->
                pct(1.5, 8.5, 48.0, 88.5) to pct(50.5, 8.5, 48.0, 88.5)
            LayoutPreset.PIP_BR ->
                pct(0.0, 6.2, 100.0, 93.8) to pct(69.5, 53.0, 28.5, 43.0)
        }
    }

    fun getTalkPipBox(W: Int, H: Int): BoxRect {
        val rx = (0.785 * W).roundToInt() and 0xFFFE
        val ry = (0.035 * H).roundToInt() and 0xFFFE
        val rw = (0.195 * W).roundToInt() and 0xFFFE
        val rh = (0.195 * H).roundToInt() and 0xFFFE
        return BoxRect(rx, ry, rw, rh)
    }

    fun generateSegmentOverlayPng(
        outFile: File,
        seg: CompiledSegment,
        settings: RenderSettings,
        W: Int,
        H: Int
    ): File {
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val sc = W / 1920f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val channel = settings.channelNameOverride.ifBlank { "GEOPOLITICAL ANALYSIS" }.uppercase()
        val speaker = settings.speakerNameOverride.ifBlank { "Guest Analyst" }
        val rawCredit = settings.sourceCreditOverride.ifBlank { "Original Broadcast" }
            .replace(Regex("\\s*\\([^)]*https?://[^)]*\\)"), "")
            .replace(Regex("https?://\\S+"), "")
            .trim()
            .ifBlank { "Original Broadcast" }

        if (seg.kind == SegmentKind.TEASER || seg.kind == SegmentKind.SPLIT) {
            val isTeaser = seg.kind == SegmentKind.TEASER
            val topBarH = 66f * sc

            // Top broadcast bar
            fillPaint.color = Color.argb(242, 15, 23, 42)
            c.drawRect(0f, 0f, W.toFloat(), topBarH, fillPaint)
            fillPaint.color = if (isTeaser) Color.parseColor("#DC2626") else Color.parseColor("#EAB308")
            c.drawRect(0f, topBarH - 3f * sc, W.toFloat(), topBarH, fillPaint)

            // Channel left
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = 25f * sc
            textPaint.color = Color.parseColor("#EAB308")
            c.drawText(ellipsize(channel, textPaint, 820f * sc), 32f * sc, 43f * sc, textPaint)

            // Source credit right
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.textSize = 22f * sc
            textPaint.color = Color.parseColor("#CBD5E1")
            val creditLine = "Source: $rawCredit  |  Independent Analysis"
            c.drawText(ellipsize(creditLine, textPaint, 980f * sc), W - 32f * sc, 42f * sc, textPaint)

            val (gBox, hBox) = getLayoutBoxes(settings.layoutPreset, W, H)

            // Frame borders
            if (settings.layoutPreset != LayoutPreset.PIP_BR) {
                strokePaint.color = if (isTeaser) Color.parseColor("#DC2626") else Color.parseColor("#EAB308")
                strokePaint.strokeWidth = 4f * sc
                c.drawRect(gBox.x.toFloat(), gBox.y.toFloat(), (gBox.x + gBox.w).toFloat(), (gBox.y + gBox.h).toFloat(), strokePaint)
            }
            strokePaint.color = Color.parseColor("#3B82F6")
            strokePaint.strokeWidth = 4f * sc
            c.drawRect(hBox.x.toFloat(), hBox.y.toFloat(), (hBox.x + hBox.w).toFloat(), (hBox.y + hBox.h).toFloat(), strokePaint)

            if (isTeaser) {
                // Bottom gradient for teaser headline
                val grad = LinearGradient(
                    0f, H - 240f * sc, 0f, H.toFloat(),
                    Color.TRANSPARENT, Color.argb(242, 5, 8, 17), Shader.TileMode.CLAMP
                )
                fillPaint.shader = grad
                c.drawRect(0f, H - 240f * sc, W.toFloat(), H.toFloat(), fillPaint)
                fillPaint.shader = null

                // Red preview banner
                val bannerTxt = seg.banner.ifBlank { "PREVIEW" }.uppercase()
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.textSize = 24f * sc
                val bw = minOf((gBox.w - 40f * sc).coerceAtLeast(220f * sc), textPaint.measureText(bannerTxt) + 48f * sc)
                val bRect = RectF(gBox.x + 20f * sc, gBox.y + 20f * sc, gBox.x + 20f * sc + bw, gBox.y + 70f * sc)
                fillPaint.color = Color.parseColor("#DC2626")
                c.drawRoundRect(bRect, 8f * sc, 8f * sc, fillPaint)
                textPaint.color = Color.WHITE
                c.drawText(ellipsize(bannerTxt, textPaint, bw - 32f * sc), bRect.left + 20f * sc, bRect.top + 34f * sc, textPaint)

                // Headline with gold bar
                if (seg.headline.isNotBlank()) {
                    fillPaint.color = Color.parseColor("#EAB308")
                    c.drawRect(48f * sc, H - 165f * sc, 58f * sc, H - 55f * sc, fillPaint)
                    textPaint.textSize = 46f * sc
                    textPaint.color = Color.WHITE
                    val words = seg.headline.uppercase().split(" ")
                    var l1 = ""
                    var l2 = ""
                    val maxW = W - 150f * sc
                    for (w in words) {
                        if (textPaint.measureText("$l1$w ") < maxW) l1 += "$w " else l2 += "$w "
                    }
                    c.drawText(l1.trim(), 76f * sc, H - 110f * sc, textPaint)
                    if (l2.isNotBlank()) {
                        c.drawText(ellipsize(l2.trim(), textPaint, maxW), 76f * sc, H - 56f * sc, textPaint)
                    }
                }
            } else {
                // Split mode badges
                val bw = minOf(460f * sc, gBox.w - 36f * sc)
                val gBadge = RectF(gBox.x + 18f * sc, gBox.y + gBox.h - 74f * sc, gBox.x + 18f * sc + bw, gBox.y + gBox.h - 18f * sc)
                fillPaint.color = Color.argb(225, 7, 11, 20)
                c.drawRoundRect(gBadge, 8f * sc, 8f * sc, fillPaint)
                fillPaint.color = Color.parseColor("#EAB308")
                c.drawRect(gBadge.left, gBadge.top, gBadge.left + 8f * sc, gBadge.bottom, fillPaint)
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.color = Color.WHITE
                textPaint.textSize = 24f * sc
                c.drawText(ellipsize(speaker, textPaint, bw - 32f * sc), gBadge.left + 20f * sc, gBadge.bottom - 18f * sc, textPaint)

                val hbw = minOf(275f * sc, hBox.w - 32f * sc)
                val hBadge = RectF(hBox.x + 16f * sc, hBox.y + hBox.h - 62f * sc, hBox.x + 16f * sc + hbw, hBox.y + hBox.h - 16f * sc)
                fillPaint.color = Color.argb(235, 37, 99, 235)
                c.drawRoundRect(hBadge, 8f * sc, 8f * sc, fillPaint)
                textPaint.color = Color.WHITE
                textPaint.textSize = 20f * sc
                c.drawText(ellipsize("HOST • LIVE REACTION", textPaint, hbw - 20f * sc), hBadge.left + 12f * sc, hBadge.bottom - 14f * sc, textPaint)
            }
        } else {
            // TALK MODE lower-third
            val grad = LinearGradient(
                0f, H - 230f * sc, 0f, H.toFloat(),
                Color.TRANSPARENT, Color.argb(235, 5, 8, 17), Shader.TileMode.CLAMP
            )
            fillPaint.shader = grad
            c.drawRect(0f, H - 230f * sc, W.toFloat(), H.toFloat(), fillPaint)
            fillPaint.shader = null

            if (settings.talkPip) {
                val pBox = getTalkPipBox(W, H)
                strokePaint.color = Color.argb(220, 234, 179, 8)
                strokePaint.strokeWidth = 4f * sc
                c.drawRect(pBox.x.toFloat(), pBox.y.toFloat(), (pBox.x + pBox.w).toFloat(), (pBox.y + pBox.h).toFloat(), strokePaint)
            }

            val box = RectF(48f * sc, H - 146f * sc, 828f * sc, H - 48f * sc)
            fillPaint.color = Color.argb(230, 7, 11, 20)
            c.drawRoundRect(box, 12f * sc, 12f * sc, fillPaint)
            fillPaint.color = Color.parseColor("#EAB308")
            c.drawRect(box.left, box.top, box.left + 10f * sc, box.bottom, fillPaint)

            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.parseColor("#EAB308")
            textPaint.textSize = 22f * sc
            c.drawText("INDEPENDENT GEOPOLITICAL COMMENTARY", 76f * sc, H - 108f * sc, textPaint)

            textPaint.color = Color.WHITE
            textPaint.textSize = 34f * sc
            c.drawText(ellipsize(channel, textPaint, 720f * sc), 76f * sc, H - 64f * sc, textPaint)
        }

        FileOutputStream(outFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()
        return outFile
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 3 && paint.measureText(text.substring(0, end) + "...") > maxWidth) {
            end--
        }
        return text.substring(0, maxOf(1, end)) + "..."
    }
}
