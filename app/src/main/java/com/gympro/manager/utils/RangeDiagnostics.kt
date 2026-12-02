package com.gympro.manager.utils

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.util.Log
import android.view.InflateException
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * تشخيص داخل التطبيق لأخطاء ورقة اختيار فترة الإيراد: بدل أن ينغلق التطبيق بلا تفسير، تُعرض نافذة
 * فيها المرحلة التي فشلت، وأصل الخطأ، وأول موضع في كود التطبيق، وتفسير مبسّط، والأثر الكامل للنسخ.
 * أداة مؤقتة لتشخيص مشكلة محددة؛ تُحذف مع استدعائها في RevenueFragment بعد حلّ المشكلة.
 */
object RangeDiagnostics {

    fun report(activity: Activity, stage: String, error: Throwable) {
        Log.e("RevenueRange", "فشل في مرحلة: $stage", error)
        val root = rootCause(error)
        val appFrame = firstAppFrame(root) ?: firstAppFrame(error)
        val text = buildString {
            appendLine("المرحلة التي فشلت: $stage")
            appendLine("نوع الخطأ: ${root.javaClass.name}")
            appendLine("الرسالة: ${root.message ?: "—"}")
            appendLine("أول موضع في كود التطبيق: ${appFrame ?: "—"}")
            appendLine("التشخيص: ${hintFor(error, root)}")
            appendLine()
            appendLine("—— الأثر الكامل ——")
            append(Log.getStackTraceString(error))
        }
        val tv = TextView(activity).apply {
            this.text = text.take(6000)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(40, 20, 40, 20)
        }
        AlertDialog.Builder(activity)
            .setTitle("تشخيص: ورقة اختيار الفترة")
            .setView(ScrollView(activity).apply { addView(tv) })
            .setPositiveButton("نسخ") { _, _ ->
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("range-diagnostics", text))
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun rootCause(t: Throwable): Throwable {
        var c = t
        var guard = 0
        while (c.cause != null && c.cause !== c && guard++ < 20) c = c.cause!!
        return c
    }

    private fun firstAppFrame(t: Throwable): String? =
        t.stackTrace.firstOrNull { it.className.startsWith("com.gympro.manager") }
            ?.let { "${it.className.substringAfterLast('.')}.${it.methodName} (${it.fileName}:${it.lineNumber})" }

    private fun hintFor(top: Throwable, root: Throwable): String {
        val msg = (root.message ?: "").lowercase()
        return when {
            top is InflateException || root is InflateException ->
                "خطأ أثناء تضخيم ملف layout. ابحث في الأثر عن «Binary XML file line» وعن «Caused by» لمعرفة العنصر."
            root is Resources.NotFoundException ->
                "مورد (drawable أو color أو font أو string) غير موجود أو غير صالح في هذا الجهاز أو الثيم."
            root is StackOverflowError ->
                "تكرار لا نهائي (دالة تستدعي نفسها أو واجهتان تقيسان بعضهما). انظر أول موضع في كود التطبيق."
            root is NullPointerException ->
                "قيمة فارغة: غالباً findViewById أعاد null، أو مورد (مثل الخط) لم يُحمَّل."
            root is ClassCastException ->
                "تحويل نوع خاطئ: عنصر في الـ layout نوعه غير النوع المتوقع في الكود."
            root is IndexOutOfBoundsException || root is ArrayIndexOutOfBoundsException ->
                "فهرس خارج المدى: غالباً في حساب خلايا التقويم أو مصفوفة الأسماء."
            root is IllegalStateException && "theme" in msg ->
                "الثيم غير مناسب: عنصر يحتاج ثيم AppCompat/Material."
            root is IllegalArgumentException ->
                "قيمة غير صالحة تُمرَّر لدالة؛ اقرأ الرسالة أعلاه."
            root is UnsupportedOperationException || root is NoSuchMethodError || root is NoClassDefFoundError ->
                "دالة أو صنف غير متوفر في هذه النسخة من المكتبة/الأندرويد."
            else -> "لم يُعرف النمط تلقائياً؛ أرسل هذا التقرير كاملاً للتحليل."
        }
    }
}
