package com.gympro.manager.ui.dashboard

import com.gympro.manager.utils.bindMemberAvatar
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import com.gympro.manager.GymApplication
import com.gympro.manager.R
import com.gympro.manager.databinding.FragmentDashboardBinding
import com.gympro.manager.model.MemberFilter
import com.gympro.manager.model.MemberListItem
import com.gympro.manager.model.PaymentStatus
import com.gympro.manager.ui.main.MainActivity
import com.gympro.manager.ui.members.AddEditMemberActivity
import com.gympro.manager.ui.members.MemberDetailActivity
import com.gympro.manager.security.AmountsGate
import com.gympro.manager.utils.CurrencyFormatter
import com.gympro.manager.utils.DateUtils
import com.gympro.manager.utils.Haptic
import com.gympro.manager.utils.NotificationNudge
import com.gympro.manager.utils.haptic
import com.gympro.manager.utils.setOnSingleClickListener
import com.gympro.manager.utils.visibleIf
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!

    private val viewModel: DashboardViewModel by viewModels {
        DashboardViewModel.Factory((requireActivity().application as GymApplication).repository)
    }

    private lateinit var expiringAdapter: DashboardMemberAdapter
    private var skeletonPulse: ObjectAnimator? = null
    private val bars = mutableListOf<View>()

    // حركات خفيفة: عدّ تصاعدي للمبلغ، نمو الأعمدة، ظهور متدرّج للأقسام، ونبض نقطة الجرس.
    private var shownAmount = 0.0
    private var amountAnimator: ValueAnimator? = null
    private var dotPulse: ObjectAnimator? = null
    private var emptyMotion: HomeEmptyMotion? = null
    private var entrancePending = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // حشوة شريط الحالة تضيفها MainActivity على fragmentContainer، فلا نكررها هنا
        setupScrollMotion()
        setupGreeting()
        setupBars()
        setupPeriodSwitch()
        setupBell()
        setupLists()
        setupStatCardClicks()
        setupEmptyStateMotion()
        observeState()
    }

    /**
     * البطاقات الثلاث (الأعضاء/غير المدفوعين/القريبين من الانتهاء) كانت تبدو تفاعلية
     * (ارتفاع + أيقونة) لكنها بلا أي إجراء عند النقر. الآن تنقل لقائمة الأعضاء مفلترة
     * مسبقاً بدل إجبار المستخدم على الذهاب لتبويب الأعضاء وتطبيق الفلتر يدوياً.
     */
    private fun setupStatCardClicks() {
        binding.cardActiveMembers.setOnSingleClickListener {
            (activity as? MainActivity)?.openMembersFiltered(MemberFilter.ACTIVE)
        }
        binding.cardUnpaid.setOnSingleClickListener {
            (activity as? MainActivity)?.openMembersFiltered(MemberFilter.UNPAID)
        }
        binding.cardExpiringSoon.setOnSingleClickListener {
            (activity as? MainActivity)?.openMembersFiltered(MemberFilter.EXPIRING_SOON)
        }
    }

    /**
     * تحية مبنية على وقت اليوم الحالي (ساعة الجهاز). سابقاً كانت أي ساعة خارج نطاق
     * "الصباح" (5-16) تُصنَّف "مساء الخير" — بما في ذلك 0 إلى 4 فجراً، وهي ليست مساءً
     * منطقياً بل ساعات متأخرة من الليل/فجر مبكر. الآن تُفرَد كنطاق ثالث بتحية محايدة
     * لا ترتبط بوقت مساء أو صباح محدَّد، بدل قول "مساء الخير" لصاحب نادٍ يفتح التطبيق
     * الساعة 3 فجراً مثلاً.
     */
    /** صورة النادي المختارة من الإعدادات؛ وإلا يبقى الحرف الأول من الاسم. */
    private fun showGymPhoto() {
        val file = java.io.File(requireContext().filesDir, "gym_photo.jpg")
        val bitmap = if (file.exists()) android.graphics.BitmapFactory.decodeFile(file.path) else null
        if (bitmap == null) {
            // حُذفت الصورة من الإعدادات: نعيد الخلفية الافتراضية والحرف الأول
            binding.tvAvatar.setBackgroundResource(R.drawable.bg_home_avatar)
            binding.tvAvatar.text = viewModel.uiState.value.gymName.trim().firstOrNull()?.uppercase() ?: "؟"
            return
        }
        val side = minOf(bitmap.width, bitmap.height)
        val square = android.graphics.Bitmap.createBitmap(
            bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        binding.tvAvatar.background = androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
            .create(resources, square).apply { isCircular = true }
        binding.tvAvatar.text = ""
    }

    /** حركة مرتبطة بالتمرير: الخلفية تتحرك أبطأ من المحتوى والرأس يتلاشى بهدوء. */
    private fun setupScrollMotion() {
        binding.scrollDashboardContent.setOnScrollChangeListener { _, _, y, _, _ ->
            val b = _binding ?: return@setOnScrollChangeListener
            val range = 96 * resources.displayMetrics.density
            val p = (y / range).coerceIn(0f, 1f)
            b.homeOrbs.translationY = -y * 0.25f
            b.homeHeader.alpha = 1f - p * 0.7f
        }
    }

    /** لون المؤشر يعبّر عن حالته، والصفر يبقى هادئاً كي لا ينبّه بلا سبب. */
    private fun styleKpi(number: android.widget.TextView, count: Int, activeColor: Int) {
        val color = androidx.core.content.ContextCompat.getColor(
            requireContext(), if (count > 0) activeColor else R.color.home_mute)
        number.setTextColor(color)
        // الأيقونة هي العنصر التالي للرقم في نفس السطر
        val row = number.parent as ViewGroup
        (row.getChildAt(1) as android.widget.ImageView).imageTintList =
            android.content.res.ColorStateList.valueOf(color)
    }

    private fun setupGreeting() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        binding.tvGreeting.text = when (hour) {
            in 5..11 -> getString(R.string.dashboard_greeting_morning)
            in 12..23 -> getString(R.string.dashboard_greeting_evening)
            else -> getString(R.string.dashboard_greeting_night)
        }
    }

    /** أعمدة الرسم المصغّر السبعة (آخر 7 أيام): الأقدم أولاً، واليوم (الأخير) أبيض ناصع. */
    private fun setupBars() {
        val density = resources.displayMetrics.density
        val gap = (5 * density).toInt()
        binding.barsContainer.removeAllViews()
        bars.clear()
        repeat(BAR_COUNT) { index ->
            val bar = View(requireContext()).apply {
                setBackgroundResource(if (index == BAR_COUNT - 1) R.drawable.bg_home_bar_current else R.drawable.bg_home_bar)
            }
            val lp = LinearLayout.LayoutParams(0, (BAR_MIN_FRACTION * BAR_AREA_DP * density).toInt(), 1f)
            if (index > 0) lp.marginStart = gap
            binding.barsContainer.addView(bar, lp)
            bars += bar
        }
    }

    private fun bindBars(values: List<Double>) {
        val density = resources.displayMetrics.density
        val max = values.maxOrNull()?.takeIf { it > 0.0 } ?: 0.0
        bars.forEachIndexed { index, bar ->
            val value = values.getOrElse(index) { 0.0 }
            val fraction = if (max > 0.0) (value / max).toFloat().coerceAtLeast(BAR_MIN_FRACTION) else BAR_MIN_FRACTION
            val lp = bar.layoutParams
            val newHeight = (fraction * BAR_AREA_DP * density).toInt()
            if (lp.height != newHeight) {
                lp.height = newHeight
                bar.layoutParams = lp
            }
            bar.pivotY = newHeight.toFloat()
        }
    }

    /** مفتاح "الشهر | الأسبوع | اليوم" داخل بطاقة الإيرادات. */
    private fun setupPeriodSwitch() {
        mapOf(
            binding.segDay to RevenuePeriod.DAY,
            binding.segWeek to RevenuePeriod.WEEK,
            binding.segMonth to RevenuePeriod.MONTH
        ).forEach { (view, period) ->
            view.setOnClickListener {
                if (viewModel.uiState.value.period != period) {
                    it.haptic(Haptic.TICK)
                    viewModel.setPeriod(period)
                }
            }
        }
    }

    /**
     * الجرس: النقطة الحمراء تظهر عند وجود ما يستدعي الانتباه (غير مدفوعين أو اشتراكات توشك على
     * الانتهاء)، والنقر يفتح قائمة الأعضاء مفلترة على الأهم (غير المدفوعين أولاً).
     */
    private fun setupBell() {
        binding.bellTip.setOnClickListener { binding.btnBell.performClick() }
        binding.btnBell.setOnSingleClickListener {
            if (!NotificationNudge.isEnabled(requireContext())) {
                hideBellTip()
                (activity as? MainActivity)?.requestEnableNotifications()
                return@setOnSingleClickListener
            }
            val state = viewModel.uiState.value
            val filter = when {
                state.unpaidCount > 0 -> MemberFilter.UNPAID
                state.expiringSoonCount > 0 -> MemberFilter.EXPIRING_SOON
                else -> null
            }
            if (filter != null) {
                (activity as? MainActivity)?.openMembersFiltered(filter)
            } else {
                android.widget.Toast.makeText(requireContext(), R.string.home_no_alerts, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun formatAmount(value: Double): String {
        val rounded = Math.round(value * 100) / 100.0
        return if (rounded == Math.rint(rounded) && Math.abs(rounded) < 1e15) {
            String.format(Locale.US, "%,d", rounded.toLong())
        } else {
            String.format(Locale.US, "%,.2f", rounded)
        }
    }

    /** أخضر للزيادة، أحمر للنقصان، وزجاجي محايد عند عدم التغيّر. */
    private fun styleDelta(delta: Int) {
        val (bg, fg) = when {
            delta > 0 -> R.drawable.bg_home_delta_up to R.color.home_delta_up_text
            delta < 0 -> R.drawable.bg_home_delta_down to R.color.home_delta_down_text
            else -> R.drawable.bg_home_chip to R.color.home_on_dark
        }
        binding.tvRevenueDelta.setBackgroundResource(bg)
        binding.tvRevenueDelta.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), fg))
    }

    private fun deltaText(period: RevenuePeriod, delta: Int): String {
        val arrow = when {
            delta > 0 -> "↗"
            delta < 0 -> "↘"
            else -> "→"
        }
        val res = when (period) {
            RevenuePeriod.DAY -> R.string.home_delta_day
            RevenuePeriod.WEEK -> R.string.home_delta_week
            RevenuePeriod.MONTH -> R.string.home_delta_month
        }
        return getString(res, arrow, Math.abs(delta))
    }

    /** "بعد يومين" / "بعد 3 أيام" … بدل "باقي N يوم" القديمة (نصوص تصميم HTML). */
    private fun expiryText(days: Int): String = when {
        days <= 0 -> getString(R.string.home_in_today)
        days == 1 -> getString(R.string.home_in_one_day)
        days == 2 -> getString(R.string.home_in_two_days)
        days in 3..10 -> getString(R.string.home_in_days, days)
        else -> getString(R.string.home_in_days_many, days)
    }

    /**
     * "مستحق منذ أسبوع" … محسوبة من بداية آخر اشتراك غير مسدَّد. إن كان آخر اشتراك مسدَّداً
     * والدَّين من اشتراكات أقدم (لا تاريخ دقيق لها في الصف المجمَّع) نعرض "رصيد متأخر" بدل
     * تاريخ قد يكون مضللاً.
     */
    private fun dueText(member: MemberListItem): String {
        val start = member.startDate
        if (start == null || member.lastSubscriptionStatus() == PaymentStatus.PAID) {
            return getString(R.string.home_due_balance)
        }
        val d = DateUtils.daysBetween(start, DateUtils.now())
        return when {
            d <= 0 -> getString(R.string.home_due_today)
            d == 1 -> getString(R.string.home_due_one_day)
            d == 2 -> getString(R.string.home_due_two_days)
            d < 7 -> getString(R.string.home_due_days, d)
            d < 14 -> getString(R.string.home_due_one_week)
            d < 21 -> getString(R.string.home_due_two_weeks)
            d < 30 -> getString(R.string.home_due_weeks, d / 7)
            d < 60 -> getString(R.string.home_due_one_month)
            d < 90 -> getString(R.string.home_due_two_months)
            d < 365 -> getString(R.string.home_due_months, minOf(d / 30, 11))
            else -> getString(R.string.home_due_over_year)
        }
    }

    /**
     * صفوف "لم يدفعوا بعد": قائمة قصيرة (حتى 4) تُبنى كصفوف عادية داخل البطاقة، فيتمدّد ارتفاع
     * البطاقة مع محتواها دائماً (RecyclerView داخل ScrollView كان يُقاس بارتفاع صف واحد).
     * الباقي يصل إليه المستخدم عبر "عرض الكل".
     */
    private fun bindUnpaidRows(items: List<MemberListItem>) {
        val container = binding.listUnpaid
        container.removeAllViews()
        val currency = viewModel.uiState.value.currency
        items.take(UNPAID_ROWS).forEachIndexed { index, member ->
            val row = com.gympro.manager.databinding.ItemDashboardUnpaidBinding.inflate(layoutInflater, container, false)
            row.divider.visibility = if (index == 0) View.GONE else View.VISIBLE
            row.tvInitial.bindMemberAvatar(member.name, member.photoPath)
            row.tvName.text = member.name
            row.tvSubtitle.text = dueText(member)
            row.tvAmount.text = CurrencyFormatter.format(member.outstandingBalance, currency)
            row.rowRoot.setOnSingleClickListener { openMember(member.id) }
            row.btnPay.setOnSingleClickListener { openMember(member.id) }
            container.addView(row.root)
        }
    }

    private fun setupLists() {
        expiringAdapter = DashboardMemberAdapter(
            subtitleProvider = { member ->
                // درجة الاستعجال: اليوم أو غداً بلون coral، وما بعده بالكهرماني (amber) كما في التصميم.
                val days = DateUtils.daysRemaining(member.endDate ?: 0L)
                val text = expiryText(days)
                if (days <= 1) SubtitlePill(text, R.drawable.bg_home_pill_coral, R.color.home_coral)
                else SubtitlePill(text, R.drawable.bg_home_pill_amber, R.color.home_amber)
            },
            onClick = { openMember(it.id) }
        )
        binding.rvExpiringSoon.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        binding.rvExpiringSoon.adapter = expiringAdapter

        // 6.2: snap لضبط توقف التمرير على بطاقة كاملة بدل منتصف بطاقة، مع الإطلالة الجزئية
        // من حواف الشاشة (المهيّأة في XML عبر margin/padding سالبَين) كإيحاء بوجود المزيد.
        LinearSnapHelper().attachToRecyclerView(binding.rvExpiringSoon)

        // "عرض الكل" (6.2): يفتح فلتر الأعضاء الموجود أصلاً بدل تكرار منطق العرض هنا.
        binding.btnViewAllExpiring.setOnSingleClickListener {
            (activity as? MainActivity)?.openMembersFiltered(MemberFilter.EXPIRING_SOON)
        }
        binding.btnViewAllUnpaid.setOnSingleClickListener {
            (activity as? MainActivity)?.openMembersFiltered(MemberFilter.UNPAID)
        }

        // زر "إضافة أول عضو" في حالة الصالة الجديدة: نفس إجراء الزر العائم.
        binding.btnEmptyAddMember.setOnSingleClickListener {
            startActivity(Intent(requireContext(), AddEditMemberActivity::class.java))
        }
    }

    private fun openMember(id: Long) {
        startActivity(Intent(requireContext(), MemberDetailActivity::class.java).putExtra(MemberDetailActivity.EXTRA_MEMBER_ID, id))
    }

    /**
     * البند 7: يضبط وصف Accessibility مُجمَّع (تسمية + قيمة + تلميح الإجراء) على كل
     * بطاقة إحصائية قابلة للنقر، بدل ترك قارئ الشاشة يقرأ عناصرها الفرعية بترتيب
     * الشجرة الافتراضي (الرقم قبل التسمية، وبلا أي إشارة أن البطاقة قابلة للنقر
     * أصلاً). الأيقونات الزخرفية داخل كل بطاقة تبقى مستبعَدة من شجرة الوصول
     * (importantForAccessibility="no" في XML) لأن هذا الوصف الموحَّد يغنيها تماماً.
     * بطاقة "إيرادات اليوم" غير قابلة للنقر أصلاً (راجع setupStatCardClicks)، فلا
     * تحتاج وصفاً موحَّداً مماثلاً — قراءة عنصريها الفرعيين تكفي كما هي.
     */
    private fun updateStatCardAccessibilityLabels(state: DashboardUiState) {
        binding.cardActiveMembers.contentDescription = getString(
            R.string.dashboard_card_content_description,
            getString(R.string.dashboard_active_members),
            state.activeCount.toString()
        )
        binding.cardUnpaid.contentDescription = getString(
            R.string.dashboard_card_content_description,
            getString(R.string.dashboard_unpaid_count),
            state.unpaidCount.toString()
        )
        binding.cardExpiringSoon.contentDescription = getString(
            R.string.dashboard_card_content_description,
            getString(R.string.dashboard_expiring_soon),
            state.expiringSoonCount.toString()
        )
    }

    /** عدّاد بجانب عنوان القسم مثل "(5)" بلون الحالة؛ يختفي عند الصفر. */
    private fun bindSectionCount(view: android.widget.TextView, count: Int) {
        view.text = count.toString()
        view.visibleIf(count > 0)
    }

    /**
     * حركة الحالات الفارغة (درع/حلقة تحصيل/تقويم/صفوف شبحية): الرسوم الكبيرة ترسم نفسها بنفسها
     * (ShieldArtView, CollectRingArtView, CalendarArtView, SheenView) والباقي يقوده HomeEmptyMotion.
     */
    private fun setupEmptyStateMotion() {
        binding.ghostSheen.configure(cornerDp = 24f, peakAlpha = 0.09f, periodMs = 4_200L, sweepMs = 1_600L, delayMs = 800L)
        emptyMotion = HomeEmptyMotion(binding)
    }

    /**
     * 7.2: وميض خفيف مستمر على هيكل الـ Skeleton (تذبذب alpha بدل شكل ثابت جامد)
     * لإيصال إحساس "جارٍ التحميل" فعلياً، لا مجرد بطاقات رمادية ساكنة.
     */
    private fun startSkeletonPulse() {
        skeletonPulse = ObjectAnimator.ofFloat(binding.skeletonDashboard, "alpha", 1f, 0.55f).apply {
            duration = 700
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    private fun stopSkeletonPulse() {
        skeletonPulse?.cancel()
        skeletonPulse = null
        binding.skeletonDashboard.alpha = 1f
    }

    private fun applyAmountSize(text: String) {
        binding.tvTodayRevenue.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            when {
                text.length > 10 -> 26f
                text.length > 8 -> 32f
                text.length > 6 -> 38f
                else -> 42f
            }
        )
    }

    /** يعدّ المبلغ تصاعدياً من القيمة المعروضة إلى الجديدة (700ms) — يعمل عند أول ظهور وعند تبديل الفترة. */
    private fun showAmount(target: Double) {
        amountAnimator?.cancel()
        val finalText = formatAmount(target)
        applyAmountSize(finalText)
        val from = shownAmount
        shownAmount = target
        if (from == target) {
            binding.tvTodayRevenue.text = finalText
            return
        }
        val whole = target == Math.rint(target)
        amountAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                if (_binding == null) return@addUpdateListener
                val v = from + (target - from) * (a.animatedValue as Float)
                binding.tvTodayRevenue.text = formatAmount(if (whole) Math.rint(v) else v)
            }
            start()
        }
    }

    /** ظهور متدرّج (تلاشٍ + صعود 20dp) لكل قسم من الشاشة عند أول تحميل، ثم نمو الأعمدة من أسفلها. */
    private fun playEntrance() {
        val density = resources.displayMetrics.density
        binding.homeContent.children.forEachIndexed { i, child ->
            child.alpha = 0f
            child.translationY = 20 * density
            child.animate().alpha(1f).translationY(0f)
                .setStartDelay(i * 70L).setDuration(420)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        bars.forEachIndexed { i, bar ->
            bar.scaleY = 0f
            bar.animate().scaleY(1f)
                .setStartDelay(350L + i * 60L).setDuration(450)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    /** نبض هادئ جداً لنقطة الجرس الحمراء (تكبير 1 → 1.35). */
    private fun updateDotPulse(visible: Boolean) {
        // هزّة واحدة للجرس عند ظهور تنبيه جديد
        if (visible && dotPulse == null) {
            ObjectAnimator.ofFloat(binding.bellIcon, View.ROTATION, 0f, 16f, -13f, 9f, -5f, 0f)
                .apply { duration = 800; startDelay = 600 }.start()
        }
        if (!visible) {
            dotPulse?.cancel()
            dotPulse = null
            return
        }
        if (dotPulse != null) return
        dotPulse = ObjectAnimator.ofPropertyValuesHolder(
            binding.bellDot,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.35f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.35f)
        ).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    /** بطاقة Hero: العنوان/المبلغ/شريحة المقارنة/الأعمدة/المفتاح حسب الفترة المختارة. */
    private fun bindRevenueCard(state: DashboardUiState) {
        binding.tvRevenueTitle.setText(
            when (state.period) {
                RevenuePeriod.DAY -> R.string.home_revenue_day
                RevenuePeriod.WEEK -> R.string.home_revenue_week
                RevenuePeriod.MONTH -> R.string.home_revenue_month
            }
        )
        binding.tvCurrencySymbol.text = state.currency
        val hidden = AmountsGate.isHidden()
        binding.tvCurrencySymbol.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        binding.barsContainer.visibility = if (hidden || state.last7Days.all { it <= 0.0 }) View.INVISIBLE else View.VISIBLE
        if (hidden) {
            // إخفاء الإيرادات: لا رقم ولا نسبة تغيّر ولا أعمدة (أيٌّ منها يكشف حجم الدخل).
            // shownAmount = 0 كي يعدّ الرقم تصاعدياً من الصفر عند الإظهار.
            amountAnimator?.cancel()
            shownAmount = 0.0
            val masked = getString(R.string.amounts_masked)
            applyAmountSize(masked)
            binding.tvTodayRevenue.text = masked
            binding.tvRevenueDelta.text = getString(R.string.amounts_hint_tap)
            styleDelta(0)
            binding.tvRevenueDelta.visibility = View.VISIBLE
        } else {
            showAmount(state.periodRevenue)
            val delta = state.deltaPercent
            if (delta == null) {
                binding.tvRevenueDelta.visibility = View.INVISIBLE
            } else {
                binding.tvRevenueDelta.text = deltaText(state.period, delta)
                styleDelta(delta)
                binding.tvRevenueDelta.visibility = View.VISIBLE
            }
        }
        bindBars(state.last7Days)
        binding.segDay.isSelected = state.period == RevenuePeriod.DAY
        binding.segWeek.isSelected = state.period == RevenuePeriod.WEEK
        binding.segMonth.isSelected = state.period == RevenuePeriod.MONTH
    }

    private fun observeState() {
        // البند 15 + 7.2: نُخفي محتوى الشاشة ونعرض هيكل الـ Skeleton إلى حين وصول أول
        // انبعاث فعلي من الحالة، بدل ظهور لوحة بأرقام صفرية وقوائم فارغة للحظة قبل التعبئة.
        var isFirstLoad = true
        binding.scrollDashboardContent.visibleIf(false)
        binding.skeletonDashboard.visibleIf(true)
        startSkeletonPulse()
        // إخفاء الإيرادات: الضغط على المبلغ المخفي (أو عبارة "اضغط لإظهار المبلغ") يطلب الرمز/البصمة.
        val revealClick = View.OnClickListener {
            if (AmountsGate.isHidden()) AmountsGate.requestReveal(requireActivity())
        }
        binding.tvTodayRevenue.setOnClickListener(revealClick)
        binding.tvRevenueDelta.setOnClickListener(revealClick)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                AmountsGate.hidden.collect {
                    val current = viewModel.uiState.value
                    if (_binding != null && current.isLoaded) bindRevenueCard(current)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    // القيمة الابتدائية ليست بيانات حقيقية: يبقى هيكل التحميل حتى أول قراءة من القاعدة
                    if (!state.isLoaded) return@collect
                    if (isFirstLoad) {
                        isFirstLoad = false
                        entrancePending = true
                        stopSkeletonPulse()
                        binding.skeletonDashboard.visibleIf(false)
                        binding.scrollDashboardContent.visibleIf(true)
                    }
                    binding.tvGymName.text = state.gymName
                    binding.tvAvatar.text = state.gymName.trim().firstOrNull()?.uppercase() ?: "؟"
                    showGymPhoto()
                    binding.tvActiveMembersCount.text = state.activeCount.toString()
                    binding.tvUnpaidCount.text = state.unpaidCount.toString()
                    binding.tvExpiringSoonCount.text = state.expiringSoonCount.toString()
                    styleKpi(binding.tvActiveMembersCount, state.activeCount, R.color.home_kpi_ok)
                    styleKpi(binding.tvUnpaidCount, state.unpaidCount, R.color.home_kpi_due)
                    styleKpi(binding.tvExpiringSoonCount, state.expiringSoonCount, R.color.home_kpi_warn)
                    val hasAlerts = state.unpaidCount + state.expiringSoonCount > 0
                    val notifOff = !NotificationNudge.isEnabled(requireContext())
                    binding.bellDot.visibleIf(hasAlerts || notifOff)
                    updateDotPulse(hasAlerts || notifOff)
                    bindRevenueCard(state)
                    updateStatCardAccessibilityLabels(state)
                    bindSectionCount(binding.tvExpiringSectionCount, state.expiringSoonCount)
                    bindSectionCount(binding.tvUnpaidSectionCount, state.unpaidCount)

                    expiringAdapter.submitList(state.expiringSoon)
                    bindUnpaidRows(state.unpaidMembers)

                    // صالة جديدة (لا أعضاء إطلاقاً): تصميم الفراغ الخاص بها بدل رسالة "الكل بخير".
                    val isNewGym = state.isLoaded && state.totalCount == 0
                    binding.rvExpiringSoon.visibleIf(state.expiringSoon.isNotEmpty())
                    binding.tvEmptyExpiring.visibleIf(state.expiringSoon.isEmpty() && !isNewGym)
                    binding.emptyNewExpiring.visibleIf(isNewGym)
                    binding.cardUnpaidList.visibleIf(state.unpaidMembers.isNotEmpty())
                    binding.tvEmptyUnpaid.visibleIf(state.unpaidMembers.isEmpty() && !isNewGym)
                    binding.emptyNewUnpaid.visibleIf(isNewGym)

                    // "اشتراكاتكم في أمان": أقرب انتهاء (يظهر فقط لو يوجد أعضاء نشطون) + شريحة التحصيل
                    val nextDays = state.nextExpiryDays
                    binding.chipNextExpiry.visibleIf(nextDays != null && nextDays > 0)
                    if (nextDays != null && nextDays > 0) {
                        binding.tvNextExpiry.text = resources.getQuantityString(
                            R.plurals.dashboard_empty_next_expiry, nextDays, nextDays
                        )
                    }
                    binding.chipCollected.visibleIf(state.activeCount > 0)
                    // علامات الأيام الآمنة لا تتجاوز فترة التذكير المفحوصة فعلاً
                    listOf(binding.dayChip0, binding.dayChip1, binding.dayChip2, binding.dayChip3, binding.dayChip4)
                        .forEachIndexed { day, chip ->
                            chip.visibility = if (day <= state.expiryDays) View.VISIBLE else View.INVISIBLE
                        }
                    emptyMotion?.refresh()

                    refreshNotificationNudges()

                    if (entrancePending) {
                        entrancePending = false
                        playEntrance()
                    }
                }
            }
        }
    }

    private companion object {
        const val BAR_COUNT = 7
        const val UNPAID_ROWS = 4
        /** ارتفاع منطقة الأعمدة داخل الحاوية: 58dp ناقص حشوة علوية 12dp (كما في تصميم HTML). */
        const val BAR_AREA_DP = 46f
        const val BAR_MIN_FRACTION = 0.12f
    }

    // ───── تذكير ذكي بتفعيل التنبيهات: جرس + تلميح + بطاقة (تعود المحاولة عند العودة من الإعدادات) ─────
    private var bellTipHideRunnable: Runnable? = null

    private fun refreshNotificationNudges() {
        val b = _binding ?: return
        val ctx = context ?: return
        val enabled = NotificationNudge.isEnabled(ctx)

        // الجرس: أيقونة "متوقف" + نقطة نابضة حين تكون التنبيهات متوقفة
        b.bellIcon.setImageResource(if (enabled) R.drawable.ic_ds_bell else R.drawable.ic_ds_bell_off)
        b.btnBell.contentDescription = getString(if (enabled) R.string.home_notifications else R.string.notif_bell_off_cd)
        val state = viewModel.uiState.value
        val hasAlerts = state.unpaidCount + state.expiringSoonCount > 0
        b.bellDot.visibleIf(hasAlerts || !enabled)
        updateDotPulse(hasAlerts || !enabled)

        // التلميح فوق الجرس (حتى 3 مرات)
        if (!enabled && NotificationNudge.shouldShowTip(ctx) && b.bellTip.visibility != View.VISIBLE) showBellTip() else if (enabled) hideBellTip()

        // البطاقة الدائمة: فقط حين توجد أرقام حقيقية تخصّه
        val alerts = if (state.expiringSoonCount > 0) state.expiringSoonCount else state.unpaidCount
        val show = NotificationNudge.shouldShowBanner(ctx, state.unpaidCount + state.expiringSoonCount)
        if (show) {
            val phrase = countPhrase(alerts)
            val resId = if (state.expiringSoonCount > 0) R.string.notif_banner_expiring else R.string.notif_banner_unpaid
            val full = getString(resId, phrase)
            val spannable = android.text.SpannableString(full)
            val start = full.indexOf(phrase)
            if (start >= 0) {
                spannable.setSpan(
                    android.text.style.ForegroundColorSpan(androidx.core.content.ContextCompat.getColor(ctx, R.color.home_amber)),
                    start, start + phrase.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            b.tvNotifBannerTitle.text = spannable
            b.btnNotifBannerEnable.setOnSingleClickListener {
                it.haptic(Haptic.CONFIRM)
                (activity as? MainActivity)?.requestEnableNotifications()
            }
            b.btnNotifBannerClose.setOnSingleClickListener {
                NotificationNudge.dismissBanner(requireContext())
                collapseBanner()
            }
            if (b.cardNotifBanner.visibility != View.VISIBLE) {
                b.cardNotifBanner.alpha = 0f
                b.cardNotifBanner.translationY = -8 * resources.displayMetrics.density
                b.cardNotifBanner.visibility = View.VISIBLE
                b.cardNotifBanner.animate().alpha(1f).translationY(0f)
                    .setStartDelay(500).setDuration(380)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        } else if (b.cardNotifBanner.visibility == View.VISIBLE) {
            collapseBanner()
        }
    }

    private fun collapseBanner() {
        val b = _binding ?: return
        b.cardNotifBanner.animate().alpha(0f).translationY(-8 * resources.displayMetrics.density)
            .setStartDelay(0).setDuration(220).withEndAction {
                _binding?.cardNotifBanner?.visibility = View.GONE
            }.start()
    }

    /** "عضو واحد / عضوان / 3 أعضاء / 12 عضواً" بصياغة عربية سليمة. */
    private fun countPhrase(n: Int): String = when {
        n == 1 -> getString(R.string.notif_count_one)
        n == 2 -> getString(R.string.notif_count_two)
        n in 3..10 -> getString(R.string.notif_count_few, n)
        else -> getString(R.string.notif_count_many, n)
    }

    private fun showBellTip() {
        val b = _binding ?: return
        NotificationNudge.markTipShown(requireContext())
        b.bellTip.visibility = View.VISIBLE
        b.bellTip.alpha = 0f
        b.bellTip.translationY = -6 * resources.displayMetrics.density
        b.bellTip.animate().alpha(1f).translationY(0f).setStartDelay(1_200).setDuration(320)
            .setInterpolator(DecelerateInterpolator()).start()
        bellTipHideRunnable?.let { b.bellTip.removeCallbacks(it) }
        bellTipHideRunnable = Runnable { hideBellTip() }.also { b.bellTip.postDelayed(it, 7_500) }
    }

    private fun hideBellTip() {
        val b = _binding ?: return
        bellTipHideRunnable?.let { b.bellTip.removeCallbacks(it) }
        bellTipHideRunnable = null
        if (b.bellTip.visibility != View.VISIBLE) return
        b.bellTip.animate().cancel()
        b.bellTip.animate().alpha(0f).setStartDelay(0).setDuration(200).withEndAction {
            _binding?.bellTip?.visibility = View.GONE
        }.start()
    }

    override fun onResume() {
        if (view != null) {
            showGymPhoto()
            setupGreeting()
        }
        super.onResume()
        // عودة من حوار الإذن أو إعدادات النظام: حدّث الجرس والبطاقة فوراً
        if (_binding != null && !isHidden) refreshNotificationNudges()
        emptyMotion?.setActive(!isHidden)
    }

    override fun onPause() {
        emptyMotion?.setActive(false)
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        if (!hidden && view != null) {
            showGymPhoto()
            setupGreeting()
        }
        super.onHiddenChanged(hidden)
        if (_binding != null) {
            if (hidden) hideBellTip() else refreshNotificationNudges()
            emptyMotion?.setActive(!hidden)
        }
    }

    override fun onDestroyView() {
        bellTipHideRunnable = null
        amountAnimator?.cancel()
        amountAnimator = null
        dotPulse?.cancel()
        dotPulse = null
        emptyMotion?.release()
        emptyMotion = null
        shownAmount = 0.0
        stopSkeletonPulse()
        super.onDestroyView()
        _binding = null
    }
}
