package com.gympro.manager.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** يُستدعى فقط حين يختار المستخدم تطبيقاً من نافذة المشاركة؛ الإلغاء لا يُحسب نسخة خارجية. */
class BackupSharedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BackupPrefs.markShared(context)
}
