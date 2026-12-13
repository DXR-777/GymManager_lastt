package com.gympro.manager.security

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * بوابة إخفاء الإيرادات (مفتاح "إخفاء الإيرادات" في إعدادات الأمان).
 *
 * الفكرة: صاحب النادي يفتح التطبيق برمزه ثم يسلّم الهاتف لموظف الاستقبال. حين يكون الإخفاء
 * مفعّلاً تُغطّى الإيرادات (بطاقة الرئيسية + شاشة الإيرادات كاملة) إلى أن يُدخل الرمز/البصمة
 * مرة أخرى. لا يشمل مبالغ العضو الواحد (سعر اشتراكه، دينه) لأن الموظف يحتاجها لتحصيل الدفع.
 *
 *  - الإخفاء فعّال فقط إذا كان قفل التطبيق مفعّلاً (لا معنى له بلا رمز يُطلب).
 *  - الإظهار مؤقت: يعود الإخفاء تلقائياً بعد [REVEAL_WINDOW_MS] أو عند مغادرة التطبيق.
 *  - التحقق يستخدم نفس [AppLockManager] (عدّاد المحاولات والإيقاف المؤقت نفسهما).
 */
object AmountsGate {

    private const val REVEAL_WINDOW_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val _hidden = MutableStateFlow(false)

    /** true = الإيرادات مغطّاة الآن. */
    val hidden: StateFlow<Boolean> = _hidden.asStateFlow()

    @Volatile private var wanted = false
    @Volatile private var revealed = false
    private val autoConceal = Runnable { conceal() }

    fun isHidden(): Boolean = _hidden.value

    /** يُستدعى من GymApplication كلما تغيّرت الإعدادات المحفوظة. */
    fun onSettingChanged(hideAmounts: Boolean) {
        wanted = hideAmounts
        if (!hideAmounts) revealed = false
        recompute()
    }

    /** يُعيد حساب الحالة (مثلاً بعد تفعيل/إيقاف قفل التطبيق). */
    fun refresh() = recompute()

    /** يعيد الإخفاء فوراً (مغادرة التطبيق، أو انتهاء مهلة الإظهار). */
    fun conceal() {
        revealed = false
        main.removeCallbacks(autoConceal)
        recompute()
    }

    private fun reveal() {
        revealed = true
        main.removeCallbacks(autoConceal)
        main.postDelayed(autoConceal, REVEAL_WINDOW_MS)
        recompute()
    }

    private fun recompute() {
        _hidden.value = wanted && AppLockManager.isEnabled() && !revealed
    }

    /** يطلب البصمة (إن كانت مفعّلة) وإلا الرمز، ثم يُظهر المبالغ مؤقتاً. */
    fun requestReveal(activity: FragmentActivity, onRevealed: (() -> Unit)? = null) {
        if (!_hidden.value) { onRevealed?.invoke(); return }
        val done: () -> Unit = { reveal(); onRevealed?.invoke() }
        if (AppLockManager.isBiometricEnabled() && AppLockManager.biometricAvailable(activity)) {
            AppLockUi.authenticate(
                activity = activity,
                title = activity.getString(R.string.amounts_reveal_title),
                subtitle = null,
                negativeText = activity.getString(R.string.lock_use_pin),
                onSuccess = done,
                onError = { showPinDialog(activity, done) }
            )
        } else {
            showPinDialog(activity, done)
        }
    }

    private fun showPinDialog(activity: FragmentActivity, onOk: () -> Unit) {
        fun px(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(6))
            gravity = Gravity.CENTER
            textSize = 24f
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            letterSpacing = 0.3f
        }
        val error = TextView(activity).apply {
            setTextColor(Color.parseColor("#FF6B6B"))
            textSize = 13f
            gravity = Gravity.CENTER
        }
        val body = TextView(activity).apply {
            text = activity.getString(R.string.amounts_reveal_message)
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            textSize = 14f
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(8), px(24), 0)
            addView(body)
            addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(12) })
            addView(error, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(8) })
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.amounts_reveal_title)
            .setView(container)
            .setNegativeButton(R.string.lock_cancel, null)
            .setPositiveButton(R.string.amounts_reveal_action, null) // يُربط يدوياً ليبقى الحوار مفتوحاً عند الخطأ
            .create()
        dialog.setOnShowListener {
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            input.requestFocus()
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                when (AppLockManager.verifyPin(input.text.toString())) {
                    AppLockManager.VerifyResult.SUCCESS -> { dialog.dismiss(); onOk() }
                    AppLockManager.VerifyResult.WRONG -> {
                        error.text = activity.getString(
                            R.string.lock_error_wrong, AppLockManager.attemptsLeftInRound().toString()
                        )
                        input.text.clear()
                    }
                    AppLockManager.VerifyResult.LOCKED_OUT -> {
                        error.text = activity.getString(
                            R.string.lock_lockout, PinPolicy.formatDuration(AppLockManager.remainingLockoutMs())
                        )
                        input.text.clear()
                    }
                    AppLockManager.VerifyResult.UNAVAILABLE -> {
                        error.text = activity.getString(R.string.amounts_reveal_unavailable)
                    }
                }
            }
        }
        dialog.show()
    }
}
