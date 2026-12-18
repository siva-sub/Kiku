package com.kiku.app.models.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.models.AndroidModelRepository
import com.kiku.core.SlotName
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real-package integration skeleton for the two llama.cpp runtimes. It is guarded by the
 * `kiku.runtimeCheck=1` instrumentation argument because the caller must be the parent's diagnostic path,
 * which owns the TextRuntimes exclusive and the RuntimeBudget admission; running it by accident would open a
 * second resident model outside that policy.
 *
 * A missing installed model is an explicit assumption with the exact pack/state/path, never a passing test.
 */
@RunWith(AndroidJUnit4::class)
class ModelRuntimeCheckerInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = AndroidModelRepository(context)

    @After
    fun close() = repository.close()

    @Test
    fun installedNotesRuntimePassesProductionCheck() =
        check(SlotName.NOTES, ModelRuntimeFamily.LLAMA_NOTES)

    @Test
    fun installedEmbeddingRuntimePassesProductionCheck() =
        check(SlotName.EMBEDDING, ModelRuntimeFamily.LLAMA_EMBEDDING)

    private fun check(slot: SlotName, family: ModelRuntimeFamily) = runBlocking {
        assumeTrue(
            "set -e kiku.runtimeCheck=1 when the app is idle and the parent holds the diagnostic guard",
            InstrumentationRegistry.getArguments().getString("kiku.runtimeCheck") == "1"
        )
        val pack = repository.defaultPack(slot)
            ?: throw AssertionError("the catalogue has no default pack for $slot")
        val row = repository.rows.value.firstOrNull { it.pack.id == pack.id }
        val lease = repository.lease(pack.id)
        if (lease == null) {
            val modelsDir = File(context.filesDir, "models").absolutePath
            assumeTrue(
                "SKIP: ${pack.displayName} (${pack.id}) is not installed: row.state=${row?.state}; " +
                    "expected a complete lease under $modelsDir/blobs",
                false
            )
            return@runBlocking
        }
        try {
            val info = packageInfo()
            val result = ModelRuntimeChecker().check(
                lease = lease,
                runtimeVersionToken = "versionName=${info.versionName}",
                installationToken = "lastUpdateTime=${info.lastUpdateTime};versionName=${info.versionName}"
            )
            assertEquals(ModelRuntimeSupport.SUPPORTED, result.support)
            assertEquals(family, result.identity.family)
            assertEquals(ModelRuntimeHealth.INFERENCE_CHECKED, result.health)
        } finally {
            lease.close()
        }
    }

    private fun packageInfo() = context.packageManager.getPackageInfo(context.packageName, 0)
}
