package com.tanisman.tracker.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.tanisman.tracker.MainActivity
import com.tanisman.tracker.R
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Notification channels and builders.
 *
 * The money channel is `VISIBILITY_PRIVATE` and its text never carries a
 * figure — a lock screen is visible to whoever picks the phone up, and an
 * amount on it is the one thing in this app that is nobody else's business
 * (threat model, "Notifications").
 */
@Singleton
class Notifications @Inject constructor(
    private val context: Context,
) {
    fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_BLOCKS, "Program", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Yaklaşan bloklar ve hatırlatmalar"
                enableVibration(true)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MONEY, "Para", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Vadesi gelen kalemler — tutar gösterilmez"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SYSTEM, "Sistem", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Yedekleme ve bakım"
            },
        )
        /*
         * Prayer times are silent by construction, not by preference.
         *
         * `IMPORTANCE_LOW` means the notification appears in the shade and
         * nowhere else: no sound, no vibration, no heads-up banner. That is the
         * whole requirement — a prayer time is something you want to see when
         * you look, not something that should interrupt you.
         *
         * The sound is cleared explicitly as well. A channel created by an
         * earlier version of the app keeps its old settings forever (Android
         * refuses to raise a channel's importance behind the user's back), so
         * this one carries a versioned id rather than trying to mutate one.
         */
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PRAYER, "Namaz vakitleri", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Vakit girince sessiz bildirim"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDER, "Hatırlatmalar", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Nefes ve duruş gibi tekrar eden hatırlatmalar"
                enableVibration(true)
            },
        )
        /*
         * CMD-001. High importance and no user-facing switch, because the
         * command is marked critical: this is the notification that fires when
         * there is no plan at all, and a channel the user can quietly silence
         * is one they will silence on exactly the week it mattered.
         */
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_COVERAGE, "Program uyarısı", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Program bittiğinde, doldurulana kadar"
                enableVibration(true)
            },
        )
    }

    fun canPost(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED ||
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU

    fun blockReminder(blockId: String, title: String, startsAt: String, minutesAway: Int): Notification {
        val open = PendingIntent.getActivity(
            context,
            blockId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_BLOCK_ID, blockId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_BLOCKS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(
                if (minutesAway > 0) "$startsAt · $minutesAway dakika sonra" else "$startsAt · şimdi",
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(
                R.drawable.ic_check,
                "Bitti",
                action(blockId, BlockActionReceiver.ACTION_DONE),
            )
            .addAction(
                R.drawable.ic_pause,
                "Ertele",
                action(blockId, BlockActionReceiver.ACTION_SNOOZE),
            )
            .build()
    }

    /** Category name only. Never a figure (threat model). */
    fun moneyDue(journalId: String, category: String, overdue: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context,
            journalId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_JOURNAL_ID, journalId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_MONEY)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (overdue) "Geciken kalem" else "Bugün vadesi gelen")
            .setContentText(category)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
    }

    /**
     * C16 — the end-of-day prompt.
     *
     * A reminder, never a gate: the gap screen is skippable by design, so this
     * is dismissible like any other notification and posts nothing at all when
     * the day has no unlogged time.
     */
    fun dayClose(gapCount: Int): Notification {
        val open = PendingIntent.getActivity(
            context,
            DAY_CLOSE_ID,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_DAY_CLOSE, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_SYSTEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Günü kapat")
            .setContentText("$gapCount kayıtsız aralık var")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
    }

    /**
     * A prayer time, at the time.
     *
     * No actions. A prayer block is a computed constraint, not a task: there is
     * nothing to mark done and nothing to defer, and offering either would be
     * offering to snooze a prayer.
     */
    fun prayerTime(label: String, at: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_PRAYER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$label · $at")
            .setContentText("Vakit girdi")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

    /**
     * A standing reminder — the sentence the user wrote, unchanged.
     *
     * `setOnlyAlertOnce` and a per-reminder id mean the 14:00 firing replaces
     * the 13:00 one rather than stacking. Thirteen identical notifications in
     * the shade by the end of the day is how a useful nudge becomes something
     * you swipe away without reading.
     */
    fun reminder(label: String, text: String, silent: Boolean): Notification =
        NotificationCompat.Builder(context, if (silent) CHANNEL_PRAYER else CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(label)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(silent)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

    /**
     * CMD-001 — the plan is about to run out, or already has.
     *
     * Deliberately has **no snooze action**. Swiping it away dismisses this
     * posting and nothing else: the next slot is a separate alarm and fires
     * regardless. The only thing that stops it is a validated `week.yaml` that
     * covers the uncovered day, which is exactly the behaviour the command
     * asks for — "bu olmazsa olmazdır".
     *
     * Tapping it opens the import screen, because that is the one action that
     * ends the notification.
     */
    fun planCoverage(daysLeft: Int): Notification {
        val open = PendingIntent.getActivity(
            context,
            COVERAGE_ID,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_ROUTE, ROUTE_IMPORT)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val detail = when {
            daysLeft <= 0 -> "Bugün için plan yok"
            daysLeft == 1 -> "Yarından sonrası boş"
            else -> "$daysLeft gün sonra program bitiyor"
        }
        return NotificationCompat.Builder(context, CHANNEL_COVERAGE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Programsız kalma, programını düzenle.")
            .setContentText(detail)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
    }

    /**
     * A subscription about to renew.
     *
     * On the money channel, which is `VISIBILITY_PRIVATE` and **never carries a
     * figure** — a lock screen is visible to whoever picks the phone up, and an
     * amount on it is the one thing in this app that is nobody else's business
     * (threat model, "Notifications"). The category name is enough to know
     * which subscription is meant.
     *
     * Tapping opens the money screen with that charge's row already open, which
     * is where the decision lives: pay it, put it off, or stop the subscription.
     */
    fun subscriptionDue(journalId: String, label: String, daysLeft: Int): Notification {
        val open = PendingIntent.getActivity(
            context,
            journalId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_ROUTE, ROUTE_MONEY)
                putExtra(EXTRA_JOURNAL_ID, journalId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val when_ = when (daysLeft) {
            0 -> "bugün"
            1 -> "yarın"
            else -> "$daysLeft gün sonra"
        }
        return NotificationCompat.Builder(context, CHANNEL_MONEY)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$label · $when_ yenileniyor")
            .setContentText("İptal etmezsen ödeme alınacak")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    /**
     * The pasted prayer timetable is running out.
     *
     * On the **system** channel, not the coverage one. A day with no plan is
     * CMD-001 and rings four times a day until it is fixed; a timetable running
     * out is not that — the device still computes every prayer time it needs,
     * and the only thing lost is the published table's precedence over the
     * computation (D-063). Getting those two wrong in either direction is bad:
     * an alarm for this would cry wolf, and silence about the other would be
     * the app failing at the one thing it promises.
     *
     * One posting, replaced each day rather than stacked, and it says the date
     * the list ends on rather than only a count — "12 Ekim" is something you
     * can act on, "7 gün" makes you work out what day that is.
     */
    fun prayerTableLow(daysLeft: Int, lastCovered: String?): Notification {
        val open = PendingIntent.getActivity(
            context,
            PRAYER_TABLE_ID,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_ROUTE, ROUTE_PRAYER_TABLE)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = when {
            daysLeft <= 0 -> "Liste bitti · bugünden itibaren hesap kullanılıyor"
            lastCovered != null -> "$lastCovered gününe kadar var · $daysLeft gün kaldı"
            else -> "$daysLeft gün kaldı"
        }
        return NotificationCompat.Builder(context, CHANNEL_SYSTEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Namaz vakti listesi bitiyor")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$text. Yeni ayın takvimini yapıştır."))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    fun systemNotice(title: String, text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_SYSTEM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()

    fun post(id: Int, notification: Notification) {
        if (!canPost()) return
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    fun cancel(id: Int) {
        runCatching { NotificationManagerCompat.from(context).cancel(id) }
    }

    private fun action(blockId: String, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        (blockId + action).hashCode(),
        Intent(context, BlockActionReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_BLOCK_ID, blockId)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        /** Fixed id: only ever one end-of-day prompt, replaced not stacked. */
        const val DAY_CLOSE_ID = 910_001
        const val EXTRA_DAY_CLOSE = "day_close"
        /** One posting at a time: the newest coverage warning replaces the last. */
        const val COVERAGE_ID = 910_003

        /** Likewise: one standing "the timetable is running out", not one a day. */
        const val PRAYER_TABLE_ID = 910_004

        /** Base id for prayer postings, offset by the prayer's index. */
        const val PRAYER_ID_BASE = 910_100

        const val CHANNEL_BLOCKS = "blocks"
        const val CHANNEL_MONEY = "money"
        const val CHANNEL_SYSTEM = "system"
        const val CHANNEL_PRAYER = "prayer"
        const val CHANNEL_REMINDER = "reminders"
        const val CHANNEL_COVERAGE = "coverage"

        /** Route to open when the notification is tapped. */
        const val EXTRA_OPEN_ROUTE = "open_route"
        const val ROUTE_IMPORT = "import"
        const val ROUTE_MONEY = "money"
        /** Settings, with the prayer card already open at the timetable. */
        const val ROUTE_PRAYER_TABLE = "prayer_table"

        /** One posting per subscription, replaced each firing rather than stacked. */
        const val SUBSCRIPTION_ID_BASE = 970_500
        const val EXTRA_BLOCK_ID = "block_id"
        const val EXTRA_JOURNAL_ID = "journal_id"
    }
}
