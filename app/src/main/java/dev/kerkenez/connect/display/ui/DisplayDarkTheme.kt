package dev.kerkenez.connect.display.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

object DisplayDarkTheme {
    val BG_CANVAS = Color.parseColor("#0F1117")
    val BG_CARD = Color.parseColor("#181C24")
    val BG_CARD_ALT = Color.parseColor("#1E2432")
    val BG_INPUT = Color.parseColor("#131720")
    val BORDER = Color.parseColor("#273042")
    val BORDER_STRONG = Color.parseColor("#334155")

    val TEXT_PRIMARY = Color.parseColor("#F1F5F9")
    val TEXT_SECONDARY = Color.parseColor("#94A3B8")
    val TEXT_MUTED = Color.parseColor("#64748B")

    val ACCENT = Color.parseColor("#2563EB")
    val ACCENT_SOFT = Color.parseColor("#1D2A44")
    val ACCENT_BORDER = Color.parseColor("#3B82F6")
    val ACCENT_TEXT = Color.parseColor("#93C5FD")

    val SUCCESS_BG = Color.parseColor("#0D281E")
    val SUCCESS_BORDER = Color.parseColor("#166534")
    val SUCCESS_TEXT = Color.parseColor("#4ADE80")

    val WARN_BG = Color.parseColor("#2A1E0A")
    val WARN_BORDER = Color.parseColor("#92400E")
    val WARN_TEXT = Color.parseColor("#FBBF24")

    val DANGER_BG = Color.parseColor("#2A1419")
    val DANGER_BORDER = Color.parseColor("#7F1D1D")
    val DANGER_TEXT = Color.parseColor("#FCA5A5")

    fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()

    fun roundedRect(ctx: Context, fill: Int, stroke: Int? = null, radiusDp: Int = 14, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) {
                setStroke(dp(ctx, strokeDp), stroke)
            }
        }
    }

    fun rippleButton(ctx: Context, fill: Int, stroke: Int? = null, radiusDp: Int = 10): RippleDrawable {
        val base = roundedRect(ctx, fill, stroke, radiusDp)
        val mask = roundedRect(ctx, Color.WHITE, null, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), base, mask)
    }

    fun stylePrimaryButton(ctx: Context, btn: Button, text: String) {
        btn.text = text
        btn.isAllCaps = false
        btn.setTextColor(Color.WHITE)
        btn.textSize = 14f
        btn.typeface = Typeface.DEFAULT_BOLD
        btn.background = rippleButton(ctx, ACCENT, null, 10)
        btn.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 12))
    }

    fun styleSecondaryButton(ctx: Context, btn: Button, text: String) {
        btn.text = text
        btn.isAllCaps = false
        btn.setTextColor(TEXT_PRIMARY)
        btn.textSize = 14f
        btn.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        btn.background = rippleButton(ctx, BG_CARD_ALT, BORDER_STRONG, 10)
        btn.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
    }

    fun styleDangerButton(ctx: Context, btn: Button, text: String) {
        btn.text = text
        btn.isAllCaps = false
        btn.setTextColor(DANGER_TEXT)
        btn.textSize = 13f
        btn.background = rippleButton(ctx, DANGER_BG, DANGER_BORDER, 10)
        btn.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
    }

    fun applyStatusPill(ctx: Context, tv: TextView, text: String, kind: String) {
        val (bg, border, fg) = when (kind) {
            "ready" -> Triple(SUCCESS_BG, SUCCESS_BORDER, SUCCESS_TEXT)
            "warn" -> Triple(WARN_BG, WARN_BORDER, WARN_TEXT)
            "error" -> Triple(DANGER_BG, DANGER_BORDER, DANGER_TEXT)
            else -> Triple(ACCENT_SOFT, ACCENT_BORDER, ACCENT_TEXT)
        }
        tv.text = text
        tv.setTextColor(fg)
        tv.background = roundedRect(ctx, bg, border, 10)
        tv.setPadding(dp(ctx, 14), dp(ctx, 11), dp(ctx, 14), dp(ctx, 11))
    }

    fun styleSwitch(sw: Switch, label: String, checked: Boolean) {
        sw.text = label
        sw.isChecked = checked
        sw.setTextColor(TEXT_PRIMARY)
        sw.textSize = 14.5f
        val thumbStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        sw.thumbTintList = ColorStateList(thumbStates, intArrayOf(Color.parseColor("#60A5FA"), Color.parseColor("#94A3B8")))
        sw.trackTintList = ColorStateList(thumbStates, intArrayOf(Color.parseColor("#1D4ED8"), Color.parseColor("#334155")))
    }

    fun styleDarkEditText(ctx: Context, et: EditText, hintText: String) {
        et.hint = hintText
        et.setTextColor(TEXT_PRIMARY)
        et.setHintTextColor(TEXT_MUTED)
        et.textSize = 14f
        et.background = roundedRect(ctx, BG_INPUT, BORDER_STRONG, 8)
        et.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
    }

    fun createDarkSpinner(ctx: Context, items: List<String>, selectedIndex: Int): Spinner {
        val adapter = object : ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(ctx)
                tv.text = getItem(position)
                tv.setTextColor(TEXT_PRIMARY)
                tv.textSize = 14.5f
                tv.gravity = Gravity.CENTER_VERTICAL
                tv.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 36), dp(ctx, 12))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(ctx)
                tv.text = getItem(position)
                tv.setTextColor(TEXT_PRIMARY)
                tv.textSize = 14.5f
                tv.setBackgroundColor(BG_CARD_ALT)
                tv.gravity = Gravity.CENTER_VERTICAL
                tv.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14))
                return tv
            }
        }
        return Spinner(ctx).apply {
            this.adapter = adapter
            background = roundedRect(ctx, BG_INPUT, BORDER_STRONG, 10)
            setPopupBackgroundDrawable(roundedRect(ctx, BG_CARD_ALT, BORDER_STRONG, 10))
            setSelection(selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        }
    }

    fun applySystemBarInsets(view: View, extraHorizDp: Int = 20, extraVertDp: Int = 16) {
        val baseH = dp(view.context, extraHorizDp)
        val baseV = dp(view.context, extraVertDp)
        view.setPadding(baseH, baseV, baseH, baseV)
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left + baseH, bars.top + baseV, bars.right + baseH, bars.bottom + baseV)
            insets
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                ViewCompat.requestApplyInsets(v)
            }
            override fun onViewDetachedFromWindow(v: View) {}
        })
    }
}
