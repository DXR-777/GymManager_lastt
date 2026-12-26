package com.gympro.manager.utils

import android.content.Context
import com.gympro.manager.data.repository.GymRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * نسخة قاعدة البيانات المشفّرة في مساحة التطبيق داخل Google Drive.
 * لا يُرفع شيء بلا كلمة مرور (تُضبط عند تفعيل النسخ التلقائي).
 */
object DriveBackup {
    private const val PREFIX = "gym_backup_"
    private const val SUFFIX = ".gymbak"
    private const val KEEP = 14
    private const val MIN_INTERVAL_MS = 20L * 60 * 60 * 1000

    suspend fun uploadIfDue(context: Context, repository: GymRepository, token: String) =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            if (!BackupPrefs.isAutoEnabled(app)) return@withContext
            if (System.currentTimeMillis() - CloudPhotoPrefs.lastBackupUploadAt(app) < MIN_INTERVAL_MS) return@withContext
            // هاتف جديد قبل الاستعادة: لا ندفع النسخ الجيدة خارج السجل بنسخ فارغة.
            if (repository.getAllMembersRaw().isEmpty()) return@withContext
            val password = BackupPrefs.password(app) ?: return@withContext
            val file = BackupManager.createBackupFile(app, repository, password)
            try {
                GoogleDriveAppData.upload(token, file.name, file, "application/octet-stream")
                CloudPhotoPrefs.markBackupUploaded(app, System.currentTimeMillis())
            } finally {
                file.delete()
            }
            GoogleDriveAppData.list(token)
                .filterKeys { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
                .entries.sortedByDescending { it.key }.drop(KEEP)
                .forEach { GoogleDriveAppData.delete(token, it.value) }
        }

    /** ينزّل أحدث نسخة، أو null إن لم توجد أي نسخة في الحساب. */
    suspend fun downloadLatest(context: Context, token: String): File? = withContext(Dispatchers.IO) {
        val latest = GoogleDriveAppData.list(token)
            .filterKeys { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
            .maxByOrNull { it.key } ?: return@withContext null
        File(context.cacheDir, "drive_restore$SUFFIX").also {
            it.delete()
            GoogleDriveAppData.download(token, latest.value, it)
        }
    }
}
