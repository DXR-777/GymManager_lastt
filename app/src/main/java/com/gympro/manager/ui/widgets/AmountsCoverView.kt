package com.gympro.manager.ui.widgets

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gympro.manager.R
import com.gympro.manager.security.AmountsGate
import kotlinx.coroutines.launch

/**
 * غطاء كامل الشاشة يُخفي الإيرادات حتى يُدخل صاحب النادي رمزه (راجع [AmountsGate]).
 * يملأ الشاشة بنفس لون الخلفية فلا يظهر شيء تحته، ويمنع اللمس عمّا تحته.
 */
class AmountsCoverView(context: Context) : LinearLayout(context) {

    private val button: TextView

    init {
        fun px(v: Int) = (v * resources.displayMetrics.density).toInt()
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(ContextCompat.getColor(context, R.color.home_bg))
        isClickable = true   // يبتلع اللمس كي لا يصل لما تحته
        isFocusable = true
        setPadding(px(32), px(32), px(32), px(32))

        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_lock)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            ImageViewCompat.setImageTintList(
                this, android.content.res.ColorStateList.valueOf(ContextCompat.getColor(context, R.color.home_mute))
            )
        }
        addView(icon, LayoutParams(px(44), px(44)))

        val title = TextView(context).apply {
            text = context.getString(R.string.amounts_cover_title)
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.home_ink))
        }
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(16) })

        addView(TextView(context).apply {
            text = context.getString(R.string.amounts_cover_body)
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
            setTextColor(ContextCompat.getColor(context, R.color.home_mute))
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })

        button = TextView(context).apply {
            text = context.getString(R.string.amounts_cover_button)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_home_cta)
            minHeight = px(48)
            setPadding(px(28), px(12), px(28), px(12))
            isClickable = true
            isFocusable = true
        }
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(24) })

        // الخط قابل للتنزيل (Google Fonts): التحميل المتزامن يرمي NotFoundException ويغلق التطبيق
        // إن لم يكن الخط متاحاً، لذا يُحمَّل بشكل غير متزامن ويبقى خط النظام عند الفشل.
        ResourcesCompat.getFont(context, R.font.cairo_medium, object : ResourcesCompat.FontCallback() {
            override fun onFontRetrieved(typeface: android.graphics.Typeface) {
                title.typeface = typeface
                button.typeface = typeface
            }

            override fun onFontRetrievalFailed(reason: Int) {}
        }, null)
    }

    fun setOnRevealClick(onClick: () -> Unit) {
        button.setOnClickListener { onClick() }
    }
}

/**
 * يضيف غطاء الإخفاء فوق محتوى الفراغمنت (جذره FrameLayout) ويتزامن مع [AmountsGate]:
 * يظهر وحده عند الإخفاء ويختفي بعد الإظهار. الحالة الأولية تُضبط فوراً كي لا يومض المحتوى.
 */
fun attachAmountsCover(root: FrameLayout, fragment: Fragment) {
    val cover = AmountsCoverView(root.context)
    cover.visibility = if (AmountsGate.isHidden()) View.VISIBLE else View.GONE
    cover.setOnRevealClick { AmountsGate.requestReveal(fragment.requireActivity()) }
    root.addView(
        cover,
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    )
    fragment.viewLifecycleOwner.lifecycleScope.launch {
        fragment.viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            AmountsGate.hidden.collect { hidden ->
                cover.visibility = if (hidden) View.VISIBLE else View.GONE
            }
        }
    }
}
