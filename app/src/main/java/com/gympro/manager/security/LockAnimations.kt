package com.gympro.manager.security

import android.animation.ObjectAnimator
import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.gympro.manager.databinding.ActivityLockBinding

/**
 * حركات شاشة القفل: تفاعلية فقط وقصيرة، بلا أي حركة مستمرة وبلا تمويه.
 * تُعطَّل كلياً عند: إزالة الحركات من النظام، توفير الطاقة، أو جهاز ضعيف الذاكرة.
 * تعتمد على الانتقال والتكبير والشفافية فقط (أرخص أنواع الحركة).
 */
object LockAnimations {

    fun enabled(context: Context): Boolean {
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
        val saver = (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
        return scale > 0f && !lowRam && !saver
    }

    private fun dp(v: View, n: Int) = n * v.resources.displayMetrics.density

    /** دخول متتابع: القفل ينزل ثم العناصر ثم الأزرار بتأخير صغير بين كل زر. */
    fun enter(b: ActivityLockBinding, keys: List<View>) {
        if (!enabled(b.root.context)) return
        val head = listOf(b.padlockFrame, b.tvTitle, b.tvSubtitle, b.dotsContainer)
        head.forEachIndexed { i, v -> rise(v, 30L + i * 45L, if (i == 0) -dp(v, 28) else dp(v, 12)) }
        keys.forEachIndexed { i, v -> rise(v, 220L + i * 22L, dp(v, 18)) }
        rise(b.tvForgot, 220L + keys.size * 22L, dp(b.tvForgot, 8))
    }

    private fun rise(v: View, delay: Long, from: Float) {
        v.alpha = 0f
        v.translationY = from
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(320)
            .setInterpolator(OvershootInterpolator(0.9f)).start()
    }

    /** ضغطة الزر: يصغر قليلاً ثم يرتد، مع اهتزاز خفيف. لا يستهلك الحدث. */
    fun attachPress(key: View) {
        key.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (enabled(v.context)) v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (v.scaleX != 1f) v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                        .setInterpolator(OvershootInterpolator(2.5f)).start()
            }
            false
        }
    }

    fun popDot(dot: View) {
        if (!enabled(dot.context)) return
        dot.scaleX = 0.4f
        dot.scaleY = 0.4f
        dot.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(3f)).start()
    }

    fun errorIn(tv: View) {
        if (!enabled(tv.context)) return
        tv.alpha = 0f
        tv.translationY = -dp(tv, 4)
        tv.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(DecelerateInterpolator()).start()
    }

    fun lockShake(frame: View) {
        if (!enabled(frame.context)) return
        frame.pivotX = frame.width / 2f
        frame.pivotY = frame.height.toFloat()
        ObjectAnimator.ofFloat(frame, View.ROTATION, 0f, -8f, 6f, -3f, 0f).setDuration(380).start()
    }

    /** نجاح: قوس القفل يرتفع وينفتح ثم ينتهي الإجراء. */
    fun unlock(b: ActivityLockBinding, onEnd: () -> Unit) {
        if (!enabled(b.root.context)) {
            onEnd()
            return
        }
        val s = b.ivShackle
        s.pivotX = s.width * 45f / 64f
        s.pivotY = s.height * 32f / 72f
        s.animate().translationY(-dp(s, 6)).rotation(-38f).setDuration(300)
            .setInterpolator(OvershootInterpolator(1.6f)).start()
        b.root.postDelayed(onEnd, 420)
    }
}
