package com.gympro.manager.utils

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException

/** الحفظ في «التنزيلات/GymManager» مباشرة: بلا اختيار مجلد وبلا أي صلاحية (أندرويد 10 فأحدث). */
object PhoneFiles {

    val canUseDownloads: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    private val FOLDER = Environment.DIRECTORY_DOWNLOADS + "/GymManager/"

    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToDownloads(context: Context, file: File, mimeType: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("create_failed")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("open_failed")
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** يُبقي أحدث [keep] نسخ تلقائية فقط (التطبيق يرى الملفات التي أنشأها بنفسه). */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun pruneBackups(context: Context, keep: Int) {
        val resolver = context.contentResolver
        val base = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val ids = mutableListOf<Long>()
        resolver.query(
            base,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(FOLDER, "gym_backup_%.gymbak"),
            "${MediaStore.MediaColumns.DISPLAY_NAME} DESC"
        )?.use { c -> while (c.moveToNext()) ids.add(c.getLong(0)) }
        ids.drop(keep).forEach { resolver.delete(ContentUris.withAppendedId(base, it), null, null) }
    }
}
