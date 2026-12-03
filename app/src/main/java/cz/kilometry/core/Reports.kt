package cz.kilometry.core

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

object ReportSchedule {
    val SEND_TIME: LocalTime = LocalTime.of(7, 0)
    private const val MAX_BACKLOG_MONTHS = 12L

    /** Okamžik, kdy je report za [m] splatný: 1. den následujícího měsíce v 7:00 místního času. */
    fun dueAt(m: YearMonth, zone: ZoneId): ZonedDateTime = m.plusMonths(1).atDay(1).atTime(SEND_TIME).atZone(zone)

    /** Měsíce (od prvního měsíce používání), jejichž report je již splatný. */
    fun dueMonths(now: ZonedDateTime, firstMonth: YearMonth): List<YearMonth> {
        val result = ArrayList<YearMonth>()
        var m = YearMonth.from(now).minusMonths(1)
        val oldest = YearMonth.from(now).minusMonths(MAX_BACKLOG_MONTHS)
        while (!m.isBefore(firstMonth) && !m.isBefore(oldest)) {
            if (!dueAt(m, now.zone).isAfter(now)) result += m
            m = m.minusMonths(1)
        }
        return result.sorted()
    }

    /** Nejbližší budoucí termín odeslání (1. den měsíce v 7:00) po okamžiku [now]. */
    fun nextRun(now: ZonedDateTime): ZonedDateTime {
        val thisMonth = YearMonth.from(now).atDay(1).atTime(SEND_TIME).atZone(now.zone)
        return if (thisMonth.isAfter(now)) thisMonth
        else YearMonth.from(now).plusMonths(1).atDay(1).atTime(SEND_TIME).atZone(now.zone)
    }

    private val TRANSIENT_BACKOFF_MIN = longArrayOf(1, 2, 5, 10, 15, 30, 60)

    fun backoffMs(attempts: Int, permanent: Boolean): Long {
        if (permanent) return 60 * 60_000L
        val i = (attempts - 1).coerceIn(0, TRANSIENT_BACKOFF_MIN.size - 1)
        return TRANSIENT_BACKOFF_MIN[i] * 60_000L
    }
}

/** Vytváření měsíčních reportů do odchozí fronty (outboxu). */
class ReportQueue(
    private val store: Store,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** Adresa účetní, která dostává krátký e-mail se součtem (prázdné = neposílat). */
    private val accountant: () -> String = { "" },
    /** Podpis pod e-mailem pro účetní. */
    private val signature: () -> String = { "" },
    /** První měsíc ostrého provozu – za dřívější (zkušební) měsíce účetní nic nedostane. */
    private val accountantFrom: () -> YearMonth? = { null },
) {

    /**
     * Zařadí do fronty reporty za všechny splatné měsíce, které ještě nebyly vytvořeny.
     * Obsah se „zmrazí“ v okamžiku vytvoření – opakované pokusy pak posílají totožnou zprávu.
     * Report za měsíc, ve kterém začala dosud probíhající jízda, se odloží do jejího dokončení.
     * @return seznam nově zařazených měsíců
     */
    fun prepareDue(now: Long): List<String> {
        val z = zone()
        val nowZ = Instant.ofEpochMilli(now).atZone(z)
        val first = store.get(Keys.FIRST_MONTH)?.let { YearMonth.parse(it) } ?: return emptyList()
        val created = ArrayList<String>()
        for (m in ReportSchedule.dueMonths(nowZ, first)) {
            val key = m.toString()
            if (store.report(key) != null) continue
            val from = m.atDay(1).atStartOfDay(z).toInstant().toEpochMilli()
            val to = m.plusMonths(1).atDay(1).atStartOfDay(z).toInstant().toEpochMilli()
            val active = store.activeTrip()
            if (active != null && active.startTime < to) continue
            val content = build(m, from, to, now)
            val rec = ReportRecord(
                month = key, status = ReportStatus.QUEUED,
                subject = content.subject, text = content.text, html = content.html, csv = content.csv,
                messageId = "", createdAt = now, nextAttemptAt = now,
            )
            store.tx {
                if (store.insertReport(rec)) {
                    created += key
                    // e-mail pro účetní vzniká jen spolu s firemním přehledem – nikdy dodatečně za staré měsíce
                    val since = accountantFrom()
                    if (accountant().contains('@') && (since == null || !m.isBefore(since))) {
                        val a = AccountantMail.build(m, z, store.get(Keys.EMPLOYEE).orEmpty(), signature(), store.tripsStartingBetween(from, to), store.places().associateBy { it.id })
                        val aKey = AccountantMail.key(m)
                        if (store.insertReport(rec.copy(month = aKey, subject = a.subject, text = a.text, html = a.html, csv = ""))) created += aKey
                    }
                }
            }
        }
        return created
    }

    fun build(m: YearMonth, from: Long, to: Long, now: Long): ReportContent {
        val trips = store.tripsStartingBetween(from, to)
        val relevant = trips.filter { it.tripClass != TripClass.PRIVATE }
        return ReportBuilder.build(
            ReportInput(
                month = m, zone = zone(),
                employee = store.get(Keys.EMPLOYEE).orEmpty(),
                vehicle = store.get(Keys.VEHICLE).orEmpty(),
                trips = relevant,
                tripGaps = relevant.associate { it.id to store.gapsForTrip(it.id) },
                outages = store.gapsOverlapping(from, to)
                    .filter { it.kind == GapKind.TRACKING_OFF || it.kind == GapKind.GPS_OFF },
                places = store.places().associateBy { it.id },
                generatedAt = now,
            )
        )
    }
}

fun interface MailSender {
    fun send(cfg: SmtpConfig, msg: MailMessage)
}

/**
 * Doručování reportů z fronty. Zabraňuje duplicitám:
 * - jedinečný klíč měsíce v úložišti (report za měsíc existuje nejvýše jednou),
 * - odeslaný report (SENT) se už nikdy znovu neodesílá,
 * - souběžná volání jsou serializována zámkem a report je před odesláním „zabrán“ (SENDING),
 * - každý pokus používá stejné Message-ID, takže případné opakované doručení po přerušeném
 *   spojení (server zprávu přijal, ale potvrzení nedorazilo) poštovní systémy rozpoznají.
 */
class ReportDelivery(
    private val store: Store,
    private val sender: MailSender,
    private val config: () -> SmtpConfig?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** Adresa účetní pro e-maily s klíčem „…-ucetni“. */
    private val accountant: () -> String = { "" },
    /** Viditelná kopie (Cc) na e-mailech pro účetní – doklad pro firmu, že souhrn odešel. */
    private val accountantCopy: () -> String = { "" },
) {
    data class Result(val sent: List<String>, val failed: Map<String, String>, val pending: Int)

    companion object {
        const val STALE_CLAIM_MS = 10 * 60_000L
        private val LOCK = Any()
    }

    /**
     * @param retryTransientNow ignorovat čekací dobu u přechodných chyb (např. právě se obnovilo připojení)
     * @param force ignorovat čekací dobu u všech chyb (uživatel změnil nastavení)
     */
    fun deliverDue(retryTransientNow: Boolean = false, force: Boolean = false): Result = synchronized(LOCK) {
        val sent = ArrayList<String>()
        val failed = LinkedHashMap<String, String>()
        val cfg = config()
        for (r0 in store.reports().filter { it.status != ReportStatus.SENT }.sortedBy { it.month }) {
            val now = clock()
            val r = store.report(r0.month) ?: continue
            if (r.status == ReportStatus.SENT) continue
            if (r.status == ReportStatus.SENDING && now - r.claimedAt < STALE_CLAIM_MS) continue
            val waitOver = r.nextAttemptAt <= now || force || (retryTransientNow && !r.lastErrorPermanent)
            if (!waitOver) continue
            if (cfg == null || !cfg.isComplete()) {
                store.updateReport(
                    r.copy(
                        status = ReportStatus.QUEUED, lastError = "Odesílání e-mailu není nastaveno",
                        lastErrorPermanent = true, nextAttemptAt = now + 60 * 60_000L,
                    )
                )
                failed[r.month] = "Odesílání e-mailu není nastaveno"
                continue
            }
            val rcfg = if (AccountantMail.isAccountant(r.month)) cfg.copy(to = listOf(accountant()), cc = accountantCopy().takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList(), bccSelf = false) else cfg
            if (!rcfg.isComplete()) {
                store.updateReport(r.copy(lastError = "Adresa účetní není nastavena", lastErrorPermanent = true, nextAttemptAt = now + 60 * 60_000L))
                failed[r.month] = "Adresa účetní není nastavena"
                continue
            }
            val messageId = r.messageId.ifEmpty {
                val id = store.get(Keys.INSTALL_ID) ?: "x"
                "km-${r.month}-$id@" + cfg.from.substringAfter('@', "localhost")
            }
            val claimed = r.copy(status = ReportStatus.SENDING, claimedAt = now, messageId = messageId)
            store.updateReport(claimed)
            try {
                sender.send(rcfg, message(claimed))
                store.updateReport(claimed.copy(status = ReportStatus.SENT, sentAt = clock(), lastError = null, lastErrorPermanent = false))
                sent += r.month
            } catch (e: Exception) {
                val permanent = (e as? SmtpException)?.permanent ?: false
                val attempts = claimed.attempts + 1
                val msg = e.message ?: e.javaClass.simpleName
                store.updateReport(
                    claimed.copy(
                        status = ReportStatus.QUEUED, attempts = attempts, lastError = msg,
                        lastErrorPermanent = permanent,
                        nextAttemptAt = clock() + ReportSchedule.backoffMs(attempts, permanent),
                    )
                )
                failed[r.month] = msg
            }
        }
        Result(sent, failed, store.reports().count { it.status != ReportStatus.SENT })
    }

    fun message(r: ReportRecord): MailMessage = MailMessage(
        subject = r.subject,
        text = r.text,
        html = r.html,
        attachments = if (r.csv.isEmpty()) emptyList()
        else listOf(Attachment("pracovni-km-${r.month}.csv", "text/csv; charset=UTF-8", r.csv.toByteArray(StandardCharsets.UTF_8))),
        messageId = r.messageId,
        date = Instant.ofEpochMilli(clock()).atZone(zone()),
    )

    /** Nejbližší okamžik, kdy je třeba se znovu pokusit o odeslání (null = nic nečeká). */
    fun nextAttemptAt(): Long? = store.reports().filter { it.status != ReportStatus.SENT }.minOfOrNull { it.nextAttemptAt }
}
