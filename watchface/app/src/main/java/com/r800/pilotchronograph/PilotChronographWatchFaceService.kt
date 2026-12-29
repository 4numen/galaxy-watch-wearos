package com.r800.pilotchronograph

import android.content.Intent
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import androidx.wear.watchface.CanvasComplicationFactory
import androidx.wear.watchface.CanvasType
import androidx.wear.watchface.ComplicationSlot
import androidx.wear.watchface.ComplicationSlotInflationFactory
import androidx.wear.watchface.ComplicationSlotsManager
import androidx.wear.watchface.TapEvent
import androidx.wear.watchface.TapType
import androidx.wear.watchface.WatchFace
import androidx.wear.watchface.WatchFaceService
import androidx.wear.watchface.WatchFaceType
import androidx.wear.watchface.WatchState
import androidx.wear.watchface.style.CurrentUserStyleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Analog pilot-instrument watch face for Wear OS 3.5.
 *
 * Interactive frames are capped at 1 Hz by [PilotChronographCanvasRenderer].
 * Ambient frames are produced once per minute by the watch-face runtime, which
 * is the CanvasRenderer equivalent of WallpaperService.Engine.onTimeTick().
 */
class PilotChronographWatchFaceService : WatchFaceService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var permissionPromptShown = false

    override fun onCreate() {
        super.onCreate()
        SilentCanvasComplication.appContext = applicationContext
        FaceTelemetry.ensureStarted(this)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun getComplicationSlotInflationFactory(
        currentUserStyleRepository: CurrentUserStyleRepository
    ): ComplicationSlotInflationFactory {
        return object : ComplicationSlotInflationFactory() {
            override fun getCanvasComplicationFactory(slotId: Int): CanvasComplicationFactory {
                return CanvasComplicationFactory { _, listener ->
                    SilentCanvasComplication(slotId, listener)
                }
            }
        }
    }

    override suspend fun createWatchFace(
        surfaceHolder: SurfaceHolder,
        watchState: WatchState,
        complicationSlotsManager: ComplicationSlotsManager,
        currentUserStyleRepository: CurrentUserStyleRepository
    ): WatchFace {
        FaceTelemetry.ensureStarted(this)
        observeWatchState(watchState)

        val renderer = PilotChronographCanvasRenderer(
            context = applicationContext,
            surfaceHolder = surfaceHolder,
            watchState = watchState,
            complicationSlotsManager = complicationSlotsManager,
            currentUserStyleRepository = currentUserStyleRepository,
            canvasType = CanvasType.HARDWARE
        )
        return WatchFace(WatchFaceType.ANALOG, renderer).setTapListener(
            object : WatchFace.TapListener {
                override fun onTapEvent(
                    tapType: Int,
                    tapEvent: TapEvent,
                    complicationSlot: ComplicationSlot?
                ) {
                    if (tapType != TapType.UP) return
                    when (hitSlot(tapEvent) ?: complicationSlot?.id) {
                        FaceTelemetry.SLOT_HEART_RATE -> openHeartRateReading()
                        FaceTelemetry.SLOT_STEPS -> openFit(
                            "com.google.android.wearable.fitness.passive.ui.PassiveActivity"
                        )
                    }
                }
            }
        )
    }

    private fun hitSlot(tapEvent: TapEvent): Int? {
        val size = resources.displayMetrics.widthPixels.coerceAtLeast(1).toFloat()
        val x = tapEvent.xPos / size
        val y = tapEvent.yPos / size
        val scale = PilotChronographCanvasRenderer.DIAL_SCALE
        return when {
            inside(x, y, 0.50f, 0.5f - 0.208f * scale, 0.13f * scale) -> FaceTelemetry.SLOT_HEART_RATE
            inside(x, y, 0.5f - 0.248f * scale, 0.5f - 0.018f * scale, 0.13f * scale) -> FaceTelemetry.SLOT_STEPS
            else -> null
        }
    }

    private fun inside(x: Float, y: Float, cx: Float, cy: Float, radius: Float): Boolean {
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= radius * radius
    }

    private fun openHeartRateReading() {
        val intent = Intent(this, HeartRateMeasureActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun openFit(activity: String) {
        val intent = Intent().setClassName("com.google.android.apps.fitness", activity).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
    }

    private fun observeWatchState(watchState: WatchState) {
        serviceScope.launch {
            combine(watchState.isVisible, watchState.isAmbient) { visible, ambient ->
                Pair(visible == true, ambient == true)
            }.collect { (visible, ambient) ->
                FaceTelemetry.setInteractiveVisible(visible, ambient)
                if (visible && !ambient) maybeRequestPermissions()
            }
        }
    }

    private fun maybeRequestPermissions() {
        val missing = PermissionActivity.REQUIRED.any {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (!missing || permissionPromptShown) return
        permissionPromptShown = true
        val intent = Intent(this, PermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }
}
