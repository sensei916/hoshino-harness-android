package app.hoshino.harness.core

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream

/** A4, selectable text, laid out with Android's installed fonts, entirely on device. */
internal object PrintableDocument {
    private const val Width = 595
    private const val Height = 842
    private const val Margin = 45
    private const val ContentTop = 83
    private const val ContentBottom = Height - 58
    internal const val MaxCharacters = 300_000
    private const val MaximumPages = 180
    private val ink = Color.rgb(24, 29, 36)
    private val accent = Color.rgb(63, 78, 100)

    fun write(output: OutputStream, title: String, text: String) {
        require(text.isNotBlank() && text.length <= MaxCharacters)
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = 11f
        }
        val header = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val footer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 9f
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, body, Width - Margin * 2)
            .setIncludePad(false)
            .setLineSpacing(3f, 1f)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .build()
        val starts = pageStarts(IntArray(layout.lineCount + 1, layout::getLineTop), ContentBottom - ContentTop)
        require(starts.size <= MaximumPages)

        val pdf = PdfDocument()
        try {
            for ((index, start) in starts.withIndex()) {
                val end = starts.getOrElse(index + 1) { layout.lineCount }
                val pageNumber = index + 1
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(Width, Height, pageNumber).create())
                try {
                    val canvas = page.canvas
                    val line = title.replace(Regex("\\s+"), " ").trim()
                    val titleText = android.text.TextUtils.ellipsize(
                        line, TextPaint(header), (Width - Margin * 2).toFloat(), android.text.TextUtils.TruncateAt.END,
                    )
                    canvas.drawText(titleText.toString(), Margin.toFloat(), 56f, header)
                    canvas.drawLine(Margin.toFloat(), 67f, (Width - Margin).toFloat(), 67f, footer)
                    canvas.drawText("$pageNumber / ${starts.size}", Margin.toFloat(), (Height - 36).toFloat(), footer)
                    canvas.save()
                    try {
                        val top = layout.getLineTop(start)
                        val bottom = layout.getLineTop(end)
                        canvas.clipRect(Margin, ContentTop, Width - Margin, ContentTop + bottom - top)
                        canvas.translate(Margin.toFloat(), (ContentTop - top).toFloat())
                        layout.draw(canvas)
                    } finally {
                        canvas.restore()
                    }
                } finally {
                    pdf.finishPage(page)
                }
            }
            pdf.writeTo(output)
        } finally {
            pdf.close()
        }
    }

    /** Last element of lineTops is the bottom of the final line. */
    internal fun pageStarts(lineTops: IntArray, height: Int): List<Int> = buildList {
        if (lineTops.size < 2) return@buildList
        add(0)
        var start = 0
        for (line in 1 until lineTops.lastIndex) {
            if (lineTops[line + 1] - lineTops[start] > height) {
                add(line)
                start = line
            }
        }
    }
}
