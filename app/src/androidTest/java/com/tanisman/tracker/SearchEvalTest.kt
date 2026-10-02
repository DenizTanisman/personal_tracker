package com.tanisman.tracker

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.tanisman.tracker.data.db.DatabaseKeyStore
import com.tanisman.tracker.data.db.TrackerDatabase
import com.tanisman.tracker.data.fold.Projector
import com.tanisman.tracker.data.log.AppLogPaths
import com.tanisman.tracker.data.log.EventLog
import com.tanisman.tracker.data.log.EventType
import com.tanisman.tracker.data.repo.SearchRepository
import com.tanisman.tracker.ml.HashNgramEmbedder
import java.io.File
import kotlin.math.log2
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ÜR-07 — the number that says whether search got better or worse.
 *
 * Every change to the index, the query language or the ranking can improve one
 * kind of query while quietly breaking another. Without a fixed set to measure
 * against, that trade is invisible until the day the thing you are looking for
 * does not come back, which is also the day you stop trusting the search box.
 *
 * The corpus is synthetic on purpose: it can live in the repository, it does
 * not change under the test, and it is written in the Turkish this app is
 * actually used in — capitals, suffixes, dotted and dotless i, words that
 * appear only in a note body.
 *
 * The thresholds are a floor, not a target. They exist to fail a regression,
 * so they are set just under what the implementation currently reaches.
 */
@RunWith(AndroidJUnit4::class)
class SearchEvalTest {

    private lateinit var db: TrackerDatabase
    private lateinit var log: EventLog
    private lateinit var projector: Projector
    private lateinit var search: SearchRepository
    private lateinit var tempDir: File

    private data class Case(val query: String, val expected: List<String>, val about: String)

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        tempDir = File(context.cacheDir, "eval-" + System.nanoTime()).apply { mkdirs() }
        db = TrackerDatabase.open(context, DatabaseKeyStore(context))
        log = EventLog(AppLogPaths(tempDir))
        projector = Projector(db, log)
        search = SearchRepository(db, HashNgramEmbedder())
        projector.rebuild()
        seedCorpus(context)
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun the_corpus_is_findable() = runBlocking {
        val cases = readCases(ApplicationProvider.getApplicationContext())
        assertThat(cases).isNotEmpty()

        var recallSum = 0.0
        var ndcgSum = 0.0
        val failures = mutableListOf<String>()

        for (case in cases) {
            val hits = search.keyword(case.query, limit = 20).keyword.map { it.id }
            val found = case.expected.count { it in hits.take(10) }
            val recall = found.toDouble() / case.expected.size
            recallSum += recall
            ndcgSum += ndcgAt5(hits, case.expected)
            if (recall < 1.0) {
                failures += "${case.query} → ${hits.take(5)} (beklenen ${case.expected}, ${case.about})"
            }
        }

        val recall = recallSum / cases.size
        val ndcg = ndcgSum / cases.size
        println("ÜR-07 recall@10=%.3f nDCG@5=%.3f (%d sorgu)".format(recall, ndcg, cases.size))
        failures.forEach { println("  eksik: $it") }

        assertThat(recall).isAtLeast(0.90)
        assertThat(ndcg).isAtLeast(0.70)
    }

    /** The first result is the one that was meant, for a query with a single answer. */
    @Test
    fun a_query_with_one_answer_puts_it_first() = runBlocking {
        val singles = readCases(ApplicationProvider.getApplicationContext())
            .filter { it.expected.size == 1 }

        val misplaced = singles.filter { case ->
            search.keyword(case.query, limit = 20).keyword.firstOrNull()?.id != case.expected.single()
        }

        // A handful may reasonably rank second — a body match under a title
        // match of another row — but most must be first, or ranking is broken.
        assertThat(misplaced.size.toDouble() / singles.size).isAtMost(0.15)
    }

    @Test
    fun searching_is_fast_enough_to_type_into() = runBlocking {
        val cases = readCases(ApplicationProvider.getApplicationContext())
        val timings = cases.map { case ->
            val started = System.nanoTime()
            search.keyword(case.query, limit = 20)
            (System.nanoTime() - started) / 1_000_000.0
        }.sorted()

        val p95 = timings[(timings.size * 0.95).toInt().coerceAtMost(timings.size - 1)]
        println("ÜR-07 p50=%.1f ms p95=%.1f ms".format(timings[timings.size / 2], p95))

        // The budget in docs/ASISTAN_MIMARI.md is 300 ms at p95 for the whole
        // keyword pass, on a corpus far larger than this one.
        assertThat(p95).isLessThan(300.0)
    }

    private suspend fun seedCorpus(context: Context) {
        for (line in context.assets.open("eval_corpus.tsv").bufferedReader().readLines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cells = line.split('\t')
            if (cells.size < 6) continue
            val event = log.append(
                EventType.ITEM_CAPTURED,
                buildJsonObject {
                    put("id", cells[0])
                    put("createdAt", "2026-09-0${(cells[0].last().code % 9) + 1}T10:00:00+03:00")
                    put("kind", cells[5])
                    put("why", cells[1])
                    if (cells[2].isNotBlank()) put("note", cells[2])
                    if (cells[3].isNotBlank()) put("topic", cells[3])
                    if (cells[4].isNotBlank()) put("subtopic", cells[4])
                    if (cells.size > 6 && cells[6].isNotBlank()) put("from", cells[6])
                },
            )
            projector.applyLive(event)
        }
    }

    private fun readCases(context: Context): List<Case> =
        context.assets.open("eval_queries.tsv").bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val cells = line.split('\t')
                if (cells.size < 2) return@mapNotNull null
                Case(
                    query = cells[0],
                    expected = cells[1].split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    about = cells.getOrElse(2) { "" },
                )
            }

    /**
     * How good the top five are, discounted by position.
     *
     * Recall says whether the answer came back at all; this says whether it came
     * back where it would be seen. A result in tenth place is not an answer.
     */
    private fun ndcgAt5(hits: List<String>, expected: List<String>): Double {
        val gains = hits.take(5).mapIndexed { index, id ->
            if (id in expected) 1.0 / log2((index + 2).toDouble()) else 0.0
        }.sum()
        val ideal = (0 until minOf(5, expected.size)).sumOf { 1.0 / log2((it + 2).toDouble()) }
        return if (ideal == 0.0) 0.0 else gains / ideal
    }
}
