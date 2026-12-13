package com.gympro.manager.ui.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.R
import com.gympro.manager.databinding.FragmentSettingsBinding
import com.gympro.manager.utils.ThemePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** التنقل بين صفحات الإعدادات، وصورة النادي. */
class SettingsPagesController(
    private val fragment: Fragment,
    private val binding: FragmentSettingsBinding
) {
    /** القسم المفتوح: 0 لا شيء، 1 الأمان، 2 النسخ والبيانات. */
    var page = 0
        private set

    fun bind(startPage: Int, pickPhoto: () -> Unit) {
        binding.menuSecurity.setOnClickListener { open(if (page == 1) 0 else 1) }
        binding.menuData.setOnClickListener { open(if (page == 2) 0 else 2) }
        binding.menuWhatsapp.setOnClickListener { binding.rowWhatsappPrefix.performClick() }
        // سهم الرجوع: MainActivity يعيدنا إلى الرئيسية
        binding.btnPageBack.setOnClickListener { fragment.requireActivity().onBackPressedDispatcher.onBackPressed() }
        binding.btnGymPhoto.setOnClickListener { pickPhoto() }
        binding.ivGymPhoto.setOnClickListener { pickPhoto() }
        binding.btnRename.setOnClickListener { binding.rowGymName.performClick() }
        binding.btnEditPrices.setOnClickListener { choosePrice() }
        binding.btnEditClub.setOnClickListener { editClub(pickPhoto) }
        bindTheme()
        showPhoto(photoFile(fragment.requireContext()))
        open(startPage)
    }

    private fun open(index: Int) {
        page = index
        binding.pageSecurity.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.pageData.visibility = if (index == 2) View.VISIBLE else View.GONE
    }

    private fun bindTheme() {
        val context = fragment.requireContext()
        binding.themeGroup.check(
            when (ThemePrefs.get(context)) {
                ThemePrefs.LIGHT -> R.id.themeLight
                ThemePrefs.DARK -> R.id.themeDark
                else -> R.id.themeSystem
            }
        )
        binding.themeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            val mode = when (id) {
                R.id.themeLight -> ThemePrefs.LIGHT
                R.id.themeDark -> ThemePrefs.DARK
                else -> ThemePrefs.SYSTEM
            }
            if (mode != ThemePrefs.get(context)) ThemePrefs.set(context, mode)
        }
    }

    private fun editClub(pickPhoto: () -> Unit) {
        val labels = arrayOf(R.string.st_change_photo, R.string.st_change_name,
            R.string.st2_currency, R.string.st_edit_prices).map { fragment.getString(it) }.toTypedArray()
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.st2_edit)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> pickPhoto()
                    1 -> binding.rowGymName.performClick()
                    2 -> binding.rowCurrency.performClick()
                    else -> choosePrice()
                }
            }
            .show()
    }

    private fun choosePrice() {
        val rows = listOf(binding.rowDailyPrice, binding.rowWeeklyPrice, binding.rowMonthlyPrice)
        val labels = arrayOf(R.string.st_price_daily_short, R.string.st_price_weekly_short,
            R.string.st_price_monthly_short).map { fragment.getString(it) }.toTypedArray()
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.st_edit_prices)
            .setItems(labels) { _, which -> rows[which].performClick() }
            .show()
    }

    /** لا يحتاج أي صلاحية: النظام يمنح الوصول للصورة المختارة فقط. */
    fun savePhoto(uri: Uri) {
        val context = fragment.requireContext().applicationContext
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = decode(context, uri)
                    val temp = File(context.filesDir, "gym_photo.tmp")
                    temp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                    check(temp.renameTo(photoFile(context)))
                }.isSuccess
            }
            if (saved) showPhoto(photoFile(context))
            else Toast.makeText(context, R.string.st_photo_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun decode(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val largest = maxOf(info.size.width, info.size.height)
                d.setTargetSampleSize(maxOf(1, largest / 512))
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply {
            inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 512)
        }
        return checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) })
    }

    private fun showPhoto(file: File) {
        if (!file.exists()) return
        binding.ivGymPhoto.scaleType = ImageView.ScaleType.CENTER_CROP
        binding.ivGymPhoto.setImageBitmap(BitmapFactory.decodeFile(file.path))
    }

    private fun photoFile(context: Context) = File(context.filesDir, "gym_photo.jpg")
}
