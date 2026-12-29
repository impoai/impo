package ai.impo.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import java.nio.ByteBuffer

internal class DocumentPageDrawing(private val page: DocumentPage, pixels: Int) {
    private val scale = pixels / maxOf(page.width, page.height)
    private val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC9CCCA.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f }

    fun draw(): Bitmap {
        canvas.drawColor(page.background or (0xFF shl 24))
        page.boxes.forEach(::box)
        return bitmap
    }

    private fun box(box: PageBox) {
        val area = RectF(box.x * scale, box.y * scale, (box.x + box.width) * scale, (box.y + box.height) * scale)
        box.fill?.let { fill -> canvas.drawRect(area, Paint().apply { color = fill }) }
        val behind = box.fill ?: page.background
        val inset = if (page.boxes.size > 1 && box.blocks.any { it is PageParagraph }) 7f * scale else 0f
        val width = (area.width() - 2 * inset).toInt()
        if (width <= 0) return
        val layouts = box.blocks.map { block -> if (block is PageParagraph) paragraph(block, width, behind) else null }
        val total = box.blocks.indices.sumOf { index -> (layouts[index]?.height ?: 0).toDouble() }.toFloat()
        var top = area.top + if (box.blocks.all { it is PageParagraph }) when (box.anchor) {
            PageAlign.Center -> maxOf(0f, (area.height() - total) / 2)
            PageAlign.End -> maxOf(0f, area.height() - total)
            PageAlign.Start -> 0f
        } else 0f
        val left = area.left + inset
        for ((index, block) in box.blocks.withIndex()) {
            if (top >= bitmap.height) return
            top += when (block) {
                is PageParagraph -> { val layout = layouts[index]!!; at(left, top) { layout.draw(canvas) }; layout.height + if (page.boxes.size == 1) layout.textSize() * .35f else 0f }
                is PageTable -> table(block, left, top, width) + 6f * scale
                is PageSheet -> sheet(block, left, top, area.right)
                is PagePicture -> picture(block, left, top, width) + if (page.boxes.size == 1) 6f * scale else 0f
            }
        }
    }

    private fun Layout.textSize() = paint.textSize

    private inline fun at(x: Float, y: Float, draw: () -> Unit) { canvas.save(); canvas.translate(x, y); draw(); canvas.restore() }

    private fun ink(behind: Int): Int = if (luminance(behind) < .45f) Color.WHITE else 0xFF1F2421.toInt()
    private fun luminance(color: Int): Float = (Color.red(color) * .299f + Color.green(color) * .587f + Color.blue(color) * .114f) / 255f

    private fun paragraph(block: PageParagraph, width: Int, behind: Int): StaticLayout {
        val text = SpannableStringBuilder()
        for (run in block.runs) {
            val start = text.length
            text.append(run.text)
            fun span(what: Any) = text.setSpan(what, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (text.length == start) continue
            span(AbsoluteSizeSpan((run.size * scale).toInt().coerceAtLeast(1)))
            if (run.bold) span(StyleSpan(Typeface.BOLD))
            run.color?.takeIf { kotlin.math.abs(luminance(it) - luminance(behind)) > .25f }?.let { span(ForegroundColorSpan(it)) }
        }
        return layout(text, width, (block.runs.firstOrNull()?.size ?: 11f) * scale, ink(behind), when (block.align) {
            PageAlign.Center -> Layout.Alignment.ALIGN_CENTER
            PageAlign.End -> Layout.Alignment.ALIGN_OPPOSITE
            PageAlign.Start -> Layout.Alignment.ALIGN_NORMAL
        })
    }

    private fun layout(text: CharSequence, width: Int, size: Float, ink: Int, alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = ink }, width.coerceAtLeast(1))
            .setAlignment(alignment).setIncludePad(false).setLineSpacing(0f, 1.1f).build()

    private fun table(block: PageTable, left: Float, top: Float, width: Int): Float {
        val columns = block.rows.maxOf { it.size }
        val column = width / columns.toFloat()
        val pad = 4f * scale
        var y = top
        for (row in block.rows) {
            if (y >= bitmap.height) break
            val cells = row.map { layout(it, (column - 2 * pad).toInt(), 10f * scale, ink(page.background)) }
            val height = maxOf(14f * scale, cells.maxOf { it.height } + 2 * pad)
            cells.forEachIndexed { index, cell ->
                canvas.drawRect(left + index * column, y, left + (index + 1) * column, y + height, line)
                at(left + index * column + pad, y + pad) { cell.draw(canvas) }
            }
            y += height
        }
        return y - top
    }

    private fun sheet(block: PageSheet, left: Float, top: Float, right: Float): Float {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f * scale; color = ink(page.background) }
        val height = 15f * scale
        val pad = 3f * scale
        block.rows.forEachIndexed { number, row ->
            val y = top + number * height
            if (y >= bitmap.height) return number * height
            var x = left
            for ((index, points) in block.widths.withIndex()) {
                if (x >= right) break
                val end = minOf(x + points * scale, right)
                canvas.drawRect(x, y, end, y + height, line)
                row.getOrNull(index)?.let { cell ->
                    val text = TextUtils.ellipsize(cell.text.replace('\n', ' '), paint, maxOf(0f, end - x - 2 * pad), TextUtils.TruncateAt.END).toString()
                    canvas.drawText(text, if (cell.number) end - pad - paint.measureText(text) else x + pad, y + height * .72f, paint)
                }
                x = end
            }
        }
        return block.rows.size * height
    }

    private fun picture(block: PagePicture, left: Float, top: Float, width: Int): Float {
        val fit = minOf(1f, width / (block.width * scale))
        val shown = RectF(left, top, left + block.width * scale * fit, top + block.height * scale * fit)
        val image = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(block.bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1_000))
            }
        }.getOrNull() ?: return 0f
        canvas.drawBitmap(image, null, shown, Paint(Paint.FILTER_BITMAP_FLAG))
        image.recycle()
        return shown.height()
    }
}
