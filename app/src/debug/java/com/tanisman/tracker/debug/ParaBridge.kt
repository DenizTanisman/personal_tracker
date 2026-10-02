package com.tanisman.tracker.debug

import android.content.Context
import android.content.Intent
import com.tanisman.tracker.MainActivity
import com.tanisman.tracker.notify.Notifications
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * How the in-app test panel asks the computer to move the emulator's clock.
 *
 * An app cannot set the system time — SET_TIME is a privileged permission no
 * installed app can hold — and a clock inside the app would have to replace
 * the 166 places that read the real one, alarms included. So the date stays
 * the emulator's own, and the button that moves it leaves a request in the
 * app's private folder for scripts/para-test.sh, which watches that folder
 * over adb, moves the clock, and writes back.
 *
 * A file rather than a socket: nothing listens on a port, cleartext stays
 * forbidden, and only something holding adb to this emulator can answer.
 */
object ParaBridge {

    private fun dir(context: Context) = File(context.filesDir, "para-bridge").apply { mkdirs() }

    /**
     * Leave [command] for the computer and wait for its answer.
     *
     * @return the reply (`ok …`), or null when nothing picked the request up —
     *   the terminal side is not running
     */
    suspend fun ask(context: Context, command: String, timeoutMs: Long = 8_000): String? =
        withContext(Dispatchers.IO) {
            val dir = dir(context)
            val response = File(dir, "response").apply { delete() }
            // Written aside and renamed, so the watcher never reads half a line.
            val pending = File(dir, "request.tmp").apply { writeText(command) }
            val request = File(dir, "request")
            pending.renameTo(request)

            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                if (response.exists()) {
                    val reply = response.readText().trim()
                    response.delete()
                    return@withContext reply
                }
                delay(150)
            }
            // Nobody took it: withdraw it, or a terminal started later would
            // act on a button pressed minutes ago.
            request.delete()
            null
        }

    suspend fun moveTo(context: Context, day: LocalDate): String? = ask(context, "time $day")

    suspend fun realDate(context: Context): String? = ask(context, "time real")

    /**
     * Back to the checkpoint: the computer stops the app, cuts the log back,
     * rebuilds the tables and reopens it on the checkpoint's date. This
     * process does not survive it.
     */
    suspend fun revert(context: Context): String? = ask(context, "revert")

    /** The computer reinstalls the app; this process does not survive it. */
    suspend fun reset(context: Context): String? = ask(context, "reset")

    /**
     * The app again, from a fresh activity, on the Para tab.
     *
     * Every screen holds the day it opened on; a new task is what makes them
     * all read the moved clock. The process — and the test bar with it —
     * carries on, which is also what happens to a phone left open past
     * midnight.
     */
    fun reopenOnMoney(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra(Notifications.EXTRA_OPEN_ROUTE, Notifications.ROUTE_MONEY)
            },
        )
    }

    const val NOT_RUNNING =
        "Bilgisayar tarafı yanıt vermedi. Tarih ve sıfırlama için Mac'te terminalde " +
            "scripts/para-test.sh açık olmalı."
}
