package com.gympro.manager.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.gympro.manager.data.local.entities.GymSettingsEntity
import com.gympro.manager.data.local.entities.MemberEntity
import com.gympro.manager.data.local.entities.PaymentEntity
import com.gympro.manager.data.local.entities.SubscriptionEntity
import com.gympro.manager.data.repository.GymRepository
import com.gympro.manager.model.PaymentMethod
import com.gympro.manager.model.SubscriptionType
import com.gympro.manager.model.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * نسخ احتياطي واستعادة كاملة لبيانات التطبيق بصيغة JSON قابلة للقراءة والمشاركة.
 *
 * ملاحظة: بيانات Room (SQLite) لا تُفقد أبداً عند إغلاق التطبيق أو إعادة تشغيل
 * الهاتف بشكل طبيعي؛ هذه الميزة هي طبقة حماية إضافية تحفظ نسخة خارجية يمكن
 * مشاركتها (واتساب، بريد، تخزين سحابي) لاستخدامها عند تغيير الهاتف أو حذف التطبيق.
 */
object BackupManager {

    private const val BACKUP_FOLDER = "GymManagerBackup"

    /** ملف صورة النادي المحفوظة من الإعدادات (نفسه الذي تقرؤه SettingsPagesController وDashboardFragment). */
    private const val GYM_PHOTO_FILE = "gym_photo.jpg"

    /** صورة النادي مصغّرة أصلاً (≤512px) فحجمها صغير؛ تُضمَّن في النسخة كي لا تضيع مع الاستعادة. */
    private fun gymPhotoToBase64(context: Context): String? {
        val file = File(context.filesDir, GYM_PHOTO_FILE)
        if (!file.exists()) return null
        return runCatching {
            android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
        }.getOrNull()
    }

    /**
     * يكتب صورة النادي المستعادة عبر ملف مؤقت ثم إعادة تسمية (فلا يبقى ملف نصف مكتوب).
     * فشلها لا يُفشل الاستعادة كلها: الصورة تفصيل ثانوي والبيانات أهم. نسخة بلا صورة تُبقي الحالية كما هي.
     */
    private fun restoreGymPhoto(context: Context, base64: String?) {
        if (base64.isNullOrEmpty()) return
        runCatching {
            val bytes = android.util.Base64.decode(base64, android.util.Base64.NO_WRAP)
            val temp = File(context.filesDir, "gym_photo.restore.tmp")
            temp.writeBytes(bytes)
            check(temp.renameTo(File(context.filesDir, GYM_PHOTO_FILE))) { "تعذّر استبدال صورة النادي" }
        }
    }

    internal class ParsedBackup(
        val createdAt: Long?,
        val members: List<MemberEntity>,
        val subscriptions: List<SubscriptionEntity>,
        val settings: GymSettingsEntity,
        val gymPhoto: String?,
        /** null = نسخة قديمة بلا دفتر دفعات (يُبنى عند الاستعادة من حالة الاشتراكات). */
        val payments: List<PaymentEntity>?
    )

    private fun backupDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(null), BACKUP_FOLDER)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /**
     * البند 26: لم يكن هناك أي طريقة لمعرفة تقدّم النسخ الاحتياطي الفعلي — فقط
     * مؤشر دوّار عام. [onProgress] اختياري (لا يكسر أي استدعاء قديم بلا Callback)،
     * يُستدعى دورياً أثناء تسلسل الأعضاء/الاشتراكات (الحلقتان اللتان يتناسب زمنهما
     * فعلياً مع حجم البيانات) بعدد العناصر المعالَجة من الإجمالي، بحيث تُبنى نسبة
     * مئوية حقيقية على الواجهة بدل تخمين. يُستدعى على Dispatchers.Main كي يستدعي
     * المستدعي (SettingsFragment) تحديث الواجهة مباشرة بأمان دون withContext إضافي.
     */
    suspend fun createBackupFile(
        context: Context,
        repository: GymRepository,
        password: CharArray? = null,
        onProgress: (suspend (processed: Int, total: Int) -> Unit)? = null
    ): File =
        withContext(Dispatchers.IO) {
            val json = buildBackupJson(context, repository, onProgress)

            val timestamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(System.currentTimeMillis())
            // بكلمة مرور → ملف مشفّر .gymbak (AES-256-GCM)؛ بدونها → JSON نصي صريح كما قبل.
            // النسخة تحتوي أسماء وهواتف العملاء، فالتشفير هو الخيار الموصى به في الواجهة.
            val plain = json.toString(2).toByteArray(Charsets.UTF_8)
            val file = if (password != null) {
                File(backupDir(context), "gym_backup_$timestamp.gymbak").also {
                    it.writeBytes(BackupCrypto.encrypt(plain, password))
                }
            } else {
                File(backupDir(context), "gym_backup_$timestamp.json").also { it.writeBytes(plain) }
            }
            password?.fill('\u0000')
            BackupPrefs.markBackupDone(context, encrypted = password != null)
            if (password != null) purgePlainBackups(context)
            file
        }

    /**
     * يبني نسخة كاملة من البيانات الحالية كـ JSON — مصدر واحد تستخدمه النسخة الاحتياطية العادية
     * ونسخة الأمان قبل الاستعادة، فلا يختلف محتوى إحداهما عن الأخرى مستقبلاً.
     */
    private suspend fun buildBackupJson(
        context: Context,
        repository: GymRepository,
        onProgress: (suspend (processed: Int, total: Int) -> Unit)? = null
    ): JSONObject {
        val members = repository.getAllMembersRaw()
        val subscriptions = repository.getAllSubscriptionsRaw()
        val settings = repository.getSettingsOnce()
        val payments = repository.getAllPaymentsRaw()
        val total = (members.size + subscriptions.size).coerceAtLeast(1)
        var processed = 0
        // يُبلَّغ كل 20 عنصراً أو عند آخر عنصر فقط (لا عند كل عنصر) — تحديث الواجهة
        // مئات المرات في الثانية لمليون عنصر مبالغة تُبطئ العملية نفسها بلا فائدة
        // مرئية؛ 20 عنصراً كافية لإحساس سلس بالتقدّم حتى مع آلاف الأعضاء.
        suspend fun tick() {
            processed++
            if (onProgress != null && (processed % 20 == 0 || processed == total)) {
                withContext(Dispatchers.Main) { onProgress(processed, total) }
            }
        }

        val json = JSONObject().apply {
            put("backupVersion", 1)
            put("createdAt", System.currentTimeMillis())
            put("settings", settingsToJson(settings))
            gymPhotoToBase64(context)?.let { put("gymPhoto", it) }
            put("members", JSONArray().apply { members.forEach { put(memberToJson(it)); tick() } })
            put("subscriptions", JSONArray().apply { subscriptions.forEach { put(subscriptionToJson(it)); tick() } })
            // دفتر الدفعات: لازم كي لا تتبدّل تواريخ تحصيل الدفعات الجزئية (فتتشوّه تقارير الأشهر) عند الاستعادة.
            put("payments", JSONArray().apply { payments.forEach { put(paymentToJson(it)) } })
        }
        return json
    }

    fun purgePlainBackups(context: Context, olderThanMs: Long = 0L) {
        val cutoff = System.currentTimeMillis() - olderThanMs
        backupDir(context).listFiles { f ->
            f.isFile && f.name.startsWith("gym_backup_") && f.extension.equals("json", ignoreCase = true)
        }?.forEach { if (it.lastModified() <= cutoff) it.delete() }
    }

    fun shareBackupFile(context: Context, file: File) = shareFile(
        context,
        file,
        if (file.extension.equals("gymbak", ignoreCase = true)) "application/octet-stream" else "application/json"
    )

    /** تنسيق حجم ملف مقروء للبشر (بايت/كيلوبايت/ميغابايت) — راجع البند 26: كان
     *  حجم الملف الناتج غير معروض إطلاقاً أثناء أو بعد النسخ الاحتياطي/الاستعادة.
     *  البند 6: Locale.US صريحة في استدعاءي format() أدناه — نفس Locale.US المستخدمة
     *  بالفعل لتنسيق اسم الملف بـ SimpleDateFormat في هذا الملف تحديداً (انظر أسفل)؛
     *  بدونها هنا أيضاً كانت الأرقام عرضة لنفس مشكلة locale الجهاز الافتراضي. */
    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes بايت"
        bytes < 1024 * 1024 -> "%.1f كيلوبايت".format(Locale.US, bytes / 1024.0)
        else -> "%.2f ميغابايت".format(Locale.US, bytes / (1024.0 * 1024.0))
    }

    fun shareFile(context: Context, file: File, mimeType: String) {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, null))
    }

    /** ملخّص نسخة احتياطية قبل تطبيقها — يُعرض للمستخدم ليتأكد أنها النسخة المقصودة. لا يمسّ أي بيانات. */
    class BackupPreview internal constructor(
        /** وقت إنشاء النسخة، أو null لنسخة قديمة بلا هذا الحقل. */
        val createdAt: Long?,
        val memberCount: Int,
        val subscriptionCount: Int,
        internal val parsed: ParsedBackup
    )

    /**
     * يقرأ النسخة ويتحقق منها (فك التشفير + التحليل الكامل) دون تطبيقها. أي ملف تالف أو كلمة مرور
     * خاطئة تفشل هنا، قبل أن يُمسّ شيء من البيانات الحالية.
     * @throws BackupPasswordRequiredException الملف مشفّر ولم تُمرَّر [password]
     * @throws BackupWrongPasswordException كلمة المرور خاطئة أو الملف تالف
     * النسخ القديمة (JSON نصي) تُقرأ كما كانت دون كلمة مرور.
     */
    suspend fun previewBackup(
        context: Context,
        uri: Uri,
        password: CharArray? = null,
        onProgress: (suspend (processed: Int, total: Int) -> Unit)? = null
    ): BackupPreview = withContext(Dispatchers.IO) {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("لا يمكن قراءة الملف")
        val text = if (BackupCrypto.isEncrypted(raw)) {
            if (password == null) throw BackupPasswordRequiredException()
            try {
                String(BackupCrypto.decrypt(raw, password), Charsets.UTF_8)
            } finally {
                password.fill('\u0000')
            }
        } else {
            String(raw, Charsets.UTF_8)
        }
        previewOf(parseBackupText(text, onProgress))
    }

    private fun previewOf(parsed: ParsedBackup) = BackupPreview(
        createdAt = parsed.createdAt,
        memberCount = parsed.members.size,
        subscriptionCount = parsed.subscriptions.size,
        parsed = parsed
    )

    /** يستبدل بيانات التطبيق بمحتوى [preview] (معاملة واحدة). استدعِ [saveSafetyCopy] قبلها دائماً. */
    suspend fun applyBackup(context: Context, repository: GymRepository, preview: BackupPreview) {
        val parsed = preview.parsed
        repository.restoreAll(parsed.members, parsed.subscriptions, parsed.settings, parsed.payments)
        withContext(Dispatchers.IO) { restoreGymPhoto(context, parsed.gymPhoto) }
    }

    /** مسار موحّد قديم: معاينة ثم تطبيق مباشرة (بلا تأكيد). الواجهة تستعمل previewBackup/applyBackup. */
    suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        repository: GymRepository,
        password: CharArray? = null,
        onProgress: (suspend (processed: Int, total: Int) -> Unit)? = null
    ) = applyBackup(context, repository, previewBackup(context, uri, password, onProgress))

    private suspend fun parseBackupText(
        text: String,
        onProgress: (suspend (processed: Int, total: Int) -> Unit)?
    ): ParsedBackup {
        val json = JSONObject(text)

        val settings = jsonToSettings(json.getJSONObject("settings"))
        val membersArray = json.getJSONArray("members")
        val subsArray = json.getJSONArray("subscriptions")
        val total = (membersArray.length() + subsArray.length()).coerceAtLeast(1)
        var processed = 0
        suspend fun tick() {
            processed++
            if (onProgress != null && (processed % 20 == 0 || processed == total)) {
                withContext(Dispatchers.Main) { onProgress(processed, total) }
            }
        }

        val members = mutableListOf<MemberEntity>()
        for (i in 0 until membersArray.length()) { members.add(jsonToMember(membersArray.getJSONObject(i))); tick() }

        val subscriptions = mutableListOf<SubscriptionEntity>()
        for (i in 0 until subsArray.length()) { subscriptions.add(jsonToSubscription(subsArray.getJSONObject(i))); tick() }

        val paymentsArray = json.optJSONArray("payments")
        val payments = paymentsArray?.let { arr -> (0 until arr.length()).map { jsonToPayment(arr.getJSONObject(it)) } }
        return ParsedBackup(
            createdAt = if (json.has("createdAt") && !json.isNull("createdAt")) json.optLong("createdAt") else null,
            members = members, subscriptions = subscriptions, settings = settings,
            gymPhoto = json.optString("gymPhoto", "").takeIf { it.isNotEmpty() },
            payments = payments
        )
    }

    // ---------------------------------------------------------------- نسخة الأمان قبل الاستعادة

    /** نسخة أمان لحالة التطبيق قبل آخر استعادة: تُحفظ في مساحة التطبيق الخاصة (لا تُشارك ولا تُنسخ تلقائياً). */
    private const val SAFETY_DIR = "safety"
    private const val SAFETY_FILE = "pre_restore_backup.json"

    /** بعد هذه المدة تُحذف نسخة الأمان تلقائياً — فهي بيانات عملاء لا يجب أن تبقى بلا سبب. */
    const val SAFETY_COPY_TTL_MS = 14L * 24 * 60 * 60 * 1000

    private fun safetyFile(context: Context) = File(File(context.filesDir, SAFETY_DIR), SAFETY_FILE)

    /**
     * يحفظ نسخة كاملة من البيانات الحالية قبل استبدالها. إن فشلت (تخزين ممتلئ مثلاً) تُرمى الاستثناء
     * فتتوقف الاستعادة ولا يُمسّ شيء — لا استعادة بلا طريق عودة.
     * تُكتب إلى ملف مؤقت ثم تُنقل، فلا تبقى نسخة نصف مكتوبة تحلّ محل نسخة سليمة سابقة.
     */
    suspend fun saveSafetyCopy(context: Context, repository: GymRepository) = withContext(Dispatchers.IO) {
        val bytes = buildBackupJson(context, repository).toString().toByteArray(Charsets.UTF_8)
        val target = safetyFile(context)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "$SAFETY_FILE.tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(target) || (target.delete() && temp.renameTo(target))) { "تعذّر حفظ نسخة الأمان" }
    }

    /** وقت حفظ نسخة الأمان إن وُجدت وكانت صالحة؛ وإلا null (وتُحذف المنتهية). */
    fun safetyCopyTime(context: Context): Long? {
        val file = safetyFile(context)
        if (!file.exists()) return null
        val age = System.currentTimeMillis() - file.lastModified()
        if (age > SAFETY_COPY_TTL_MS) { file.delete(); return null }
        return file.lastModified()
    }

    /** يعيد البيانات إلى ما كانت عليه قبل آخر استعادة. @return false إن لم توجد نسخة أمان. */
    suspend fun restoreSafetyCopy(context: Context, repository: GymRepository): Boolean {
        val file = safetyFile(context)
        if (safetyCopyTime(context) == null) return false
        val preview = withContext(Dispatchers.IO) { previewOf(parseBackupText(file.readText(Charsets.UTF_8), null)) }
        applyBackup(context, repository, preview)
        return true
    }

    /**
     * البند 25: كان التصدير يقتصر على `observeActiveMembers` فقط، فالأعضاء
     * المؤرشفون/المحذوفون لا يظهرون في CSV إطلاقاً بلا أي خيار لتضمينهم.
     * الآن [archivedMembers] معامل اختياري (فارغ افتراضياً كي لا يكسر أي استدعاء
     * قديم)؛ عند تمريره تُضاف صفوفهم مع عمود "الحالة" إضافي (نشط/مؤرشف) حتى لا
     * يختلط الأعضاء الحاليون بالمحذوفين بصمت داخل نفس الملف.
     */
    /**
     * البند: أحرف تُعامَل كبداية صيغة (Formula) في Excel/Google Sheets/LibreOffice إن
     * وُجدت في أول خانة الحقل — راجع csvField أدناه.
     */
    private val CSV_FORMULA_TRIGGER_CHARS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    /**
     * البند 1 (حقن CSV/CSV Injection، CWE-1236): كانت appendRow في exportMembersCsv تكتب
     * حقول المستخدم (الاسم، اسم/رقم المُرسِل...) مباشرة بين علامتي اقتباس بلا أي تعقيم،
     * بثغرتين حقيقيتين معاً:
     * 1) أي علامة اقتباس (") داخل القيمة نفسها (اسم كُتب فعلياً بهذا الشكل، أو نُسخ من
     *    مصدر خارجي) كانت تكسر بنية الصف وتُزيح كل الأعمدة التالية بصمت — CSV غير صالح
     *    دون أي خطأ ظاهر عند التصدير.
     * 2) الأخطر: أي قيمة تبدأ بـ =/+/-/@ (اسم مُرسِل نُسخ ولصق من واتساب مثلاً، قد يحتوي
     *    نصاً كهذا بالصدفة أو عمداً) يُفسِّره Excel/Google Sheets/LibreOffice كصيغة فعلية
     *    تُنفَّذ تلقائياً عند فتح الملف (مثل =HYPERLINK(...) أو صيغ أخطر) — لا علاقة لهذا
     *    بصلاحيات نظام التشغيل إطلاقاً؛ يكفي فتح الملف المصدَّر في برنامج جداول بيانات.
     * الحل القياسي (OWASP): تهريب علامات الاقتباس الداخلية بمضاعفتها ("" بدل ")، وإضافة
     * علامة اقتباس مفردة (') قبل أي قيمة تبدأ بأحد أحرف الصيغة أعلاه — تُجبر برنامج
     * الجداول على معاملتها كنص حرفي بدل صيغة، بلا أي أثر مرئي على القيمة المعروضة.
     */
    private fun csvField(value: String): String {
        val safeValue = if (value.isNotEmpty() && value[0] in CSV_FORMULA_TRIGGER_CHARS) {
            "'$value"
        } else {
            value
        }
        val escaped = safeValue.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    suspend fun exportMembersCsv(
        context: Context,
        members: List<com.gympro.manager.model.MemberListItem>,
        archivedMembers: List<com.gympro.manager.model.MemberListItem> = emptyList()
    ): File =
        withContext(Dispatchers.IO) {
            val sb = StringBuilder()
            sb.append("الاسم,رقم الجوال,نوع الاشتراك,تاريخ البدء,تاريخ الانتهاء,السعر,حالة الدفع,طريقة الدفع,اسم المُرسِل,رقم جوال المُرسِل,الحالة\n")
            fun appendRow(m: com.gympro.manager.model.MemberListItem, statusLabel: String) {
                val type = m.type?.name ?: "-"
                val start = m.startDate?.let { DateUtils.formatDateShort(it) } ?: "-"
                val end = m.endDate?.let { DateUtils.formatDateShort(it) } ?: "-"
                val price = m.price?.toString() ?: "-"
                val paid = when (m.lastSubscriptionStatus()) {
                    com.gympro.manager.model.PaymentStatus.PAID -> "مدفوع"
                    com.gympro.manager.model.PaymentStatus.PARTIAL -> "جزئي"
                    com.gympro.manager.model.PaymentStatus.UNPAID -> "غير مدفوع"
                    null -> "-"
                }
                val paymentMethod = m.paymentMethod?.label(context) ?: "-"
                val senderName = m.senderName ?: "-"
                val senderPhone = m.senderPhone ?: "-"
                val fields = listOf(
                    m.name, m.phone, type, start, end, price, paid,
                    paymentMethod, senderName, senderPhone, statusLabel
                )
                sb.append(fields.joinToString(",") { csvField(it) }).append("\n")
            }
            members.forEach { appendRow(it, "نشط") }
            archivedMembers.forEach { appendRow(it, "مؤرشف/محذوف") }
            val timestamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(System.currentTimeMillis())
            val file = File(backupDir(context), "members_export_$timestamp.csv")
            file.writeText("\uFEFF" + sb.toString()) // BOM: كي يقرأ Excel العربية
            file
        }

    /**
     * تصدير أي تقرير مُجهَّز مسبقاً (صفوف/خلايا) إلى ملف .xlsx حقيقي — راجع البند 24:
     * مشاركة تقرير الإيرادات كانت نصاً عادياً فقط بلا أي ملف قابل للفتح في Excel.
     * عام (لا يخصّ الإيرادات وحدها) كي يُعاد استخدامه لأي تقرير جدولي لاحقاً؛
     * بناء محتوى الصفوف مسؤولية المستدعي (مثلاً RevenueFragment) لإبقاء هذا الملف
     * بلا اعتماد على طبقة الـ UI.
     */
    suspend fun exportXlsx(
        context: Context,
        fileNamePrefix: String,
        sheetName: String,
        rows: List<List<XlsxWriter.Cell>>,
        columnWidths: List<Int> = emptyList()
    ): File = withContext(Dispatchers.IO) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(System.currentTimeMillis())
        val safePrefix = fileNamePrefix.ifBlank { "report" }.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
        val file = File(backupDir(context), "${safePrefix}_$timestamp.xlsx")
        XlsxWriter.write(file, sheetName, rows, columnWidths)
        file
    }

    // ---------- تحويل JSON ----------

    private fun memberToJson(m: MemberEntity) = JSONObject().apply {
        put("id", m.id)
        put("name", m.name)
        put("phone", m.phone)
        put("notes", m.notes)
        put("photoPath", m.photoPath ?: JSONObject.NULL)
        put("isDeleted", m.isDeleted)
        put("deletedAt", m.deletedAt ?: JSONObject.NULL)
        put("createdAt", m.createdAt)
    }

    private fun jsonToMember(o: JSONObject) = MemberEntity(
        id = o.getLong("id"),
        name = o.getString("name"),
        phone = o.getString("phone"),
        notes = o.optString("notes", ""),
        photoPath = if (o.isNull("photoPath")) null else o.getString("photoPath"),
        isDeleted = o.optBoolean("isDeleted", false),
        deletedAt = if (o.isNull("deletedAt")) null else o.getLong("deletedAt"),
        createdAt = o.optLong("createdAt", System.currentTimeMillis())
    )

    private fun subscriptionToJson(s: SubscriptionEntity) = JSONObject().apply {
        put("id", s.id)
        // memberId أصبح قابلاً لأن يكون NULL (اشتراك مدفوع بقي بعد حذف عضوه نهائياً —
        // راجع SubscriptionEntity/MIGRATION_3_4)، فيجب تسلسله بأمان بدل افتراضه دائماً موجوداً.
        put("memberId", s.memberId ?: JSONObject.NULL)
        put("type", s.type.name)
        put("price", s.price)
        put("startDate", s.startDate)
        put("endDate", s.endDate)
        put("isPaid", s.isPaid)
        put("createdAt", s.createdAt)
        // تاريخ التحصيل الفعلي للدفعة — لازم للمحافظة على دقة تقارير الإيرادات بعد
        // استعادة نسخة احتياطية. بدونه، أي استعادة كانت ستُعيد ضبط كل الدفعات المُحصَّلة
        // سابقاً إلى paidAt = null (افتراضي الحقل)، فتختفي من كل تقارير الإيرادات الماضية
        // دون أي تنبيه لصاحب الجيم رغم أن الاشتراك ما زال isPaid = true ظاهرياً.
        put("paidAt", s.paidAt ?: JSONObject.NULL)
        put("billingAnchorDay", s.billingAnchorDay)
        put("paymentMethod", s.paymentMethod.name)
        // اسم ورقم جوال المُرسِل في حالة الدفع الإلكتروني — حقلان اختياريان بحتان لا علاقة
        // لهما بأي حساب إيراد، راجع الشرح الكامل في SubscriptionEntity.senderName/senderPhone.
        put("senderName", s.senderName ?: JSONObject.NULL)
        put("senderPhone", s.senderPhone ?: JSONObject.NULL)
        // مبلغ الدفع الجزئي (ميزة "الدفع الجزئي" الجديدة) — بدون تسلسله هنا، كانت أي
        // استعادة لنسخة احتياطية ستُفقد تماماً حالة "جزئي" لكل الاشتراكات (تعود isPaid=0
        // بلا paidAmount، أي UNPAID بالكامل) رغم أن جزءاً حقيقياً منها كان قد دخل الإيراد
        // فعلاً قبل النسخ الاحتياطي — راجع SubscriptionEntity.paidAmount وPaymentStatus.kt.
        put("paidAmount", s.paidAmount ?: JSONObject.NULL)
    }

    private fun jsonToSubscription(o: JSONObject) = SubscriptionEntity(
        id = o.getLong("id"),
        // نسخ احتياطية قديمة (قبل هذا الإصلاح) لن تحتوي قيمة NULL أصلاً؛ ندعم الحالتين معاً.
        memberId = if (!o.has("memberId") || o.isNull("memberId")) null else o.getLong("memberId"),
        type = SubscriptionType.fromString(o.getString("type")),
        price = o.getDouble("price"),
        startDate = o.getLong("startDate"),
        endDate = o.getLong("endDate"),
        isPaid = o.optBoolean("isPaid", false),
        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
        // نسخ احتياطية قديمة (قبل هذا الإصلاح) لن تحتوي هذا الحقل؛ في هذه الحالة فقط
        // (وليس عند null صريحة) نستخدم createdAt كأفضل تقدير بدل فقدان الإيراد تماماً —
        // نفس منطق ترقية قاعدة البيانات MIGRATION_2_3 تماماً، حفاظاً على الاتساق.
        paidAt = when {
            !o.has("paidAt") -> if (o.optBoolean("isPaid", false)) o.optLong("createdAt", System.currentTimeMillis()) else null
            o.isNull("paidAt") -> null
            else -> o.getLong("paidAt")
        },
        billingAnchorDay = o.optInt("billingAnchorDay", 0),
        // نسخ احتياطية قديمة (قبل إضافة ميزة طريقة الدفع) لن تحتوي هذا الحقل إطلاقاً؛
        // PaymentMethod.fromString تُرجع PALPAY افتراضياً لأي قيمة مفقودة أو غير معروفة،
        // فتتم الاستعادة بنجاح دائماً دون استثناء (نفس متطلب "الافتراضي PALPAY" في الإضافة).
        paymentMethod = PaymentMethod.fromString(o.optString("paymentMethod")),
        // نسخ احتياطية قديمة (قبل إضافة اسم/رقم جوال المُرسِل) لن تحتوي هذين الحقلين إطلاقاً؛
        // isNull/has تتعامل مع الحالتين معاً (حقل غائب تماماً، أو حقل موجود بقيمة NULL صريحة)
        // وتُرجع null بأمان في كلتا الحالتين — بلا أي استثناء أو Crash.
        senderName = if (!o.has("senderName") || o.isNull("senderName")) null else o.getString("senderName"),
        senderPhone = if (!o.has("senderPhone") || o.isNull("senderPhone")) null else o.getString("senderPhone"),
        // نسخ احتياطية قديمة (قبل إضافة ميزة "الدفع الجزئي") لن تحتوي هذا الحقل إطلاقاً؛
        // isNull/has تتعامل مع الحالتين معاً وتُرجع null بأمان (أي UNPAID أو PAID بحسب
        // isPaid المُستعاد، كما كان الحال بالضبط قبل وجود هذه الميزة) — لا استثناء ولا Crash.
        paidAmount = if (!o.has("paidAmount") || o.isNull("paidAmount")) null else o.getDouble("paidAmount")
    )

    private fun paymentToJson(p: PaymentEntity) = JSONObject().apply {
        put("id", p.id)
        put("subscriptionId", p.subscriptionId)
        put("amount", p.amount)
        put("paidAt", p.paidAt)
        put("paymentMethod", p.paymentMethod.name)
    }

    private fun jsonToPayment(o: JSONObject) = PaymentEntity(
        id = o.getLong("id"),
        subscriptionId = o.getLong("subscriptionId"),
        amount = o.getDouble("amount"),
        paidAt = o.getLong("paidAt"),
        paymentMethod = PaymentMethod.fromString(o.optString("paymentMethod", PaymentMethod.PALPAY.name))
    )

    private fun settingsToJson(s: GymSettingsEntity) = JSONObject().apply {
        put("gymName", s.gymName)
        put("dailyPrice", s.dailyPrice)
        put("weeklyPrice", s.weeklyPrice)
        put("monthlyPrice", s.monthlyPrice)
        put("whatsappPrefix", s.whatsappPrefix ?: JSONObject.NULL)
        put("currencySymbol", s.currencySymbol)
        put("logoPath", s.logoPath ?: JSONObject.NULL)
        put("notifyExpiry", s.notifyExpiry)
        put("notifyUnpaid", s.notifyUnpaid)
        put("isSetupComplete", s.isSetupComplete)
        put("expiryDays", s.expiryDays)
        put("hideAmounts", s.hideAmounts)
    }

    private fun jsonToSettings(o: JSONObject) = GymSettingsEntity(
        id = 1,
        gymName = o.optString("gymName", ""),
        dailyPrice = o.optDouble("dailyPrice", 3.0),
        weeklyPrice = o.optDouble("weeklyPrice", 20.0),
        monthlyPrice = o.optDouble("monthlyPrice", 60.0),
        whatsappPrefix = if (o.isNull("whatsappPrefix")) null else o.optString("whatsappPrefix"),
        currencySymbol = o.optString("currencySymbol", "₪"),
        logoPath = if (o.isNull("logoPath")) null else o.optString("logoPath"),
        notifyExpiry = o.optBoolean("notifyExpiry", true),
        notifyUnpaid = o.optBoolean("notifyUnpaid", true),
        isSetupComplete = o.optBoolean("isSetupComplete", true),
        expiryDays = o.optInt("expiryDays", 3).let { if (it == 1 || it == 3 || it == 7) it else 3 },
        hideAmounts = o.optBoolean("hideAmounts", false)
    )
}
