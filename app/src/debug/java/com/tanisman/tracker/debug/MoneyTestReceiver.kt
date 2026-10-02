package com.tanisman.tracker.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The money test mode's adb entry point, driven from scripts/para-test.sh.
 *
 *     adb shell am broadcast -a com.tanisman.tracker.debug.MONEY_TEST \
 *         -n com.tanisman.tracker.debug/com.tanisman.tracker.debug.MoneyTestReceiver \
 *         --es cmd <command> [extras]
 *
 * | cmd        | extras                                  | does                                   |
 * |------------|-----------------------------------------|----------------------------------------|
 * | `status`   |                                         | the figures, as `key=value;…`          |
 * | `cash`     | `amount` (long, signed kuruş)           | a posted test deposit or withdrawal    |
 * | `commit`   | `amount` (kuruş), `days`, `name`        | a scheduled test payment `days` ahead  |
 * | `uncommit` | `all` (boolean)                         | deletes the last (or every) test one   |
 * | `scenario` |                                         | the starting ledger, on a fresh install|
 * | `check`    |                                         | journals and cash by id prefix         |
 * | `ready`    |                                         | has the launch-time rebuild finished   |
 * | `checkpoint` | `label`                               | remembers this point for "geri al"     |
 * | `rebuild`  |                                         | tables from the log (app has no screen)|
 * | `overlay`  |                                         | shows the in-app test bar              |
 *
 * And for scripts/demo/para_senaryolar.py, the row buttons by name: `find`
 * (`q`), `row` (`action`, `id`), `rowwith` (`action` edit / confirmat /
 * refund / refundable, `id`, `amount`, `days`), `split` (`parts`), `budget`, `limits`,
 * `lines`, `spendcheck` / `spend` (`amount`,
 * `category`, `reason`), `bucket` (`id`, `delta`), `reserves`, `fund`
 * (`action`, `name`).
 *
 * Every reply ends with the figures, so the terminal can show what moved.
 * "Today" is the device's date: the test mode moves the emulator's clock, and
 * every figure here follows it the way the app's own screens do.
 */
@AndroidEntryPoint
class MoneyTestReceiver : BroadcastReceiver() {

    @Inject lateinit var actions: MoneyTestActions

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val reply = try {
                val today = LocalDate.now()
                val done = when (val cmd = intent.getStringExtra("cmd")) {
                    null, "status" -> "ok"
                    "cash" -> actions.cash(intent.getLongExtra("amount", 0L), today)
                    "commit" -> actions.commit(
                        amount = intent.getLongExtra("amount", 0L),
                        on = today.plusDays(intent.getIntExtra("days", 1).toLong()),
                        name = intent.getStringExtra("name") ?: "Test ödenmez",
                    )
                    "uncommit" -> actions.uncommit(all = intent.getBooleanExtra("all", false))
                    "scenario" -> actions.scenario(today)
                    "check" -> actions.check()
                    // Whether the launch-time rebuild has run. A write made
                    // while it runs is lost from the projection: the rebuild
                    // clears the tables and replays only the log it had read.
                    "ready" -> "ok;ready=${actions.ready()}"
                    "find" -> actions.find(intent.getStringExtra("q").orEmpty())
                    "row" -> actions.row(intent.getStringExtra("action").orEmpty(), intent.getStringExtra("id").orEmpty())
                    "rowwith" -> actions.rowWith(
                        intent.getStringExtra("action").orEmpty(),
                        intent.getStringExtra("id").orEmpty(),
                        intent.getLongExtra("amount", 0L),
                        intent.getIntExtra("days", 0).toLong(),
                        today,
                    )
                    "split" -> actions.split(intent.getStringExtra("parts").orEmpty(), today)
                    "budget" -> actions.budget(today)
                    "limits" -> actions.limits(today)
                    "forecast" -> actions.forecast(intent.getIntExtra("days", 30), today)
                    "people" -> actions.people()
                    "statement" -> actions.sampleStatement(today)
                    "reconcile" -> actions.reconcileSample(today)
                    "tag" -> actions.tag(intent.getStringExtra("id").orEmpty(), intent.getStringExtra("tags").orEmpty())
                    "project" -> actions.project(intent.getStringExtra("name").orEmpty(), intent.getLongExtra("amount", 0L))
                    "projects" -> actions.projects()
                    "closeproject" -> actions.closeProject(intent.getStringExtra("name").orEmpty())
                    "person" -> actions.person(intent.getStringExtra("name").orEmpty())
                    "pmove" -> actions.personMove(
                        intent.getStringExtra("name").orEmpty(),
                        intent.getStringExtra("move").orEmpty(),
                        intent.getLongExtra("amount", 0L),
                        intent.getIntExtra("days", 0).toLong(),
                        today,
                    )
                    "share" -> actions.share(
                        intent.getStringExtra("name").orEmpty(),
                        intent.getLongExtra("amount", 0L),
                        intent.getLongExtra("theirs", 0L),
                        intent.getStringExtra("category") ?: "Yemek",
                        intent.getBooleanExtra("ipaid", true),
                        today,
                    )
                    "lines" -> actions.lines(today)
                    "spendcheck" -> actions.spendCheck(intent.getLongExtra("amount", 0L), today)
                    "spend" -> actions.spend(
                        intent.getLongExtra("amount", 0L),
                        intent.getStringExtra("category") ?: "Market",
                        today,
                        intent.getStringExtra("reason"),
                        today.plusDays(intent.getIntExtra("days", 0).toLong()),
                    )
                    "bucket" -> actions.bucket(intent.getStringExtra("id").orEmpty(), intent.getLongExtra("delta", 0L))
                    "reserves" -> actions.reserves()
                    "fund" -> actions.fund(intent.getStringExtra("action").orEmpty(), intent.getStringExtra("name").orEmpty())
                    "checkpoint" -> actions.checkpoint(intent.getStringExtra("label") ?: "Kayıt noktası", today)
                    "rebuild" -> actions.rebuild()
                    "overlay" -> {
                        ParaTestOverlayService.start(context)
                        "ok"
                    }
                    else -> "error=bilinmeyen komut: $cmd"
                }
                "$done;${actions.figures(today)}"
            } catch (t: Throwable) {
                "error=${t.javaClass.simpleName}: ${t.message}"
            }
            pending.resultData = reply
            pending.finish()
        }
    }
}
