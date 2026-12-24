package com.gympro.manager.utils

import android.content.Context
import com.gympro.manager.data.repository.GymRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

object AutoBackupRunner {

    const val KEEP_COUNT = 8

    suspend fun run(context: Context, repository: GymRepository): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        try {
            if (!BackupPrefs.isAutoEnabled(app)) return@withContext false
            val password = BackupPrefs.password(app) ?: throw IOException("no_password")
            val local = BackupManager.createBackupFile(app, repository, password)
            try {
                if (PhoneFiles.canUseDownloads) {
                    PhoneFiles.saveToDownloads(app, local, "application/octet-stream")
                    runCatching { PhoneFiles.pruneBackups(app, KEEP_COUNT) }
                } else {
                    // أندرويد 8 و9: مجلد التطبيق على الهاتف (بلا طلب صلاحيات).
                    val dir = app.getExternalFilesDir("backups") ?: throw IOException("no_storage")
                    local.copyTo(File(dir, local.name), overwrite = true)
                    dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP_COUNT)?.forEach { it.delete() }
                }
            } finally {
                local.delete()
            }
            BackupPrefs.markAutoResult(app, true)
            true
        } catch (e: Exception) {
            CrashReporter.record(e)
            BackupPrefs.markAutoResult(app, false, e.message ?: e.javaClass.simpleName)
            false
        }
    }
}
