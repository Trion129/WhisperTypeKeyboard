package me.trion.whispertype.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import me.trion.whispertype.voice.AudioInjection
import java.io.File

/**
 * Debug builds only. Arms a WAV (16-bit PCM) from the app's files dir as the
 * audio for the next live dictation, so the full mic -> recognizer -> live
 * text path can be tested without speaking:
 *
 *   adb shell am broadcast -a me.trion.whispertype.debug.INJECT_CLIP \
 *       -n me.trion.whispertype.debug/me.trion.whispertype.debug.InjectClipReceiver \
 *       --es path clips/test.wav
 *
 * then tap the mic.
 */
class InjectClipReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val relative = intent.getStringExtra("path") ?: return
        val root = context.filesDir.canonicalFile
        val file = File(root, relative).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.isFile) {
            Log.w("WhisperType", "Inject clip rejected: $relative")
            resultCode = 1
            return
        }
        AudioInjection.arm(file)
        Log.i("WhisperType", "Next live dictation will read ${file.name}")
        resultCode = 0
    }
}
