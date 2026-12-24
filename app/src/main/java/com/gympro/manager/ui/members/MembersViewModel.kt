package com.gympro.manager.ui.members

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.gympro.manager.data.local.entities.GymSettingsEntity
import com.gympro.manager.data.repository.GymRepository
import com.gympro.manager.model.MemberFilter
import com.gympro.manager.model.MemberListItem
import com.gympro.manager.model.MemberSort
import com.gympro.manager.utils.DateUtils
import com.gympro.manager.utils.CrashReporter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** أعداد كل فلتر (على كامل الأعضاء بصرف النظر عن البحث) — تظهر داخل رقائق الفلترة وعنوان الشاشة. */
data class MemberCounts(
    val all: Int,
    val active: Int,
    val expiring: Int,
    val expired: Int,
    val unpaid: Int
)

class MembersViewModel(private val repository: GymRepository) : ViewModel() {

    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(MemberFilter.ALL)
    private val sort = MutableStateFlow(MemberSort.NAME)

    val settings: StateFlow<GymSettingsEntity> = repository.observeSettings()
        .map { it ?: GymSettingsEntity() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), GymSettingsEntity())

    private val expiryDays = repository.observeSettings()
        .map { (it?.expiryDays ?: 3).coerceIn(1, 7) }
        .distinctUntilChanged()

    /**
     * راجع البند 24: قائمة الأعضاء مُقسَّمة على صفحات (Paging 3) بدل تحميل النتيجة
     * كاملة في StateFlow<List<...>> دفعة واحدة كما كانت سابقاً — مع نادٍ كبير (600+ عضو)
     * كان كل تغيير بسيط (بحث/فلتر/تعديل عضو واحد) يُعيد تحميل وحساب كل الصفوف من جديد.
     * الفرز (الاسم/الأقرب انتهاءً/الأحدث) يُنفَّذ في SQL مباشرة عبر
     * GymRepository.getActiveMembersPaged (راجع MemberDao لثلاث دوال الفرز المنفصلة).
     * فلاتر الحالة (نشط/منتهي/غير مدفوع/قريب الانتهاء) تبقى في Kotlin عبر PagingData.filter
     * باستخدام نفس دوال MemberListItem.isActive/isExpired/isUnpaid بالضبط — بلا أي تغيير
     * في منطق التصفية نفسه، فقط في مكان تنفيذه، حتى لا تُفقد الدقة الموثَّقة في DateUtils
     * (حساب يوم يولياني مصمَّم خصيصاً لتفادي أخطاء التوقيت الصيفي) بمحاولة إعادة كتابتها
     * كشرط SQL مختلف قد يتصرف بشكل مختلف عند حواف التوقيت الصيفي.
     * debounce/distinctUntilChanged على البحث بنفس القيم والسبب المستخدمين سابقاً
     * (راجع التوثيق الأصلي أدناه على currentQuery) — لم يتغيّر شيء هنا.
     * cachedIn(viewModelScope): يحتفظ بالصفحات المُحمَّلة عبر دورة حياة الشاشة (تدوير
     * الجهاز مثلاً) بدل إعادة تحميلها من الصفر في كل اشتراك جديد.
     */
    /**
     * إصلاح: قائمة الأعضاء كانت Flow "بارداً" يُنشأ من جديد عند كل مرة تبدأ فيها الشاشة
     * (repeatOnLifecycle) ويموت كلياً عند أول خطأ (catch خارج flatMapLatest كان يُنهي
     * التدفق بعد emptyList). الآن: تدفق "ساخن" يعمل داخل ViewModel طوال عمره — مثل
     * DashboardViewModel الذي يعرض العضو الجديد بنجاح — وأي خطأ يُعالَج داخل الاستعلام
     * فقط دون إنهاء التدفق، فتصل كل إضافة جديدة للقائمة مباشرة.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    private val membersState: StateFlow<List<MemberListItem>?> =
        combine(
            query.debounce(300).distinctUntilChanged(),
            filter,
            sort,
            expiryDays
        ) { q, currentFilter, currentSort, days -> Triple(q, currentFilter to days, currentSort) }
            .flatMapLatest { (q, filterAndDays, currentSort) ->
                val (currentFilter, days) = filterAndDays
                repository.observeActiveMembers(q)
                    .map { list ->
                        val filtered = list.filter { matchesFilter(it, currentFilter, days) }
                        when (currentSort) {
                            MemberSort.NAME -> filtered
                            MemberSort.NEWEST -> filtered.sortedByDescending { it.id }
                            MemberSort.EXPIRY_SOONEST -> filtered.sortedWith(
                                compareBy<MemberListItem> { it.endDate == null }.thenBy { it.endDate ?: Long.MAX_VALUE }
                            )
                        }
                    }
                    .catch { error ->
                        CrashReporter.record(error)
                        emit(emptyList())
                    }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val members: Flow<List<MemberListItem>> = membersState.filterNotNull()

    /** null حتى أول حساب؛ بعدها تُحدَّث مع كل تغيّر في قاعدة البيانات. */
    val counts: StateFlow<MemberCounts?> = repository.observeActiveMembers("")
        .combine(expiryDays) { list, days -> list to days }
        .map { (list, days) ->
            MemberCounts(
                all = list.size,
                active = list.count { matchesFilter(it, MemberFilter.ACTIVE, days) },
                expiring = list.count { matchesFilter(it, MemberFilter.EXPIRING_SOON, days) },
                expired = list.count { matchesFilter(it, MemberFilter.EXPIRED, days) },
                unpaid = list.count { matchesFilter(it, MemberFilter.UNPAID, days) }
            )
        }
        .catch { error ->
            CrashReporter.record(error)
            emit(MemberCounts(0, 0, 0, 0, 0))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val currentFilter: StateFlow<MemberFilter> = filter.asStateFlow()
    val currentSort: StateFlow<MemberSort> = sort.asStateFlow()
    /** يبقى غير مؤخَّر عمداً (لا debounce) كي يعكس نص حقل البحث الفعلي فوراً لأي
     *  استخدام واجهة آخر مثل رسالة "لا نتائج لبحثك" في MembersFragment. */
    val currentQuery: StateFlow<String> = query.asStateFlow()

    /**
     * إصلاح: المسافات الطرفية (تضيفها لوحة المفاتيح العربية تلقائياً بعد الكلمة) كانت تُمرَّر كما هي
     * إلى LIKE '%...%' فلا تطابق أي اسم من كلمة واحدة، بينما الواجهة تعدّ النص "فارغاً" (isNotBlank)
     * فتعرض شاشة "لا يوجد أعضاء" رغم وجودهم. لذا نقصّ الطرفين هنا ليبقى البحث والواجهة متسقين.
     */
    fun setQuery(text: String) {
        query.value = text.trim()
    }

    fun setFilter(newFilter: MemberFilter) {
        filter.value = newFilter
    }

    fun setSort(newSort: MemberSort) {
        sort.value = newSort
    }

    private fun matchesFilter(member: MemberListItem, filterValue: MemberFilter, days: Int): Boolean {
        val now = DateUtils.now()
        return when (filterValue) {
            MemberFilter.ALL -> true
            MemberFilter.ACTIVE -> member.isActive(now)
            MemberFilter.EXPIRED -> member.isExpired(now)
            MemberFilter.UNPAID -> member.isUnpaid()
            MemberFilter.EXPIRING_SOON ->
                member.isActive(now) && DateUtils.isExpiringSoon(member.endDate!!, days, now)
        }
    }

    class Factory(private val repository: GymRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MembersViewModel(repository) as T
    }
}
