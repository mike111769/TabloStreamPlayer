package com.tablostream.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.KeyEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Canvas-rendered guide: only visible channel/program cells are drawn. */
internal class EpgGuideView(context: Context) : View(context) {
    var onSelectedChannel: ((OtaChannel) -> Unit)? = null
    private var channels: List<OtaChannel> = emptyList()
    private var airings: List<ProgramAiring> = emptyList()
    private var airingsByChannel: Map<String, List<ProgramAiring>> = emptyMap()
    private var firstVisibleRow = 0
    private var selectedRow = 0
    private var timelineStartMs = alignedTimelineStart(System.currentTimeMillis())
    private var rowHeight = dp(54f)
    private var leftWidth = dp(200f)
    private var headerHeight = dp(48f)
    private var pixelsPerHour = dp(180f)

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff101820.toInt() }
    private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff1b2b37.toInt() }
    private val channelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff17242e.toInt() }
    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff315a72.toInt() }
    private val altCellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff3e5260.toInt() }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xfff0b23c.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
    }
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff536574.toInt()
        strokeWidth = dp(1f)
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffff4e55.toInt()
        strokeWidth = dp(3f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xfff5f7f8.toInt()
        textSize = dp(14f)
    }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffc2d0d9.toInt()
        textSize = dp(11f)
    }
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffffffff.toInt()
        textSize = dp(17f)
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
    }
    private val timeFormat = SimpleDateFormat("h:mm a", Locale.US)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(backgroundPaint.color)
    }

    fun submit(channels: List<OtaChannel>, airings: List<ProgramAiring>) {
        this.channels = channels
        this.airings = airings
        airingsByChannel = airings.groupBy(ProgramAiring::channelId)
        val channelIds = channels.mapTo(HashSet(), OtaChannel::identifier)
        val matched = airings.count { it.channelId in channelIds }
        DiagnosticLogger.log(
            "GUIDE",
            "GRID_DATA_SUBMITTED",
            "channels=${channels.size} airings=${airings.size} channelMatchedAirings=$matched"
        )
        firstVisibleRow = firstVisibleRow.coerceAtMost(max(0, channels.size - 1))
        selectedRow = selectedRow.coerceIn(0, max(0, channels.size - 1))
        invalidate()
    }

    fun moveChannelPage(direction: Int) {
        if (channels.isEmpty()) return
        val pageSize = visibleRows()
        firstVisibleRow = (firstVisibleRow + direction * pageSize).coerceIn(
            0,
            max(0, channels.size - pageSize)
        )
        selectedRow = firstVisibleRow
        invalidate()
    }

    fun moveTime(direction: Int) {
        timelineStartMs += direction * HOUR_MS
        invalidate()
    }

    fun selectedChannel(): OtaChannel? = channels.getOrNull(selectedRow)

    fun selectChannel(direction: Int) {
        if (channels.isEmpty()) return
        selectedRow = (selectedRow + direction).coerceIn(0, channels.lastIndex)
        if (selectedRow < firstVisibleRow) firstVisibleRow = selectedRow
        if (selectedRow >= firstVisibleRow + visibleRows()) {
            firstVisibleRow = selectedRow - visibleRows() + 1
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width > 0 && height > 0) {
            DiagnosticLogger.log("GUIDE", "GRID_VIEWPORT", "widthPx=$width heightPx=$height density=${resources.displayMetrics.density}")
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(backgroundPaint.color)
        drawTimeScale(canvas)
        if (channels.isEmpty()) {
            drawCentered(canvas, "Sign in or load the Tablo guide from Settings", height / 2f)
            return
        }
        if (airings.isEmpty()) {
            drawCentered(canvas, "Waiting for the Tablo program schedule", height / 2f)
        }
        val count = visibleRows()
        val now = System.currentTimeMillis()
        val right = width.toFloat()
        for (slot in 0 until count) {
            val channelIndex = firstVisibleRow + slot
            val channel = channels.getOrNull(channelIndex) ?: break
            val top = headerHeight + slot * rowHeight
            val bottom = top + rowHeight
            canvas.drawRect(0f, top, leftWidth, bottom, channelPaint)
            canvas.drawRect(leftWidth, top, right, bottom, backgroundPaint)
            canvas.drawLine(0f, bottom, right, bottom, separatorPaint)

            val num = if (channel.major > 0) "${channel.major}.${channel.minor}" else "—"
            val baseline = top + rowHeight * 0.64f
            canvas.drawText(num, dp(10f), baseline, numberPaint)
            val stationX = dp(64f)
            canvas.drawText(
                ellipsize(channel.callSign, leftWidth - stationX - dp(8f)),
                stationX,
                baseline,
                textPaint
            )

            val rowAirings = airingsByChannel[channel.identifier].orEmpty()
            rowAirings.forEachIndexed { airingIndex, airing ->
                if (airing.endMs <= timelineStartMs || airing.startMs >= timelineEndMs()) return@forEachIndexed
                val x1 = leftWidth + ((airing.startMs - timelineStartMs).toFloat() / HOUR_MS) * pixelsPerHour
                val x2 = leftWidth + ((airing.endMs - timelineStartMs).toFloat() / HOUR_MS) * pixelsPerHour
                val cell = RectF(max(leftWidth, x1) + dp(2f), top + dp(4f), min(right, x2) - dp(2f), bottom - dp(4f))
                if (cell.width() <= dp(8f)) return@forEachIndexed
                val paint = if (airingIndex % 2 == 0) cellPaint else altCellPaint
                canvas.drawRoundRect(cell, dp(5f), dp(5f), paint)
                if (channelIndex == selectedRow) canvas.drawRoundRect(cell, dp(5f), dp(5f), selectedPaint)
                val available = cell.width() - dp(12f)
                if (available > dp(52f)) {
                    canvas.save()
                    canvas.clipRect(cell.left + dp(6f), cell.top, cell.right - dp(4f), cell.bottom)
                    val titleAndTime = "${airing.title} ${compactTime(airing.startMs)}-${compactTime(airing.endMs)}"
                    val label = if (available > dp(138f)) titleAndTime else airing.title
                    canvas.drawText(ellipsize(label, available), cell.left + dp(8f), top + baselineOffset(), textPaint)
                    canvas.restore()
                }
            }
            if (channelIndex == selectedRow) {
                canvas.drawRect(dp(1f), top + dp(1f), leftWidth - dp(2f), bottom - dp(1f), selectedPaint)
            }
        }

        val nowX = leftWidth + ((now - timelineStartMs).toFloat() / HOUR_MS) * pixelsPerHour
        if (nowX in leftWidth..right) {
            canvas.drawLine(nowX, headerHeight, nowX, min(height.toFloat(), headerHeight + count * rowHeight), nowPaint)
            canvas.drawRoundRect(nowX - dp(24f), dp(3f), nowX + dp(24f), headerHeight - dp(4f), dp(6f), dp(6f), nowPaint)
            val nowLabelPaint = Paint(textPaint).apply { textSize = dp(12f); typeface = android.graphics.Typeface.DEFAULT_BOLD }
            canvas.drawText("NOW", nowX - dp(16f), dp(27f), nowLabelPaint)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { selectChannel(-1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { selectChannel(1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { moveTime(1); return true }
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_REWIND -> { moveTime(-1); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                selectedChannel()?.let { onSelectedChannel?.invoke(it) }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun drawTimeScale(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), headerHeight, headerPaint)
        canvas.drawRect(0f, 0f, leftWidth, headerHeight, channelPaint)
        canvas.drawText("CHANNEL", dp(14f), headerHeight / 2f + dp(6f), smallTextPaint)
        val firstHour = floor(timelineStartMs.toDouble() / HOUR_MS).toLong() * HOUR_MS
        var time = firstHour
        while (time < timelineEndMs()) {
            val x = leftWidth + ((time - timelineStartMs).toFloat() / HOUR_MS) * pixelsPerHour
            if (x >= leftWidth && x < width) {
                canvas.drawLine(x, 0f, x, height.toFloat(), separatorPaint)
                canvas.drawText(timeFormat.format(Date(time)), x + dp(8f), headerHeight / 2f + dp(6f), textPaint)
            }
            time += HOUR_MS
        }
    }

    private fun timelineEndMs(): Long = timelineStartMs + ((width - leftWidth) / pixelsPerHour * HOUR_MS).toLong()
    private fun visibleRows(): Int = max(1, floor((height - headerHeight) / rowHeight).toInt())

    private fun compactTime(timeMs: Long): String =
        timeFormat.format(Date(timeMs)).replace(" ", "").lowercase(Locale.US)

    private fun baselineOffset(): Float = rowHeight * 0.64f

    private fun ellipsize(value: String, maxWidth: Float): String {
        if (textPaint.measureText(value) <= maxWidth) return value
        var result = value
        while (result.isNotEmpty() && textPaint.measureText("$result…") > maxWidth) result = result.dropLast(1)
        return if (result.isEmpty()) "" else "$result…"
    }

    private fun ellipsize(value: String, maxChars: Int): String =
        if (value.length <= maxChars) value else value.take(maxChars - 1) + "…"

    private fun drawCentered(canvas: Canvas, message: String, y: Float) {
        val paint = Paint(textPaint).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText(message, width / 2f, y, paint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    companion object {
        private const val HOUR_MS = 60L * 60L * 1000L
        private fun alignedTimelineStart(now: Long): Long =
            floor(now.toDouble() / HOUR_MS).toLong() * HOUR_MS
    }
}
