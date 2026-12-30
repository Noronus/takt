package app.takt.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** [updatedAt]: unix s of the last realtime update of all its trips. */
@Serializable data class PinnedJourney(val itinerary: Itinerary, val updatedAt: Long)

/**
 * "Route anpinnen": one chosen connection stays on top of the journey tab and is open again when the app is
 * opened, until [KEEP_S] after its arrival. Saved on the phone. Unlike "Fahrt begleiten" it never notifies.
 */
class Pin(private val prefs: Prefs, private val repo: Repo) {
    private val _active = MutableStateFlow(prefs.loadPinned())
    val active: StateFlow<PinnedJourney?> = _active

    private fun set(p: PinnedJourney?) { _active.value = p; prefs.savePinned(p) }

    fun pin(it: Itinerary) = set(PinnedJourney(it, now()))
    fun unpin() = set(null)
    fun isPinned(it: Itinerary) = _active.value?.itinerary?.let { p -> sameRides(p, it) } == true

    /** Fetches the realtime of its trips; one that cannot be loaded keeps its last known times. */
    suspend fun refresh() {
        val p = _active.value ?: return
        var all = true
        val legs = p.itinerary.legs.map { l ->
            if (l.mode == "walk" || l.trip == null) return@map l
            try { l.withTrip(repo.trip(l.trip).value) } catch (e: CancellationException) { throw e } catch (e: Exception) { all = false; l }
        }
        // unpinned or replaced while loading: leave that alone
        if (_active.value !== p) return
        set(PinnedJourney(p.itinerary.copy(legs = alignWalks(legs)), if (all) now() else p.updatedAt))
    }

    /** Removes the pin once it is over. A delay the phone has not heard of yet is looked up first. */
    suspend fun dropIfOver() {
        val p = _active.value ?: return
        if (now() <= end(p) + KEEP_S) return
        if (now() <= end(p) + LATE_S) refresh()
        val q = _active.value ?: return
        if (now() > end(q) + KEEP_S) unpin()
    }

    private fun end(p: PinnedJourney) = p.itinerary.legs.lastOrNull()?.let { it.to.rt ?: it.to.t } ?: 0
    private fun now() = System.currentTimeMillis() / 1000

    companion object {
        const val KEEP_S = 15 * 60L
        private const val LATE_S = 3 * 3600L
    }
}

/** Same vehicles at the same planned times; walks may differ (own position moved). */
fun sameRides(a: Itinerary, b: Itinerary) = rides(a) == rides(b)
private fun rides(it: Itinerary) =
    if (it.legs.all { l -> l.mode == "walk" }) it.legs.map { l -> "walk:${l.from.t}" }
    else it.legs.filter { l -> l.mode != "walk" }.map { l -> "${l.mode}:${l.trip}:${l.from.t}" }

/** The leg with the current times, platforms and cancellations of its trip. */
fun Leg.withTrip(t: TripResponse): Leg {
    fun find(p: LegPlace, time: (TripStop) -> TimePair?) = t.stops.filter { s -> if (p.station != null) s.station == p.station else s.name == p.name }
        .minByOrNull { s -> kotlin.math.abs((time(s)?.t ?: Long.MAX_VALUE / 2) - (p.t ?: 0)) }
    val a = find(from) { it.dep }
    val b = find(to) { it.arr }
    val off = t.cancelled || a?.cancelled == true || b?.cancelled == true
    // without realtime for the trip the last known one stays (e.g. INSA times of a train, which DELFI lacks)
    if (!t.realtime) return copy(cancelled = cancelled || off)
    return copy(
        from = from.copy(rt = a?.dep?.rt ?: from.rt, track = a?.track ?: from.track),
        to = to.copy(rt = b?.arr?.rt ?: to.rt, track = b?.track ?: to.track),
        realtime = true, cancelled = off,
    )
}

/** Walks follow the vehicles: the first ends at the departure, the others start at the arrival before them. */
fun alignWalks(legs: List<Leg>): List<Leg> {
    val out = legs.toMutableList()
    for (i in out.indices) {
        val l = out[i]
        if (l.mode != "walk" || out.size == 1) continue
        val start = if (i == 0) (out[1].from.rt ?: out[1].from.t)?.minus(l.duration) else out[i - 1].to.let { it.rt ?: it.t }
        if (start != null) out[i] = l.copy(from = l.from.copy(rt = start), to = l.to.copy(rt = start + l.duration))
    }
    return out
}
