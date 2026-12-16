package com.gympro.manager.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.R

/**
 * نافذة موحّدة بتصميم التطبيق (أزرار زجاجية): أيقونة، عنوان، شرح، محتوى اختياري، وحتى ثلاثة أزرار.
 * زران: جنباً إلى جنب. ثلاثة: فوق بعض، الرئيسي أولاً.
 * للنوافذ ذات الحقول: أعد false من primary لإبقاء النافذة مفتوحة عند فشل التحقق.
 */
class St5Dialog(private val context: Context) {

    enum class Tone(val tile: Int, val tint: Int, val button: Int) {
        NEUTRAL(R.drawable.bg_st5_tone_neutral, 0xFFC9CDEB.toInt(), R.drawable.bg_st5_btn_primary),
        WARNING(R.drawable.bg_st5_tone_warning, 0xFFF2B84B.toInt(), R.drawable.bg_st5_btn_primary),
        DANGER(R.drawable.bg_st5_tone_danger, 0xFFFF7A8A.toInt(), R.drawable.bg_st5_btn_danger)
    }

    private class Btn(val label: CharSequence, val dismiss: Boolean, val action: (AlertDialog) -> Boolean)

    private var icon = R.drawable.ic_st5_info
    private var tone = Tone.NEUTRAL
    private var title: CharSequence = ""
    private var message: CharSequence? = null
    private var content: View? = null
    private var primary: Btn? = null
    private var secondary: Btn? = null
    private var tertiary: Btn? = null
    private var cancelable = true
    private var secure = false
    private var onCancel: (() -> Unit)? = null
    private var onShown: ((AlertDialog, TextView) -> Unit)? = null

    fun icon(res: Int, tone: Tone = Tone.NEUTRAL) = apply { icon = res; this.tone = tone }
    fun title(res: Int) = apply { title = context.getString(res) }
    fun message(text: CharSequence) = apply { message = text }
    fun message(res: Int) = apply { message = context.getString(res) }
    fun content(view: View) = apply { content = view }
    fun cancelable(value: Boolean) = apply { cancelable = value }
    fun secure(value: Boolean) = apply { secure = value }
    fun onCancel(block: () -> Unit) = apply { onCancel = block }

    /** يُستدعى بعد العرض مع النافذة وزرّها الرئيسي (لتعطيله أو لتركيز حقل). */
    fun onShown(block: (AlertDialog, TextView) -> Unit) = apply { onShown = block }

    /** أعد true (الافتراضي) لإغلاق النافذة بعد التنفيذ، أو false لإبقائها. */
    fun primary(res: Int, action: (AlertDialog) -> Boolean = { true }) = apply {
        primary = Btn(context.getString(res), false, action)
    }

    fun secondary(res: Int, dismiss: Boolean = true, action: () -> Unit = {}) = apply {
        secondary = Btn(context.getString(res), dismiss) { action(); true }
    }

    fun tertiary(res: Int, action: () -> Unit = {}) = apply {
        tertiary = Btn(context.getString(res), true) { action(); true }
    }

    private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()

    private fun button(b: Btn, bg: Int, dialog: AlertDialog, isPrimary: Boolean): TextView =
        TextView(context).apply {
            text = b.label
            gravity = Gravity.CENTER
            setTextColor(if (isPrimary || bg != R.drawable.bg_st5_btn_secondary) 0xFFFFFFFF.toInt() else 0xFFE4E6F8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = ResourcesCompat.getFont(context, R.font.cairo_bold) ?: Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setBackgroundResource(bg)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val close = if (isPrimary) b.action(dialog) else { b.action(dialog); b.dismiss }
                if (close) dialog.dismiss()
            }
        }

    fun show(): AlertDialog {
        val v = LayoutInflater.from(context).inflate(R.layout.dialog_st5_generic, null)
        v.findViewById<FrameLayout>(R.id.st5Tile).setBackgroundResource(tone.tile)
        v.findViewById<ImageView>(R.id.st5Icon).apply { setImageResource(icon); setColorFilter(tone.tint) }
        v.findViewById<TextView>(R.id.st5Title).text = title
        message?.let { v.findViewById<TextView>(R.id.st5Message).apply { text = it; visibility = View.VISIBLE } }
        content?.let { v.findViewById<FrameLayout>(R.id.st5Content).apply { addView(it); visibility = View.VISIBLE } }
        val dialog = MaterialAlertDialogBuilder(context).setView(v).setCancelable(cancelable).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onCancel?.let { cb -> dialog.setOnCancelListener { cb() } }

        val bar = v.findViewById<LinearLayout>(R.id.st5Buttons)
        val side = listOfNotNull(secondary, tertiary)
        val stacked = side.size > 1
        bar.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        fun lp(): LinearLayout.LayoutParams =
            if (stacked) LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(8) }
            else LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(5); marginEnd = dp(5) }
        val main = primary?.let { button(it, tone.button, dialog, true) }
        if (stacked) {
            main?.let { bar.addView(it, lp().apply { topMargin = 0 }) }
            side.forEach { bar.addView(button(it, R.drawable.bg_st5_btn_secondary, dialog, false), lp()) }
        } else {
            // في الواجهة العربية: الثانوي عند البداية (يمين)، والرئيسي على الجهة الأخرى
            side.forEach { bar.addView(button(it, R.drawable.bg_st5_btn_secondary, dialog, false), lp()) }
            main?.let { bar.addView(it, lp()) }
        }
        dialog.show()
        main?.let { onShown?.invoke(dialog, it) }
        return dialog
    }
}
