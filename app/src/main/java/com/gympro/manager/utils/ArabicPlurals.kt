package com.gympro.manager.utils

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * موارد مضبوطة على العربية لاختيار صيغ <plurals> الصحيحة حتى لو كانت لغة الهاتف غير عربية
 * (وإلا طُبِّقت قواعد الإنجليزية: one/other فقط).
 */
val Context.arabicResources: Resources
    get() = createConfigurationContext(
        Configuration(resources.configuration).apply { setLocale(Locale("ar")) }
    ).resources
