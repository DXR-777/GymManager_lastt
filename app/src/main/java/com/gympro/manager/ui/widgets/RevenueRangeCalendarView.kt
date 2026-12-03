package com.gympro.manager.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.gympro.manager.R
import com.gympro.manager.utils.DateUtils
import java.util.Calendar

/**
 * تقويم شهري لاختيار نطاق تواريخ (ورقة اختيار فترة الإيراد — تصميم ب).
 *
 * لماذا View مخصّص بدل MaterialDatePicker: (1) أرقام غربية دائماً مهما كانت لغة الجهاز، (2) نفس
 * هوية الشاشة الزجاجية، (3) يعيش داخل الورقة بلا نافذة ثانية، (4) يعمل بالتقويم المحلي مباشرة
 * فلا حاجة لتحويل UTC (مصدر إزاحة اليوم في الحل القديم).
 *
 * المنطق: أول لمسة = بداية، ثانية بعدها (أو في نفس اليوم) = نهاية، لمسة بعد اكتمال النطاق أو
 * لمسة يوم أسبق من البداية = بداية جديدة. الأيام المستقبلية معطّلة. الأسبوع يبدأ بالأحد،
 * والعمود الأول عند اليمين (RTL).
 *
 * إمكانية الوصول: ExploreByTouchHelper يعرض كل يوم عنصراً مستقلاً لـ TalkBack.
 */
class RevenueRangeCalendarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onRangeChanged(startMillis: Long?, endMillis: Long?)
        fun onMonthChanged(monthStartMillis: Long)
    }

    var listener: Listener? = null

    private var year: Int = Calendar.getInstance().get(Calendar.YEAR)
    private var month: Int = Calendar.getInstance().get(Calendar.MONTH) // 0-11
    private var startKey: Int? = null
    private var endKey: Int? = null
    private var firstOffset = 0
    private var daysInMonth = 30

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val ink = ContextCompat.getColor(context, R.color.home_ink)
    private val mute = ContextCompat.getColor(context, R.color.home_mute)
    private val crim = ContextCompat.getColor(context, R.color.home_crim)
    private val vio = ContextCompat.getColor(context, R.color.home_vio)
    private val bandColor = ContextCompat.getColor(context, R.color.rev_range_fill)
    // الخطوط قابلة للتنزيل (Google Fonts): getFont المتزامن يرمي NotFoundException إن لم تكن محمّلة،
    // فنطلبها بـ callback ونبقى على الخط الافتراضي حتى تصل (نفس نمط RevenueBarsView).
    private var fontMedium: Typeface? = null
    private var fontBold: Typeface? = null

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bandColor }
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = mute
    }

    private val labelH get() = dp(26f)
    private val rowH get() = dp(38f)
    private val weekLabels = arrayOf("أحد", "إثنين", "ثلاثاء", "أربعاء", "خميس", "جمعة", "سبت")

    private val helper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = dayAt(x, y) ?: ExploreByTouchHelper.INVALID_ID

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            for (d in 1..daysInMonth) ids.add(d)
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val key = keyOf(year, month, id)
            val state = when {
                key > todayKey() -> context.getString(R.string.rev_range_a11y_off)
                key == startKey -> context.getString(R.string.rev_range_a11y_start)
                key == endKey -> context.getString(R.string.rev_range_a11y_end)
                startKey != null && endKey != null && key > startKey!! && key < endKey!! ->
                    context.getString(R.string.rev_range_a11y_in)
                else -> ""
            }
            node.contentDescription = (DateUtils.formatDate(millisOf(key)) + " " + state).trim()
            node.setBoundsInParent(cellRect(id))
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            node.isEnabled = key <= todayKey()
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                onDayTapped(id)
                return true
            }
            return false
        }
    }

    private fun loadFont(res: Int, onReady: (Typeface) -> Unit) {
        try {
            ResourcesCompat.getFont(context, res, object : ResourcesCompat.FontCallback() {
                override fun onFontRetrieved(typeface: Typeface) {
                    onReady(typeface)
                    invalidate()
                }

                override fun onFontRetrievalFailed(reason: Int) {}
            }, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
            // نبقى على الخط الافتراضي
        }
    }

    init {
        loadFont(R.font.cairo_medium) { fontMedium = it }
        loadFont(R.font.cairo_bold) { fontBold = it }
        recomputeMonth()
        isClickable = true
        androidx.core.view.ViewCompat.setAccessibilityDelegate(this, helper)
    }

    // ---------- واجهة عامة ----------

    val rangeStartMillis: Long? get() = startKey?.let { millisOf(it) }
    val rangeEndMillis: Long? get() = endKey?.let { millisOf(it) }

    /** منتصف ليل أول يوم من الشهر المعروض. */
    val monthStartMillis: Long get() = millisOf(keyOf(year, month, 1))

    /** لا ننتقل لشهر مستقبلي. */
    val canGoNext: Boolean
        get() {
            val c = Calendar.getInstance()
            return year < c.get(Calendar.YEAR) || (year == c.get(Calendar.YEAR) && month < c.get(Calendar.MONTH))
        }

    fun setRange(start: Long?, end: Long?, showMonthOf: Long? = null) {
        startKey = start?.let { keyOfMillis(it) }
        endKey = end?.let { keyOfMillis(it) }
        if (showMonthOf != null) {
            val c = Calendar.getInstance().apply { timeInMillis = showMonthOf }
            year = c.get(Calendar.YEAR)
            month = c.get(Calendar.MONTH)
            recomputeMonth()
            listener?.onMonthChanged(monthStartMillis)
        }
        changed()
    }

    fun showPreviousMonth() = shiftMonth(-1)

    fun showNextMonth() {
        if (canGoNext) shiftMonth(1)
    }

    // ---------- الحالة ----------

    private fun shiftMonth(delta: Int) {
        val c = Calendar.getInstance().apply { clear(); set(year, month, 1); add(Calendar.MONTH, delta) }
        year = c.get(Calendar.YEAR)
        month = c.get(Calendar.MONTH)
        recomputeMonth()
        listener?.onMonthChanged(monthStartMillis)
        changed()
    }

    private fun changed() {
        invalidate()
        helper.invalidateRoot()
        listener?.onRangeChanged(rangeStartMillis, rangeEndMillis)
    }

    private fun recomputeMonth() {
        val c = Calendar.getInstance().apply { clear(); set(year, month, 1) }
        firstOffset = c.get(Calendar.DAY_OF_WEEK) - 1 // الأحد = 0
        daysInMonth = c.getActualMaximum(Calendar.DAY_OF_MONTH)
    }

    private fun onDayTapped(day: Int) {
        val key = keyOf(year, month, day)
        if (key > todayKey()) return
        val s = startKey
        val e = endKey
        if (s == null || e != null || key < s) {
            startKey = key
            endKey = null
        } else {
            endKey = key
        }
        changed()
    }

    // ---------- مفاتيح الأيام (yyyymmdd) ----------

    private fun keyOf(y: Int, m: Int, d: Int) = y * 10000 + (m + 1) * 100 + d

    private fun keyOfMillis(millis: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        return keyOf(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
    }

    private fun todayKey() = keyOfMillis(System.currentTimeMillis())

    private fun millisOf(key: Int): Long {
        val c = Calendar.getInstance()
        c.clear()
        c.set(key / 10000, (key / 100) % 100 - 1, key % 100)
        return c.timeInMillis
    }

    // ---------- الهندسة ----------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (labelH + rowH * 6).toInt()
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(h, heightMeasureSpec)
        )
    }

    private fun cellW() = width / 7f

    /** مركز الخلية: العمود 0 عند اليمين. */
    private fun cellCenterX(col: Int) = width - (col + 0.5f) * cellW()
    private fun cellCenterY(row: Int) = labelH + (row + 0.5f) * rowH

    private fun cellRect(day: Int): Rect {
        val i = firstOffset + day - 1
        val cx = cellCenterX(i % 7)
        val cy = cellCenterY(i / 7)
        return Rect(
            (cx - cellW() / 2).toInt(), (cy - rowH / 2).toInt(),
            (cx + cellW() / 2).toInt(), (cy + rowH / 2).toInt()
        )
    }

    private fun dayAt(x: Float, y: Float): Int? {
        if (y < labelH || x < 0 || x > width) return null
        val row = ((y - labelH) / rowH).toInt()
        val col = ((width - x) / cellW()).toInt().coerceIn(0, 6)
        val day = row * 7 + col - firstOffset + 1
        return if (day in 1..daysInMonth) day else null
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        helper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                dayAt(event.x, event.y)?.let {
                    performClick()
                    onDayTapped(it)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    // ---------- الرسم ----------

    private fun baseline(cy: Float, p: Paint): Float = cy - (p.fontMetrics.ascent + p.fontMetrics.descent) / 2f

    override fun onDraw(canvas: Canvas) {
        val cw = cellW()
        val today = todayKey()

        // أسماء الأيام
        textPaint.typeface = fontMedium
        textPaint.textSize = dp(11f)
        textPaint.color = mute
        for (c in 0..6) {
            canvas.drawText(weekLabels[c], cellCenterX(c), baseline(labelH / 2f, textPaint), textPaint)
        }

        val bandHalf = dp(18f)
        val radius = dp(18f)
        val s = startKey
        val e = endKey
        for (day in 1..daysInMonth) {
            val i = firstOffset + day - 1
            val cx = cellCenterX(i % 7)
            val cy = cellCenterY(i / 7)
            val key = keyOf(year, month, day)
            val isStart = key == s
            val isEnd = key == e
            val range = s != null && e != null && e > s

            // شريط النطاق: النهاية الأحدث على اليسار (RTL)
            if (range) {
                val left = cx - cw / 2
                val right = cx + cw / 2
                when {
                    key > s!! && key < e!! -> canvas.drawRect(left, cy - bandHalf, right, cy + bandHalf, bandPaint)
                    isStart -> canvas.drawRect(left, cy - bandHalf, cx, cy + bandHalf, bandPaint)
                    isEnd -> canvas.drawRect(cx, cy - bandHalf, right, cy + bandHalf, bandPaint)
                }
            }

            val selected = isStart || isEnd
            if (selected) {
                circlePaint.shader = LinearGradient(cx - radius, cy - radius, cx + radius, cy + radius, crim, vio, Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, radius, circlePaint)
                circlePaint.shader = null
            } else if (key == today) {
                canvas.drawCircle(cx, cy, radius - dp(1f), ringPaint)
            }

            val disabled = key > today
            textPaint.typeface = if (selected) fontBold else fontMedium
            textPaint.textSize = dp(14f)
            textPaint.color = if (selected) Color.WHITE else ink
            textPaint.alpha = if (disabled) 80 else 255
            canvas.drawText(day.toString(), cx, baseline(cy, textPaint), textPaint)
            textPaint.alpha = 255
        }
    }
}
