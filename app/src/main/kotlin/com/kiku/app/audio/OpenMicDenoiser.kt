package com.kiku.app.audio

import android.content.Context
import com.kiku.ml.audio.AudioGraph
import com.kiku.ml.audio.AudioWindow
import kotlinx.coroutines.CancellationException

/** Open only on the named transcription or audio cleanup worker. The DSP path needs no model or network. */
internal fun openMicDenoiser(context: Context): MicDenoiser = guarded { EnvironmentDenoiser.open(context) }

/** Explicit personal mic only. A degraded stream is not an isolated recording. */
internal fun openPersonalDenoiser(context: Context): MicDenoiser =
    personalDenoiser { AudioGraph.NEAR_FIELD.open(context.assets) }

/** Saved audio worker only. Missing or failed FRCRN inference must abort the derivative. */
internal fun openEnhancedDenoiser(context: Context): MicDenoiser =
    enhancedDenoiser { AudioGraph.FRCRN.open(context.assets) }

internal fun personalDenoiser(open: () -> AudioWindow): MicDenoiser =
    guarded { WindowDenoiser(AudioGraph.NEAR_FIELD, open) }

internal fun enhancedDenoiser(open: () -> AudioWindow): MicDenoiser = WindowDenoiser(AudioGraph.FRCRN, open)

@Suppress("TooGenericExceptionCaught") // Native runtimes and asset readers signal initialization differently.
private fun guarded(open: () -> MicDenoiser?): MicDenoiser {
    val model = try {
        open()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    }
    return GuardedDenoiser(model)
}
