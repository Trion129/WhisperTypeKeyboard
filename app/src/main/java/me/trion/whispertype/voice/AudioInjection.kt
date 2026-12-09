package me.trion.whispertype.voice

import java.io.File

/**
 * Test hook: a WAV clip the next live dictation reads instead of the
 * microphone, paced like real time. Only the debug build's shell-only
 * receiver ever arms it; release builds have no way to set it.
 */
object AudioInjection {
    @Volatile private var clip: File? = null

    fun arm(file: File) {
        clip = file
    }

    /** Returns the armed clip once, then disarms. */
    fun take(): File? = synchronized(this) { clip.also { clip = null } }
}
