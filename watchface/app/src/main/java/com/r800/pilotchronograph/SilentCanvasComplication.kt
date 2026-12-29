package com.r800.pilotchronograph

import android.graphics.Canvas
import android.graphics.Rect
import androidx.wear.watchface.CanvasComplication
import androidx.wear.watchface.RenderParameters
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.NoDataComplicationData
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Ingests complication payloads without drawing the stock complication chrome.
 * The pilot face renders icon-only badges itself.
 */
class SilentCanvasComplication(
    private val slotId: Int,
    private val invalidateCallback: CanvasComplication.InvalidateCallback
) : CanvasComplication {

    private var data: ComplicationData = NoDataComplicationData()

    override fun render(
        canvas: Canvas,
        bounds: Rect,
        zonedDateTime: ZonedDateTime,
        renderParameters: RenderParameters,
        slotId: Int
    ) = Unit

    override fun drawHighlight(
        canvas: Canvas,
        bounds: Rect,
        boundsType: Int,
        zonedDateTime: ZonedDateTime,
        color: Int
    ) {
        val paint = highlightPaint
        paint.color = color
        canvas.drawRect(bounds, paint)
    }

    override fun getData(): ComplicationData = data

    override fun loadData(complicationData: ComplicationData, loadDrawablesAsynchronous: Boolean) {
        data = complicationData
        val context = appContext
        if (context != null) {
            FaceTelemetry.ensureStarted(context)
            FaceTelemetry.onComplication(
                slotId,
                complicationData,
                context.resources,
                Instant.now()
            )
        } else {
            pending[slotId] = complicationData
        }
        invalidateCallback.onInvalidate()
    }

    companion object {
        @Volatile
        var appContext: android.content.Context? = null
            set(value) {
                field = value
                if (value != null) flushPending(value)
            }

        private val pending = HashMap<Int, ComplicationData>()

        private fun flushPending(context: android.content.Context) {
            if (pending.isEmpty()) return
            val snapshot = HashMap(pending)
            pending.clear()
            val now = Instant.now()
            for ((slotId, data) in snapshot) {
                FaceTelemetry.onComplication(slotId, data, context.resources, now)
            }
        }

        private val highlightPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 3f
        }
    }
}
