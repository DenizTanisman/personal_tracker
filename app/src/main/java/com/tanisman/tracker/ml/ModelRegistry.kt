package com.tanisman.tracker.ml

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where an on-device model would live, and whether one is present.
 *
 * §1 fixes LFM2.5-2.6B and EmbeddingGemma-300M as the models. Neither can ship
 * inside the APK — together they are several gigabytes — so they are loaded at
 * runtime from the app's private storage if the user puts them there, and the
 * app is fully functional without them (DECISIONS D-012).
 *
 * Nothing here downloads anything. A model arrives by file transfer, on
 * purpose: an app that fetches multi-gigabyte binaries on its own is a
 * different threat model than the one in `docs/THREAT_MODEL.md`.
 */
@Singleton
class ModelRegistry @Inject constructor(
    private val filesDir: File,
) {
    fun modelsDir(): File = File(filesDir, "models").apply { mkdirs() }

    fun generativeModel(): File? = modelsDir()
        .listFiles { f -> f.isFile && f.name.endsWith(".gguf") }
        ?.sortedBy { it.name }
        ?.firstOrNull()

    fun embeddingModel(): File? = modelsDir()
        .listFiles { f -> f.isFile && (f.name.endsWith(".onnx") || f.name.endsWith(".task")) }
        ?.sortedBy { it.name }
        ?.firstOrNull()

    fun status(): Status = Status(
        generative = generativeModel()?.name,
        embedding = embeddingModel()?.name,
        directory = modelsDir().absolutePath,
    )

    data class Status(val generative: String?, val embedding: String?, val directory: String)
}

/**
 * A local generative runner.
 *
 * Left as an interface with no implementation in this build: the runtime that
 * would back it (a GGUF inference library) is not shipped, and a stub that
 * pretended to run a model would be worse than an absent one. Providing an
 * implementation is the only change needed to switch `ModelEnrichmentEngine`
 * on — the prompt, the fence, the schema and the retry cap are already built
 * around it.
 */
interface LocalLlmRunner {
    fun isLoaded(): Boolean

    /**
     * @param prompt already fenced and sanitised by [PromptGuard].
     * @return the raw completion, which the caller treats strictly as data.
     */
    suspend fun complete(prompt: String, maxTokens: Int, temperature: Float): String?
}
