// Platform callbacks throw RemoteException/RuntimeException; a failed optional detail falls back to the service
// context or to no audio source, and the caller still receives an explicit error if the session cannot run.
@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.recognition

import android.content.AttributionSource
import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.speech.ModelDownloadListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Kiku as the system's speech recogniser (docs/design/android-api-contracts.md). The metadata makes it
 * discoverable and selectable; [RecognitionSession] honours the caller's masks/options, external PCM input and
 * cancellation, and opens the microphone through the caller's attribution context.
 *
 * The transcription engine is the shared [com.kiku.pipeline.asr.AsrSlot] installed by the app integration. With
 * no engine installed the service reports an error rather than returning invented text.
 */
class KikuRecognitionService : RecognitionService() {

    private var session: RecognitionSession? = null

    override fun getMaxConcurrentSessionsCount(): Int = 1

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        if (session != null) {
            listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }
        val extras = recognizerIntent.extras?.let { bundle ->
            bundle.keySet().associateWith { bundle.get(it) }
        }.orEmpty()
        val options = RecognitionProtocol.optionsFrom(extras)
        val engine = try {
            RecognitionEngines.create(options)
        } catch (failure: RuntimeException) {
            null
        }
        if (engine == null) {
            listener.error(SpeechRecognizer.ERROR_SERVER)
            return
        }
        val external = externalAudio(recognizerIntent)
        val attributionContext = attributionContextFor(listener)
        val created = RecognitionSession(
            serviceContext = this,
            attributionContext = attributionContext,
            options = options,
            audioSource = external,
            engine = engine,
            callback = listener,
            onFinished = ::releaseSession
        )
        session = created
        created.start()
    }

    private fun releaseSession(finished: RecognitionSession) {
        if (session === finished) session = null
    }

    override fun onStopListening(listener: Callback) {
        session?.stop()
    }

    override fun onCancel(listener: Callback) {
        val active = session
        session = null
        active?.cancel()
    }

    @androidx.annotation.RequiresApi(34)
    override fun onCheckRecognitionSupport(
        recognizerIntent: Intent,
        attributionSource: AttributionSource,
        supportCallback: SupportCallback
    ) {
        // Empty is honest: without an installed engine Kiku cannot claim a language, and a claim would make the
        // system route dictation here for audio it cannot transcribe.
        supportCallback.onSupportResult(RecognitionSupport.Builder().build())
    }

    @androidx.annotation.RequiresApi(33)
    override fun onCheckRecognitionSupport(recognizerIntent: Intent, supportCallback: SupportCallback) {
        supportCallback.onSupportResult(RecognitionSupport.Builder().build())
    }

    @androidx.annotation.RequiresApi(34)
    override fun onTriggerModelDownload(
        recognizerIntent: Intent,
        attributionSource: AttributionSource,
        listener: ModelDownloadListener
    ) {
        // Deliverables are downloaded by the model layer, not by the recogniser service; telling the system so
        // avoids a caller waiting forever on a download this service will never start.
        listener.onError(SpeechRecognizer.ERROR_SERVER)
    }

    override fun onDestroy() {
        val active = session
        session = null
        active?.cancel()
        super.onDestroy()
    }

    private fun externalAudio(intent: Intent): ParcelFileDescriptor? = try {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE) as? ParcelFileDescriptor
    } catch (failure: RuntimeException) {
        null
    }

    private fun attributionContextFor(listener: Callback): Context {
        val attribution = try {
            listener.callingAttributionSource
        } catch (failure: RuntimeException) {
            return this
        }
        return try {
            createContext(ContextParams.Builder().setNextAttributionSource(attribution).build())
        } catch (failure: RuntimeException) {
            this
        }
    }
}
