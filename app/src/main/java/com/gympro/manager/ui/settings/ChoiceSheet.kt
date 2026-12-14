package com.gympro.manager.ui.settings

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gympro.manager.R
import com.gympro.manager.databinding.BottomSheetChoiceBinding
import com.gympro.manager.databinding.ItemChoiceOptionBinding

/**
 * ورقة اختيار واحد من قائمة قصيرة (مقدمة واتساب، مدة التنبيه المسبق): تُظهر الخيار الحالي،
 * وعند الضغط على خيار تُطبَّق القيمة فوراً (دون زر تأكيد) ثم تُغلق بعد لحظة قصيرة ليرى المستخدم اختياره.
 * عند [timelineDays] (غير null) يُرسم مخطط زمني من 7 أيام حتى الانتهاء مع جملة توضيحية تتبع الاختيار.
 */
class ChoiceSheet(
    private val context: Context,
    private val title: String,
    private val options: List<String>,
    private var selected: Int,
    private val note: String? = null,
    /** لكل خيار: عدد الأيام التي يمثّلها على المخطط الزمني، أو null لعدم عرض المخطط. */
    private val timelineDays: List<Int>? = null,
    /** نص الجملة التوضيحية للخيار المحدد (يُستعمل مع المخطط الزمني). */
    private val captionFor: ((Int) -> String)? = null,
    private val onPick: (Int) -> Unit
) {
    private lateinit var dialog: BottomSheetDialog
    private lateinit var sheet: BottomSheetChoiceBinding
    private val rows = mutableListOf<ItemChoiceOptionBinding>()

    fun show() {
        dialog = BottomSheetDialog(context)
        sheet = BottomSheetChoiceBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(sheet.root)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        sheet.choiceTitle.text = title
        if (!note.isNullOrEmpty()) {
            sheet.choiceNote.text = note
            sheet.choiceNote.visibility = View.VISIBLE
        }
        options.forEachIndexed { index, label ->
            val row = ItemChoiceOptionBinding.inflate(LayoutInflater.from(context), sheet.choiceOptions, false)
            row.optLabel.text = label
            row.root.setOnClickListener { choose(index) }
            sheet.choiceOptions.addView(row.root)
            rows.add(row)
        }
        if (timelineDays != null) {
            buildTimeline()
            sheet.choiceTimeline.visibility = View.VISIBLE
            sheet.choiceTimelineLabels.visibility = View.VISIBLE
            sheet.choiceCaption.visibility = View.VISIBLE
        }
        render()
        dialog.show()
    }

    private fun choose(index: Int) {
        if (index != selected) {
            selected = index
            render()
            onPick(index)
        }
        // تأخير قصير كي يرى المستخدم أن اختياره طُبِّق قبل إغلاق الورقة.
        sheet.root.postDelayed({ if (dialog.isShowing) dialog.dismiss() }, 280)
    }

    private fun render() {
        rows.forEachIndexed { i, row ->
            val on = i == selected
            row.root.setBackgroundResource(if (on) R.drawable.bg_home_sort_row_selected else R.drawable.bg_home_sort_row)
            row.optRadio.setBackgroundResource(if (on) R.drawable.bg_home_radio_on else R.drawable.bg_home_radio_off)
            row.optRadio.setImageResource(if (on) R.drawable.ic_ds_check else 0)
            row.root.isSelected = on
            // قارئ الشاشة: الخيار الحالي يُعلَن محدداً.
            row.root.contentDescription = row.optLabel.text
        }
        timelineDays?.let { days ->
            paintTimeline(days[selected])
            sheet.choiceCaption.text = captionFor?.invoke(selected).orEmpty()
        }
    }

    /** 7 خلايا للأيام + خلية الانتهاء؛ الخلايا المضاءة هي الفترة التي يصل فيها التنبيه. */
    private fun buildTimeline() {
        val bar = sheet.choiceTimeline
        bar.removeAllViews()
        repeat(TIMELINE_CELLS) { index ->
            val cell = View(context)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            if (index > 0) lp.marginStart = (3 * context.resources.displayMetrics.density).toInt()
            bar.addView(cell, lp)
        }
    }

    private fun paintTimeline(days: Int) {
        val bar = sheet.choiceTimeline
        val on = ContextCompat.getColor(context, R.color.home_lav)
        val off = ContextCompat.getColor(context, R.color.home_line)
        val expiry = ContextCompat.getColor(context, R.color.home_crim)
        val radius = 4 * context.resources.displayMetrics.density
        for (i in 0 until bar.childCount) {
            val lit = i >= TIMELINE_CELLS - 1 - days
            val color = if (i == TIMELINE_CELLS - 1) expiry else if (lit) on else off
            bar.getChildAt(i).background = android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = radius
            }
        }
    }

    private companion object {
        const val TIMELINE_CELLS = 8
    }
}
