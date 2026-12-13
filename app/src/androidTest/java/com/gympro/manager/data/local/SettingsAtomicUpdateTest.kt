package com.gympro.manager.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gympro.manager.data.repository.GymRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** تعديلان متزامنان على الإعدادات (حفظ من الشاشة + ربط Google) يجب أن يبقى أثر كليهما. */
@RunWith(AndroidJUnit4::class)
class SettingsAtomicUpdateTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: GymRepository

    @Before fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = GymRepository(db)
    }

    @After fun tearDown() = db.close()

    @Test fun concurrentUpdates_keepBothChanges() = runBlocking {
        repeat(50) { round ->
            val name = "نادي $round"
            val email = "user$round@example.com"
            listOf(
                async(Dispatchers.IO) { repo.updateSettings { it.copy(gymName = name) } },
                async(Dispatchers.IO) { repo.updateGoogleAccount(email, "اسم") }
            ).awaitAll()
            val s = repo.getSettingsOnce()
            assertEquals(name, s.gymName)
            assertEquals(email, s.googleAccountEmail)
        }
    }
}
