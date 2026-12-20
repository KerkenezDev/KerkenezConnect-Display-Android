package dev.kerkenez.connect.display

import android.content.pm.ActivityInfo
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.kerkenez.connect.display.display.DisplayMetricsHelper
import dev.kerkenez.connect.display.display.DisplayPrefs
import dev.kerkenez.connect.display.ui.DisplayDarkTheme as DT

class DisplaySettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        val prefs = DisplayPrefs(this)
        val panel = DisplayMetricsHelper.queryPanelCapabilities(this)
        val resPresets = DisplayMetricsHelper.buildResolutionPresets(panel.landscapeWidth, panel.landscapeHeight)
        val hzRates = panel.supportedRefreshRatesHz
        val scaleOptions = listOf(0 to "Auto (${panel.recommendedScalePercent}%)", 100 to "100%", 125 to "125%", 150 to "150%", 175 to "175%", 200 to "200%")
        val codecs = listOf("auto" to "Auto (HEVC / H.264)", "h264" to "H.264")
        val inputModes = listOf("pen_touch" to "Pen + Touch (Palm Rejection)", "pen_only" to "Pen Only", "touch_only" to "Touch Only")

        val scroll = ScrollView(this).apply {
            setBackgroundColor(DT.BG_CANVAS)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        DT.applySystemBarInsets(root, extraHorizDp = 24, extraVertDp = 18)
        scroll.addView(root)

        // Header bar with Back button
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = DT.dp(this@DisplaySettingsActivity, 20) }
        }

        val btnBack = Button(this).apply {
            DT.styleSecondaryButton(this@DisplaySettingsActivity, this, "←")
            textSize = 18f
            setPadding(DT.dp(this@DisplaySettingsActivity, 14), DT.dp(this@DisplaySettingsActivity, 6), DT.dp(this@DisplaySettingsActivity, 14), DT.dp(this@DisplaySettingsActivity, 6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = DT.dp(this@DisplaySettingsActivity, 14) }
            setOnClickListener { finish() }
        }
        header.addView(btnBack)

        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "Display Settings"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DT.TEXT_PRIMARY)
        })
        titleCol.addView(TextView(this).apply {
            text = "${panel.landscapeWidth}×${panel.landscapeHeight} panel • changes apply next session"
            textSize = 12.5f
            setTextColor(DT.TEXT_SECONDARY)
        })
        header.addView(titleCol)
        root.addView(header)

        fun createCard(sectionTitle: String): LinearLayout {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = DT.roundedRect(this@DisplaySettingsActivity, DT.BG_CARD, DT.BORDER, 14)
                setPadding(DT.dp(this@DisplaySettingsActivity, 18), DT.dp(this@DisplaySettingsActivity, 16), DT.dp(this@DisplaySettingsActivity, 18), DT.dp(this@DisplaySettingsActivity, 18))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = DT.dp(this@DisplaySettingsActivity, 16) }
            }
            card.addView(TextView(this).apply {
                text = sectionTitle
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DT.ACCENT_TEXT)
                setPadding(0, 0, 0, DT.dp(this@DisplaySettingsActivity, 8))
            })
            root.addView(card)
            return card
        }

        fun addSpinner(parent: LinearLayout, label: String, items: List<String>, selectedIndex: Int): android.widget.Spinner {
            parent.addView(TextView(this).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DT.TEXT_PRIMARY)
                setPadding(0, DT.dp(this@DisplaySettingsActivity, 10), 0, DT.dp(this@DisplaySettingsActivity, 6))
            })
            return DT.createDarkSpinner(this, items, selectedIndex).also { sp ->
                sp.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                parent.addView(sp)
            }
        }

        // Card 1: Video Output
        val outputCard = createCard("VIDEO OUTPUT")

        val currentResIdx = resPresets.indexOfFirst { it.width == prefs.requestedWidth && it.height == prefs.requestedHeight }.coerceAtLeast(0)
        val spRes = addSpinner(outputCard, "Resolution", resPresets.map { it.label }, currentResIdx)

        // Strictly numeric Hz labels derived from Display.supportedModes (KT-58)
        val currentHzIdx = hzRates.indexOf(prefs.requestedRefreshHz).coerceAtLeast(0)
        val spHz = addSpinner(outputCard, "Refresh Rate", hzRates.map { DisplayMetricsHelper.formatHzLabel(it) }, currentHzIdx)

        val currentScaleIdx = scaleOptions.indexOfFirst { it.first == prefs.dpiScalePercent }.coerceAtLeast(0)
        val spScale = addSpinner(outputCard, "Windows DPI Scale Hint", scaleOptions.map { it.second }, currentScaleIdx)

        val currentCodecIdx = codecs.indexOfFirst { it.first == prefs.preferredCodec }.coerceAtLeast(0)
        val spCodec = addSpinner(outputCard, "Video Codec", codecs.map { it.second }, currentCodecIdx)

        // Card 2: Input & Session
        val inputCard = createCard("INPUT & SESSION")

        val currentInputIdx = inputModes.indexOfFirst { it.first == prefs.inputMode }.coerceAtLeast(0)
        val spInput = addSpinner(inputCard, "Input Mode", inputModes.map { it.second }, currentInputIdx)

        val divider = View(this).apply {
            setBackgroundColor(DT.BORDER)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, DT.dp(this@DisplaySettingsActivity, 1)).apply {
                topMargin = DT.dp(this@DisplaySettingsActivity, 16)
                bottomMargin = DT.dp(this@DisplaySettingsActivity, 10)
            }
        }
        inputCard.addView(divider)

        val swCursor = Switch(this).apply {
            DT.styleSwitch(this, "Show Hover Cursor Overlay", prefs.showHoverCursor)
            setPadding(0, DT.dp(this@DisplaySettingsActivity, 8), 0, DT.dp(this@DisplaySettingsActivity, 8))
        }
        val swAwake = Switch(this).apply {
            DT.styleSwitch(this, "Keep Screen Awake During Session", prefs.keepScreenAwake)
            setPadding(0, DT.dp(this@DisplaySettingsActivity, 8), 0, DT.dp(this@DisplaySettingsActivity, 4))
        }
        inputCard.addView(swCursor)
        inputCard.addView(swAwake)

        val btnSave = Button(this).apply {
            DT.stylePrimaryButton(this@DisplaySettingsActivity, this, "Save Settings")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = DT.dp(this@DisplaySettingsActivity, 4) }
            setOnClickListener {
                val chosenRes = resPresets[spRes.selectedItemPosition]
                prefs.requestedWidth = chosenRes.width
                prefs.requestedHeight = chosenRes.height
                prefs.requestedRefreshHz = hzRates[spHz.selectedItemPosition]
                prefs.dpiScalePercent = scaleOptions[spScale.selectedItemPosition].first
                prefs.preferredCodec = codecs[spCodec.selectedItemPosition].first
                prefs.inputMode = inputModes[spInput.selectedItemPosition].first
                prefs.showHoverCursor = swCursor.isChecked
                prefs.keepScreenAwake = swAwake.isChecked
                finish()
            }
        }
        root.addView(btnSave)

        setContentView(scroll)
    }
}
