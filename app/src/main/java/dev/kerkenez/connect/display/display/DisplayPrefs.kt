package dev.kerkenez.connect.display.display

import android.content.Context

class DisplayPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("kdisp_settings", Context.MODE_PRIVATE)

    var requestedWidth: Int
        get() = prefs.getInt("width", 0)
        set(value) = prefs.edit().putInt("width", value).apply()

    var requestedHeight: Int
        get() = prefs.getInt("height", 0)
        set(value) = prefs.edit().putInt("height", value).apply()

    var requestedRefreshHz: Int
        get() = prefs.getInt("refresh_hz", 0)
        set(value) = prefs.edit().putInt("refresh_hz", value).apply()

    var dpiScalePercent: Int
        get() = prefs.getInt("dpi_scale", 0) // 0 = Auto
        set(value) = prefs.edit().putInt("dpi_scale", value).apply()

    var preferredCodec: String
        get() = prefs.getString("codec", "auto") ?: "auto"
        set(value) = prefs.edit().putString("codec", value).apply()

    var inputMode: String
        get() = prefs.getString("input_mode", "pen_touch") ?: "pen_touch" // "pen_touch", "pen_only", "touch_only"
        set(value) = prefs.edit().putString("input_mode", value).apply()

    var showHoverCursor: Boolean
        get() = prefs.getBoolean("show_cursor", true)
        set(value) = prefs.edit().putBoolean("show_cursor", value).apply()

    var keepScreenAwake: Boolean
        get() = prefs.getBoolean("keep_awake", true)
        set(value) = prefs.edit().putBoolean("keep_awake", value).apply()

    var controlPort: Int
        get() = prefs.getInt("control_port", 1760)
        set(value) = prefs.edit().putInt("control_port", value).apply()

    var readyServiceEnabled: Boolean
        get() = prefs.getBoolean("ready_service", false)
        set(value) = prefs.edit().putBoolean("ready_service", value).apply()
}
