package me.trion.whispertype.ime

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Keypress vibration at a user-chosen strength, built from the device's tuned
 * haptic effects. They are short and actively braked, unlike a raw one-shot
 * pulse, which leaves the motor ringing for ~100 ms and feels soft and late.
 */
class KeyHaptics(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    private val effects = HashMap<Int, VibrationEffect?>()

    fun play(level: Int) {
        val v = vibrator ?: return
        try {
            val effect = effects.getOrPut(level) { buildEffect(v, level) }
            if (effect != null) {
                v.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(12)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildEffect(v: Vibrator, level: Int): VibrationEffect? {
        val lvl = level.coerceIn(ORIGINAL, MAX)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        if (lvl == ORIGINAL || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // The keyboard's original 12 ms pulse.
            return VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        if (lvl == MAX) return VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        // Scalable primitives (API 30+, when the motor supports them).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val primitive = if (lvl == LIGHT) {
                VibrationEffect.Composition.PRIMITIVE_TICK
            } else {
                VibrationEffect.Composition.PRIMITIVE_CLICK
            }
            if (v.areAllPrimitivesSupported(primitive)) {
                return VibrationEffect.startComposition()
                    .addPrimitive(primitive, PRIMITIVE_SCALE.getValue(lvl))
                    .compose()
            }
        }
        // Older devices: the nearest fixed tuned effect.
        return VibrationEffect.createPredefined(
            if (lvl == LIGHT) VibrationEffect.EFFECT_TICK else VibrationEffect.EFFECT_CLICK
        )
    }

    companion object {
        /** Tuned effects off: the original 12 ms pulse, kept for users who upgrade. */
        const val ORIGINAL = 0
        const val LIGHT = 1
        const val SOFT = 2
        const val MEDIUM = 3
        const val STRONG = 4
        const val MAX = 5
        /** Default for new installs. */
        const val DEFAULT_NEW_INSTALL = MEDIUM
        /** Default for users updating from a version without this setting. */
        const val DEFAULT_UPGRADE = ORIGINAL

        /** The level to save the first time it's read, when none is saved yet. */
        fun initialLevel(freshInstall: Boolean): Int =
            if (freshInstall) DEFAULT_NEW_INSTALL else DEFAULT_UPGRADE

        private val PRIMITIVE_SCALE = mapOf(LIGHT to 1.0f, SOFT to 0.5f, MEDIUM to 0.8f, STRONG to 1.0f)
    }
}
