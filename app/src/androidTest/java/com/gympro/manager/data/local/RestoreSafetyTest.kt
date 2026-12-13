package com.gympro.manager.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gympro.manager.data.repository.GymRepository
import com.gympro.manager.model.PaymentMethod
import com.gympro.manager.model.SubscriptionType
import com.gympro.manager.utils.BackupManager
import com.gympro.manager.utils.DateUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** نسخة الأمان قبل الاستعادة: تُحفظ، تُعيد البيانات كما كانت، وتنتهي صلاحيتها. */
@RunWith(AndroidJUnit4::class)
class RestoreSafetyTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: GymRepository

    @Before fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "safety").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = GymRepository(db)
    }

    @After fun tearDown() {
        db.close()
        File(context.filesDir, "safety").deleteRecursively()
    }

    private suspend fun addMember(name: String) = repo.addMemberWithSubscription(
        name = name, phone = "0599000000", notes = "", photoPath = null,
        type = SubscriptionType.MONTHLY, price = 100.0, startDate = DateUtils.now(),
        isPaid = true, paymentMethod = PaymentMethod.CASH, paidAmount = null
    )

    @Test fun noSafetyCopy_initially() {
        assertNull(BackupManager.safetyCopyTime(context))
    }

    @Test fun safetyCopy_thenWipe_thenUndo_bringsEverythingBack() = runBlocking {
        addMember("أحمد"); addMember("سالم")
        BackupManager.saveSafetyCopy(context, repo)
        assertNotNull(BackupManager.safetyCopyTime(context))

        // استعادة "خاطئة" تمحو كل شيء
        repo.restoreAll(emptyList(), emptyList(), repo.getSettingsOnce(), emptyList())
        assertEquals(0, repo.getAllMembersRaw().size)

        assertEquals(true, BackupManager.restoreSafetyCopy(context, repo))
        assertEquals(2, repo.getAllMembersRaw().size)
        assertEquals(2, repo.getAllSubscriptionsRaw().size)
        assertEquals("دفتر الدفعات يعود أيضاً", 2, repo.getAllPaymentsRaw().size)
    }

    @Test fun expiredSafetyCopy_isDeletedAndNotRestorable() = runBlocking {
        addMember("أحمد")
        BackupManager.saveSafetyCopy(context, repo)
        val f = File(File(context.filesDir, "safety"), "pre_restore_backup.json")
        f.setLastModified(System.currentTimeMillis() - BackupManager.SAFETY_COPY_TTL_MS - 60_000)

        assertNull(BackupManager.safetyCopyTime(context))
        assertFalse("المنتهية تُحذف", f.exists())
        assertFalse(BackupManager.restoreSafetyCopy(context, repo))
    }

    @Test fun savingTwice_replacesPreviousCopy() = runBlocking {
        addMember("أحمد")
        BackupManager.saveSafetyCopy(context, repo)
        addMember("سالم")
        BackupManager.saveSafetyCopy(context, repo)
        repo.restoreAll(emptyList(), emptyList(), repo.getSettingsOnce(), emptyList())
        BackupManager.restoreSafetyCopy(context, repo)
        assertEquals(2, repo.getAllMembersRaw().size)
    }
}
