package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Push to talk for Oli: the phone's own speech service turns speech into text (on the phone when it can). Only the
 * text comes back; the audio never reaches Oli or the AI. Main thread only. One instance per listen: after a final
 * result, an error (an empty result counts as ERROR_NO_MATCH) or [cancel] it is spent.
 */
class Voice(
    private val ctx: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private var rec: SpeechRecognizer? = null
    private var onDevice = false
    private var stopped = false            // the hold was released: a retry would record with nobody to stop it

    fun start() {
        release()
        // Android 12+: the on-device engine when there is one, so speech stays on the phone
        onDevice = !onDeviceFailed && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        val r = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        else SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) {
                if (rec !== r) return
                best(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), null)?.let(onPartial)
            }
            override fun onResults(b: Bundle?) {
                if (rec !== r) return
                release()
                val text = best(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), b?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES))
                if (text != null) onFinal(text) else this@Voice.onError(SpeechRecognizer.ERROR_NO_MATCH)
            }
            override fun onError(code: Int) {
                if (rec !== r) return
                release()
                // the on-device engine has no pack for this language: the phone's usual speech service from now on
                if (onDevice && languageMissing(code)) onDeviceFailed = true
                if (retryWithDefault(code, onDevice, stopped)) { try { start(); return } catch (_: Exception) { release() } }
                this@Voice.onError(code)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) {}
            override fun onBufferReceived(buf: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(type: Int, p: Bundle?) {}
        })
        // no EXTRA_LANGUAGE: the phone's own language
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3))
    }

    /** Release of the hold: stop recording; the final text still arrives through onFinal. */
    fun stop() { stopped = true; rec?.stopListening() }

    /** Drops this listen without any callback. */
    fun cancel() = release()

    private fun release() {
        val r = rec ?: return
        rec = null
        try { r.destroy() } catch (_: Exception) { }
    }

    companion object {
        /** The on-device engine lacked this language once: later listens in this process go straight to the usual service. */
        private var onDeviceFailed = false

        fun languageMissing(code: Int) = code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE

        /** Retry with the usual service only while still held; after release the error is reported instead. */
        fun retryWithDefault(code: Int, onDevice: Boolean, stopped: Boolean) = onDevice && !stopped && languageMissing(code)

        fun available(ctx: Context) = SpeechRecognizer.isRecognitionAvailable(ctx)

        /** The top non-blank result (highest confidence when the scores fit the list), trimmed; null when none. */
        fun best(results: List<String>?, confidences: FloatArray?): String? {
            if (results.isNullOrEmpty()) return null
            val ok = results.indices.filter { results[it].isNotBlank() }
            if (ok.isEmpty()) return null
            val c = confidences?.takeIf { it.size == results.size && it.any { f -> f > 0f } }
            val i = if (c == null) ok.first() else ok.maxByOrNull { c[it] } ?: ok.first()
            return results[i].trim()
        }

        /** Typed text kept, speech after it with one space. */
        fun join(before: String, spoken: String) = if (before.isBlank()) spoken else before.trimEnd() + " " + spoken

        /** A plain line for a recognizer error; null for a cancel (ERROR_CLIENT), which needs none. */
        fun errorText(code: Int): String? = when (code) {
            SpeechRecognizer.ERROR_CLIENT -> null
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard. Hold the mic and speak, then let go."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "Voice input needs the internet or an offline voice pack for your language. Type your question instead."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_AUDIO -> "The microphone is busy. Try again in a moment."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone access is off for Spectrum Notify."
            else -> "Voice input did not work this time. Try again, or type your question."
        }
    }
}
