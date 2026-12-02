package cz.kilometry.core

import kotlin.math.max
import kotlin.math.min

data class DetectorConfig(
    /** Interval GPS při ověřování, zda jde o jízdu autem. */
    val probeIntervalMs: Long = 1_000,
    /** Interval GPS během záznamu jízdy. */
    val recordIntervalMs: Long = 2_000,
    /** Jak dlouho maximálně ověřovat jízdu po detekci pohybu. */
    val probeTimeoutMs: Long = 120_000,
    /** Po této době ověřování skončí, pokud telefon prokazatelně stojí na místě. */
    val probeStationaryAbortMs: Long = 60_000,
    /** Rychlost, od které se pohyb považuje za jízdu autem (m/s; 5,5 m/s ≈ 20 km/h). */
    val drivingSpeed: Float = 5.5f,
    /** Kolik poloh s rychlostí jízdy je potřeba k potvrzení. */
    val drivingFixesNeeded: Int = 3,
    /** Alternativní potvrzení: posun o tuto vzdálenost průměrnou rychlostí jízdy. */
    val drivingDisplacementM: Double = 250.0,
    /** Polohy s horší přesností se nepoužijí. */
    val maxAccuracyM: Float = 35f,
    /** Delší mezera mezi platnými polohami je výpadek měření (úsek se nezapočítá). */
    val gapThresholdMs: Long = 30_000,
    /** Rychlost, od které se vozidlo „jede“ (m/s; 2,5 m/s = 9 km/h). Pomalejší pohyb = stání, popojíždění nebo chůze. */
    val rollingSpeed: Float = 2.5f,
    /** Po této době bez jízdy se vyhodnotí, zda jízda skončila, nebo se jen stojí (kolona). */
    val stopDurationMs: Long = 240_000,
    /** Jak dlouho může vozidlo stát (kolona, uzavírka), aby šlo stále o tutéž jízdu. */
    val pauseWindowMs: Long = 30 * 60_000L,
    /** Rozjezd po pauze dál než tato vzdálenost od místa stání = nová jízda. */
    val resumeMaxM: Double = 2_000.0,
    /** Úsek mezi místem stání a první polohou po rozjezdu se započte, je-li kratší (jinak je to výpadek). */
    val resumeCountM: Double = 300.0,
    /** Vystoupení z auta: telefon se vzdálí od auta alespoň o tuto vzdálenost chůzí… */
    val walkAwayM: Double = 60.0,
    /** …a chůzí stráví alespoň tuto dobu. */
    val walkAwayMs: Long = 30_000,
    /** Bez platné polohy po tuto dobu jízda končí (ztráta signálu, např. podzemní garáž). */
    val signalLostEndMs: Long = 240_000,
    /** Kratší „jízdy“ jsou falešné detekce a zahodí se. */
    val minTripDistanceM: Double = 300.0,
    /** Implikovaná rychlost nad touto hodnotou = chybná poloha (m/s; 70 m/s = 252 km/h). */
    val maxPlausibleSpeed: Double = 70.0,
    /** Bez údaje o rychlosti se vzdálenost sčítá po úsecích delších než tento práh (potlačení šumu polohy). */
    val decimationM: Double = 40.0,
    /** Maximální prodleva opětovného ověřování po neúspěšných pokusech (šetření baterie). */
    val maxProbeCooldownMs: Long = 180_000,
)

sealed class DetectorOut {
    data class StartGps(val intervalMs: Long) : DetectorOut()
    object StopGps : DetectorOut()
    data class ArmMotion(val delayMs: Long) : DetectorOut()
    /** Platforma má za danou dobu zavolat onTick (konec pauzy i bez pohybu telefonu). */
    data class ScheduleTick(val delayMs: Long) : DetectorOut()
    data class TripStarted(val start: Fix) : DetectorOut()
    /** Vozidlo stojí – jízda je pozastavena (GPS vypnuto), může pokračovat. */
    object TripPaused : DetectorOut()
    /** Po stání (kolona) jízda pokračuje – stále tatáž jízda. */
    object TripResumed : DetectorOut()
    data class PointAccepted(val fix: Fix, val totalDistanceM: Double) : DetectorOut()
    data class GapDetected(val from: Fix, val to: Fix) : DetectorOut()
    data class TripEnded(
        val start: Fix,
        val end: Fix,
        val distanceM: Double,
        val reason: EndReason,
    ) : DetectorOut()
    object TripDiscarded : DetectorOut()
}

/**
 * Stavový automat detekce a měření jízdy. Neobsahuje žádné I/O – na vstupu dostává události
 * (pohyb, poloha, časový tik) a vrací příkazy a události pro platformu. Díky tomu je plně
 * testovatelný simulovanými GPS stopami.
 *
 * Zásada: vzdálenost je součtem úseků mezi skutečně naměřenými polohami. Úsek přes výpadek
 * signálu delší než [DetectorConfig.gapThresholdMs] se nepočítá, ale vrací se jako [DetectorOut.GapDetected].
 *
 * Stání: po [DetectorConfig.stopDurationMs] bez jízdy jízda skončí jen tehdy, když vozidlo stojí na známém
 * místě ([knownPlace]) nebo řidič s telefonem odešel pěšky. Jinak se jízda pozastaví (kolona, uzavírka):
 * GPS se vypne a rozjede-li se vozidlo do [DetectorConfig.pauseWindowMs] z téhož místa, pokračuje tatáž jízda.
 */
class TripDetector(
    val cfg: DetectorConfig = DetectorConfig(),
    /** Je na této poloze známé místo (domov, práce, dříve navštívené)? Tam se nečeká na pokračování. */
    var knownPlace: (Double, Double) -> Boolean = { _, _ -> false },
) {

    enum class State { IDLE, PROBING, RECORDING, PAUSED }

    var state: State = State.IDLE
        private set

    /** Probíhá ověřování pohybu během pozastavené jízdy? */
    val resuming: Boolean get() = state == State.PROBING && pausedAt != null

    var gpsEnabled: Boolean = true

    // --- ověřování (probe) ---
    private var probeStart = 0L
    private val probeFixes = ArrayList<Fix>()
    private var failedProbes = 0

    // --- záznam ---
    private var startFix: Fix? = null
    private var lastValid: Fix? = null
    /** Poslední bod, do kterého je vzdálenost započtena. */
    private var anchor: Fix? = null
    /** Poslední poloha, kdy vozidlo jelo (= konec jízdy, místo případné kolony). */
    private var lastDriving: Fix? = null
    private var distAtLastDriving = 0.0
    private var walkMs = 0L
    private var distance = 0.0
    private val outliers = ArrayList<Fix>()

    // --- pauza ---
    private var pausedAt: Long? = null

    val currentDistanceM: Double get() = when (state) {
        State.RECORDING -> distance
        State.PAUSED -> distAtLastDriving
        State.PROBING -> if (pausedAt != null) distAtLastDriving else 0.0
        State.IDLE -> 0.0
    }

    /** Telefon zaznamenal významný pohyb. */
    fun onMotion(now: Long): List<DetectorOut> {
        if (state != State.IDLE && state != State.PAUSED) return emptyList()
        if (!gpsEnabled) return listOf(DetectorOut.ArmMotion(cfg.maxProbeCooldownMs))
        if (state == State.PAUSED && now - pausedAt!! >= cfg.pauseWindowMs) {
            // pauza vypršela – předchozí jízda skončila, ověřujeme novou
            val out = endPaused().toMutableList()
            return out + onMotion(now)
        }
        state = State.PROBING
        probeStart = now
        probeFixes.clear()
        return listOf(DetectorOut.StartGps(cfg.probeIntervalMs))
    }

    fun onFix(fix: Fix): List<DetectorOut> = when (state) {
        State.IDLE, State.PAUSED -> emptyList()
        State.PROBING -> probeFix(fix)
        State.RECORDING -> recordFix(fix)
    }

    /** Pravidelný tik (např. každých 10 s) pro vyhodnocení časových limitů, i když polohy nepřicházejí. */
    fun onTick(now: Long): List<DetectorOut> = when (state) {
        State.IDLE -> emptyList()
        State.PROBING -> if (now - probeStart >= cfg.probeTimeoutMs) abortProbe(now) else emptyList()
        State.RECORDING -> {
            val lv = lastValid!!
            if (now - lv.time >= cfg.signalLostEndMs) finish(EndReason.SIGNAL_LOST) else emptyList()
        }
        State.PAUSED -> if (now - pausedAt!! >= cfg.pauseWindowMs) endPaused() else emptyList()
    }

    /** Vynucené ukončení (zastavení služby, vypnutí telefonu). */
    fun forceEnd(): List<DetectorOut> = when (state) {
        State.IDLE -> emptyList()
        State.PAUSED -> endPaused()
        State.PROBING -> if (pausedAt != null) listOf(DetectorOut.StopGps) + endPaused() else {
            reset(); listOf(DetectorOut.StopGps)
        }
        State.RECORDING -> finish(EndReason.TRACKING_INTERRUPTED)
    }

    // ------------------------------------------------------------------------------------------

    private fun probeFix(fix: Fix): List<DetectorOut> {
        if (fix.time - probeStart >= cfg.probeTimeoutMs) return abortProbe(fix.time)
        if (fix.accuracy > cfg.maxAccuracyM) return emptyList()
        if (probeFixes.isNotEmpty() && fix.time <= probeFixes.last().time) return emptyList()
        probeFixes.add(fix)

        val fast = probeFixes.count { it.hasSpeed && it.speed >= cfg.drivingSpeed }
        val first = probeFixes.first()
        val disp = Geo.distance(first, fix)
        val dtS = (fix.time - first.time) / 1000.0
        val byDisplacement = dtS > 0 && disp >= cfg.drivingDisplacementM &&
            disp / dtS >= cfg.drivingSpeed && disp / dtS <= cfg.maxPlausibleSpeed
        // po stání v koloně stačí obyčejný rozjezd (rychlost popojíždění), nemusí to být hned 20 km/h
        val rolling = pausedAt != null && probeFixes.count { it.hasSpeed && it.speed >= cfg.rollingSpeed } >= cfg.drivingFixesNeeded

        if (fast >= cfg.drivingFixesNeeded || byDisplacement || rolling) return startRecording()

        // Telefon zjevně stojí (např. u okna v kanceláři) – nemá smysl dál svítit GPS.
        if (fix.time - probeStart >= cfg.probeStationaryAbortMs && probeFixes.size >= 10) {
            val recent = probeFixes.filter { fix.time - it.time <= cfg.probeStationaryAbortMs }
            val still = recent.all { Geo.distance(it, fix) <= 30.0 && (!it.hasSpeed || it.speed < 1.0f) }
            if (still) return abortProbe(fix.time)
        }
        return emptyList()
    }

    private fun abortProbe(now: Long): List<DetectorOut> {
        failedProbes++
        val cooldown = min((failedProbes - 1) * 60_000L, cfg.maxProbeCooldownMs)
        if (pausedAt != null) {
            // pozastavená jízda trvá dál (nebo už vypršela)
            probeFixes.clear()
            if (now - pausedAt!! >= cfg.pauseWindowMs) return listOf(DetectorOut.StopGps) + endPaused()
            state = State.PAUSED
            return listOf(DetectorOut.StopGps, DetectorOut.ArmMotion(cooldown))
        }
        reset()
        return listOf(DetectorOut.StopGps, DetectorOut.ArmMotion(cooldown))
    }

    private fun startRecording(): List<DetectorOut> {
        val fixes = ArrayList(probeFixes)
        probeFixes.clear()
        failedProbes = 0
        val first = fixes.first()
        val out = mutableListOf<DetectorOut>()

        val pause = pausedAt
        val stopPoint = lastDriving
        if (pause != null && stopPoint != null) {
            val d = Geo.distance(stopPoint, first)
            if (first.time - pause < cfg.pauseWindowMs && d <= cfg.resumeMaxM) {
                // kolona: pokračuje tatáž jízda
                pausedAt = null
                state = State.RECORDING
                distance = distAtLastDriving
                if (d <= cfg.resumeCountM) distance += d else out += DetectorOut.GapDetected(stopPoint, first)
                lastValid = first; anchor = first; lastDriving = first; distAtLastDriving = distance; walkMs = 0
                outliers.clear()
                out += DetectorOut.StartGps(cfg.recordIntervalMs)
                out += DetectorOut.TripResumed
                if (distance > 0) out += DetectorOut.PointAccepted(first, distance)
                for (f in fixes.drop(1)) out += recordFix(f)
                return out
            }
            // auto se mezitím přesunulo jinam (nebo pauza vypršela) – předchozí jízda skončila
            out += endPaused()
        }

        state = State.RECORDING
        startFix = first
        lastValid = first
        anchor = first
        lastDriving = first
        distAtLastDriving = 0.0
        walkMs = 0
        distance = 0.0
        outliers.clear()
        out += DetectorOut.StartGps(cfg.recordIntervalMs)
        out += DetectorOut.TripStarted(first)
        for (f in fixes.drop(1)) out += recordFix(f)
        return out
    }

    private fun recordFix(fix: Fix): List<DetectorOut> {
        if (fix.accuracy > cfg.maxAccuracyM) return emptyList()
        val last = lastValid!!
        val dt = fix.time - last.time
        if (dt <= 0) return emptyList()
        val out = ArrayList<DetectorOut>(2)

        val d = Geo.distance(last, fix)
        val implied = d / (dt / 1000.0)
        if (dt < cfg.gapThresholdMs && implied > cfg.maxPlausibleSpeed) {
            // Chybná poloha (odraz signálu). Pokud se ale řada „chybných“ poloh shoduje mezi sebou,
            // chybná byla naopak poslední platná poloha – úsek se pak bere jako výpadek.
            outliers += fix
            if (outliers.size >= 5 && consistent(outliers)) {
                val resume = outliers.first()
                outliers.clear()
                out += DetectorOut.GapDetected(last, resume)
                lastValid = resume
                anchor = resume
                lastDriving = resume
                distAtLastDriving = distance
                return out
            }
            return out
        }
        outliers.clear()

        if (dt >= cfg.gapThresholdMs) {
            out += DetectorOut.GapDetected(last, fix)
            lastValid = fix
            anchor = fix
            lastDriving = fix
            distAtLastDriving = distance
            walkMs = 0
            return out
        }

        val inc = increment(last, fix, dt, d)
        if (inc > 0.0) {
            distance += inc
            out += DetectorOut.PointAccepted(fix, distance)
        }
        lastValid = fix

        val driving = if (fix.hasSpeed) fix.speed >= cfg.rollingSpeed else inc > 0.0
        val ld = lastDriving!!
        if (driving) {
            lastDriving = fix
            distAtLastDriving = distance
            walkMs = 0
        } else {
            if (fix.hasSpeed && fix.speed >= 0.7f && fix.speed < cfg.rollingSpeed) walkMs += dt
            if (fix.time - ld.time >= cfg.stopDurationMs) out += stopReached(fix)
        }
        return out
    }

    /** Vozidlo nejede už [DetectorConfig.stopDurationMs]: konec jízdy, nebo jen stání v koloně? */
    private fun stopReached(now: Fix): List<DetectorOut> {
        val ld = lastDriving!!
        val walkedAway = walkMs >= cfg.walkAwayMs && Geo.distance(ld, now) >= cfg.walkAwayM
        if (walkedAway || knownPlace(ld.lat, ld.lon)) return finish(EndReason.STOPPED)
        state = State.PAUSED
        pausedAt = now.time
        return listOf(DetectorOut.StopGps, DetectorOut.TripPaused, DetectorOut.ArmMotion(0), DetectorOut.ScheduleTick(cfg.pauseWindowMs))
    }

    /**
     * Přírůstek vzdálenosti mezi dvěma po sobě jdoucími platnými polohami.
     *
     * 1. Mají-li obě polohy rychlost z GNSS (Dopplerovské měření, přesnost ~0,1–0,5 m/s), integruje se
     *    rychlost v čase (lichoběžníkové pravidlo). Je to přímé měření pohybu, které na rozdíl od rozdílu
     *    poloh není zatíženo šumem polohy (ten délku systematicky nadhodnocuje o jednotky procent).
     *    Pokud se rychlostní a polohový údaj zásadně rozcházejí, použije se polohový.
     * 2. Při stání (rychlost < 0,5 m/s na obou koncích) se nic nepřičítá – drift GPS se nesčítá.
     * 3. Bez rychlosti (nebo při delší mezeře do [DetectorConfig.gapThresholdMs]) se použije lomená čára
     *    mezi polohami, ale až po posunu o více než šum polohy (decimace potlačí „cik-cak“ šumu).
     */
    private fun increment(last: Fix, fix: Fix, dt: Long, dGeo: Double): Double {
        val a = anchor!!
        if (fix.hasSpeed && last.hasSpeed && dt <= 5_000) {
            anchor = fix
            if (fix.speed < 0.5f && last.speed < 0.5f) return 0.0
            val dSpeed = (last.speed + fix.speed) / 2.0 * dt / 1000.0
            return if (kotlin.math.abs(dSpeed - dGeo) <= max(30.0, 0.5 * dGeo)) dSpeed else dGeo
        }
        val dA = Geo.distance(a, fix)
        val threshold = max(cfg.decimationM, 2.0 * max(a.accuracy, fix.accuracy))
        if (dA > threshold) {
            anchor = fix
            return dA
        }
        return 0.0
    }

    private fun consistent(fixes: List<Fix>): Boolean {
        for (i in 1 until fixes.size) {
            val dt = (fixes[i].time - fixes[i - 1].time) / 1000.0
            if (dt <= 0) return false
            if (Geo.distance(fixes[i - 1], fixes[i]) / dt > cfg.maxPlausibleSpeed) return false
        }
        return true
    }

    /**
     * Konec jízdy. Koncem je poslední okamžik, kdy vozidlo jelo – chůze po zaparkování ani
     * popojetí na parkovišti se do jízdy nepočítá.
     */
    private fun finish(reason: EndReason): List<DetectorOut> {
        val start = startFix!!
        val end = lastDriving!!
        val dist = distAtLastDriving
        reset()
        failedProbes = 0
        val result: DetectorOut = if (dist < cfg.minTripDistanceM) DetectorOut.TripDiscarded
        else DetectorOut.TripEnded(start, end, dist, reason)
        return listOf(DetectorOut.StopGps, result, DetectorOut.ArmMotion(0))
    }

    /** Pozastavená jízda definitivně skončila v místě stání. */
    private fun endPaused(): List<DetectorOut> {
        val start = startFix!!
        val end = lastDriving!!
        val dist = distAtLastDriving
        reset()
        val result: DetectorOut = if (dist < cfg.minTripDistanceM) DetectorOut.TripDiscarded
        else DetectorOut.TripEnded(start, end, dist, EndReason.STOPPED)
        return listOf(result)
    }

    private fun reset() {
        state = State.IDLE
        probeFixes.clear()
        startFix = null
        lastValid = null
        anchor = null
        lastDriving = null
        distAtLastDriving = 0.0
        walkMs = 0
        distance = 0.0
        pausedAt = null
        outliers.clear()
    }
}
