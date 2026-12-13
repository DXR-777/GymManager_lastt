package com.gympro.manager.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gympro.manager.data.local.entities.GymSettingsEntity
import com.gympro.manager.data.repository.GymRepository
import com.gympro.manager.model.PaymentMethod
import com.gympro.manager.model.SubscriptionType
import com.gympro.manager.utils.DateUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * يختبر دفتر الدفعات (payments) الذي يعتمد عليه الإيراد: كل دفعة تُنسب إلى شهر استلامها.
 * الحالة المحورية: دفع جزئي في شهر ثم تسديد الباقي في شهر لاحق — كان الاشتراك كله يُنسب للشهر
 * الأخير فيفقد الشهر الأول ما استلمه فعلاً.
 *
 * قاعدة في الذاكرة بلا ملفات. الزمن الحقيقي يُستعمل لإنشاء الدفعة، ثم يُزاح تاريخها يدوياً إلى
 * "يناير" عبر PaymentDao لمحاكاة مرور شهر.
 */
@RunWith(AndroidJUnit4::class)
class PaymentLedgerTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: GymRepository

    private val jan = 1_000_000_000_000L          // أي لحظة قديمة تمثّل "الشهر الأول"
    private val janRange = (jan - 1000) to (jan + 1000)

    @Before fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = GymRepository(db)
    }

    @After fun tearDown() = db.close()

    private fun nowRange() = DateUtils.startOfDay(DateUtils.now()) to DateUtils.endOfDay(DateUtils.now())

    private suspend fun revenue(range: Pair<Long, Long>) = repo.revenueForRange(range.first, range.second)

    /** عضو + اشتراك بسعر 100؛ يُرجع الاشتراك المحفوظ. */
    private suspend fun newSubscription(isPaid: Boolean, paidAmount: Double? = null) = run {
        val memberId = repo.addMemberWithSubscription(
            name = "أحمد", phone = "0599000000", notes = "", photoPath = null,
            type = SubscriptionType.MONTHLY, price = 100.0, startDate = DateUtils.now(),
            isPaid = isPaid, paymentMethod = PaymentMethod.CASH, paidAmount = paidAmount
        )
        db.subscriptionDao().getCurrentForMember(memberId)!!
    }

    /** يزيح تاريخ كل دفعات الاشتراك إلى "يناير". */
    private suspend fun moveToJan(subscriptionId: Long) {
        db.paymentDao().forSubscription(subscriptionId).forEach { db.paymentDao().update(it.copy(paidAt = jan)) }
    }

    @Test fun partialThenSettle_keepsEachAmountInItsOwnMonth() = runBlocking {
        val sub = newSubscription(isPaid = false, paidAmount = 40.0)
        moveToJan(sub.id)                                   // مرّ شهر: الـ40 استُلمت في "يناير"
        assertEquals(40.0, revenue(janRange), 0.0)

        repo.settleDebt(db.subscriptionDao().getCurrentForMember(sub.memberId!!)!!, PaymentMethod.CASH)

        assertEquals("يناير يحتفظ بما استلمه فعلاً", 40.0, revenue(janRange), 0.0)
        assertEquals("الشهر الحالي يُظهر المتبقي فقط", 60.0, revenue(nowRange()), 0.0)
        assertEquals(100.0, db.paymentDao().totalForSubscription(sub.id), 0.0)
    }

    @Test fun fullPaymentOnCreate_createsSinglePayment() = runBlocking {
        val sub = newSubscription(isPaid = true)
        assertEquals(1, db.paymentDao().forSubscription(sub.id).size)
        assertEquals(100.0, revenue(nowRange()), 0.0)
    }

    @Test fun unpaidSubscription_hasNoPayments() = runBlocking {
        val sub = newSubscription(isPaid = false)
        assertEquals(0, db.paymentDao().forSubscription(sub.id).size)
        assertEquals(0.0, revenue(nowRange()), 0.0)
    }

    @Test fun increasingPartialAmount_addsOnlyTheDifferenceAsNewMoney() = runBlocking {
        val sub = newSubscription(isPaid = false, paidAmount = 40.0)
        moveToJan(sub.id)
        repo.updateSubscriptionDetails(
            original = db.subscriptionDao().getCurrentForMember(sub.memberId!!)!!,
            type = SubscriptionType.MONTHLY, price = 100.0, startDate = sub.startDate,
            isPaid = false, paidAmount = 70.0
        )
        assertEquals(40.0, revenue(janRange), 0.0)
        assertEquals(30.0, revenue(nowRange()), 0.0)
    }

    @Test fun undoPayment_removesLatestPaymentsFirst() = runBlocking {
        val sub = newSubscription(isPaid = false, paidAmount = 40.0)
        moveToJan(sub.id)
        repo.settleDebt(db.subscriptionDao().getCurrentForMember(sub.memberId!!)!!, PaymentMethod.CASH)

        // تراجع عن "مدفوع" (تصحيح خطأ إدخال): تُزال دفعة الباقي الأحدث، وتبقى دفعة يناير.
        repo.togglePaidStatus(db.subscriptionDao().getCurrentForMember(sub.memberId!!)!!)

        assertEquals(0.0, db.paymentDao().totalForSubscription(sub.id), 0.0)
    }

    @Test fun priceCorrectionOnPaidSubscription_doesNotCreateTodayRevenue() = runBlocking {
        val sub = newSubscription(isPaid = true)
        moveToJan(sub.id)
        repo.updateSubscriptionDetails(
            original = db.subscriptionDao().getCurrentForMember(sub.memberId!!)!!,
            type = SubscriptionType.MONTHLY, price = 120.0, startDate = sub.startDate,
            isPaid = true
        )
        assertEquals("التصحيح يبقى في شهره الأصلي", 120.0, revenue(janRange), 0.0)
        assertEquals(0.0, revenue(nowRange()), 0.0)
    }

    @Test fun deletingMember_keepsHistoricalPayments() = runBlocking {
        val sub = newSubscription(isPaid = true)
        repo.permanentDeleteMember(sub.memberId!!)
        assertEquals(100.0, revenue(nowRange()), 0.0)
        assertNull(db.memberDao().getByIdOnce(sub.memberId!!))
    }

    @Test fun restoreWithoutPayments_rebuildsLedgerFromSubscriptions() = runBlocking {
        val sub = newSubscription(isPaid = false, paidAmount = 25.0)
        val members = repo.getAllMembersRaw()
        val subs = repo.getAllSubscriptionsRaw()

        // نسخة قديمة بلا دفتر (payments = null) → يُبنى الدفتر من الاشتراكات.
        repo.restoreAll(members, subs, GymSettingsEntity(), payments = null)

        assertEquals(25.0, db.paymentDao().totalForSubscription(sub.id), 0.0)
    }

    @Test fun restoreWithPayments_keepsOriginalPaymentDates() = runBlocking {
        val sub = newSubscription(isPaid = false, paidAmount = 40.0)
        moveToJan(sub.id)
        val members = repo.getAllMembersRaw()
        val subs = repo.getAllSubscriptionsRaw()
        val payments = repo.getAllPaymentsRaw()

        repo.restoreAll(members, subs, GymSettingsEntity(), payments)

        assertEquals(40.0, revenue(janRange), 0.0)
    }
}
