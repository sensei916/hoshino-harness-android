package app.hoshino.harness.assistant

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Android versions that require a recognizer in the assistant manifest can use the device's on-device engine. */
class AssistantRecognitionService : RecognitionService() {
    private var active: Callback? = null
    private var engine: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, callback: Callback) {
        if (active != null) {
            callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }
        val recognizer = createEngine()
        if (recognizer == null) {
            callback.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            return
        }
        active = callback
        engine = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle) = forward { readyForSpeech(params) }
            override fun onBeginningOfSpeech() = forward { beginningOfSpeech() }
            override fun onRmsChanged(rmsdB: Float) = forward { rmsChanged(rmsdB) }
            override fun onBufferReceived(buffer: ByteArray) = forward { bufferReceived(buffer) }
            override fun onEndOfSpeech() = forward { endOfSpeech() }
            override fun onPartialResults(partialResults: Bundle) = forward { partialResults(partialResults) }
            override fun onError(error: Int) { forward { error(error) }; release() }
            override fun onResults(results: Bundle) { forward { results(results) }; release() }
            override fun onEvent(eventType: Int, params: Bundle) = Unit

            private fun forward(action: Callback.() -> Unit) {
                if (active === callback) runCatching { callback.action() }
            }
        })
        runCatching { recognizer.startListening(Intent(intent).putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true)) }
            .onFailure { runCatching { callback.error(SpeechRecognizer.ERROR_CLIENT) }; release() }
    }

    override fun onStopListening(callback: Callback) {
        if (active === callback) engine?.stopListening()
    }

    override fun onCancel(callback: Callback) {
        if (active === callback) release()
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun createEngine(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= 31) {
            return if (SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else null
        }
        return null
    }

    private fun release() {
        val recognizer = engine
        engine = null
        active = null
        recognizer?.cancel()
        recognizer?.destroy()
    }
}
