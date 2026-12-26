package me.trion.whispertype.voice

import android.content.Context
import android.util.Log
import me.trion.whispertype.util.Prefs
import java.io.File
import java.util.Collections
import java.util.WeakHashMap

class LocalAsrEngine(private val context: Context) {
    private val downloader = ModelDownloader(context)
    private val prefs = Prefs(context)
    /** Written only under [engineLock]; volatile so [loadedStreamingEngine] can read it without the lock. */
    @Volatile private var engine: AsrEngine? = null
    private var loadedModelId: String? = null
    private var loadedLanguage: String? = null
    private var loadedGeneration: String? = null
    private var legacyMaintenanceDone = false

    /**
     * One-time upgrade path from 1.3.x: the old RTranslator folder is not
     * usable by sherpa, so it is purged and obsolete prefs are dropped.
     */
    private fun runLegacyMaintenance() {
        if (legacyMaintenanceDone) return
        legacyMaintenanceDone = true
        runCatching { downloader.purgeLegacyInstall() }
        prefs.migrate()
    }

    fun ensureLoaded(): String? = synchronized(engineLock) {
        runLegacyMaintenance()
        val id = prefs.activeModelId
        if (id.isBlank()) return "Install a model in settings"
        val model = downloader.resolveModel(id)
            ?: return "Model files are missing, reinstall in settings"
        val language = prefs.languageFor(id, model.spec.languagePolicy)
        if (engine != null && loadedModelId == id && loadedLanguage == language &&
            loadedGeneration == model.generation
        ) return null
        if (engine != null) release()
        return try {
            val started = android.os.SystemClock.elapsedRealtime()
            engine = AsrEngineFactory.create(model, language)
            Log.i("WhisperType", "Loaded model $id in ${android.os.SystemClock.elapsedRealtime() - started} ms")
            loadedModelId = id
            loadedLanguage = language
            loadedGeneration = model.generation
            synchronized(loadedEngines) { loadedEngines.add(this) }
            null
        } catch (e: Exception) {
            Log.e("WhisperType", "Failed to load model", e)
            "Failed to load model: ${e.message}"
        }
    }

    fun isModelReady(): Boolean {
        runLegacyMaintenance()
        val id = prefs.activeModelId
        return id.isNotBlank() && downloader.isInstalled(id)
    }

    /** The active model streams (live dictation) rather than transcribing finished recordings. */
    fun isStreamingModel(): Boolean =
        isModelReady() && downloader.modelSpec(prefs.activeModelId)?.layout?.isStreaming == true

    /**
     * Runs [block] with the loaded streaming engine under the engine lock, so a
     * model swap or release cannot happen mid-decode. Returns null (or the load
     * error through [onError]) when no streaming engine is available.
     */
    fun <T> withStreamingEngine(onError: (String) -> Unit = {}, block: (SherpaStreamingEngine) -> T): T? =
        synchronized(engineLock) {
            val error = ensureLoaded()
            if (error != null) {
                onError(error)
                return null
            }
            val streaming = engine as? SherpaStreamingEngine ?: return null
            block(streaming)
        }

    /**
     * Like [withStreamingEngine], but only if a streaming engine is already
     * loaded: no model lookup or load. For the per-chunk calls of a running
     * live session, which only need to know the model hasn't been swapped.
     */
    fun <T> withLoadedStreamingEngine(block: (SherpaStreamingEngine) -> T): T? =
        synchronized(engineLock) {
            val streaming = engine as? SherpaStreamingEngine ?: return null
            block(streaming)
        }

    /**
     * The streaming engine currently loaded, without loading one. Doesn't take
     * the engine lock, so the main thread never waits for a model load.
     */
    fun loadedStreamingEngine(): SherpaStreamingEngine? = engine as? SherpaStreamingEngine

    fun currentModelTitle(): String {
        val id = prefs.activeModelId
        return downloader.modelSpec(id)?.title ?: "Imported model"
    }

    /** Segment capability snapshot taken when a recording starts. */
    fun currentMaxSegmentMs(): Long =
        downloader.modelSpec(prefs.activeModelId)?.maxSegmentMs ?: 28_000L

    /** Tells the loaded engine a new recording started (per-recording state). */
    fun onRecordingStart() = synchronized(engineLock) {
        (engine as? SherpaWhisperEngine)?.onRecordingStart()
    }

    fun transcribeWav(wavFile: File): Result = synchronized(engineLock) {
        val loadError = ensureLoaded()
        if (loadError != null) return Result.Error(loadError)
        // TEMPORARY local-only diagnostics (remove with AsrDiagnostics before
        // release): metrics + audio copy, never transcription text.
        val diagnosticsOn = AsrDiagnostics.enabled(context)
        val activeEngine = engine as? SherpaWhisperEngine
        activeEngine?.onTrace =
            if (diagnosticsOn) ({ AsrDiagnostics.onEngineTrace(it) }) else null
        if (diagnosticsOn) {
            AsrDiagnostics.onRecordingCaptured(context, wavFile, loadedModelId, loadedLanguage)
        }
        return try {
            val wav = WavReader.read(wavFile)
            val text = engine!!.transcribe(wav.samples, wav.sampleRate)
            if (text.isBlank()) Result.Error("No speech detected") else Result.Success(text)
        } catch (e: Exception) {
            Log.e("WhisperType", "Transcription failed", e)
            Result.Error(e.message ?: "Transcription failed")
        }
    }

    fun release() = synchronized(engineLock) {
        engine?.release()
        engine = null
        loadedModelId = null
        loadedLanguage = null
        loadedGeneration = null
        synchronized(loadedEngines) { loadedEngines.remove(this) }
    }

    sealed class Result {
        data class Success(val text: String) : Result()
        data class Error(val message: String) : Result()
    }

    companion object {
        private val loadedEngines = Collections.newSetFromMap(
            WeakHashMap<LocalAsrEngine, Boolean>()
        )
        private val engineLock = Any()

        /** Serializes file replacement with decoding and releases native file users first. */
        fun <T> withModelMutation(block: () -> T): T = synchronized(engineLock) {
            releaseAll()
            block()
        }

        fun releaseAll() = synchronized(engineLock) {
            loadedEngines.toList().forEach { it.release() }
        }
    }
}
