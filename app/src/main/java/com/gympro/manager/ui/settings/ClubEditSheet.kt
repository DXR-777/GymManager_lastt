package com.gympro.manager.ui.settings

import android.content.Context
import android.graphics.BitmapFactory
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.R
import com.gympro.manager.databinding.BottomSheetClubEditBinding
import com.gympro.manager.utils.limitDecimalPlaces
import com.gympro.manager.utils.toSafeMoneyOrNull
import java.io.File

/** قيم بطاقة النادي كما تُكتب في الحقول (نصوصاً)، تُقارَن للكشف عن وجود تعديل غير محفوظ. */
data class ClubValues(
    val name: String,
    val currency: String,
    val daily: String,
    val weekly: String,
    val monthly: String
)

/**
 * ورقة «بيانات النادي»: الاسم والعملة والأسعار والصورة في مكان واحد، تُحفظ كلها بزر «حفظ التغييرات» فقط.
 * لا يُكتب أي سعر أو اسم أثناء الكتابة (تفادياً لحفظ قيمة ناقصة أثناء الإدخال)؛ أما الصورة فتُطبَّق فور اختيارها.
 * ما دام هناك تعديل غير محفوظ لا تُغلق الورقة بالسحب أو الضغط خارجها؛ زر الإغلاق يسأل عن التجاهل.
 */
class ClubEditSheet(
    private val context: Context,
    /** العملات الجاهزة: الرمز + مورد اسمها (نفس القائمة المستعملة في الإعداد الأولي). */
    private val currencies: List<Pair<String, Int>>,
    private val initial: ClubValues,
    private val photoFile: () -> File,
    private val onPickPhoto: () -> Unit,
    private val onRemovePhoto: () -> Unit,
    private val onSave: (ClubValues) -> Unit,
    private val onClosed: () -> Unit
) {
    enum class Field { NAME, CURRENCY, DAILY, WEEKLY, MONTHLY }

    private lateinit var dialog: BottomSheetDialog
    private lateinit var b: BottomSheetClubEditBinding
    private val touched = mutableSetOf<EditText>()
    private val chips = mutableMapOf<String, Chip>()
    private var otherChip: Chip? = null
    private var loading = true

    fun show(focus: Field?) {
        dialog = BottomSheetDialog(context)
        b = BottomSheetClubEditBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(b.root)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.setOnDismissListener { onClosed() }

        b.clubName.setText(initial.name)
        listOf(b.clubPriceDaily, b.clubPriceWeekly, b.clubPriceMonthly).forEach { it.limitDecimalPlaces(2) }
        b.clubName.filters = arrayOf(InputFilter.LengthFilter(60))
        b.clubPriceDaily.setText(initial.daily)
        b.clubPriceWeekly.setText(initial.weekly)
        b.clubPriceMonthly.setText(initial.monthly)
        buildCurrencyChips()
        showCurrency()
        b.clubCurrencySelect.setOnClickListener { anchor ->
            val menu = android.widget.PopupMenu(context, anchor)
            val all = chips.values.toList() + listOfNotNull(otherChip)
            all.forEachIndexed { i, chip -> menu.menu.add(0, i, i, chip.text) }
            menu.setOnMenuItemClickListener { all[it.itemId].isChecked = true; true }
            menu.show()
        }
        b.clubPhotoChange.background = null
        b.clubPhotoChange.setTextColor(androidx.core.content.ContextCompat.getColor(b.root.context, R.color.club_photo_link))

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) = Unit
            override fun onTextChanged(s: CharSequence?, st: Int, bf: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                refresh()
            }
        }
        listOf(b.clubName, b.clubCurrencyCustom, b.clubPriceDaily, b.clubPriceWeekly, b.clubPriceMonthly).forEach { et ->
            et.addTextChangedListener(watcher)
            et.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus && !loading) { touched.add(et); refresh() } }
        }

        b.clubClose.setOnClickListener { requestClose() }
        b.clubSave.setOnClickListener { trySave() }
        b.clubAvatar.setOnClickListener { onPickPhoto() }
        b.clubPhotoChange.setOnClickListener { onPickPhoto() }
        b.clubPhotoRemove.setOnClickListener { onRemovePhoto() }
        refreshPhoto()

        loading = false
        refresh()
        dialog.show()
        when (focus) {
            Field.NAME -> b.clubName.requestFocus()
            Field.DAILY -> b.clubPriceDaily.requestFocus()
            Field.WEEKLY -> b.clubPriceWeekly.requestFocus()
            Field.MONTHLY -> b.clubPriceMonthly.requestFocus()
            Field.CURRENCY -> b.clubCurrencyChips.requestFocus()
            null -> Unit
        }
    }

    /** إغلاق فوري (عند تدمير الشاشة) دون سؤال التجاهل. */
    fun dismiss() {
        if (::dialog.isInitialized && dialog.isShowing) {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }

    /** يُستدعى بعد تغيّر صورة النادي (اختيار أو إزالة) لتحديث المعاينة وأزرارها. */
    fun refreshPhoto() {
        if (!::b.isInitialized) return
        val file = photoFile()
        val has = file.exists()
        if (has) {
            b.clubAvatar.scaleType = ImageView.ScaleType.CENTER_CROP
            b.clubAvatar.setImageBitmap(BitmapFactory.decodeFile(file.path))
        } else {
            b.clubAvatar.scaleType = ImageView.ScaleType.CENTER_INSIDE
            b.clubAvatar.setImageResource(R.drawable.ic_st5_dumbbell)
        }
        b.clubPhotoChange.setText(if (has) R.string.st3_photo_change else R.string.st3_photo_add)
        b.clubPhotoRemove.visibility = if (has) View.VISIBLE else View.GONE
    }

    // ───────────────────────────── العملة ─────────────────────────────

    private fun showCurrency() {
        val chosen = chips.entries.firstOrNull { it.value.isChecked }
        b.clubCurrencySelect.text = if (chosen != null) {
            "${chosen.key}   ${chosen.value.text.toString().substringBefore(" —")}"
        } else otherChip?.text
    }

    private fun buildCurrencyChips() {
        currencies.forEach { (symbol, nameRes) ->
            val chip = newChip(context.getString(nameRes), symbol)
            chips[symbol] = chip
        }
        otherChip = newChip(context.getString(R.string.st3_currency_other), null)
        val known = currencies.map { it.first }
        val current = initial.currency
        if (current in known) {
            chips[current]?.isChecked = true
        } else {
            otherChip?.isChecked = true
            b.clubCurrencyCustom.setText(current)
            b.clubCurrencyCustom.visibility = View.VISIBLE
        }
        b.clubCurrencyChips.setOnCheckedStateChangeListener { _, _ ->
            val other = otherChip?.isChecked == true
            showCurrency()
            b.clubCurrencyCustom.visibility = if (other) View.VISIBLE else View.GONE
            if (other && b.clubCurrencyCustom.text.isNullOrBlank()) b.clubCurrencyCustom.requestFocus()
            if (!loading) refresh()
        }
    }

    private fun newChip(text: String, symbol: String?): Chip {
        val chip = Chip(context).apply {
            id = View.generateViewId()
            this.text = text
            isCheckable = true
            isCheckedIconVisible = false
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.home_ink))
            chipBackgroundColor = androidx.core.content.ContextCompat.getColorStateList(context, R.color.st2_theme_bg)
            chipStrokeColor = androidx.core.content.ContextCompat.getColorStateList(context, R.color.home_lav)
            chipStrokeWidth = context.resources.displayMetrics.density
            tag = symbol
        }
        b.clubCurrencyChips.addView(chip)
        return chip
    }

    private fun currentCurrency(): String {
        if (otherChip?.isChecked == true) return b.clubCurrencyCustom.text?.toString()?.trim().orEmpty()
        return chips.entries.firstOrNull { it.value.isChecked }?.key ?: initial.currency
    }

    // ───────────────────────────── التحقق والحالة ─────────────────────────────

    private fun current() = ClubValues(
        name = b.clubName.text?.toString()?.trim().orEmpty(),
        currency = currentCurrency(),
        daily = b.clubPriceDaily.text?.toString()?.trim().orEmpty(),
        weekly = b.clubPriceWeekly.text?.toString()?.trim().orEmpty(),
        monthly = b.clubPriceMonthly.text?.toString()?.trim().orEmpty()
    )

    private fun isDirty() = current() != initial.copy(
        name = initial.name.trim(), currency = initial.currency.trim(),
        daily = initial.daily.trim(), weekly = initial.weekly.trim(), monthly = initial.monthly.trim()
    )

    private fun priceError(text: String): Int? {
        val v = text.toSafeMoneyOrNull()
        return when {
            v == null -> R.string.setup_error_price_field
            v <= 0 -> R.string.setup_error_price_must_be_positive
            else -> null
        }
    }

    /** يحدّث رسائل الخطأ (للحقول التي لمسها المستخدم أو بعد محاولة حفظ) وحالة زر الحفظ وإمكانية الإغلاق. */
    private fun refresh(showAll: Boolean = false) {
        val v = current()
        fun show(et: EditText) = showAll || et in touched

        val nameErr = v.name.isEmpty()
        b.clubNameErr.text = context.getString(R.string.setup_error_gym_name)
        b.clubNameErr.visibility = if (nameErr && show(b.clubName)) View.VISIBLE else View.GONE

        val curErr = v.currency.isEmpty()
        b.clubCurrencyErr.visibility =
            if (curErr && otherChip?.isChecked == true && show(b.clubCurrencyCustom)) View.VISIBLE else View.GONE

        val dailyErr = priceError(v.daily)
        val weeklyErr = priceError(v.weekly)
        val monthlyErr = priceError(v.monthly)
        val shownPriceErr = listOf(
            dailyErr.takeIf { show(b.clubPriceDaily) },
            weeklyErr.takeIf { show(b.clubPriceWeekly) },
            monthlyErr.takeIf { show(b.clubPriceMonthly) }
        ).firstOrNull { it != null }
        if (shownPriceErr != null) {
            b.clubPriceErr.text = context.getString(shownPriceErr)
            b.clubPriceErr.visibility = View.VISIBLE
        } else {
            b.clubPriceErr.visibility = View.GONE
        }
        b.clubPricesLabel.text = context.getString(
            R.string.st3_prices_label, v.currency.ifEmpty { "—" }
        )

        val valid = !nameErr && !curErr && dailyErr == null && weeklyErr == null && monthlyErr == null
        val dirty = isDirty()
        b.clubSave.isEnabled = dirty && valid
        b.clubSave.alpha = if (dirty && valid) 1f else 0.45f
        // أثناء وجود تعديل غير محفوظ: لا إغلاق بالسحب أو بالضغط خارج الورقة (يمنع ضياع ما كُتب).
        dialog.setCancelable(!dirty)
        dialog.setCanceledOnTouchOutside(!dirty)
    }

    private fun trySave() {
        refresh(showAll = true)
        if (!b.clubSave.isEnabled) return
        val values = current()
        dialog.setCancelable(true)
        dialog.dismiss()
        onSave(values)
    }

    private fun requestClose() {
        if (!isDirty()) {
            dialog.dismiss()
            return
        }
        com.gympro.manager.ui.St5Dialog(context)
            .icon(R.drawable.ic_st5_warn_tri, com.gympro.manager.ui.St5Dialog.Tone.WARNING)
            .title(R.string.st3_discard_title)
            .message(R.string.st3_discard_message)
            .primary(R.string.st3_discard_keep)
            .secondary(R.string.st3_discard_confirm) {
                dialog.setCancelable(true)
                dialog.dismiss()
            }
            .show()
    }
}
