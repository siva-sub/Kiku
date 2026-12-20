package com.kiku.app.controller

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Never wait for a native close on the UI thread. Only live capture may reuse a matching offer. */
internal suspend fun AppEnvironment.prepareStage(stage: ModelStage) = withContext(Dispatchers.IO) {
    val warm = if (stage == ModelStage.LIVE) {
        selectedPack(SlotName.LIVE_ASR)?.takeIf {
            it.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER && it in RuntimeBudget.livePacks(this@prepareStage)
        }?.id
    } else null
    speechStandby.discardUnless(warm)
    textCache.retireAll()
    if (stage != ModelStage.QUERY) releaseKnowledge()
}

internal suspend fun <T> AppEnvironment.withModelStage(stage: ModelStage, work: suspend () -> T): T =
    modelLane.run(stage, work)
