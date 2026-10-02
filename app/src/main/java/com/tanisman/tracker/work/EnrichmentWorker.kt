package com.tanisman.tracker.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.repo.ItemRepository
import com.tanisman.tracker.ml.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * C4/C5 — background enrichment.
 *
 * Runs over items with `enrich_state = raw`. A failure marks that one item
 * `failed` and moves on: a login-walled page must never be able to block the
 * queue behind it.
 */
@HiltWorker
class EnrichmentWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val items: ItemRepository,
    private val db: TrackerDatabase,
    private val fetcher: PageFetcher,
    private val heuristic: HeuristicEnrichmentEngine,
    private val model: ModelEnrichmentEngine,
    private val embedder: Embedder,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A forced run re-reads pages whose summary was written by an older
        // version of the extractor. Ordinary runs only touch untouched items.
        val forced = inputData.getBoolean(KEY_FORCE, false)
        if (forced) {
            // A forced run is one pass over one batch and never retries: it
            // would otherwise loop over the same items forever.
            val batch = items.allForReenrichment(BATCH_SIZE).filter { it.url != null }
            if (batch.isNotEmpty()) enrich(batch)
            return Result.success()
        }

        // Drain the queue rather than doing one batch and asking to be woken
        // up again. A retry is the *failure* channel, and it is paid for with
        // backoff — five minutes, then ten, then twenty. A three-hundred item
        // backlog import (C7) is fifteen batches, which under that policy is
        // more than a day before the last item has a summary, and the first
        // thing a new user does is import their backlog.
        val deadline = System.currentTimeMillis() + BUDGET_MILLIS
        while (System.currentTimeMillis() < deadline) {
            val batch = items.awaitingEnrichment(BATCH_SIZE)
            if (batch.isEmpty()) return Result.success()
            enrich(batch)
        }
        // Out of time, not out of luck: whatever is left is picked up by the
        // next run, and *that* is what a retry legitimately means here.
        return if (items.awaitingEnrichment(1).isNotEmpty()) Result.retry() else Result.success()
    }

    private suspend fun enrich(batch: List<com.tanisman.tracker.data.db.entity.ItemEntity>) {
        val knownTopics = db.topics().byFrequencyOnce().map { it.name }
        for (item in batch) {
            try {
                enrichOne(item.id, item.url, item.why, knownTopics)
            } catch (t: Throwable) {
                // One item's failure is its own. The reason is a fixed class
                // name, never an exception message that might carry a URL.
                items.recordEnrichmentFailure(item.id, "unexpected")
            }
        }
    }

    private suspend fun enrichOne(
        id: String,
        url: String?,
        why: String,
        knownTopics: List<String>,
    ) {
        var title: String? = null
        var description: String? = null
        var text = why

        if (url != null) {
            when (val fetched = fetchWithRetries(url)) {
                is PageFetcher.Result.Ok -> {
                    title = fetched.title
                    description = fetched.description
                    text = fetched.text.ifBlank { why }
                }
                is PageFetcher.Result.Failed -> {
                    // A page that cannot be read still leaves a usable item:
                    // the user's own `why` is enriched instead, and the item is
                    // marked failed so the fetch is not retried forever.
                    val enrichment = heuristic.enrich(
                        pageTitle = null,
                        pageDescription = null,
                        pageText = why,
                        why = why,
                        knownTopics = knownTopics,
                        outputLanguage = OUTPUT_LANGUAGE,
                    )
                    if (enrichment != null) writeEnrichment(id, why, enrichment)
                    items.recordEnrichmentFailure(id, fetched.reason.name.lowercase())
                    return
                }
            }
        }

        // The model first when one is installed, the rules underneath it.
        val enrichment = model
            .takeIf { it.isAvailable() }
            ?.enrich(title, description, text, why, knownTopics, OUTPUT_LANGUAGE)
            ?: heuristic.enrich(title, description, text, why, knownTopics, OUTPUT_LANGUAGE)

        if (enrichment == null) {
            items.recordEnrichmentFailure(id, "no_summary")
            return
        }
        writeEnrichment(id, listOfNotNull(title, description, why, text.take(1_000)).joinToString(" "), enrichment)
    }

    /**
     * Fetch, retrying only what could plausibly succeed on a second attempt.
     *
     * A login wall and a 404 answer identically every time, so retrying them
     * costs the user three delays for the same result — and, worse, keeps a
     * dead item in front of the live ones. A timeout or a 5xx is worth another
     * go, which is what stops a flaky connection from silently costing a
     * summary.
     */
    private suspend fun fetchWithRetries(url: String): PageFetcher.Result {
        var last: PageFetcher.Result = PageFetcher.Result.Failed(PageFetcher.Reason.NETWORK)
        repeat(MAX_FETCH_ATTEMPTS) { attempt ->
            last = fetcher.fetch(url)
            if (last is PageFetcher.Result.Ok) return last
            val reason = (last as PageFetcher.Result.Failed).reason
            if (!reason.transient) return last
            if (attempt < MAX_FETCH_ATTEMPTS - 1) {
                kotlinx.coroutines.delay(RETRY_BACKOFF_MS * (attempt + 1))
            }
        }
        return last
    }

    private suspend fun writeEnrichment(id: String, embedText: String, enrichment: Enrichment) {
        val vector = embedder.embed(embedText)
        items.recordEnrichment(
            buildJsonObject {
                put("id", id)
                put("summary", enrichment.summary)
                enrichment.expiry?.let { put("expiry", it.toString()) }
                enrichment.topic?.let { put("topic", it) }
                enrichment.subtopic?.let { put("subtopic", it) }
                put("confidence", enrichment.confidence)
                if (vector != null) {
                    put("model", embedder.model)
                    put(
                        "vector",
                        android.util.Base64.encodeToString(
                            Vectors.toBytes(vector),
                            android.util.Base64.NO_WRAP,
                        ),
                    )
                    put("vectorDim", embedder.dim)
                }
            },
        )
    }

    companion object {
        const val NAME = "enrichment"
        const val KEY_FORCE = "force"
        private const val BATCH_SIZE = 20

        /**
         * How long one run keeps draining before handing back to WorkManager.
         * Comfortably inside the ten minutes a worker is given, with room for
         * the batch in flight to finish.
         */
        private const val BUDGET_MILLIS = 4L * 60 * 1000

        /** Three attempts, per M4.4, but only for failures worth repeating. */
        private const val MAX_FETCH_ATTEMPTS = 3
        private const val RETRY_BACKOFF_MS = 800L
        private const val OUTPUT_LANGUAGE = "Turkish"
    }
}
