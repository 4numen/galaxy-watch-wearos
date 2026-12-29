package com.r800.pilotchronograph

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import androidx.wear.watchface.CanvasType
import androidx.wear.watchface.ComplicationSlotsManager
import androidx.wear.watchface.DrawMode
import androidx.wear.watchface.Renderer
import androidx.wear.watchface.WatchState
import androidx.wear.watchface.style.CurrentUserStyleRepository
import java.time.ZonedDateTime
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Battery-minded CanvasRenderer2 for the Classic Blue Pilot dial.
 *
 * Static art is cached in [onSurfaceChanged]. [render] draws that bitmap once,
 * then overlays live values, the battery arc, the wind arrow, and the hands.
 * Interactive updates are locked to 1000 ms.
 */
class PilotChronographCanvasRenderer(
    private val context: Context,
    surfaceHolder: SurfaceHolder,
    private val watchState: WatchState,
    private val complicationSlotsManager: ComplicationSlotsManager,
    currentUserStyleRepository: CurrentUserStyleRepository,
    canvasType: Int
) : Renderer.CanvasRenderer2<PilotChronographCanvasRenderer.PilotAssets>(
    surfaceHolder,
    currentUserStyleRepository,
    watchState,
    canvasType,
    interactiveDrawModeUpdateDelayMillis = 1000L,
    clearWithBackgroundTintBeforeRenderingHighlightLayer = true
) {

    class PilotAssets : SharedAssets {
        override fun onDestroy() = Unit
    }

    private val typefaceBold: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val typefaceRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = typefaceBold
        color = Color.WHITE
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val handFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lumePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val batteryTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val batteryProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ambientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = AMBIENT_LINE
    }

    private val fontMetrics = Paint.FontMetrics()
    private val batteryRect = RectF()
    private val scratchRect = RectF()
    private val weatherTopRect = RectF()
    private val weatherBotRect = RectF()
    private val weatherIconBounds = RectF()
    private val iconDst = RectF()
    private val iconMatrix = Matrix()
    private var hourHandShader: LinearGradient? = null
    private var minuteHandShader: LinearGradient? = null

    private val heartPath = Path()
    private val shoePath = Path()
    private val sunPath = Path()
    private val cloudPath = Path()
    private val rainPath = Path()
    private val thermoPath = Path()
    private val batteryIconPath = Path()
    private val windArrowPath = Path()
    private val hourHandPath = Path()
    private val minuteHandPath = Path()
    private val secondHandPath = Path()
    private val weatherPanelPath = Path()
    private val dateOuterPath = Path()
    private val hourLumePath = Path()
    private val minuteLumePath = Path()
    private val embossClipPath = Path()

    private var backgroundBitmap: Bitmap? = null
    private var footprintsBitmap: Bitmap? = null
    private var weatherSunBitmap: Bitmap? = null
    private var weatherCloudBitmap: Bitmap? = null
    private var weatherPartlyBitmap: Bitmap? = null
    private var weatherRainBitmap: Bitmap? = null
    private var windArrowBitmap: Bitmap? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var diameter = 0f
    private var cx = 0f
    private var cy = 0f

    private var hrCx = 0f
    private var hrCy = 0f
    private var hrR = 0f
    private var stepsCx = 0f
    private var stepsCy = 0f
    private var stepsR = 0f
    private var battCx = 0f
    private var battCy = 0f
    private var battR = 0f
    private var dateLeft = 0f
    private var dateTop = 0f
    private var dateRight = 0f
    private var dateBottom = 0f
    private var dateSplit = 0f
    private var weatherTextX = 0f
    private var weatherTempY = 0f
    private var weatherWindX = 0f
    private var weatherWindY = 0f
    private var weatherRight = 0f
    private var weatherCuspLeftX = 0f
    private var weatherCuspRightX = 0f
    private var weatherCuspY = 0f
    private var windArrowCx = 0f
    private var windArrowCy = 0f
    private var weatherTopStartDeg = 0f
    private var weatherTopSweepDeg = 0f

    init {
        FaceTelemetry.setInvalidateCallback {
            // The host on this watch only redraws while shouldAnimate() is true.
            animatePulseUntilMs = android.os.SystemClock.uptimeMillis() + 160L
            postInvalidate()
        }
        FaceTelemetry.ensureStarted(context)
    }

    override suspend fun createSharedAssets(): PilotAssets = PilotAssets()

    override suspend fun init() {
        super.init()
        val bounds = screenBounds
        if (bounds.width() > 0 && bounds.height() > 0) {
            onSurfaceChanged(bounds.width(), bounds.height())
        }
    }

    private val tickHandler = Handler(Looper.getMainLooper())
    private var animatePulseUntilMs = 0L
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!wantsSecondTicks()) return
            // This host only redraws while shouldAnimate() is true, and it ignores the
            // 1 Hz delay in that mode. Pulse animation for one frame each second.
            animatePulseUntilMs = android.os.SystemClock.uptimeMillis() + 180L
            postInvalidate()
            scheduleSecondTick()
        }
    }

    override fun shouldAnimate(): Boolean {
        return wantsSecondTicks() && android.os.SystemClock.uptimeMillis() < animatePulseUntilMs
    }

    override fun onRenderParametersChanged(renderParameters: androidx.wear.watchface.RenderParameters) {
        super.onRenderParametersChanged(renderParameters)
        if (wantsSecondTicks()) scheduleSecondTick() else tickHandler.removeCallbacks(tickRunnable)
    }

    override fun onDestroy() {
        tickHandler.removeCallbacks(tickRunnable)
        FaceTelemetry.setInvalidateCallback(null)
        backgroundBitmap?.recycle()
        backgroundBitmap = null
        recycleIcons()
        super.onDestroy()
    }

    private fun wantsSecondTicks(): Boolean {
        val mode = renderParameters.drawMode
        return mode == DrawMode.INTERACTIVE || mode == DrawMode.MUTE
    }

    private fun scheduleSecondTick() {
        tickHandler.removeCallbacks(tickRunnable)
        if (!wantsSecondTicks()) return
        val delay = 1000L - (System.currentTimeMillis() % 1000L)
        tickHandler.postDelayed(tickRunnable, delay.coerceAtLeast(16L))
    }

    override fun render(
        canvas: Canvas,
        bounds: Rect,
        zonedDateTime: ZonedDateTime,
        sharedAssets: PilotAssets
    ) {
        if (bounds.width() != surfaceWidth || bounds.height() != surfaceHeight) {
            onSurfaceChanged(bounds.width(), bounds.height())
        }
        FaceTelemetry.refreshDate(zonedDateTime)
        syncComplications(zonedDateTime)

        val ambient = renderParameters.drawMode == DrawMode.AMBIENT
        val muted = renderParameters.drawMode == DrawMode.MUTE ||
            renderParameters.drawMode == DrawMode.LOW_BATTERY_INTERACTIVE
        val lowBit = ambient && watchState.hasLowBitAmbient
        setAntiAlias(!lowBit)

        canvas.save()
        if (ambient && watchState.hasBurnInProtection) {
            val minute = zonedDateTime.minute
            val dx = ((minute % 5) - 2) * diameter / 360f
            val dy = (((minute / 5) % 5) - 2) * diameter / 360f
            canvas.translate(dx, dy)
        }

        if (ambient) {
            tickHandler.removeCallbacks(tickRunnable)
            canvas.drawColor(Color.BLACK)
            withDialScale(canvas) { drawAmbient(canvas, zonedDateTime) }
        } else {
            scheduleSecondTick()
            val cached = backgroundBitmap
            if (cached != null && !cached.isRecycled) {
                canvas.drawBitmap(cached, 0f, 0f, bitmapPaint)
            } else {
                canvas.drawColor(COLOR_OUTER)
            }
            withDialScale(canvas) {
                drawInteractiveComplications(canvas)
                drawHands(canvas, zonedDateTime, showSeconds = !muted, ambient = false)
            }
        }
        canvas.restore()
    }

    override fun renderHighlightLayer(
        canvas: Canvas,
        bounds: Rect,
        zonedDateTime: ZonedDateTime,
        sharedAssets: PilotAssets
    ) {
        for (slot in complicationSlotsManager.complicationSlots.values) {
            if (slot.enabled) {
                slot.renderHighlightLayer(canvas, zonedDateTime, renderParameters)
            }
        }
    }

    /**
     * Rebuilds every size-dependent Paint, Path, and the cached dial bitmap.
     * Called from [init] and whenever the destination surface changes.
     */
    fun onSurfaceChanged(width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
        diameter = min(width, height).toFloat()
        cx = width * 0.5f
        cy = height * 0.5f
        layoutSlots()
        configureTextSizes()
        buildIconPaths()
        buildHandPaths()
        loadIconBitmaps()
        hourHandShader = LinearGradient(
            cx - diameter * 0.02f, cy, cx + diameter * 0.02f, cy,
            intArrayOf(COLOR_SILVER_MID, COLOR_LUME, COLOR_SILVER_MID),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        minuteHandShader = hourHandShader
        rebuildBackground()
    }

    private val lastComplicationData = HashMap<Int, androidx.wear.watchface.complications.data.ComplicationData>()

    private fun syncComplications(zonedDateTime: ZonedDateTime) {
        val instant = zonedDateTime.toInstant()
        for ((slotId, slot) in complicationSlotsManager.complicationSlots) {
            val data = slot.complicationData.value
            if (lastComplicationData[slotId] === data) continue
            lastComplicationData[slotId] = data
            FaceTelemetry.onComplication(slotId, data, context.resources, instant)
        }
    }

    private fun layoutSlots() {
        hrCx = cx
        hrCy = cy - diameter * 0.208f
        hrR = diameter * 0.108f

        stepsCx = cx - diameter * 0.248f
        stepsCy = cy - diameter * 0.018f
        stepsR = diameter * 0.112f

        battCx = cx
        battCy = cy + diameter * 0.358f
        battR = diameter * 0.086f
        batteryRect.set(battCx - battR, battCy - battR, battCx + battR, battCy + battR)

        dateLeft = cx + diameter * 0.112f
        dateRight = cx + diameter * 0.348f
        dateTop = cy - diameter * 0.046f
        dateBottom = cy + diameter * 0.046f
        dateSplit = dateLeft + (dateRight - dateLeft) * 0.58f

        val leftCusp = batonTopInnerCorner(8)
        val rightCusp = batonTopInnerCorner(4)
        weatherCuspLeftX = leftCusp.first
        weatherCuspRightX = rightCusp.first
        weatherCuspY = (leftCusp.second + rightCusp.second) * 0.5f

        // Sized so double-digit temperature and double-digit wind speed stay inside the lens.
        val iconSize = diameter * 0.112f
        val iconCx = cx - diameter * 0.148f
        val iconCy = cy + diameter * 0.196f
        weatherIconBounds.set(
            iconCx - iconSize * 0.5f,
            iconCy - iconSize * 0.5f,
            iconCx + iconSize * 0.5f,
            iconCy + iconSize * 0.5f
        )
        weatherTextX = cx - diameter * 0.062f
        weatherTempY = cy + diameter * 0.168f
        weatherWindX = weatherTextX
        weatherWindY = cy + diameter * 0.214f
        weatherRight = weatherCuspRightX - diameter * 0.028f
        windArrowCx = weatherWindX + diameter * 0.018f
        windArrowCy = weatherWindY
        buildWeatherPanelPath(weatherPanelPath, 0f)
    }

    private fun configureTextSizes() {
        batteryTrackPaint.strokeWidth = diameter * 0.014f
        batteryProgressPaint.strokeWidth = diameter * 0.014f
        batteryTrackPaint.color = COLOR_SILVER_DARK
        batteryProgressPaint.color = COLOR_LUME
        handStroke.strokeWidth = diameter * 0.006f
        ambientPaint.strokeWidth = diameter * 0.0045f
    }

    private fun rebuildBackground() {
        backgroundBitmap?.recycle()
        val bitmap = Bitmap.createBitmap(surfaceWidth, surfaceHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        fillPaint.shader = null
        fillPaint.color = COLOR_OUTER
        canvas.drawCircle(cx, cy, diameter * 0.5f, fillPaint)
        withDialScale(canvas) {
            drawDialFace(canvas)
            drawRailroad(canvas)
            drawHourBatons(canvas)
            drawEmbossedCircle(canvas, hrCx, hrCy, hrR)
            drawEmbossedCircle(canvas, stepsCx, stepsCy, stepsR)
            drawDateWindow(canvas)
            drawWeatherPanel(canvas)
            drawBatteryRing(canvas)
        }
        backgroundBitmap = bitmap
    }

    private fun withDialScale(canvas: Canvas, block: () -> Unit) {
        canvas.save()
        canvas.scale(DIAL_SCALE, DIAL_SCALE, cx, cy)
        block()
        canvas.restore()
    }

    private fun drawDialFace(canvas: Canvas) {
        fillPaint.shader = RadialGradient(
            cx - diameter * 0.14f,
            cy - diameter * 0.20f,
            diameter * 0.86f,
            intArrayOf(COLOR_HIGHLIGHT, COLOR_INNER, COLOR_MID, COLOR_OUTER, COLOR_EDGE),
            floatArrayOf(0f, 0.20f, 0.48f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, diameter * 0.5f, fillPaint)
        fillPaint.shader = null

        fillPaint.shader = RadialGradient(
            cx - diameter * 0.18f,
            cy - diameter * 0.26f,
            diameter * 0.34f,
            intArrayOf(0x22FFFFFF, 0x0AE6ECF2, 0x00FFFFFF),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, diameter * 0.5f, fillPaint)
        fillPaint.shader = null

        fillPaint.shader = RadialGradient(
            cx + diameter * 0.20f,
            cy + diameter * 0.26f,
            diameter * 0.52f,
            intArrayOf(0x73040C18, 0x00040C18),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, diameter * 0.5f, fillPaint)
        fillPaint.shader = null
    }

    private fun drawRailroad(canvas: Canvas) {
        val outer = diameter * 0.468f
        val inner = diameter * 0.438f
        strokePaint.color = COLOR_SILVER
        strokePaint.strokeWidth = diameter * 0.0032f
        canvas.drawCircle(cx, cy, outer, strokePaint)
        canvas.drawCircle(cx, cy, inner, strokePaint)

        for (second in 0 until 60) {
            val angle = Math.toRadians(second * 6.0 - 90.0)
            val major = second % 5 == 0
            val tickOuter = outer
            val tickInner = if (major) inner - diameter * 0.006f else inner + diameter * 0.006f
            strokePaint.strokeWidth = if (major) diameter * 0.0045f else diameter * 0.0024f
            strokePaint.color = if (major) COLOR_LUME else COLOR_SILVER
            canvas.drawLine(
                cx + cos(angle).toFloat() * tickInner,
                cy + sin(angle).toFloat() * tickInner,
                cx + cos(angle).toFloat() * tickOuter,
                cy + sin(angle).toFloat() * tickOuter,
                strokePaint
            )
        }
    }

    private fun drawHourBatons(canvas: Canvas) {
        for (hour in 0 until 12) {
            val angle = hour * 30f
            if (hour == 0) {
                drawBaton(canvas, angle, -diameter * 0.022f, diameter * 0.012f)
                drawBaton(canvas, angle, diameter * 0.022f, diameter * 0.012f)
            } else {
                drawBaton(canvas, angle, 0f, diameter * 0.016f)
            }
        }
    }

    private fun drawBaton(canvas: Canvas, angleDeg: Float, tangentOffset: Float, halfW: Float) {
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        val top = cy - diameter * 0.422f
        val bottom = cy - diameter * 0.332f
        val left = cx - halfW + tangentOffset
        val right = cx + halfW + tangentOffset
        val radius = diameter * 0.0035f

        fillPaint.color = 0xFF1A2430.toInt()
        scratchRect.set(
            left + diameter * 0.005f,
            top + diameter * 0.005f,
            right + diameter * 0.005f,
            bottom + diameter * 0.005f
        )
        canvas.drawRoundRect(scratchRect, radius, radius, fillPaint)

        fillPaint.shader = LinearGradient(
            left, top, right, top,
            intArrayOf(COLOR_SILVER_DARK, COLOR_LUME, COLOR_SILVER, COLOR_SILVER_MID),
            floatArrayOf(0f, 0.28f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        scratchRect.set(left, top, right, bottom)
        canvas.drawRoundRect(scratchRect, radius, radius, fillPaint)
        fillPaint.shader = null

        fillPaint.color = COLOR_LUME
        scratchRect.set(
            left + halfW * 0.38f,
            top + diameter * 0.010f,
            right - halfW * 0.38f,
            bottom - diameter * 0.010f
        )
        canvas.drawRoundRect(scratchRect, diameter * 0.002f, diameter * 0.002f, fillPaint)
        canvas.restore()
    }

    private fun drawEmbossedCircle(canvas: Canvas, x: Float, y: Float, radius: Float) {
        fillPaint.shader = RadialGradient(
            x - radius * 0.20f,
            y - radius * 0.26f,
            radius * 1.18f,
            intArrayOf(0xFF123A62.toInt(), 0xFF0A2744.toInt(), 0xFF071C33.toInt()),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(x, y, radius, fillPaint)
        fillPaint.shader = null

        val lip = diameter * 0.0042f
        embossClipPath.reset()
        embossClipPath.addCircle(x, y, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(embossClipPath)
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeWidth = diameter * 0.016f
        strokePaint.color = 0x99040C18.toInt()
        canvas.drawCircle(x + lip, y + lip * 1.15f, radius, strokePaint)
        strokePaint.strokeWidth = diameter * 0.008f
        strokePaint.color = 0x3A06101C
        canvas.drawCircle(x + lip * 1.6f, y + lip * 1.8f, radius, strokePaint)
        strokePaint.strokeWidth = diameter * 0.010f
        strokePaint.color = 0x739BB4C8
        canvas.drawCircle(x - lip * 0.85f, y - lip * 1.05f, radius, strokePaint)
        canvas.restore()
    }

    private fun drawDateWindow(canvas: Canvas) {
        fillPaint.color = 0xFF04101F.toInt()
        scratchRect.set(
            dateLeft + diameter * 0.004f,
            dateTop + diameter * 0.004f,
            dateRight + diameter * 0.004f,
            dateBottom + diameter * 0.004f
        )
        canvas.drawRoundRect(scratchRect, diameter * 0.008f, diameter * 0.008f, fillPaint)

        fillPaint.shader = LinearGradient(
            dateLeft, dateTop, dateLeft, dateBottom,
            intArrayOf(COLOR_SILVER, COLOR_SILVER_MID, COLOR_SILVER_DARK),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        scratchRect.set(dateLeft, dateTop, dateRight, dateBottom)
        canvas.drawRoundRect(scratchRect, diameter * 0.008f, diameter * 0.008f, fillPaint)
        fillPaint.shader = null

        fillPaint.color = COLOR_PANEL
        scratchRect.set(
            dateLeft + diameter * 0.008f,
            dateTop + diameter * 0.008f,
            dateSplit - diameter * 0.004f,
            dateBottom - diameter * 0.008f
        )
        canvas.drawRoundRect(scratchRect, diameter * 0.004f, diameter * 0.004f, fillPaint)
        scratchRect.set(
            dateSplit + diameter * 0.004f,
            dateTop + diameter * 0.008f,
            dateRight - diameter * 0.008f,
            dateBottom - diameter * 0.008f
        )
        canvas.drawRoundRect(scratchRect, diameter * 0.004f, diameter * 0.004f, fillPaint)
        dateOuterPath.reset()
    }

    private fun drawBatteryRing(canvas: Canvas) {
        drawEmbossedCircle(canvas, battCx, battCy, battR + diameter * 0.012f)
    }

    private fun dial(units: Float): Float = units * diameter / 1000f

    /** Upper inner corner of an hour baton, in dial coordinates. */
    private fun batonTopInnerCorner(hour: Int): Pair<Float, Float> {
        val angle = Math.toRadians(hour * 30.0)
        val halfW = diameter * 0.016f
        val innerY = cy - diameter * 0.332f
        val cosA = cos(angle).toFloat()
        val sinA = sin(angle).toFloat()
        var bestX = cx
        var bestY = Float.POSITIVE_INFINITY
        for (localX in floatArrayOf(cx - halfW, cx + halfW)) {
            val dx = localX - cx
            val dy = innerY - cy
            val x = cx + dx * cosA - dy * sinA
            val y = cy + dx * sinA + dy * cosA
            if (y < bestY) {
                bestX = x
                bestY = y
            }
        }
        return bestX to bestY
    }

    private fun buildWeatherPanelPath(path: Path, inset: Float) {
        val leftX = weatherCuspLeftX + inset
        val rightX = weatherCuspRightX - inset
        val chordY = weatherCuspY
        val topApexY = cy + diameter * 0.108f + inset
        val botTroughY = cy + diameter * 0.320f - inset
        val halfSpan = (rightX - leftX) * 0.5f

        val hTop = (chordY - topApexY).coerceAtLeast(1f)
        val rTop = (halfSpan * halfSpan + hTop * hTop) / (2f * hTop)
        val topCenterY = chordY + (rTop - hTop)
        weatherTopRect.set(cx - rTop, topCenterY - rTop, cx + rTop, topCenterY + rTop)
        val topHalfDeg = Math.toDegrees(asin((halfSpan / rTop).coerceIn(0f, 1f).toDouble())).toFloat()
        weatherTopStartDeg = -90f + topHalfDeg
        weatherTopSweepDeg = -2f * topHalfDeg

        val hBot = (botTroughY - chordY).coerceAtLeast(1f)
        val rBot = (halfSpan * halfSpan + hBot * hBot) / (2f * hBot)
        val botCenterY = chordY - (rBot - hBot)
        weatherBotRect.set(cx - rBot, botCenterY - rBot, cx + rBot, botCenterY + rBot)
        val botHalfDeg = Math.toDegrees(asin((halfSpan / rBot).coerceIn(0f, 1f).toDouble())).toFloat()
        // Left cusp is below the bottom-arc center, so its angle is 90° plus the half-sweep.
        // Sweep counter-clockwise through the trough to the right cusp.
        val botStartDeg = 90f + botHalfDeg
        val botSweepDeg = -2f * botHalfDeg

        path.reset()
        path.moveTo(rightX, chordY)
        path.arcTo(weatherTopRect, weatherTopStartDeg, weatherTopSweepDeg, false)
        path.arcTo(weatherBotRect, botStartDeg, botSweepDeg, false)
        path.close()
    }

    private fun drawWeatherPanel(canvas: Canvas) {
        buildWeatherPanelPath(weatherPanelPath, 0f)
        fillPaint.shader = LinearGradient(
            cx, cy + dial(108f), cx, cy + dial(324f),
            intArrayOf(0xFF0A2744.toInt(), 0xFF071C33.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(weatherPanelPath, fillPaint)
        fillPaint.shader = null

        val lip = dial(3.2f)
        canvas.save()
        canvas.clipPath(weatherPanelPath)
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeWidth = dial(6.5f)
        strokePaint.color = 0x99040C18.toInt()
        canvas.save()
        canvas.translate(lip, lip * 1.2f)
        canvas.drawPath(weatherPanelPath, strokePaint)
        canvas.restore()
        strokePaint.strokeWidth = dial(3.4f)
        strokePaint.color = 0x3A06101C
        canvas.save()
        canvas.translate(lip * 1.7f, lip * 1.9f)
        canvas.drawPath(weatherPanelPath, strokePaint)
        canvas.restore()
        strokePaint.strokeWidth = dial(3.6f)
        strokePaint.color = 0x739BB4C8
        canvas.save()
        canvas.translate(-lip * 0.85f, -lip * 1.05f)
        canvas.drawPath(weatherPanelPath, strokePaint)
        canvas.restore()
        canvas.restore()
    }

    private fun drawInteractiveComplications(canvas: Canvas) {
        drawHeartIcon(canvas, hrCx, hrCy - hrR * 0.26f, hrR * 0.62f, COLOR_LUME)
        textPaint.color = Color.WHITE
        textPaint.textSize = diameter * 0.056f
        drawCenteredText(canvas, FaceTelemetry.heartRateText, hrCx, hrCy + hrR * 0.38f, textPaint)

        footprintsBitmap?.let { drawIcon(canvas, it, stepsCx, stepsCy - stepsR * 0.32f, stepsR * 1.02f) }
        textPaint.textSize = stepsTextSize(FaceTelemetry.stepsText)
        drawCenteredText(canvas, FaceTelemetry.stepsText, stepsCx, stepsCy + stepsR * 0.38f, textPaint)

        textPaint.textSize = diameter * 0.044f
        textPaint.color = COLOR_LUME
        val dayCx = (dateLeft + dateSplit) * 0.5f
        val dateCx = (dateSplit + dateRight) * 0.5f
        val dateCy = (dateTop + dateBottom) * 0.5f
        drawCenteredText(canvas, FaceTelemetry.dayText, dayCx, dateCy, textPaint)
        drawCenteredText(canvas, FaceTelemetry.dateText, dateCx, dateCy, textPaint)

        weatherBitmap(FaceTelemetry.weatherKind)?.let {
            iconDst.set(weatherIconBounds)
            canvas.drawBitmap(it, null, iconDst, bitmapPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = diameter * 0.056f
        textPaint.color = Color.WHITE
        drawLeftText(canvas, FaceTelemetry.tempText, weatherTextX, weatherTempY, textPaint)

        val windTextX = if (FaceTelemetry.hasWindBearing) {
            windArrowBitmap?.let {
                drawRotatedIcon(canvas, it, windArrowCx, windArrowCy, diameter * 0.044f, FaceTelemetry.windBearingDeg)
            }
            weatherWindX + diameter * 0.042f
        } else {
            weatherWindX
        }
        textPaint.textSize = fittedWindTextSize(FaceTelemetry.windText, weatherRight - windTextX)
        textPaint.color = Color.WHITE
        drawLeftText(canvas, FaceTelemetry.windText, windTextX, weatherWindY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER

        canvas.drawArc(batteryRect, -90f, 360f, false, batteryTrackPaint)
        canvas.drawArc(
            batteryRect,
            -90f,
            FaceTelemetry.batteryPercent * 3.6f,
            false,
            batteryProgressPaint
        )
        drawBatteryIcon(canvas, battCx, battCy - battR * 0.28f, battR * 0.42f, COLOR_LUME)
        textPaint.textSize = diameter * 0.042f
        textPaint.color = Color.WHITE
        drawCenteredText(canvas, FaceTelemetry.batteryText, battCx, battCy + battR * 0.32f, textPaint)
    }

    private fun stepsTextSize(text: String): Float {
        return if (text.length >= 6) diameter * 0.048f else diameter * 0.058f
    }

    private fun fittedWindTextSize(text: String, maxWidth: Float): Float {
        var size = diameter * 0.044f
        textPaint.textSize = size
        val floor = diameter * 0.034f
        while (size > floor && textPaint.measureText(text) > maxWidth) {
            size -= diameter * 0.002f
            textPaint.textSize = size
        }
        return size
    }

    private fun loadIconBitmaps() {
        recycleIcons()
        val resources = context.resources
        footprintsBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_footprints)
        weatherSunBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_weather_sun)
        weatherCloudBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_weather_cloud)
        weatherPartlyBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_weather_partly)
        weatherRainBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_weather_rain)
        windArrowBitmap = BitmapFactory.decodeResource(resources, R.drawable.ic_wind_arrow)
    }

    private fun recycleIcons() {
        footprintsBitmap?.recycle()
        weatherSunBitmap?.recycle()
        weatherCloudBitmap?.recycle()
        weatherPartlyBitmap?.recycle()
        weatherRainBitmap?.recycle()
        windArrowBitmap?.recycle()
        footprintsBitmap = null
        weatherSunBitmap = null
        weatherCloudBitmap = null
        weatherPartlyBitmap = null
        weatherRainBitmap = null
        windArrowBitmap = null
    }

    private fun weatherBitmap(kind: WeatherKind): Bitmap? {
        return when (kind) {
            WeatherKind.SUN -> weatherSunBitmap
            WeatherKind.CLOUD -> weatherCloudBitmap
            WeatherKind.RAIN -> weatherRainBitmap
            WeatherKind.PARTLY -> weatherPartlyBitmap
        }
    }

    private fun drawIcon(canvas: Canvas, bitmap: Bitmap, x: Float, y: Float, size: Float) {
        val half = size * 0.5f
        iconDst.set(x - half, y - half, x + half, y + half)
        canvas.drawBitmap(bitmap, null, iconDst, bitmapPaint)
    }

    private fun drawRotatedIcon(
        canvas: Canvas,
        bitmap: Bitmap,
        x: Float,
        y: Float,
        size: Float,
        degrees: Float
    ) {
        val scale = size / bitmap.width.toFloat()
        iconMatrix.reset()
        iconMatrix.postTranslate(-bitmap.width * 0.5f, -bitmap.height * 0.5f)
        iconMatrix.postScale(scale, scale)
        iconMatrix.postRotate(degrees)
        iconMatrix.postTranslate(x, y)
        canvas.drawBitmap(bitmap, iconMatrix, bitmapPaint)
    }

    private fun drawAmbient(canvas: Canvas, zonedDateTime: ZonedDateTime) {
        textPaint.color = AMBIENT_TEXT
        textPaint.typeface = typefaceRegular
        textPaint.textSize = diameter * 0.042f
        drawCenteredText(canvas, FaceTelemetry.heartRateText, hrCx, hrCy, textPaint)
        drawCenteredText(canvas, FaceTelemetry.stepsText, stepsCx, stepsCy, textPaint)
        drawCenteredText(
            canvas,
            FaceTelemetry.dayText,
            (dateLeft + dateSplit) * 0.5f,
            (dateTop + dateBottom) * 0.5f,
            textPaint
        )
        drawCenteredText(
            canvas,
            FaceTelemetry.dateText,
            (dateSplit + dateRight) * 0.5f,
            (dateTop + dateBottom) * 0.5f,
            textPaint
        )
        textPaint.textSize = diameter * 0.036f
        drawCenteredText(canvas, FaceTelemetry.tempText, cx, cy + diameter * 0.18f, textPaint)
        drawCenteredText(canvas, FaceTelemetry.windText, cx, cy + diameter * 0.25f, textPaint)
        drawCenteredText(canvas, FaceTelemetry.batteryText, battCx, battCy, textPaint)
        textPaint.typeface = typefaceBold

        ambientPaint.color = AMBIENT_LINE
        canvas.drawCircle(hrCx, hrCy, hrR, ambientPaint)
        canvas.drawCircle(stepsCx, stepsCy, stepsR, ambientPaint)
        canvas.drawCircle(battCx, battCy, battR, ambientPaint)

        drawHands(canvas, zonedDateTime, showSeconds = false, ambient = true)
    }

    private fun drawHands(
        canvas: Canvas,
        zonedDateTime: ZonedDateTime,
        showSeconds: Boolean,
        ambient: Boolean
    ) {
        val seconds = zonedDateTime.second
        val minutes = zonedDateTime.minute
        val hours = zonedDateTime.hour
        val hourDeg = (hours % 12) * 30f + minutes * 0.5f
        val minuteDeg = minutes * 6f + seconds * 0.1f
        val secondDeg = seconds * 6f

        if (ambient) {
            handStroke.color = AMBIENT_LINE
            handStroke.strokeWidth = diameter * 0.008f
            drawAmbientHand(canvas, hourDeg, diameter * 0.22f)
            handStroke.strokeWidth = diameter * 0.006f
            drawAmbientHand(canvas, minuteDeg, diameter * 0.32f)
        } else {
            drawSwordHand(canvas, hourDeg, hourHandPath, hourLumePath)
            drawSwordHand(canvas, minuteDeg, minuteHandPath, minuteLumePath)
            if (showSeconds) {
                canvas.save()
                canvas.rotate(secondDeg, cx, cy)
                handFill.color = COLOR_LUME
                canvas.drawPath(secondHandPath, handFill)
                canvas.restore()
            }
            fillPaint.color = COLOR_SILVER_DARK
            canvas.drawCircle(cx, cy, diameter * 0.030f, fillPaint)
            fillPaint.color = COLOR_SILVER
            canvas.drawCircle(cx, cy, diameter * 0.022f, fillPaint)
            fillPaint.color = COLOR_LUME
            canvas.drawCircle(cx, cy, diameter * 0.012f, fillPaint)
            fillPaint.color = COLOR_PANEL
            canvas.drawCircle(cx, cy, diameter * 0.005f, fillPaint)
        }
    }

    private fun drawSwordHand(canvas: Canvas, degrees: Float, path: Path, lumePath: Path) {
        canvas.save()
        canvas.rotate(degrees, cx, cy)
        handFill.color = 0xFF1A2430.toInt()
        canvas.save()
        canvas.translate(diameter * 0.004f, diameter * 0.005f)
        canvas.drawPath(path, handFill)
        canvas.restore()
        handFill.shader = if (path === hourHandPath) hourHandShader else minuteHandShader
        canvas.drawPath(path, handFill)
        handFill.shader = null
        lumePaint.color = COLOR_LUME
        lumePaint.style = Paint.Style.FILL
        canvas.drawPath(lumePath, lumePaint)
        canvas.restore()
    }

    private fun drawAmbientHand(canvas: Canvas, degrees: Float, length: Float) {
        canvas.save()
        canvas.rotate(degrees, cx, cy)
        canvas.drawLine(cx, cy + diameter * 0.04f, cx, cy - length, handStroke)
        canvas.restore()
    }

    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        paint.getFontMetrics(fontMetrics)
        val baseline = y - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun drawLeftText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        paint.getFontMetrics(fontMetrics)
        val baseline = y - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun drawRightText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        paint.getFontMetrics(fontMetrics)
        val baseline = y - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun setAntiAlias(enabled: Boolean) {
        fillPaint.isAntiAlias = enabled
        strokePaint.isAntiAlias = enabled
        textPaint.isAntiAlias = enabled
        handFill.isAntiAlias = enabled
        handStroke.isAntiAlias = enabled
        lumePaint.isAntiAlias = enabled
        batteryTrackPaint.isAntiAlias = enabled
        batteryProgressPaint.isAntiAlias = enabled
        ambientPaint.isAntiAlias = enabled
    }

    private fun buildHandPaths() {
        hourHandPath.reset()
        hourLumePath.reset()
        buildSword(hourHandPath, hourLumePath, diameter * 0.228f, diameter * 0.052f, diameter * 0.022f)
        minuteHandPath.reset()
        minuteLumePath.reset()
        buildSword(minuteHandPath, minuteLumePath, diameter * 0.338f, diameter * 0.068f, diameter * 0.018f)

        secondHandPath.reset()
        val half = diameter * 0.0028f
        secondHandPath.addRect(cx - half, cy - diameter * 0.412f, cx + half, cy + diameter * 0.118f, Path.Direction.CW)
        secondHandPath.addCircle(cx, cy + diameter * 0.092f, diameter * 0.015f, Path.Direction.CW)
    }

    private fun buildSword(path: Path, lumePath: Path, length: Float, tail: Float, width: Float) {
        path.moveTo(cx, cy - length)
        path.lineTo(cx + width * 0.72f, cy - length * 0.16f)
        path.lineTo(cx + width, cy + tail * 0.15f)
        path.lineTo(cx + width * 0.42f, cy + tail)
        path.lineTo(cx - width * 0.42f, cy + tail)
        path.lineTo(cx - width, cy + tail * 0.15f)
        path.lineTo(cx - width * 0.72f, cy - length * 0.16f)
        path.close()

        val lumeW = width * 0.28f
        lumePath.moveTo(cx, cy - length * 0.86f)
        lumePath.lineTo(cx + lumeW, cy - length * 0.18f)
        lumePath.lineTo(cx + lumeW * 0.70f, cy + tail * 0.42f)
        lumePath.lineTo(cx - lumeW * 0.70f, cy + tail * 0.42f)
        lumePath.lineTo(cx - lumeW, cy - length * 0.18f)
        lumePath.close()
    }

    private fun buildIconPaths() {
        buildHeart(heartPath)
        buildShoe(shoePath)
        buildSun(sunPath)
        buildCloud(cloudPath)
        buildRain(rainPath)
        buildThermo(thermoPath)
        buildBatteryIcon(batteryIconPath)
        buildWindArrow(windArrowPath)
    }

    private fun drawHeartIcon(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        fillPaint.color = color
        canvas.drawPath(heartPath, fillPaint)
        canvas.restore()
    }

    private fun drawShoeIcon(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        strokePaint.color = color
        strokePaint.strokeWidth = 0.08f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(-0.70f, -0.16f, -0.46f, -0.16f, strokePaint)
        canvas.drawLine(-0.74f, 0.00f, -0.48f, 0.00f, strokePaint)
        canvas.drawLine(-0.68f, 0.16f, -0.46f, 0.16f, strokePaint)
        fillPaint.color = color
        canvas.drawPath(shoePath, fillPaint)
        fillPaint.color = COLOR_SILVER
        canvas.drawRoundRect(-0.40f, 0.18f, 0.52f, 0.32f, 0.06f, 0.06f, fillPaint)
        strokePaint.color = COLOR_PANEL
        strokePaint.strokeWidth = 0.04f
        canvas.drawLine(-0.08f, -0.18f, 0.10f, -0.04f, strokePaint)
        canvas.drawLine(0.00f, -0.20f, 0.16f, -0.06f, strokePaint)
        canvas.restore()
    }

    private fun drawWeatherIcon(
        canvas: Canvas,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        kind: WeatherKind
    ) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        fillPaint.color = color
        strokePaint.color = color
        strokePaint.strokeWidth = 0.08f
        when (kind) {
            WeatherKind.SUN -> {
                canvas.drawCircle(0f, 0f, 0.28f, fillPaint)
                strokePaint.strokeWidth = 0.08f
                canvas.drawPath(sunPath, strokePaint)
            }
            WeatherKind.CLOUD -> canvas.drawPath(cloudPath, fillPaint)
            WeatherKind.RAIN -> {
                canvas.save()
                canvas.translate(0f, -0.20f)
                canvas.scale(0.92f, 0.92f)
                canvas.drawPath(cloudPath, fillPaint)
                canvas.restore()
                fillPaint.color = COLOR_SILVER
                canvas.drawPath(rainPath, fillPaint)
            }
            WeatherKind.PARTLY -> {
                canvas.save()
                canvas.translate(-0.28f, -0.32f)
                canvas.scale(0.72f, 0.72f)
                canvas.drawCircle(0f, 0f, 0.28f, fillPaint)
                strokePaint.strokeWidth = 0.08f
                canvas.drawPath(sunPath, strokePaint)
                canvas.restore()
                canvas.drawPath(cloudPath, fillPaint)
            }
        }
        canvas.restore()
    }

    private fun drawThermoIcon(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        fillPaint.color = color
        canvas.drawPath(thermoPath, fillPaint)
        canvas.restore()
    }

    private fun drawBatteryIcon(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        strokePaint.color = color
        strokePaint.strokeWidth = 0.12f
        canvas.drawPath(batteryIconPath, strokePaint)
        fillPaint.color = color
        scratchRect.set(-0.42f, -0.22f, 0.28f, 0.22f)
        canvas.drawRect(scratchRect, fillPaint)
        canvas.restore()
    }

    private fun buildHeart(path: Path) {
        path.reset()
        path.moveTo(0f, 0.46f)
        path.cubicTo(-0.62f, 0.08f, -0.52f, -0.46f, 0f, -0.18f)
        path.cubicTo(0.52f, -0.46f, 0.62f, 0.08f, 0f, 0.46f)
        path.close()
    }

    private fun buildShoe(path: Path) {
        path.reset()
        // Running shoe facing right: heel, raised collar, instep, and rounded toe.
        path.moveTo(-0.36f, 0.14f)
        path.lineTo(-0.36f, -0.02f)
        path.quadTo(-0.36f, -0.22f, -0.18f, -0.24f)
        path.lineTo(-0.06f, -0.26f)
        path.quadTo(0.04f, -0.28f, 0.08f, -0.12f)
        path.quadTo(0.24f, -0.08f, 0.42f, -0.02f)
        path.quadTo(0.56f, 0.02f, 0.52f, 0.14f)
        path.close()
    }

    private fun buildSun(path: Path) {
        path.reset()
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val x1 = cos(a).toFloat() * 0.38f
            val y1 = sin(a).toFloat() * 0.38f
            val x2 = cos(a).toFloat() * 0.52f
            val y2 = sin(a).toFloat() * 0.52f
            path.moveTo(x1, y1)
            path.lineTo(x2, y2)
        }
    }

    private fun buildCloud(path: Path) {
        path.reset()
        path.addCircle(-0.22f, 0.04f, 0.22f, Path.Direction.CW)
        path.addCircle(0.10f, -0.06f, 0.28f, Path.Direction.CW)
        path.addCircle(0.30f, 0.08f, 0.20f, Path.Direction.CW)
        path.addRect(-0.40f, 0.04f, 0.42f, 0.28f, Path.Direction.CW)
    }

    private fun buildRain(path: Path) {
        path.reset()
        addDrop(path, -0.20f, 0.18f)
        addDrop(path, 0.00f, 0.24f)
        addDrop(path, 0.20f, 0.18f)
    }

    private fun addDrop(path: Path, x: Float, y: Float) {
        path.moveTo(x, y)
        path.lineTo(x - 0.08f, y + 0.16f)
        path.quadTo(x, y + 0.26f, x + 0.08f, y + 0.16f)
        path.close()
    }

    private fun buildThermo(path: Path) {
        path.reset()
        path.addRoundRect(-0.12f, -0.55f, 0.12f, 0.22f, 0.12f, 0.12f, Path.Direction.CW)
        path.addCircle(0f, 0.34f, 0.22f, Path.Direction.CW)
    }

    private fun buildBatteryIcon(path: Path) {
        path.reset()
        path.addRoundRect(-0.55f, -0.32f, 0.42f, 0.32f, 0.08f, 0.08f, Path.Direction.CW)
        path.addRect(0.42f, -0.12f, 0.58f, 0.12f, Path.Direction.CW)
    }

    private fun buildWindArrow(path: Path) {
        path.reset()
        val s = diameter * 0.030f
        path.moveTo(0f, -s)
        path.lineTo(s * 0.55f, s * 0.15f)
        path.lineTo(s * 0.18f, s * 0.05f)
        path.lineTo(s * 0.18f, s)
        path.lineTo(-s * 0.18f, s)
        path.lineTo(-s * 0.18f, s * 0.05f)
        path.lineTo(-s * 0.55f, s * 0.15f)
        path.close()
    }

    companion object {
        /** Scales the cached dial so the outer minute circle sits on the screen edge. */
        const val DIAL_SCALE = 0.494f / 0.468f
        private const val COLOR_HIGHLIGHT = 0xFF2A6298.toInt()
        private const val COLOR_OUTER = 0xFF0A2242.toInt()
        private const val COLOR_MID = 0xFF123863.toInt()
        private const val COLOR_INNER = 0xFF1A4A78.toInt()
        private const val COLOR_EDGE = 0xFF04101C.toInt()
        private const val COLOR_PANEL = 0xFF071A31.toInt()
        private const val COLOR_LUME = 0xFFFFFFFF.toInt()
        private const val COLOR_SILVER = 0xFFE6ECF2.toInt()
        private const val COLOR_SILVER_MID = 0xFFB7C2CE.toInt()
        private const val COLOR_SILVER_DARK = 0xFF6E7C8A.toInt()
        private const val AMBIENT_TEXT = 0xFF9AABC0.toInt()
        private const val AMBIENT_LINE = 0xFFB7C6D6.toInt()
    }
}
