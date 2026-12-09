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
        val lvl = level.coerceIn(LIGHT, MAX)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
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
        const val LIGHT = 0
        const val SOFT = 1
        const val MEDIUM = 2
        const val STRONG = 3
        const val MAX = 4
        /** The standard tuned click, a sensible default on any phone. */
        const val DEFAULT = STRONG

        private val PRIMITIVE_SCALE = mapOf(LIGHT to 1.0f, SOFT to 0.5f, MEDIUM to 0.8f, STRONG to 1.0f)
    }
}
