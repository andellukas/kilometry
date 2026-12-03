package cz.kilometry.android

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import cz.kilometry.core.AccountantMail
import cz.kilometry.core.Format
import cz.kilometry.core.ReportDelivery
import cz.kilometry.core.ReportQueue
import cz.kilometry.core.ReportSchedule
import cz.kilometry.core.ReportStatus
import cz.kilometry.core.SmtpClient
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/** Vytváření, odesílání a plánování měsíčních reportů. */
object Reporting {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "kilometry-report") }

    private fun client() = SmtpClient(
        SSLSocketFactory.getDefault() as SSLSocketFactory,
        HttpsURLConnection.getDefaultHostnameVerifier(),
    )

    /**
     * Připraví splatné reporty a pokusí se odeslat čekající. Bezpečné volat kdykoli a opakovaně
     * (budík, start telefonu, obnovení připojení, otevření aplikace) – duplicitám brání [ReportDelivery].
     */
    fun run(c: Context, retryTransientNow: Boolean = false, force: Boolean = false, done: (() -> Unit)? = null) {
        val ctx = c.applicationContext
        exec.execute {
            try {
                val app = App.get(ctx)
                val store = app.store
                val now = System.currentTimeMillis()
                ReportQueue(store, accountant = { Settings.ACCOUNTANT }, signature = { Settings.SIGNATURE }, accountantFrom = { Settings.ACCOUNTANT_FROM }).prepareDue(now)
                val delivery = ReportDelivery(
                    store, { cfg, msg -> client().send(cfg, msg) }, { Settings.smtpConfig(store) },
                    accountant = { Settings.ACCOUNTANT },
                    accountantCopy = { Settings.DISPLAY_EMAIL },
                )
                val res = delivery.deliverDue(retryTransientNow, force)
                if (res.sent.isNotEmpty() || res.pending == 0) Notifications.cancel(ctx, Notifications.ID_ALERT_REPORT)
                // Upozornit jen na chybu, kterou nevyřeší samo opakování (např. změněné heslo firemního e-mailu).
                // Nedokončené firemní nastavení zaměstnance neobtěžuje – nemůže s ním nic udělat.
                val stuck = store.reports().filter {
                    it.status != ReportStatus.SENT && it.lastErrorPermanent && it.lastError?.contains("není nastaveno") != true
                }
                if (stuck.isNotEmpty() && res.failed.isNotEmpty()) {
                    val m = AccountantMail.monthOf(stuck.first().month)
                    Notifications.alert(
                        ctx, Notifications.ID_ALERT_REPORT,
                        "Přehled za ${Format.MONTHS[m.monthValue - 1]} se nepodařilo odeslat",
                        Settings.plainError(stuck.first().lastError),
                    )
                }
                schedule(ctx)
                app.notifyChanged()
            } catch (e: Exception) {
                android.util.Log.e("Kilometry", "Report", e)
                schedule(ctx)
            } finally {
                done?.invoke()
            }
        }
    }

    /** Naplánuje budík na nejbližší termín: 1. den měsíce v 7:00 nebo opakovaný pokus o odeslání. */
    fun schedule(c: Context) {
        val app = App.get(c)
        val now = System.currentTimeMillis()
        val nextRun = ReportSchedule.nextRun(Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())).toInstant().toEpochMilli()
        val retry = ReportDelivery(app.store, { _, _ -> }, { null }).nextAttemptAt()
        val at = if (retry != null) minOf(nextRun, maxOf(retry, now + 15_000)) else nextRun
        app.store.put("next_report_alarm", at.toString())
        Alarms.setExact(c, Alarms.REQ_REPORT, AlarmReceiver.ACTION_REPORT, at)
        // připomenutí nezařazených jízd poslední den měsíce v 18:00
        val remindAt = nextRun - 13 * 3600_000L
        if (remindAt > now) {
            c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, remindAt, Alarms.pending(c, Alarms.REQ_REMINDER, AlarmReceiver.ACTION_REMINDER),
            )
        }
    }

    /** Večer před odesláním upozorní na jízdy, které by v reportu byly vedeny jako nezařazené. */
    fun remind(c: Context, done: () -> Unit) {
        val ctx = c.applicationContext
        exec.execute {
            try {
                val z = ZoneId.systemDefault()
                val m = YearMonth.now(z)
                val from = m.atDay(1).atStartOfDay(z).toInstant().toEpochMilli()
                val n = App.get(ctx).store.unclassifiedTrips(from).size
                if (n > 0) {
                    Notifications.alert(
                        ctx, Notifications.ID_ALERT_REPORT,
                        "Zítra ráno odchází přehled kilometrů",
                        "U ${if (n == 1) "1 jízdy" else "$n jízd"} ještě nevíme, jestli byla pracovní. Otevřete aplikaci a klepněte na Pracovní nebo Soukromá.",
                    )
                }
            } finally {
                done()
            }
        }
    }
}

object Alarms {
    const val REQ_REPORT = 10
    const val REQ_WATCHDOG = 11
    const val REQ_REMINDER = 12

    fun pending(c: Context, req: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
        c, req, Intent(c, AlarmReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun setExact(c: Context, req: Int, action: String, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = pending(c, req, action)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** Hodinová kontrola, že sledování běží (obnoví ho, pokud ho systém ukončil). */
    fun scheduleWatchdog(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        am.setInexactRepeating(
            AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR,
            AlarmManager.INTERVAL_HOUR, pending(c, REQ_WATCHDOG, AlarmReceiver.ACTION_WATCHDOG),
        )
    }
}
