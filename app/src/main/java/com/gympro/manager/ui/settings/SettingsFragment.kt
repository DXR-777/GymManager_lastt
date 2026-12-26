package com.gympro.manager.ui.settings

import com.gympro.manager.utils.toSafePhoneDigits
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.BuildConfig
import com.gympro.manager.GymApplication
import com.gympro.manager.data.local.entities.GymSettingsEntity
import com.gympro.manager.data.repository.GymRepository
import com.gympro.manager.R
import com.gympro.manager.databinding.DialogCurrencyPickerBinding
import com.gympro.manager.databinding.FragmentSettingsBinding
import com.gympro.manager.security.AppLockManager
import com.gympro.manager.security.AppLockUi
import com.gympro.manager.security.LockActivity
import com.gympro.manager.ui.archive.ArchiveActivity
import com.gympro.manager.utils.BackupManager
import com.gympro.manager.utils.AutoBackupRunner
import com.gympro.manager.utils.BackupPrefs
import com.gympro.manager.utils.PhoneFiles
import android.text.format.DateUtils as AndroidDateUtils
import com.gympro.manager.utils.limitDecimalPlaces
import com.gympro.manager.utils.setOnSingleClickListener
import com.gympro.manager.utils.setupClearFocusOnOutsideTouch
import com.gympro.manager.utils.toCleanString
import com.gympro.manager.utils.toSafeMoneyOrNull
import com.gympro.manager.utils.toast
import com.gympro.manager.utils.visibleIf
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.gympro.manager.utils.SnackType
import com.gympro.manager.utils.showSnack
import androidx.appcompat.app.AlertDialog
import com.gympro.manager.databinding.DialogBackupPasswordBinding
import com.gympro.manager.utils.BackupPasswordRequiredException
import com.gympro.manager.utils.BackupWrongPasswordException

/**
 * خيار عملة في منتقي الإعدادات — مطابق تماماً (بنفس الترتيب والرموز) لقائمة
 * [com.gympro.manager.ui.setup.GymSetupActivity]، بما في ذلك خيار "عملة أخرى"
 * الحرّ (راجع البند 23) كي لا تتصرف نفس شاشة الأسعار بشكل مختلف بين الإعداد
 * الأولي والإعدادات لاحقاً.
 */
private data class SettingsCurrencyOption(val code: String, val symbol: String, val nameRes: Int)

/** حدّ أقصى معقول لطول رمز العملة المُدخَل يدوياً عبر "عملة أخرى" — راجع البند 23. */
private const val CUSTOM_CURRENCY_MAX_LENGTH = 6

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    // ---- حفظ صور الأعضاء في Google Drive (انظر CloudPhotosSettingsController) ----
    private var cloudPhotos: CloudPhotosSettingsController? = null

    // الحفظ التلقائي: لا زر "حفظ"؛ أي تغيير صالح يُحفظ بعد تأخير قصير. settingsLoaded يمنع
    // اعتبار تحميل القيم الأولي تعديلاً من المستخدم.
    private var settingsLoaded = false

    /** مدة التذكير المسبق المختارة (1 أو 3 أو 7)؛ تُحفظ مع باقي الإعدادات تلقائياً. */
    private var expiryDays = 3
    private var autoSaveDirty = false
    private var autoSaveJob: Job? = null
    private var statusResetJob: Job? = null
    private val cloudSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        cloudPhotos?.onSignInResult(result.data)
    }
    private val cloudConsentLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        cloudPhotos?.onConsentResult(result.data)
    }

    private val repository by lazy { (requireActivity().application as GymApplication).repository }

    private var pagesController: SettingsPagesController? = null
    private var clubSheet: ClubEditSheet? = null
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) pagesController?.savePhoto(uri)
    }

    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) previewRestore(uri, null)
    }

    /** الإجراء الأمني الجاري تنفيذه عبر LockActivity — يحدد ما يحدث عند نجاحها. */
    private enum class LockAction { ENABLE, DISABLE, CHANGE, NEW_RECOVERY }
    private var pendingLockAction: LockAction? = null

    private val lockLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val action = pendingLockAction
        pendingLockAction = null
        if (result.resultCode == Activity.RESULT_OK) {
            when (action) {
                LockAction.ENABLE -> view?.showSnack(getString(R.string.lock_enabled_toast), SnackType.SUCCESS)
                LockAction.DISABLE -> {
                    AppLockManager.disable()
                    view?.showSnack(getString(R.string.lock_disabled_toast), SnackType.INFO)
                }
                LockAction.NEW_RECOVERY -> AppLockManager.generateRecoveryCode()?.let {
                    AppLockUi.showRecoveryCodeDialog(requireContext(), it) {}
                }
                else -> Unit
            }
        }
        if (_binding != null) refreshSecurityUi()
    }

    // نفس الترتيب والرموز الثلاثة بالضبط الموجودة في GymSetupActivity — أي تعديل
    // هنا يجب أن يُطابَق هناك أيضاً حتى لا تتفرّق الشاشتان مجدداً.
    private val currencyOptions = listOf(
        SettingsCurrencyOption("ILS", "₪", R.string.currency_name_ils),
        SettingsCurrencyOption("USD", "$", R.string.currency_name_usd),
        SettingsCurrencyOption("JOD", "د.أ", R.string.currency_name_jod)
    )

    /**
     * null يعني أن القيمة الحالية في etCurrency ليست إحدى الخيارات الثلاثة الجاهزة —
     * إما عملة مخصّصة اختارها المستخدم صراحةً عبر "عملة أخرى" (راجع البند 23) أو رمز
     * حرّ قديم محفوظ من قبل هذا الإصلاح. في الحالتين يبقى الحقل معروضاً كما هو، ويُبرَز
     * صفّ "عملة أخرى" تحديداً في المنتقي بدل أي من الثلاث (راجع showCurrencyPicker).
     */
    private var selectedCurrency: SettingsCurrencyOption? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pagesController = SettingsPagesController(this, binding).also {
            it.bind(savedInstanceState?.getInt("settings_page") ?: 0) {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        cloudPhotos = CloudPhotosSettingsController(
            this, binding, repository,
            launchSignIn = { cloudSignInLauncher.launch(it) },
            launchConsent = { cloudConsentLauncher.launch(it) },
            onBackupDownloaded = { previewRestore(it, null) }
        ).also { it.bind() }
        requireActivity().setupClearFocusOnOutsideTouch(view)

        // بطاقة النادي: «تعديل» والصورة والاسم والأسعار كلها تفتح ورقة «بيانات النادي» الموحّدة.
        pagesController?.onPhotoChanged = { clubSheet?.refreshPhoto() }
        binding.btnEditClub.setOnSingleClickListener { openClubSheet(null) }
        binding.ivGymPhoto.setOnSingleClickListener { openClubSheet(null) }
        binding.btnBackupNow.setOnSingleClickListener { backupNow() }
        binding.bannerSyncError.setOnClickListener { binding.btnCloudSyncNow.performClick() }
        binding.tvTrashDays.text = getString(R.string.st3_days_value, GymRepository.ARCHIVE_RETENTION_DAYS)
        binding.tvAboutVersion.text = BuildConfig.VERSION_NAME
        refreshBackupGuard()

        // حقل العملة نفسه غير قابل للكتابة المباشرة (يفتح المنتقي فقط) — لكن المنتقي
        // نفسه يشمل الآن ثلاث عملات جاهزة + "عملة أخرى" حرّة عبر حوار مخصّص (البند 23)،
        // فلا يُفرض على صاحب النادي طباعة عشوائية في الحقل نفسه قد تكسر تنسيق الأسعار.
        binding.etCurrency.setOnSingleClickListener { showCurrencyPicker() }
        binding.tilCurrency.setEndIconOnClickListener { showCurrencyPicker() }

        // البند 4: نفس القيد المطبَّق على etPrice في AddEditMemberActivity وعلى
        // حقول الأسعار في GymSetupActivity — بدونه يمكن حفظ سعر بخانات عشرية
        // غير محدودة (مثل 12.123456) من شاشة الإعدادات تحديداً.
        binding.etDailyPrice.limitDecimalPlaces(2)
        binding.etWeeklyPrice.limitDecimalPlaces(2)
        binding.etMonthlyPrice.limitDecimalPlaces(2)

        refreshAutoBackupUi()
        // "*/*": الملف المشفّر .gymbak نوعه octet-stream فلا يظهر في منتقي JSON فقط؛ المحتوى يُتحقق منه عند القراءة.
        binding.btnRestoreBackup.setOnSingleClickListener { restoreLauncher.launch(arrayOf("*/*")) }
        binding.rowUndoRestore.setOnSingleClickListener { confirmUndoRestore() }
        refreshUndoRestoreRow()
        binding.btnExportCsv.setOnSingleClickListener { exportMembers() }
        binding.btnOpenArchive.setOnSingleClickListener { startActivity(Intent(requireContext(), ArchiveActivity::class.java)) }
        binding.btnAbout.setOnSingleClickListener { showAbout() }
        binding.btnOpenNotificationSettings.setOnSingleClickListener {
            val main = activity as? com.gympro.manager.ui.main.MainActivity
            if (main != null) main.requestEnableNotifications() else openSystemNotificationSettings()
        }

        applyWhatsappPrefixLabels()
        setupSettingRows()
        setupSecuritySection()
    }

    /**
     * البند 4: كانت تسميتا rbPrefix970/972 نصاً عربياً حرفياً ثابتاً في XML، مكرَّراً
     * فعلياً لنفس المحتوى المستخدم في شاشة الإعداد الأولي (activity_gym_setup.xml،
     * onboarding_prefix_palestine/israel_*) — الاستثناء الوحيد لهذا النمط في كل شجرة
     * التخطيطات. إعادة استخدام نفس مورديّ الاسم والرمز هنا (بدل تكرارهما حرفياً) تضمن
     * مصدراً واحداً للتسمية في الشاشتين معاً، فلا يتكرّر هنا نفس انحراف ثيمات الوضع
     * الليلي الذي عالجه البند 3 (نسخة تُحدَّث، وأخرى منسية تتجمّد على القديم).
     */
    private fun applyWhatsappPrefixLabels() {
        binding.rbPrefix970.text = getString(
            R.string.whatsapp_prefix_label_format,
            getString(R.string.onboarding_prefix_palestine_label),
            getString(R.string.onboarding_prefix_palestine_code)
        )
        binding.rbPrefix972.text = getString(
            R.string.whatsapp_prefix_label_format,
            getString(R.string.onboarding_prefix_israel_label),
            getString(R.string.onboarding_prefix_israel_code)
        )
    }

    // ───────────────────────────── الأمان: قفل التطبيق ─────────────────────────────
    // كل مفتاح هنا يعتمد على click (لا onCheckedChange): نُرجع المفتاح لحالته الفعلية فوراً،
    // ثم تُحدَّث الحالة الحقيقية من AppLockManager بعد نجاح الإجراء (refreshSecurityUi) —
    // فلا يبقى مفتاح "مفعَّل" شكلياً بينما المستخدم ألغى/فشل التأكيد.

    private fun setupSecuritySection() {
        binding.switchAppLock.setOnClickListener {
            val turnOn = binding.switchAppLock.isChecked
            binding.switchAppLock.isChecked = !turnOn
            if (turnOn) launchLock(LockAction.ENABLE, LockActivity.MODE_SETUP)
            else launchLock(LockAction.DISABLE, LockActivity.MODE_VERIFY)
        }
        binding.switchBiometric.setOnClickListener {
            val turnOn = binding.switchBiometric.isChecked
            binding.switchBiometric.isChecked = !turnOn
            if (turnOn) {
                AppLockUi.authenticate(
                    activity = requireActivity(),
                    title = getString(R.string.lock_biometric_title),
                    subtitle = null,
                    negativeText = getString(R.string.lock_cancel),
                    onSuccess = {
                        AppLockManager.setBiometricEnabled(true)
                        if (_binding != null) refreshSecurityUi()
                    }
                )
            } else {
                AppLockManager.setBiometricEnabled(false)
                refreshSecurityUi()
            }
        }
        binding.rowAutoLock.setOnClickListener { showAutoLockPicker() }
        binding.switchSecureScreen.setOnClickListener {
            AppLockManager.setSecureScreen(binding.switchSecureScreen.isChecked)
            AppLockManager.applySecureFlag(requireActivity())
        }
        binding.btnChangePin.setOnSingleClickListener { launchLock(LockAction.CHANGE, LockActivity.MODE_CHANGE) }
        binding.btnNewRecovery.setOnSingleClickListener { launchLock(LockAction.NEW_RECOVERY, LockActivity.MODE_VERIFY) }
        refreshSecurityUi()
    }

    private fun launchLock(action: LockAction, mode: String) {
        pendingLockAction = action
        lockLauncher.launch(Intent(requireContext(), LockActivity::class.java).putExtra(LockActivity.EXTRA_MODE, mode))
    }

    private fun refreshSecurityUi() {
        val enabled = AppLockManager.isEnabled()
        binding.switchAppLock.isChecked = enabled
        binding.containerAppLockOptions.visibleIf(enabled)
        binding.tvLockNote.visibleIf(!enabled)
        binding.tvSecurityStatus.setText(if (enabled) R.string.st3_lock_on else R.string.st3_lock_off)
        binding.tvSecurityStatus.setTextColor(
            androidx.core.content.ContextCompat.getColor(requireContext(), if (enabled) R.color.home_mint else R.color.home_mute)
        )
        if (!enabled && binding.switchHideAmounts.isChecked) {
            binding.switchHideAmounts.isChecked = false   // أُوقف القفل: يُطفأ الإخفاء معه
        }

        val biometricAvailable = AppLockManager.biometricAvailable(requireContext())
        binding.switchBiometric.isEnabled = biometricAvailable
        binding.switchBiometric.isChecked = biometricAvailable && AppLockManager.isBiometricEnabled()
        binding.tvBiometricLabel.setText(
            if (biometricAvailable) R.string.settings_biometric else R.string.settings_biometric_unavailable
        )

        binding.tvAutoLockValue.text = autoLockLabel(AppLockManager.autoLockDelayMs())
        binding.switchSecureScreen.isChecked = AppLockManager.isSecureScreenEnabled()
    }

    private fun autoLockLabel(ms: Long): String = getString(
        when (ms) {
            0L -> R.string.settings_auto_lock_immediate
            30_000L -> R.string.settings_auto_lock_30s
            300_000L -> R.string.settings_auto_lock_5m
            else -> R.string.settings_auto_lock_1m
        }
    )

    private fun showAutoLockPicker() {
        val options = AppLockManager.AUTO_LOCK_OPTIONS_MS
        val labels = options.map { autoLockLabel(it) }
        val checked = options.indexOf(AppLockManager.autoLockDelayMs()).coerceAtLeast(0)
        ChoiceSheet(
            context = requireContext(),
            title = getString(R.string.settings_auto_lock),
            options = labels,
            selected = checked,
            onPick = { which ->
                AppLockManager.setAutoLockDelayMs(options[which])
                refreshSecurityUi()
            }
        ).show()
    }

    // هنا (بعد استعادة حالة العرض وقبل أول رسم) حتى لا تطغى الحالة المستعادة على القيم المحفوظة.
    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        val cached = repository.cachedSettings
        if (cached != null) bindSettings(cached) else loadSettings()
    }

    /** يضع المفاتيح في موضعها النهائي مباشرة دون حركة انزلاق. */
    private fun snapSwitches() = with(binding) {
        listOf(
            switchNotifyExpiry, switchNotifyUnpaid, switchHideAmounts, switchAppLock,
            switchBiometric, switchSecureScreen, switchAutoBackup
        ).forEach { it.jumpDrawablesToCurrentState() }
    }

    override fun onResume() {
        super.onResume()
        // يُعاد الفحص في كل onResume لا onViewCreated فقط — راجع البند 20: المستخدم قد
        // يفتح إعدادات النظام لتفعيل/تعطيل الإشعارات ثم يعود لهذه الشاشة عبر زر الرجوع
        // دون إعادة إنشاء الفرجمنت، فيجب أن يظهر الشريط أو يختفي فوراً بحسب الحالة الفعلية
        // الحالية، لا الحالة وقت فتح الشاشة أول مرة.
        updateNotificationsDisabledWarning()
        refreshSecurityUi()
        refreshBackupGuard()
        snapSwitches()
    }

    /**
     * NotificationManagerCompat.areNotificationsEnabled() يغطي حالتين معاً: رفض إذن
     * POST_NOTIFICATIONS (أندرويد 13+) وتعطيل إشعارات التطبيق يدوياً من إعدادات النظام
     * (أي إصدار) — وهو أشمل من فحص الإذن وحده. لو كانت الإشعارات معطّلة فعلياً، يظهر
     * شريط تحذير فوق مفتاحي "تنبيه الانتهاء/غير المدفوع" بدل تركهما قابلين للتفعيل دون
     * أي مؤشر بأن التنبيهات لن تصل فعلياً مهما كانت حالة هذين المفتاحين.
     */
    private fun updateNotificationsDisabledWarning() {
        val enabled = NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()
        binding.containerNotificationsDisabledWarning.visibleIf(!enabled)
    }

    private fun openSystemNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, requireContext().packageName)
        startActivity(intent)
    }

    /**
     * منتقي عملة مخصّص، بنفس التخطيط (dialog_currency_picker.xml) ونمط
     * BottomSheetDialog الشفاف المستخدمَين أصلاً في GymSetupActivity، حتى لا
     * تبدو شاشة الإعدادات وكأنها تطبيق مختلف عند اختيار العملة.
     */
    private fun showCurrencyPicker() {
        val dialog = BottomSheetDialog(requireContext())
        val sheet = DialogCurrencyPickerBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)

        val rows = listOf(
            sheet.rowCurrencyIls to currencyOptions[0],
            sheet.rowCurrencyUsd to currencyOptions[1],
            sheet.rowCurrencyJod to currencyOptions[2]
        )
        rows.forEach { (row, option) ->
            row.setBackgroundResource(
                if (option.code == selectedCurrency?.code) R.drawable.bg_onboarding_feature_card
                else R.drawable.bg_onboarding_selectable_card_unselected
            )
            row.setOnSingleClickListener {
                selectedCurrency = option
                binding.etCurrency.setText(option.symbol)
                updatePriceSuffixes()
                dialog.dismiss()
            }
        }

        // صفّ "عملة أخرى" (البند 23): مُبرَز حين تكون القيمة الحالية غير فارغة ولا تطابق
        // أياً من الثلاث الجاهزة — يشمل هذا كلا الحالتين: عملة اختارها المستخدم للتو عبر
        // هذا الصفّ، أو رمزاً حراً قديماً محفوظاً من قبل هذا الإصلاح (راجع loadSettings).
        val currentSymbol = binding.etCurrency.text?.toString()?.trim().orEmpty()
        val isCustomSelected = selectedCurrency == null && currentSymbol.isNotEmpty()
        sheet.rowCurrencyCustom.setBackgroundResource(
            if (isCustomSelected) R.drawable.bg_onboarding_feature_card
            else R.drawable.bg_onboarding_selectable_card_unselected
        )
        sheet.tvCurrencyCustomSymbol.text = if (isCustomSelected) currentSymbol else "+"
        sheet.tvCurrencyCustomSubtitle.text = if (isCustomSelected) {
            currentSymbol
        } else {
            getString(R.string.onboarding_currency_custom_subtitle)
        }
        sheet.rowCurrencyCustom.setOnSingleClickListener {
            dialog.dismiss()
            showCustomCurrencyDialog()
        }

        dialog.show()
    }

    /** حوار إدخال حرّ لرمز عملة غير مدرجة ضمن الثلاث الجاهزة — راجع البند 23. */
    private fun showCustomCurrencyDialog() {
        val currentSymbol = binding.etCurrency.text?.toString()?.trim().orEmpty()
        val isCurrentlyCustom = selectedCurrency == null && currentSymbol.isNotEmpty()
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.currency_custom_dialog_hint)
            filters = arrayOf(InputFilter.LengthFilter(CUSTOM_CURRENCY_MAX_LENGTH))
            setText(currentSymbol.takeIf { isCurrentlyCustom })
            setSelection(text.length)
            // حقل زجاجي بدل الخط السفلي الافتراضي (نفس ألوان Widget.GymManager.TextInputLayout.Glass)
            setBackgroundResource(R.drawable.bg_input_glass)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
        }
        val paddingH = resources.getDimensionPixelSize(R.dimen.spacing_lg)
        val paddingV = resources.getDimensionPixelSize(R.dimen.spacing_sm)
        input.setPadding(paddingH, paddingV, paddingH, paddingV)
        // الحقل داخل حاوية بهوامش حتى لا يلتصق إطاره الزجاجي بحافتَي الحوار
        val inputContainer = android.widget.FrameLayout(requireContext()).apply {
            setPadding(paddingH, paddingV, paddingH, 0)
            addView(
                input,
                android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_info)
            .title(R.string.currency_custom_dialog_title)
            .content(inputContainer)
            .primary(R.string.action_confirm) {
                val symbol = input.text?.toString()?.trim().orEmpty()
                if (symbol.isEmpty()) {
                    view?.showSnack(getString(R.string.currency_custom_dialog_error_empty), SnackType.ERROR)
                    false
                } else {
                    selectedCurrency = null
                    binding.etCurrency.setText(symbol)
                    updatePriceSuffixes()
                    true
                }
            }
            .secondary(R.string.action_cancel)
            .show()
    }

    // ───────────── صفوف الإعدادات (قوائم مجمّعة): تعرض القيم وتفتح حوار تعديل ─────────────
    // الحقول الأصلية (etGymName… rgWhatsappPrefix) باقية في الـ layout مخفيةً وهي مصدر القيم والتحقق؛
    // الصفوف تقرأ منها وتكتب فيها فقط، فلا يتغيّر منطق الحفظ/التحميل.

    private fun setupSettingRows() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                if (_binding != null) {
                    refreshRows()
                    scheduleAutoSave()
                }
            }
        }
        listOf(binding.etGymName, binding.etCurrency, binding.etDailyPrice, binding.etWeeklyPrice, binding.etMonthlyPrice)
            .forEach { it.addTextChangedListener(watcher) }
        binding.rgWhatsappPrefix.setOnCheckedChangeListener { _, _ ->
            if (_binding != null) {
                refreshRows()
                scheduleAutoSave()
            }
        }

        binding.rowGymName.setOnSingleClickListener { openClubSheet(ClubEditSheet.Field.NAME) }
        binding.rowCurrency.setOnSingleClickListener { openClubSheet(ClubEditSheet.Field.CURRENCY) }
        binding.rowDailyPrice.setOnSingleClickListener { openClubSheet(ClubEditSheet.Field.DAILY) }
        binding.rowWeeklyPrice.setOnSingleClickListener { openClubSheet(ClubEditSheet.Field.WEEKLY) }
        binding.rowMonthlyPrice.setOnSingleClickListener { openClubSheet(ClubEditSheet.Field.MONTHLY) }
        binding.rowWhatsappPrefix.setOnSingleClickListener { showPrefixPicker() }
        binding.rowExpiryDays.setOnSingleClickListener { showExpiryDaysPicker() }
        refreshRows()
    }

    /** يحدّث قيم الصفوف من الحقول الأصلية، ويُظهر أخطاء التحقق (التي تُكتب على الحقول المخفية) تحت الصف المعني. */
    private fun refreshRows() {
        val b = binding
        val currency = b.etCurrency.text?.toString()?.trim().takeIf { !it.isNullOrEmpty() } ?: "₪"
        fun valueOf(et: EditText) = et.text?.toString()?.trim().orEmpty()
        b.tvGymNameValue.text = valueOf(b.etGymName).ifEmpty { "—" }
        b.tvCurrencyValue.text = currency
        // الرقم كبير والعملة صغيرة باهتة بعده (مطابق لتصميم HTML)
        fun price(et: EditText): CharSequence {
            val v = valueOf(et)
            if (v.isEmpty()) return "—"
            return android.text.SpannableString("$v $currency").apply {
                val flags = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                setSpan(android.text.style.RelativeSizeSpan(0.55f), v.length, length, flags)
                setSpan(android.text.style.ForegroundColorSpan(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.st5_sub)), v.length, length, flags)
            }
        }
        b.tvDailyPriceValue.text = price(b.etDailyPrice)
        b.tvWeeklyPriceValue.text = price(b.etWeeklyPrice)
        b.tvMonthlyPriceValue.text = price(b.etMonthlyPrice)
        b.tvNoPrices.visibility = if (listOf(b.tvDailyPriceValue, b.tvWeeklyPriceValue, b.tvMonthlyPriceValue)
                .all { it.text.toString() == "—" }) android.view.View.VISIBLE else android.view.View.GONE
        val prefixButton = when (b.rgWhatsappPrefix.checkedRadioButtonId) {
            R.id.rbPrefix970 -> b.rbPrefix970
            R.id.rbPrefix972 -> b.rbPrefix972
            else -> b.rbPrefixAuto
        }
        b.tvWhatsappPrefixValue.text = customPrefix?.takeIf { b.rgWhatsappPrefix.checkedRadioButtonId == -1 }
            ?: prefixButton.text.toString().substringBefore(" (")
        b.tvExpiryDaysValue.text = getString(expiryDaysLabelRes(expiryDays)).substringBefore(" قبل")
        showRowError(b.tvGymNameHint, b.tilGymName.error)
        showRowError(b.tvDailyPriceHint, b.tilDailyPrice.error)
        showRowError(b.tvWeeklyPriceHint, b.tilWeeklyPrice.error)
        showRowError(b.tvMonthlyPriceHint, b.tilMonthlyPrice.error)
    }

    private fun showRowError(tv: android.widget.TextView, error: CharSequence?) {
        tv.visibleIf(!error.isNullOrEmpty())
        tv.text = error
    }

    /**
     * ورقة «بيانات النادي»: تُعرض القيم الحالية من الحقول الأصلية المخفية، ولا يُكتب شيء فيها إلا عند الضغط
     * على «حفظ التغييرات» (بعد تحقق الورقة نفسها بنفس قواعد saveSettings). فلا يُحفظ سعر ناقص أثناء الكتابة.
     */
    private fun openClubSheet(focus: ClubEditSheet.Field?) {
        if (!settingsLoaded || _binding == null || clubSheet != null) return
        fun text(et: EditText) = et.text?.toString()?.trim().orEmpty()
        val initial = ClubValues(
            name = text(binding.etGymName),
            currency = text(binding.etCurrency).ifEmpty { "₪" },
            daily = text(binding.etDailyPrice),
            weekly = text(binding.etWeeklyPrice),
            monthly = text(binding.etMonthlyPrice)
        )
        val photo = pagesController
        clubSheet = ClubEditSheet(
            context = requireContext(),
            currencies = currencyOptions.map { it.symbol to it.nameRes },
            initial = initial,
            photoFile = { photo?.photoFile(requireContext()) ?: java.io.File(requireContext().filesDir, "gym_photo.jpg") },
            onPickPhoto = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onRemovePhoto = { photo?.removePhoto() },
            onSave = { applyClub(it) },
            onClosed = { clubSheet = null }
        ).also { it.show(focus) }
    }

    private fun applyClub(v: ClubValues) {
        if (_binding == null) return
        binding.etGymName.setText(v.name)
        selectedCurrency = currencyOptions.firstOrNull { it.symbol == v.currency }
        binding.etCurrency.setText(v.currency)
        binding.etDailyPrice.setText(v.daily)
        binding.etWeeklyPrice.setText(v.weekly)
        binding.etMonthlyPrice.setText(v.monthly)
        binding.tilGymName.error = null
        binding.tilDailyPrice.error = null
        binding.tilWeeklyPrice.error = null
        binding.tilMonthlyPrice.error = null
        updatePriceSuffixes()
        refreshRows()
        // حفظ فوري واحد (بدل انتظار مهلة الحفظ التلقائي) لأن المستخدم ضغط «حفظ» صراحةً.
        autoSaveJob?.cancel()
        saveSettings(silent = true)
        view?.showSnack(getString(R.string.st3_club_saved), SnackType.SUCCESS)
    }

    /** رمز دولة غير 970/972 (مثل ‎+962). يُستعمل عندما لا يكون أي زر في المجموعة محدداً. */
    private var customPrefix: String? = null

    private fun showCountryCodeDialog() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.whatsapp_code_hint)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            filters = arrayOf(InputFilter.LengthFilter(5))
            setText(customPrefix)
            setBackgroundResource(R.drawable.bg_input_glass)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
            val pad = resources.getDimensionPixelSize(R.dimen.spacing_lg)
            setPadding(pad, pad / 2, pad, pad / 2)
            textDirection = android.view.View.TEXT_DIRECTION_LTR
        }
        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_phone)
            .title(R.string.whatsapp_code_title)
            .content(input)
            .primary(R.string.action_confirm) {
                val digits = input.text.toString().toSafePhoneDigits().removePrefix("00")
                if (digits.length !in 1..4 || digits.startsWith("0")) {
                    input.error = getString(R.string.whatsapp_code_error)
                    false
                } else {
                    when (digits) {
                        "970" -> binding.rgWhatsappPrefix.check(R.id.rbPrefix970)
                        "972" -> binding.rgWhatsappPrefix.check(R.id.rbPrefix972)
                        else -> {
                            customPrefix = "+$digits"
                            binding.rgWhatsappPrefix.clearCheck()
                            refreshRows()
                            scheduleAutoSave()
                        }
                    }
                    true
                }
            }
            .secondary(R.string.action_cancel)
            .show()
    }

    /** اختيار مقدمة أرقام واتساب: ورقة سفلية بثلاثة خيارات تكتب في RadioGroup الأصلي المخفي. */
    private fun showPrefixPicker() {
        val ids = listOf(R.id.rbPrefixAuto, R.id.rbPrefix970, R.id.rbPrefix972)
        val labels = listOf(binding.rbPrefixAuto.text, binding.rbPrefix970.text, binding.rbPrefix972.text).map { it.toString() } +
            (getString(R.string.whatsapp_code_other) + (customPrefix?.takeIf { binding.rgWhatsappPrefix.checkedRadioButtonId == -1 }?.let { " ($it)" } ?: ""))
        val checked = binding.rgWhatsappPrefix.checkedRadioButtonId
        val current = if (checked == -1) ids.size else ids.indexOf(checked).coerceAtLeast(0)
        ChoiceSheet(
            context = requireContext(),
            title = getString(R.string.st3_whatsapp_sheet_title),
            options = labels,
            selected = current,
            note = getString(R.string.st3_whatsapp_sheet_note),
            onPick = { which -> if (which < ids.size) binding.rgWhatsappPrefix.check(ids[which]) else showCountryCodeDialog() }
        ).show()
    }

    private fun expiryDaysLabelRes(days: Int): Int = when (days) {
        1 -> R.string.st_expiry_days_1
        7 -> R.string.st_expiry_days_7
        else -> R.string.st_expiry_days_3
    }

    /** اختيار مدة التذكير قبل الانتهاء: ورقة سفلية مع مخطط زمني؛ يُحفظ تلقائياً كبقية الإعدادات. */
    private fun showExpiryDaysPicker() {
        val values = listOf(1, 3, 7)
        val phrases = listOf(R.string.st3_expiry_days_phrase_1, R.string.st3_expiry_days_phrase_3, R.string.st3_expiry_days_phrase_7)
        ChoiceSheet(
            context = requireContext(),
            title = getString(R.string.st3_expiry_sheet_title),
            options = values.map { getString(expiryDaysLabelRes(it)) },
            selected = values.indexOf(expiryDays).coerceAtLeast(0),
            timelineDays = values,
            captionFor = { i -> getString(R.string.st3_expiry_caption, getString(phrases[i])) },
            onPick = { which ->
                if (_binding != null && values[which] != expiryDays) {
                    expiryDays = values[which]
                    refreshRows()
                    scheduleAutoSave()
                }
            }
        ).show()
    }

    /** يظهر صف المدة فقط والتنبيه مفعّل، كي لا يوحي بإعداد لا أثر له. */
    private fun updateExpiryDaysVisibility() {
        binding.containerExpiryDays.visibleIf(binding.switchNotifyExpiry.isChecked)
    }

    private fun updatePriceSuffixes() {
        val currency = binding.etCurrency.text?.toString()?.trim().takeIf { !it.isNullOrEmpty() } ?: "₪"
        binding.tilDailyPrice.suffixText = currency
        binding.tilWeeklyPrice.suffixText = currency
        binding.tilMonthlyPrice.suffixText = currency
    }

    /** يعطّل كل أزرار الإجراءات ويُظهر مؤشر تحميل صغير أثناء أي عملية حفظ/نسخ/استعادة */
    private fun setBusy(isBusy: Boolean) {
        binding.progressSettings.visibleIf(isBusy)
        val enabled = !isBusy
        binding.btnBackupNow.isEnabled = enabled
        binding.btnRestoreBackup.isEnabled = enabled
        binding.rowUndoRestore.isEnabled = enabled
        binding.btnExportCsv.isEnabled = enabled
    }

    private fun loadSettings() {
        viewLifecycleOwner.lifecycleScope.launch {
            bindSettings(repository.getSettingsOnce())
        }
    }

    private fun bindSettings(settings: GymSettingsEntity) {
        settingsLoaded = false // تعبئة القيم ليست تعديلاً من المستخدم
        binding.etGymName.setText(settings.gymName)
        // يُطابَق رمز العملة المحفوظ مع إحدى الخيارات الثلاثة كي يظهر مختاراً في
        // المنتقي؛ لو كان رمزاً حراً قديماً (من قبل هذا الإصلاح) لا يطابق أياً
        // منها، يبقى selectedCurrency فارغاً لكن يظل معروضاً كما هو دون فرض
        // قيمة مختلفة على المستخدم قبل أن يفتح المنتقي بنفسه.
        selectedCurrency = currencyOptions.firstOrNull { it.symbol == settings.currencySymbol }
        binding.etCurrency.setText(settings.currencySymbol)
        binding.etDailyPrice.setText(settings.dailyPrice.toCleanString())
        binding.etWeeklyPrice.setText(settings.weeklyPrice.toCleanString())
        binding.etMonthlyPrice.setText(settings.monthlyPrice.toCleanString())
        updatePriceSuffixes()

        when (settings.whatsappPrefix) {
            "+970" -> binding.rgWhatsappPrefix.check(R.id.rbPrefix970)
            "+972" -> binding.rgWhatsappPrefix.check(R.id.rbPrefix972)
            null -> binding.rgWhatsappPrefix.check(R.id.rbPrefixAuto)
            else -> {
                customPrefix = settings.whatsappPrefix
                binding.rgWhatsappPrefix.clearCheck()
                refreshRows()
            }
        }

        binding.switchNotifyExpiry.isChecked = settings.notifyExpiry
        expiryDays = settings.expiryDays.takeIf { it == 1 || it == 3 || it == 7 } ?: 3
        refreshRows()
        updateExpiryDaysVisibility()
        binding.switchNotifyUnpaid.isChecked = settings.notifyUnpaid
        binding.switchHideAmounts.isChecked = settings.hideAmounts && AppLockManager.isEnabled()
        // تُربط المستمعات بعد ضبط القيم الأولية حتى لا يُحفظ التحميل نفسه كتعديل.
        binding.switchNotifyExpiry.setOnCheckedChangeListener { _, _ ->
            updateExpiryDaysVisibility()
            scheduleAutoSave()
        }
        binding.switchNotifyUnpaid.setOnCheckedChangeListener { _, _ -> scheduleAutoSave() }
        binding.switchHideAmounts.setOnCheckedChangeListener { _, _ -> scheduleAutoSave() }
        snapSwitches()
        settingsLoaded = true
    }

    /** يؤجّل الحفظ 600ms ليُجمَّع أكثر من تغيير متتالٍ في حفظة واحدة. */
    private fun scheduleAutoSave() {
        if (!settingsLoaded || _binding == null) return
        autoSaveDirty = true
        autoSaveJob?.cancel()
        autoSaveJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(600)
            saveSettings(silent = true)
        }
    }

    private fun showAutoSaveStatus(saving: Boolean) {
        val b = _binding ?: return
        statusResetJob?.cancel()
        b.tvSettingsStatus.visibility = android.view.View.VISIBLE
        b.tvSettingsStatus.setText(if (saving) R.string.st_autosave_saving else R.string.st_autosave_saved)
        if (!saving) {
            statusResetJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(1800)
                _binding?.tvSettingsStatus?.visibility = android.view.View.INVISIBLE
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pagesController?.let { outState.putInt("settings_page", it.page) }
    }

    override fun onPause() {
        super.onPause()
        // مغادرة الشاشة قبل انقضاء التأخير: احفظ فوراً كي لا يضيع آخر تعديل.
        if (autoSaveDirty && settingsLoaded && _binding != null) {
            autoSaveJob?.cancel()
            saveSettings(silent = true)
        }
    }

    private fun saveSettings(silent: Boolean = false) {
        val gymName = binding.etGymName.text?.toString()?.trim().orEmpty()
        if (gymName.isEmpty()) {
            binding.tilGymName.error = getString(R.string.setup_error_gym_name)
            refreshRows()
            return
        }
        binding.tilGymName.error = null

        // toSafeDoubleOrNull (لا toDoubleOrNull القياسية) لقبول الأرقام العربية-الهندية،
        // بنفس المعالجة المطبَّقة على نفس الحقول تماماً في شاشة الإعداد الأولي وشاشة
        // إضافة/تعديل عضو — بدونها كان نفس الرقم يُقبل هناك ويُرفَض هنا فقط.
        val daily = binding.etDailyPrice.text?.toString()?.toSafeMoneyOrNull()
        val weekly = binding.etWeeklyPrice.text?.toString()?.toSafeMoneyOrNull()
        val monthly = binding.etMonthlyPrice.text?.toString()?.toSafeMoneyOrNull()

        // كل حقل يُرفض أيضاً إن كان صفراً أو سالباً — بدونها كان يمكن حفظ سعر
        // 0/سالب كسعر افتراضي دائم للنادي من شاشة الإعدادات (بعكس شاشة الإعداد
        // الأولي التي تفحص هذا فقط). الرسالة تتغيّر حسب نوع الخطأ.
        binding.tilDailyPrice.error = when {
            daily == null -> getString(R.string.setup_error_price_field)
            daily <= 0 -> getString(R.string.setup_error_price_must_be_positive)
            else -> null
        }
        binding.tilWeeklyPrice.error = when {
            weekly == null -> getString(R.string.setup_error_price_field)
            weekly <= 0 -> getString(R.string.setup_error_price_must_be_positive)
            else -> null
        }
        binding.tilMonthlyPrice.error = when {
            monthly == null -> getString(R.string.setup_error_price_field)
            monthly <= 0 -> getString(R.string.setup_error_price_must_be_positive)
            else -> null
        }
        refreshRows()
        if (daily == null || weekly == null || monthly == null ||
            daily <= 0 || weekly <= 0 || monthly <= 0
        ) return

        val currency = binding.etCurrency.text?.toString()?.trim().takeIf { !it.isNullOrEmpty() } ?: "₪"
        val prefix = when (binding.rgWhatsappPrefix.checkedRadioButtonId) {
            R.id.rbPrefix970 -> "+970"
            R.id.rbPrefix972 -> "+972"
            -1 -> customPrefix
            else -> null
        }

        autoSaveDirty = false
        if (silent) showAutoSaveStatus(true) else setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            // NonCancellable: لو غادر المستخدم الشاشة أثناء الحفظ يكتمل الكتابة في القاعدة.
            withContext(NonCancellable) {
                // copy من الصف الحالي بدل كيان جديد: save() يستبدل الصف كاملاً (REPLACE)، فبناء
                // كيان جديد كان يصفّر حقولاً لا تعرضها هذه الشاشة (حساب Google وشعار النادي).
                repository.updateSettings { current ->
                    current.copy(
                        id = 1,
                        gymName = gymName,
                        dailyPrice = daily,
                        weeklyPrice = weekly,
                        monthlyPrice = monthly,
                        whatsappPrefix = prefix,
                        currencySymbol = currency,
                        notifyExpiry = binding.switchNotifyExpiry.isChecked,
                        expiryDays = expiryDays,
                        // بلا قفل تطبيق لا معنى للإخفاء (لا رمز يُطلب لإظهاره) فلا يُحفظ مفعّلاً.
                        hideAmounts = binding.switchHideAmounts.isChecked && AppLockManager.isEnabled(),
                        notifyUnpaid = binding.switchNotifyUnpaid.isChecked,
                        isSetupComplete = true
                    )
                }
            }
            if (silent) {
                showAutoSaveStatus(false)
            } else {
                setBusy(false)
                view?.showSnack(getString(R.string.settings_save_success), SnackType.SUCCESS)
            }
        }
    }

    private fun backupNow() {
        showBackupPasswordDialog { password -> runBackup(password) }
    }

    /** يطلب كلمة مرور (مع تأكيد) أو يسمح بنسخة بلا تشفير؛ الإلغاء لا يفعل شيئاً. */
    private fun showBackupPasswordDialog(
        allowSkip: Boolean = true,
        onCancel: (() -> Unit)? = null,
        onChosen: (CharArray?) -> Unit
    ) {
        val dialogBinding = DialogBackupPasswordBinding.inflate(layoutInflater)
        if (!allowSkip) dialogBinding.tvBackupPasswordMessage.setText(R.string.auto_backup_password_message)
        dialogBinding.root.setPadding(0, 0, 0, 0)
        val d = com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_lock)
            .title(R.string.backup_password_title)
            .content(dialogBinding.root)
            .onCancel { onCancel?.invoke() }
            .primary(R.string.backup_password_encrypt) { dialog ->
                val password = dialogBinding.etBackupPassword.text?.toString().orEmpty()
                val confirm = dialogBinding.etBackupPasswordConfirm.text?.toString().orEmpty()
                dialogBinding.tilBackupPassword.error = null
                dialogBinding.tilBackupPasswordConfirm.error = null
                when {
                    password.length < 6 -> {
                        dialogBinding.tilBackupPassword.error = getString(R.string.backup_password_too_short)
                        false
                    }
                    password != confirm -> {
                        dialogBinding.tilBackupPasswordConfirm.error = getString(R.string.backup_password_mismatch)
                        false
                    }
                    else -> { onChosen(password.toCharArray()); true }
                }
            }
        if (allowSkip) {
            d.secondary(R.string.backup_password_skip) { onChosen(null) }
            d.tertiary(R.string.action_cancel) { onCancel?.invoke() }
        } else {
            d.secondary(R.string.action_cancel) { onCancel?.invoke() }
        }
        d.show()
    }

    private fun enableAutoBackup(password: CharArray?) {
        val ctx = requireContext().applicationContext
        BackupPrefs.setPassword(ctx, password)
        password?.fill('\u0000')
        BackupPrefs.setAutoEnabled(ctx, true)
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = AutoBackupRunner.run(ctx, repository)
            if (!ok) BackupPrefs.setAutoEnabled(ctx, false)
            view?.showSnack(
                getString(if (ok) R.string.auto_backup_enabled_toast else R.string.auto_backup_failed_toast),
                if (ok) SnackType.SUCCESS else SnackType.ERROR
            )
            if (_binding != null) refreshAutoBackupUi()
        }
    }

    private fun refreshAutoBackupUi() {
        val ctx = requireContext()
        cloudPhotos?.onAutoBackupChanged()
        val enabled = BackupPrefs.isAutoEnabled(ctx)
        binding.switchAutoBackup.setOnCheckedChangeListener(null)
        binding.switchAutoBackup.isChecked = enabled
        binding.switchAutoBackup.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                showBackupPasswordDialog(allowSkip = false, onCancel = { refreshAutoBackupUi() }) { enableAutoBackup(it) }
            } else {
                BackupPrefs.disableAuto(ctx)
                refreshAutoBackupUi()
            }
        }
        val last = BackupPrefs.lastBackupAt(ctx)
        binding.tvAutoBackupStatus.text = when {
            BackupPrefs.lastError(ctx) == "no_password" -> getString(R.string.auto_backup_status_no_password)
            BackupPrefs.lastError(ctx) != null -> getString(R.string.auto_backup_status_error)
            !enabled -> getString(R.string.auto_backup_status_off)
            last == 0L -> getString(R.string.auto_backup_status_never)
            else -> getString(
                R.string.auto_backup_status_last,
                AndroidDateUtils.formatDateTime(
                    ctx, last,
                    AndroidDateUtils.FORMAT_SHOW_DATE or AndroidDateUtils.FORMAT_SHOW_TIME or AndroidDateUtils.FORMAT_ABBREV_MONTH
                )
            )
        }
    }

    /** سطر الحالة تحت عنوان القسم: كهرماني حتى تُرسل نسخة خارج الهاتف، ثم أخضر مع تاريخها. */
    private fun refreshBackupGuard() {
        if (_binding == null) return
        val ctx = requireContext()
        val last = BackupPrefs.lastSharedAt(ctx)
        val stale = last == 0L || System.currentTimeMillis() - last > BackupPrefs.EXTERNAL_COPY_MAX_AGE_MS
        binding.tvDataStatus.text =
            if (stale) getString(R.string.st3_bk_phone_only)
            else getString(R.string.st3_bk_external_last, formatBackupTime(last))
        binding.tvDataStatus.setTextColor(
            androidx.core.content.ContextCompat.getColor(ctx, if (stale) R.color.backup_warn else R.color.home_mint)
        )
    }

    private fun runBackup(password: CharArray?) {
        setBusy(true)
        showBackupProgress()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val file = BackupManager.createBackupFile(requireContext(), repository, password) { processed, total ->
                    updateBackupProgress(processed, total)
                }
                view?.showSnack(
                    getString(R.string.settings_backup_success_with_size, BackupManager.formatFileSize(file.length())),
                    SnackType.SUCCESS
                )
                BackupManager.shareBackupFile(requireContext(), file)
                if (_binding != null) { refreshAutoBackupUi(); refreshBackupGuard() }
            } catch (e: Exception) {
                view?.showSnack(getString(R.string.settings_backup_error), SnackType.ERROR)
            } finally {
                hideBackupProgress()
                setBusy(false)
            }
        }
    }

    /**
     * البند 26: تُظهر شريط تقدّم محدَّد (نسبة مئوية حقيقية) بدل مؤشر دوّار عام
     * أثناء النسخ الاحتياطي/الاستعادة تحديداً، حيث يهمّ حجم البيانات فعلياً.
     */
    private fun showBackupProgress() {
        binding.containerBackupProgress.visibleIf(true)
        binding.progressBackupDeterminate.progress = 0
        binding.tvBackupProgressDetail.text = getString(R.string.settings_progress_detail, 0, 0, 0)
    }

    private fun hideBackupProgress() {
        binding.containerBackupProgress.visibleIf(false)
    }

    private fun updateBackupProgress(processed: Int, total: Int) {
        val percent = if (total <= 0) 0 else (processed * 100 / total).coerceIn(0, 100)
        binding.progressBackupDeterminate.progress = percent
        binding.tvBackupProgressDetail.text = getString(R.string.settings_progress_detail, percent, processed, total)
    }

    /**
     * الخطوة 1: قراءة النسخة والتحقق منها دون أي تغيير. الملف التالف أو كلمة المرور الخاطئة
     * يفشلان هنا، قبل أن يُمسّ شيء. الحوار يُعرض بعد finally حتى لا يبقى التطبيق "مشغولاً" خلفه.
     */
    private fun previewRestore(uri: android.net.Uri, password: CharArray?) {
        setBusy(true)
        showBackupProgress()
        viewLifecycleOwner.lifecycleScope.launch {
            var askPassword = false
            var preview: BackupManager.BackupPreview? = null
            var currentMembers = 0
            var currentSubs = 0
            try {
                preview = BackupManager.previewBackup(requireContext(), uri, password) { processed, total ->
                    updateBackupProgress(processed, total)
                }
                currentMembers = repository.getAllMembersRaw().size
                currentSubs = repository.getAllSubscriptionsRaw().size
            } catch (e: BackupPasswordRequiredException) {
                askPassword = true
            } catch (e: BackupWrongPasswordException) {
                view?.showSnack(getString(R.string.backup_wrong_password), SnackType.ERROR)
                askPassword = true
            } catch (e: Exception) {
                showInvalidFileDialog()
            } finally {
                setBusy(false)
                hideBackupProgress()
            }
            if (askPassword) promptRestorePassword(uri)
            else if (preview != null && _binding != null) confirmRestore(preview, currentMembers, currentSubs)
        }
    }

    private fun showInvalidFileDialog() {
        if (_binding == null) return
        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_info, com.gympro.manager.ui.St5Dialog.Tone.WARNING)
            .title(R.string.restore_invalid_title)
            .message(R.string.restore_invalid_message)
            .primary(R.string.restore_pick_another) { restoreLauncher.launch(arrayOf("*/*")); true }
            .secondary(R.string.action_cancel)
            .show()
    }

    /** الخطوة 2: يرى المستخدم ما سيُستبدل بما (التاريخ والأعداد) قبل أن يوافق. */
    private fun confirmRestore(preview: BackupManager.BackupPreview, currentMembers: Int, currentSubs: Int) {
        val date = preview.createdAt?.let { formatBackupTime(it) } ?: getString(R.string.restore_date_unknown)
        val message = StringBuilder(
            getString(
                R.string.restore_preview_message,
                date, preview.memberCount, preview.subscriptionCount, currentMembers, currentSubs
            )
        )
        val dangerous = preview.memberCount < currentMembers
        if (preview.memberCount == 0 && currentMembers > 0) {
            message.append("\n\n").append(getString(R.string.restore_warning_empty))
        } else if (dangerous) {
            message.append("\n\n").append(getString(R.string.restore_warning_fewer, currentMembers - preview.memberCount))
        }
        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_restore, if (dangerous) com.gympro.manager.ui.St5Dialog.Tone.WARNING else com.gympro.manager.ui.St5Dialog.Tone.NEUTRAL)
            .title(R.string.settings_restore_confirm_title)
            .message(message.toString())
            .primary(if (dangerous) R.string.restore_action_replace else R.string.action_confirm) { doRestore(preview); true }
            .secondary(R.string.action_cancel)
            .show()
    }

    /** الخطوة 3: نسخة أمان أولاً (فشلها يوقف العملية كلها)، ثم الاستبدال. */
    private fun doRestore(preview: BackupManager.BackupPreview) {
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                try {
                    BackupManager.saveSafetyCopy(requireContext(), repository)
                } catch (e: Exception) {
                    view?.showSnack(getString(R.string.restore_safety_failed), SnackType.ERROR)
                    return@launch
                }
                BackupManager.applyBackup(requireContext(), repository, preview)
                com.gympro.manager.utils.CloudPhotoSync.scheduleIfEnabled(requireContext())
                view?.showSnack(getString(R.string.restore_success_with_undo), SnackType.SUCCESS)
                loadSettings()
            } catch (e: Exception) {
                view?.showSnack(e.message ?: getString(R.string.settings_restore_error), SnackType.ERROR)
            } finally {
                setBusy(false)
                refreshUndoRestoreRow()
            }
        }
    }

    private fun formatBackupTime(millis: Long): String =
        java.text.SimpleDateFormat("yyyy/MM/dd  HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(millis))

    /** صف "التراجع عن آخر استعادة": يظهر فقط ما دامت نسخة الأمان موجودة وصالحة. */
    private fun refreshUndoRestoreRow() {
        if (_binding == null) return
        val saved = BackupManager.safetyCopyTime(requireContext())
        binding.rowUndoRestore.visibleIf(saved != null)
        if (saved != null) {
            binding.tvUndoRestoreInfo.text = getString(R.string.restore_undo_info, formatBackupTime(saved))
        }
    }

    private fun confirmUndoRestore() {
        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_restore)
            .title(R.string.restore_undo_title)
            .message(R.string.restore_undo_confirm_message)
            .primary(R.string.restore_undo_action) {
                setBusy(true)
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val ok = BackupManager.restoreSafetyCopy(requireContext(), repository)
                        view?.showSnack(
                            getString(if (ok) R.string.restore_undo_success else R.string.restore_undo_missing),
                            if (ok) SnackType.SUCCESS else SnackType.ERROR
                        )
                        if (ok) loadSettings()
                    } catch (e: Exception) {
                        view?.showSnack(e.message ?: getString(R.string.settings_restore_error), SnackType.ERROR)
                    } finally {
                        setBusy(false)
                        refreshUndoRestoreRow()
                    }
                }
                true
            }
            .secondary(R.string.action_cancel)
            .show()
    }

    private fun promptRestorePassword(uri: android.net.Uri) {
        if (_binding == null) return
        val dialogBinding = DialogBackupPasswordBinding.inflate(layoutInflater)
        dialogBinding.tvBackupPasswordMessage.setText(R.string.restore_password_message)
        dialogBinding.tilBackupPasswordConfirm.visibleIf(false)
        dialogBinding.root.setPadding(0, 0, 0, 0)
        com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_lock)
            .title(R.string.restore_password_title)
            .content(dialogBinding.root)
            .primary(R.string.restore_password_action) {
                previewRestore(uri, dialogBinding.etBackupPassword.text?.toString().orEmpty().toCharArray())
                true
            }
            .secondary(R.string.action_cancel)
            .show()
    }

    /** سؤال واحد واضح: أين يذهب ملف Excel؟ */
    private fun exportMembers() {
        val dialog = com.gympro.manager.ui.St5Dialog(requireContext())
            .icon(R.drawable.ic_st5_export)
            .title(R.string.settings_export_excel)
            .message(R.string.export_message)
        if (PhoneFiles.canUseDownloads) {
            dialog.primary(R.string.export_save_phone) { exportMembers(toPhone = true); true }
                .secondary(R.string.export_send) { exportMembers(toPhone = false) }
        } else {
            dialog.primary(R.string.export_send) { exportMembers(toPhone = false); true }
                .secondary(R.string.action_cancel)
        }
        dialog.show()
    }

    private fun exportMembers(toPhone: Boolean) {
        setBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val members = repository.observeActiveMembers("").first()
                val file = BackupManager.exportMembersXlsx(requireContext(), members)
                val mime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                if (toPhone && PhoneFiles.canUseDownloads) {
                    PhoneFiles.saveToDownloads(requireContext(), file, mime)
                    view?.showSnack(getString(R.string.export_saved), SnackType.SUCCESS)
                } else {
                    BackupManager.shareFile(requireContext(), file, mime)
                }
            } catch (e: Exception) {
                view?.showSnack(getString(R.string.settings_export_csv_error), SnackType.ERROR)
            } finally {
                setBusy(false)
            }
        }
    }

    fun showAbout() {
        val view = layoutInflater.inflate(R.layout.dialog_st5_about, null)
        view.findViewById<android.widget.TextView>(R.id.tvAboutVersion).text =
            getString(R.string.st5_version, BuildConfig.VERSION_NAME)
        val dialog = MaterialAlertDialogBuilder(requireContext()).setView(view).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        view.findViewById<android.view.View>(R.id.btnAboutDone).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    override fun onDestroyView() {
        clubSheet?.dismiss()
        clubSheet = null
        pagesController = null
        settingsLoaded = false
        autoSaveJob?.cancel()
        statusResetJob?.cancel()
        cloudPhotos = null
        super.onDestroyView()
        _binding = null
    }
}
