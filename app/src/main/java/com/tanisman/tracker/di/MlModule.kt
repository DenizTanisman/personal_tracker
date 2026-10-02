package com.tanisman.tracker.di

import com.tanisman.tracker.ml.Embedder
import com.tanisman.tracker.ml.HashNgramEmbedder
import com.tanisman.tracker.ml.LocalLlmRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MlModule {

    /**
     * No GGUF runtime ships in this build, so the model-backed engine reports
     * itself unavailable and the heuristic engine runs. Supplying an
     * implementation here is the only change needed to switch it on
     * (DECISIONS D-012).
     */
    @Provides
    @Singleton
    fun localLlmRunner(): LocalLlmRunner? = null

    @Provides
    @Singleton
    fun embedder(hashing: HashNgramEmbedder): Embedder = hashing
}
