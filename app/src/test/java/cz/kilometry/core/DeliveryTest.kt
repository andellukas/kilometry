package cz.kilometry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DeliveryTest {

    private val cfg = SmtpConfig("smtp.example.cz", 465, SmtpSecurity.SSL_TLS, "jan", "heslo", "jan@example.cz", listOf("mzdy@firma.cz"))

    private fun storeWithData(firstMonth: String = "2026-10"): InMemoryStore {
        val s = InMemoryStore()
        s.put(Keys.FIRST_MONTH, firstMonth)
        s.put(Keys.INSTALL_ID, "abc123")
        s.put(Keys.EMPLOYEE, "Jan Novák")
        s.insertTrip(Trip(0, at(2026, 11, 3, 8, 0), at(2026, 11, 3, 9, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 10_000.0, tripClass = TripClass.WORK))
        return s
    }

    // ---------------------------------------------------------------- plán

    @Test
    fun schedule_dueExactlyAtSevenOnFirstDay() {
        val first = YearMonth.of(2026, 10)
        val before = java.time.ZonedDateTime.of(2026, 12, 1, 6, 59, 59, 0, PRAGUE)
        val after = java.time.ZonedDateTime.of(2026, 12, 1, 7, 0, 0, 0, PRAGUE)
        assertEquals(listOf(YearMonth.of(2026, 10)), ReportSchedule.dueMonths(before, first))
        assertEquals(listOf(YearMonth.of(2026, 10), YearMonth.of(2026, 11)), ReportSchedule.dueMonths(after, first))
        assertEquals(after, ReportSchedule.nextRun(before))
        assertEquals(java.time.ZonedDateTime.of(2027, 1, 1, 7, 0, 0, 0, PRAGUE), ReportSchedule.nextRun(after))
    }

    @Test
    fun schedule_respectsDaylightSavingTime() {
        // 1. 4. 2027 7:00 je letní čas (UTC+2)
        val due = ReportSchedule.dueAt(YearMonth.of(2027, 3), PRAGUE)
        assertEquals(at(2027, 4, 1, 7, 0), due.toInstant().toEpochMilli())
        assertEquals(5, due.toInstant().atZone(java.time.ZoneOffset.UTC).hour)
    }

    @Test
    fun schedule_doesNotReportMonthsBeforeInstallation() {
        val now = java.time.ZonedDateTime.of(2026, 12, 15, 12, 0, 0, 0, PRAGUE)
        assertEquals(listOf(YearMonth.of(2026, 11)), ReportSchedule.dueMonths(now, YearMonth.of(2026, 11)))
        assertTrue(ReportSchedule.dueMonths(now, YearMonth.of(2026, 12)).isEmpty())
    }

    @Test
    fun backoff_growsAndCaps() {
        assertEquals(60_000L, ReportSchedule.backoffMs(1, false))
        assertEquals(5 * 60_000L, ReportSchedule.backoffMs(3, false))
        assertEquals(60 * 60_000L, ReportSchedule.backoffMs(50, false))
        assertEquals(60 * 60_000L, ReportSchedule.backoffMs(1, true))
    }

    // ---------------------------------------------------------------- fronta

    @Test
    fun queue_createsEachMonthOnce_andFreezesContent() {
        val s = storeWithData()
        val q = ReportQueue(s, { PRAGUE })
        assertEquals(listOf("2026-10", "2026-11"), q.prepareDue(at(2026, 12, 1, 7, 0)))
        assertEquals(emptyList<String>(), q.prepareDue(at(2026, 12, 1, 7, 5)))
        val text = s.report("2026-11")!!.text
        assertTrue(text.contains("10,0 km"))
        // pozdější změna dat neovlivní již vytvořený report
        s.insertTrip(Trip(0, at(2026, 11, 20, 8, 0), at(2026, 11, 20, 9, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 5_000.0, tripClass = TripClass.WORK))
        q.prepareDue(at(2026, 12, 1, 8, 0))
        assertEquals(text, s.report("2026-11")!!.text)
    }

    @Test
    fun queue_waitsForTripRunningAcrossMidnight() {
        val s = storeWithData("2026-11")
        s.insertTrip(Trip(0, at(2026, 11, 30, 23, 50), at(2026, 11, 30, 23, 50), 49.0, 16.0, 49.0, 16.0, active = true))
        val q = ReportQueue(s, { PRAGUE })
        assertTrue(q.prepareDue(at(2026, 12, 1, 7, 0)).isEmpty())
        s.trips.values.forEach { s.updateTrip(it.copy(active = false, endTime = at(2026, 12, 1, 0, 30))) }
        assertEquals(listOf("2026-11"), q.prepareDue(at(2026, 12, 1, 7, 1)))
    }

    // ---------------------------------------------------------------- doručení

    @Test
    fun delivery_sendsOnce_neverDuplicates() {
        val s = storeWithData()
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        val sent = ArrayList<MailMessage>()
        var now = at(2026, 12, 1, 7, 0)
        val d = ReportDelivery(s, { _, m -> sent += m }, { cfg }, { now }, { PRAGUE })
        val r1 = d.deliverDue()
        assertEquals(listOf("2026-10", "2026-11"), r1.sent)
        now += 60_000
        assertTrue(d.deliverDue(force = true).sent.isEmpty())
        assertTrue(d.deliverDue(retryTransientNow = true).sent.isEmpty())
        assertEquals(2, sent.size)
        assertTrue(s.reports().all { it.status == ReportStatus.SENT })
        assertEquals("km-2026-11-abc123@example.cz", s.report("2026-11")!!.messageId)
    }

    @Test
    fun delivery_offline_retriesWithBackoff_sameMessageId() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        var now = at(2026, 12, 1, 7, 0)
        var online = false
        val ids = ArrayList<String>()
        val d = ReportDelivery(s, { _, m ->
            ids += m.messageId
            if (!online) throw SmtpException("Chyba spojení: no route to host", permanent = false)
        }, { cfg }, { now }, { PRAGUE })

        assertEquals(1, d.deliverDue().failed.size)
        val r = s.report("2026-11")!!
        assertEquals(ReportStatus.QUEUED, r.status)
        assertEquals(1, r.attempts)
        assertEquals(now + 60_000, r.nextAttemptAt)
        // před uplynutím čekací doby se nezkouší
        now += 30_000
        assertTrue(d.deliverDue().failed.isEmpty())
        assertEquals(1, ids.size)
        // obnovení připojení -> okamžitý pokus
        online = true
        assertEquals(listOf("2026-11"), d.deliverDue(retryTransientNow = true).sent)
        assertEquals(2, ids.size)
        assertEquals(ids[0], ids[1])
    }

    @Test
    fun delivery_wrongPassword_isPermanent_notHammered() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        val now = at(2026, 12, 1, 7, 0)
        val calls = AtomicInteger()
        val d = ReportDelivery(s, { _, _ ->
            calls.incrementAndGet(); throw SmtpException("Přihlášení odmítnuto (535)", permanent = true)
        }, { cfg }, { now }, { PRAGUE })
        d.deliverDue()
        d.deliverDue(retryTransientNow = true)
        assertEquals(1, calls.get())
        val r = s.report("2026-11")!!
        assertTrue(r.lastErrorPermanent)
        assertEquals(now + 60 * 60_000L, r.nextAttemptAt)
        // po opravě nastavení uživatel vynutí pokus
        d.deliverDue(force = true)
        assertEquals(2, calls.get())
    }

    @Test
    fun delivery_notConfigured_keepsReportQueued() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        val d = ReportDelivery(s, { _, _ -> error("nemá se volat") }, { null }, { at(2026, 12, 1, 7, 0) }, { PRAGUE })
        val res = d.deliverDue()
        assertEquals(1, res.pending)
        assertEquals("Odesílání e-mailu není nastaveno", s.report("2026-11")!!.lastError)
    }

    @Test
    fun delivery_concurrentTriggers_sendOnlyOnce() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        val calls = AtomicInteger()
        val d = ReportDelivery(s, { _, _ -> calls.incrementAndGet(); Thread.sleep(50) }, { cfg }, { at(2026, 12, 1, 7, 0) }, { PRAGUE })
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(16) { pool.submit { start.await(); d.deliverDue(force = true) } }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, calls.get())
    }

    @Test
    fun delivery_crashDuringSend_staleClaimIsRetried() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        // simulace pádu aplikace během odesílání: záznam zůstal ve stavu SENDING
        val r = s.report("2026-11")!!
        s.updateReport(r.copy(status = ReportStatus.SENDING, claimedAt = at(2026, 12, 1, 7, 0), messageId = "km-2026-11-abc123@example.cz"))
        var now = at(2026, 12, 1, 7, 5)
        val sent = ArrayList<MailMessage>()
        val d = ReportDelivery(s, { _, m -> sent += m }, { cfg }, { now }, { PRAGUE })
        d.deliverDue(force = true)
        assertTrue("čerstvě zabraný report se neposílá", sent.isEmpty())
        now = at(2026, 12, 1, 7, 11)
        d.deliverDue()
        assertEquals(1, sent.size)
        assertEquals("km-2026-11-abc123@example.cz", sent[0].messageId)
        assertFalse(s.reports().any { it.status != ReportStatus.SENT })
    }

    @Test
    fun message_hasCsvAttachment() {
        val s = storeWithData("2026-11")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        val d = ReportDelivery(s, { _, _ -> }, { cfg }, { at(2026, 12, 1, 7, 0) }, { PRAGUE })
        val m = d.message(s.report("2026-11")!!)
        assertEquals("pracovni-km-2026-11.csv", m.attachments.single().fileName)
        assertEquals("Pracovní kilometry – listopad 2026 – Jan Novák", m.subject)
    }

    // ---------------------------------------------------------------- e-mail pro účetní

    private val ucetni = "Pavel Jarolímek <jarolimek.pavel@hans.cz>"

    @Test
    fun accountant_getsShortMailOncePerMonth_onlyWorkKmPerDay() {
        val s = storeWithData("2026-11")
        s.insertTrip(Trip(0, at(2026, 11, 3, 16, 0), at(2026, 11, 3, 17, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 5_250.0, tripClass = TripClass.WORK))
        s.insertTrip(Trip(0, at(2026, 11, 7, 10, 0), at(2026, 11, 7, 11, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 99_000.0, tripClass = TripClass.PRIVATE))
        s.insertTrip(Trip(0, at(2026, 11, 9, 6, 0), at(2026, 11, 9, 8, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 120_040.0, tripClass = TripClass.WORK))
        val q = ReportQueue(s, { PRAGUE }, { ucetni }, { "Lukáš Anděl" })
        assertEquals(listOf("2026-11", "2026-11-ucetni"), q.prepareDue(at(2026, 12, 1, 7, 0)))
        assertTrue(q.prepareDue(at(2026, 12, 1, 8, 0)).isEmpty())

        val sent = ArrayList<Pair<SmtpConfig, MailMessage>>()
        val d = ReportDelivery(s, { c, m -> sent += c to m }, { cfg }, { at(2026, 12, 1, 7, 0) }, { PRAGUE }, { ucetni })
        d.deliverDue()
        d.deliverDue(force = true)
        assertEquals(2, sent.size)
        val (c, m) = sent.single { it.second.subject.startsWith("km ") }
        assertEquals(listOf(ucetni), c.to)
        assertEquals("km listopad 2026 – Jan Novák", m.subject)
        assertTrue(m.attachments.isEmpty())
        assertTrue(m.text, m.text.startsWith("Dobrý den,\r\n\r\nposílám kilometry za měsíc listopad 2026.\r\n\r\nJan Novák: celkem 135,3 km"))
        assertTrue(m.text.contains("út 3. 11.  15,3 km\r\npo 9. 11.  120,0 km"))
        assertFalse("soukromá jízda se nepočítá", m.text.contains("so 7. 11."))
        assertTrue(m.text.endsWith("S pozdravem\r\nLukáš Anděl\r\n(automaticky odesláno AI asistentem)\r\n"))
        assertTrue(m.html!!.contains("135,3 km"))
        // firemní přehled jde dál jen na firemní adresu
        assertEquals(listOf("mzdy@firma.cz"), sent.single { !it.second.subject.startsWith("km ") }.first.to)
        assertEquals("km-2026-11-ucetni-abc123@example.cz", m.messageId)
    }

    @Test
    fun accountant_getsVisibleCopyToCompany() {
        val s = storeWithData("2026-11")
        s.insertTrip(Trip(0, at(2026, 11, 3, 16, 0), at(2026, 11, 3, 17, 0), 49.0, 16.0, 49.1, 16.1, distanceM = 5_000.0, tripClass = TripClass.WORK))
        ReportQueue(s, { PRAGUE }, { ucetni }, { "Lukáš Anděl" }).prepareDue(at(2026, 12, 1, 7, 0))
        val sent = ArrayList<Pair<SmtpConfig, MailMessage>>()
        val d = ReportDelivery(s, { c, m -> sent += c to m }, { cfg }, { at(2026, 12, 1, 7, 0) }, { PRAGUE }, { ucetni }, { "info@vyskovepraceandel.cz" })
        d.deliverDue(); d.deliverDue(force = true)
        val acc = sent.single { it.second.subject.startsWith("km ") }
        assertEquals("účetní má viditelnou kopii na firmu", listOf("info@vyskovepraceandel.cz"), acc.first.cc)
        assertTrue("Cc je v hlavičce e-mailu", Mime.build(acc.first, acc.second).contains("Cc: info@vyskovepraceandel.cz"))
        // firemní přehled žádnou kopii nemá
        assertTrue(sent.single { !it.second.subject.startsWith("km ") }.first.cc.isEmpty())
    }

    @Test
    fun accountant_notCreatedForOldMonthsOrWhenDisabled() {
        val s = storeWithData("2026-10")
        ReportQueue(s, { PRAGUE }).prepareDue(at(2026, 12, 1, 7, 0))
        assertEquals(listOf("2026-10", "2026-11"), s.reports().map { it.month }.sorted())
        // účetní doplněna později: za už vytvořené měsíce se zpětně nic neposílá
        ReportQueue(s, { PRAGUE }, { ucetni }, { "L" }).prepareDue(at(2026, 12, 2, 7, 0))
        assertEquals(2, s.reports().size)
    }

    @Test
    fun smtp_displayNamesAreEncoded() {
        val c = cfg.copy(to = listOf(ucetni), fromName = "Výškové práce Anděl")
        val mime = Mime.build(c, MailMessage("km listopad", "x", null, emptyList(), "id@x", java.time.ZonedDateTime.of(2026, 12, 1, 7, 0, 0, 0, PRAGUE)))
        assertTrue(mime, mime.contains("To: =?UTF-8?B?"))
        assertTrue(mime.contains("<jarolimek.pavel@hans.cz>\r\n"))
        assertTrue(mime.contains("From: =?UTF-8?B?"))
        assertTrue(c.isComplete())
        assertEquals("jarolimek.pavel@hans.cz", SmtpConfig.address(ucetni))
    }

    @Test
    fun accountant_skipsTrialMonths_firstMailForJanuaryOnFirstFebruary() {
        val s = InMemoryStore()
        s.put(Keys.FIRST_MONTH, "2026-12"); s.put(Keys.INSTALL_ID, "abc"); s.put(Keys.EMPLOYEE, "Jan Wáclav")
        val q = ReportQueue(s, { PRAGUE }, { ucetni }, { "Lukáš Anděl" }, { YearMonth.of(2027, 1) })
        assertEquals(listOf("2026-12"), q.prepareDue(at(2027, 1, 1, 7, 0)))
        assertEquals(listOf("2027-01", "2027-01-ucetni"), q.prepareDue(at(2027, 2, 1, 7, 0)))
    }
}
