package dev.kerkenez.connect.display.display

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ResolutionPreset(val label: String, val width: Int, val height: Int)

data class PanelCapabilities(
    val landscapeWidth: Int,
    val landscapeHeight: Int,
    val densityDpi: Int,
    val supportedRefreshRatesHz: List<Int>,
    val recommendedScalePercent: Int,
    val supportsHevc: Boolean,
    val supportsLowLatency: Boolean
)

/**
 * Queries real Display.supportedModes and physical panel size with zero device-specific hardcoding (KT-58).
 * Normalizes portrait-native panels (e.g., 1600x2560) into landscape-native (2560x1600) cleanly.
 */
object DisplayMetricsHelper {

    fun queryPanelCapabilities(context: Context): PanelCapabilities {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        val display: Display = if (Build.VERSION.SDK_INT >= 30) {
            context.display ?: wm.defaultDisplay
        } else {
            wm.defaultDisplay
        }

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(dm)

        val rawW = display.mode.physicalWidth.takeIf { it > 0 } ?: dm.widthPixels
        val rawH = display.mode.physicalHeight.takeIf { it > 0 } ?: dm.heightPixels
        val landW = max(rawW, rawH) and 1.inv()
        val landH = min(rawW, rawH) and 1.inv()

        val rates = display.supportedModes
            .map { it.refreshRate.roundToInt() }
            .filter { it in 24..240 }
            .distinct()
            .sortedDescending()
            .ifEmpty { listOf(60) }

        val dpi = dm.densityDpi.coerceAtLeast(160)
        val recommendedScale = computeRecommendedScalePercent(dpi, landW)

        return PanelCapabilities(
            landscapeWidth = landW,
            landscapeHeight = landH,
            densityDpi = dpi,
            supportedRefreshRatesHz = rates,
            recommendedScalePercent = recommendedScale,
            supportsHevc = hasHardwareDecoder("video/hevc"),
            supportsLowLatency = Build.VERSION.SDK_INT >= 30
        )
    }

    fun getFriendlyDeviceName(context: Context): String {
        return try {
            Settings.Global.getString(context.contentResolver, "device_name")
                ?.takeIf { it.isNotBlank() } ?: Build.MODEL
        } catch (_: Exception) {
            Build.MODEL
        }
    }

    fun buildResolutionPresets(nativeW: Int, nativeH: Int): List<ResolutionPreset> {
        val w85 = (((nativeW * 0.85).roundToInt()) and 1.inv()).coerceAtLeast(320)
        val h85 = (((nativeH * 0.85).roundToInt()) and 1.inv()).coerceAtLeast(240)
        val w75 = (((nativeW * 0.75).roundToInt()) and 1.inv()).coerceAtLeast(320)
        val h75 = (((nativeH * 0.75).roundToInt()) and 1.inv()).coerceAtLeast(240)
        val presets = mutableListOf(
            ResolutionPreset("Native ($nativeW×$nativeH)", nativeW, nativeH),
            ResolutionPreset("85% ($w85×$h85)", w85, h85),
            ResolutionPreset("75% ($w75×$h75)", w75, h75)
        )
        if (nativeH > 1080) {
            val aspect = nativeW.toDouble() / nativeH.toDouble()
            val h1080 = 1080
            val w1080 = (((h1080 * aspect).roundToInt()) and 1.inv()).coerceAtLeast(320)
            presets.add(ResolutionPreset("1080p ($w1080×$h1080)", w1080, h1080))
        }
        return presets.distinctBy { "${it.width}x${it.height}" }
    }

    fun computeRecommendedScalePercent(densityDpi: Int, landscapeWidth: Int): Int {
        return when {
            densityDpi >= 380 -> 200
            densityDpi >= 320 -> 150
            densityDpi >= 240 && landscapeWidth >= 2000 -> 125
            else -> 100
        }
    }

    fun formatHzLabel(hz: Int): String = "$hz Hz"

    fun findBestDisplayModeId(display: Display, targetRefreshHz: Int): Int {
        val modes = display.supportedModes
        val current = display.mode
        return modes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .minByOrNull { kotlin.math.abs(it.refreshRate - targetRefreshHz.toFloat()) }
            ?.modeId ?: current.modeId
    }

    private fun hasHardwareDecoder(mime: String): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    (if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.name.contains("OMX.google.", true))
            }
        } catch (_: Exception) {
            false
        }
    }
}
