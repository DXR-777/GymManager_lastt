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
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gympro.manager.R
import com.gympro.manager.databinding.FragmentSettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** التنقل بين صفحات الإعدادات، وصورة النادي. */
class SettingsPagesController(
    private val fragment: Fragment,
    private val binding: FragmentSettingsBinding
) {
    var page = 0
        private set

    private val pages = listOf(binding.pageMain, binding.pageSecurity, binding.pageData,
        binding.pageWhatsapp, binding.pageGeneral)

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = show(0)
    }

    fun bind(startPage: Int, pickPhoto: () -> Unit) {
        fragment.requireActivity().onBackPressedDispatcher
            .addCallback(fragment.viewLifecycleOwner, backCallback)
        listOf(binding.menuSecurity, binding.menuData, binding.menuWhatsapp, binding.menuGeneral)
            .forEachIndexed { i, row -> row.setOnClickListener { show(i + 1) } }
        binding.btnPageBack.setOnClickListener { show(0) }
        binding.btnGymPhoto.setOnClickListener { pickPhoto() }
        binding.ivGymPhoto.setOnClickListener { pickPhoto() }
        binding.btnRename.setOnClickListener { binding.rowGymName.performClick() }
        binding.btnEditPrices.setOnClickListener { choosePrice() }
        showPhoto(photoFile(fragment.requireContext()))
        show(startPage)
    }

    private fun show(index: Int) {
        page = index
        pages.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
        binding.btnPageBack.visibility = if (index == 0) View.GONE else View.VISIBLE
        backCallback.isEnabled = index != 0
        binding.root.scrollTo(0, 0)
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
