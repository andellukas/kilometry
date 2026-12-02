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
    /** Poloměr, ve kterém se vozidlo považuje za stojící. */
    val stopRadiusM: Double = 80.0,
    /** Jak dlouho musí vozidlo stát, aby jízda skončila. */
    val stopDurationMs: Long = 240_000,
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
    data class TripStarted(val start: Fix) : DetectorOut()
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
 */
class TripDetector(val cfg: DetectorConfig = DetectorConfig()) {

    enum class State { IDLE, PROBING, RECORDING }

    var state: State = State.IDLE
        private set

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
    private var stopAnchor: Fix? = null
    /** Poslední poloha, ve které se vozidlo prokazatelně pohybovalo (= konec jízdy). */
    private var lastMoving: Fix? = null
    private var distance = 0.0
    private val outliers = ArrayList<Fix>()

    val currentDistanceM: Double get() = if (state == State.RECORDING) distance else 0.0

    /** Telefon zaznamenal významný pohyb. */
    fun onMotion(now: Long): List<DetectorOut> {
        if (state != State.IDLE) return emptyList()
        if (!gpsEnabled) return listOf(DetectorOut.ArmMotion(cfg.maxProbeCooldownMs))
        state = State.PROBING
        probeStart = now
        probeFixes.clear()
        return listOf(DetectorOut.StartGps(cfg.probeIntervalMs))
    }

    fun onFix(fix: Fix): List<DetectorOut> = when (state) {
        State.IDLE -> emptyList()
        State.PROBING -> probeFix(fix)
        State.RECORDING -> recordFix(fix)
    }

    /** Pravidelný tik (např. každých 10 s) pro vyhodnocení časových limitů, i když polohy nepřicházejí. */
    fun onTick(now: Long): List<DetectorOut> = when (state) {
        State.IDLE -> emptyList()
        State.PROBING -> if (now - probeStart >= cfg.probeTimeoutMs) abortProbe() else emptyList()
        State.RECORDING -> {
            val lv = lastValid!!
            if (now - lv.time >= cfg.signalLostEndMs) finish(EndReason.SIGNAL_LOST) else emptyList()
        }
    }

    /** Vynucené ukončení (zastavení služby, vypnutí telefonu). */
    fun forceEnd(): List<DetectorOut> = when (state) {
        State.IDLE -> emptyList()
        State.PROBING -> {
            reset(); listOf(DetectorOut.StopGps)
        }
        State.RECORDING -> finish(EndReason.TRACKING_INTERRUPTED)
    }

    // ------------------------------------------------------------------------------------------

    private fun probeFix(fix: Fix): List<DetectorOut> {
        if (fix.time - probeStart >= cfg.probeTimeoutMs) return abortProbe()
        if (fix.accuracy > cfg.maxAccuracyM) return emptyList()
        if (probeFixes.isNotEmpty() && fix.time <= probeFixes.last().time) return emptyList()
        probeFixes.add(fix)

        val fast = probeFixes.count { it.hasSpeed && it.speed >= cfg.drivingSpeed }
        val first = probeFixes.first()
        val disp = Geo.distance(first, fix)
        val dtS = (fix.time - first.time) / 1000.0
        val byDisplacement = dtS > 0 && disp >= cfg.drivingDisplacementM &&
            disp / dtS >= cfg.drivingSpeed && disp / dtS <= cfg.maxPlausibleSpeed

        if (fast >= cfg.drivingFixesNeeded || byDisplacement) return startRecording()

        // Telefon zjevně stojí (např. u okna v kanceláři) – nemá smysl dál svítit GPS.
        if (fix.time - probeStart >= cfg.probeStationaryAbortMs && probeFixes.size >= 10) {
            val recent = probeFixes.filter { fix.time - it.time <= cfg.probeStationaryAbortMs }
            val still = recent.all { Geo.distance(it, fix) <= 30.0 && (!it.hasSpeed || it.speed < 1.0f) }
            if (still) return abortProbe()
        }
        return emptyList()
    }

    private fun abortProbe(): List<DetectorOut> {
        failedProbes++
        reset()
        val cooldown = min((failedProbes - 1) * 60_000L, cfg.maxProbeCooldownMs)
        return listOf(DetectorOut.StopGps, DetectorOut.ArmMotion(cooldown))
    }

    private fun startRecording(): List<DetectorOut> {
        val fixes = ArrayList(probeFixes)
        probeFixes.clear()
        state = State.RECORDING
        failedProbes = 0
        val first = fixes.first()
        startFix = first
        lastValid = first
        anchor = first
        stopAnchor = first
        lastMoving = first
        distance = 0.0
        outliers.clear()
        val out = mutableListOf<DetectorOut>(
            DetectorOut.StartGps(cfg.recordIntervalMs),
            DetectorOut.TripStarted(first),
        )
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
                stopAnchor = resume
                lastMoving = resume
                return out
            }
            return out
        }
        outliers.clear()

        if (dt >= cfg.gapThresholdMs) {
            out += DetectorOut.GapDetected(last, fix)
            lastValid = fix
            anchor = fix
            lastMoving = fix
            if (Geo.distance(stopAnchor!!, fix) > cfg.stopRadiusM) stopAnchor = fix
            return out
        }

        val inc = increment(last, fix, dt, d)
        if (inc > 0.0) {
            distance += inc
            lastMoving = fix
            out += DetectorOut.PointAccepted(fix, distance)
        }
        lastValid = fix

        // Odpočet stání začíná až v okamžiku, kdy vozidlo skutečně stojí (rychlost ~0 nebo setrvání v okruhu).
        val sa = stopAnchor!!
        val movingNow = fix.hasSpeed && fix.speed >= 1.0f
        if (movingNow || Geo.distance(sa, fix) > cfg.stopRadiusM) {
            stopAnchor = fix
        } else if (fix.time - sa.time >= cfg.stopDurationMs) {
            out += finish(EndReason.STOPPED)
        }
        return out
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

    private fun finish(reason: EndReason): List<DetectorOut> {
        val start = startFix!!
        val end = lastMoving!!
        val dist = distance
        reset()
        failedProbes = 0
        val result: DetectorOut = if (dist < cfg.minTripDistanceM) DetectorOut.TripDiscarded
        else DetectorOut.TripEnded(start, end, dist, reason)
        return listOf(DetectorOut.StopGps, result, DetectorOut.ArmMotion(0))
    }

    private fun reset() {
        state = State.IDLE
        probeFixes.clear()
        startFix = null
        lastValid = null
        anchor = null
        stopAnchor = null
        lastMoving = null
        distance = 0.0
        outliers.clear()
    }
}
