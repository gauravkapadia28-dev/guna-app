package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.StartupState
import app.guna.tracker.engine.string
import app.guna.tracker.habits.parseHomeTileOrder
import app.guna.tracker.habits.parseHomeTiles
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val MAX_RECENT = 20

/** How many of today's entries the Today so far card lists. */
const val MAX_TODAY_SO_FAR = 5

/** Kinds kept out of shortcuts by default and out of Today so far (private subjects). */
private val PRIVATE_KINDS = setOf("libido", "sexual_activity")

/**
 * Kinds the generic form can't enter. `food_after` is opened from a meal; `hunch` has its own
 * form and tile (see HomeScreen); `hunch_outcome` is answered from a hunch's detail screen.
 */
val KINDS_WITHOUT_TILE = setOf("food_after", "hunch", "hunch_outcome")

/** Tile words that say more than the catalogue's label. */
private val tileLabels = mapOf(EFFECT_CHECK_KIND to "Effect check")

data class Tile(val kind: String, val label: String)

/** One recent entry; [detail] is the card's second line. */
data class RecentRow(val entryId: String, val label: String, val detail: String)

/** The agni reading line and the signs behind it; null when there is no reading to show. */
data class AgniLine(
    val text: String,
    val knownSigns: Int,
    val used: List<String>,
    val missing: List<String>,
)

/** The guṇa reading line, optional candidate doṣas, and the signs behind it. */
data class GunaLine(
    val text: String,
    val candidates: String?,
    val used: List<String>,
    val missing: List<String>,
)

/** One doṣa the kṣaya reading reads as low, and the pieces behind it (ADR-013 §7). */
data class KshayaLine(
    val dosha: String,
    val text: String,
    val known: List<String>,
    val missing: List<String>,
)

sealed interface HomeState {
    data object Loading : HomeState
    data class Blocked(val message: String) : HomeState
    data class Ready(
        val tiles: List<Tile>,
        val recent: List<RecentRow>,
        val message: String? = null,
        /** Detected events waiting to be confirmed. */
        val draftCount: Int = 0,
        /** The agni reading, or null when the engine gave none. */
        val agni: AgniLine? = null,
        /** The guṇa reading, or null when the engine gave none. */
        val guna: GunaLine? = null,
        /** One line per doṣa read as low; empty when none is or the engine gave none. */
        val kshaya: List<KshayaLine> = emptyList(),
        /** Pinned, hidden, and ordered tile kind ids from `settings.home_tiles`. */
        val pinnedKinds: List<String> = emptyList(),
        val hiddenKinds: List<String> = emptyList(),
        val orderedKinds: List<String> = emptyList(),
        val hasCheckInToday: Boolean = false,
        /** Today's visible entries, newest first, at most five. */
        val todaySoFar: List<RecentRow> = emptyList(),
        /** How many more of today's visible entries there are beyond [todaySoFar]. */
        val todayMore: Int = 0,
    ) : HomeState {
        /**
         * Tiles visible on the calm Home row: pinned in user order, hidden excluded. Unconfigured
         * skips Phase/Mood duplicates of the inline scales and never includes private kinds.
         */
        fun homeTiles(): List<Tile> {
            val hidden = hiddenKinds.toSet()
            val visible = tiles.filter { it.kind !in hidden }
            if (pinnedKinds.isEmpty()) {
                val shareable = visible.filterNot { it.kind in PRIVATE_KINDS }
                val nonDuplicate = shareable.filterNot { it.kind in setOf("phase_rating", "mood_moment") }
                return (nonDuplicate.ifEmpty { shareable }).take(6)
            }
            val orderIndex = orderedKinds.withIndex().associate { it.value to it.index }
            val pinned = pinnedKinds.toSet()
            val preferred = pinnedKinds
                .mapNotNull { id -> visible.firstOrNull { it.kind == id } }
                .sortedWith(
                    compareBy<Tile>(
                        { orderIndex[it.kind] ?: Int.MAX_VALUE },
                        { pinnedKinds.indexOf(it.kind) },
                    ),
                )
            val shareable = visible.filterNot { it.kind in PRIVATE_KINDS }
            return if (preferred.isNotEmpty()) preferred else visible.filter { it.kind in pinned }.ifEmpty { shareable.take(6) }
        }
    }
}

/** Tiles for [kinds], the most often logged by hand first, otherwise in catalogue order. */
fun tiles(kinds: List<KindSpec>, entries: List<EntryVersion>): List<Tile> {
    val uses = entries.filter { it.source == "manual" }.groupingBy { it.kind }.eachCount()
    return kinds.filter { it.id !in KINDS_WITHOUT_TILE }
        .sortedByDescending { uses[it.id] ?: 0 }
        .map { Tile(it.id, tileLabels[it.id] ?: it.label) }
}

/** How many filled values a recent card shows after the time. */
private const val RECENT_VALUES = 2

/**
 * The second line of a recent card: the time, then up to [RECENT_VALUES] filled values in the
 * catalogue's field order. An entry with no values to show reads "Logged", so its card doesn't
 * look blank.
 * An id with no name to show for it is left out.
 */
fun recentDetail(
    kind: KindSpec?,
    entry: EntryVersion,
    medicineNames: Map<String, String> = emptyMap(),
): String {
    val time = describeOccurred(entry.occurred)
    if (kind == null) return time
    val shown = kind.fields.map { it.name }
        .filter {
            it != "meal" && it != "exposure" && (it != "medicine_id" || medicineNames.isNotEmpty())
        }
        .mapNotNull { name -> entry.payload[name]?.let { name to it } }
        .take(RECENT_VALUES)
    val values = describePayload(JsonObject(shown.toMap()), medicineNames)
    if (values.isEmpty()) return "Logged · $time"
    return (listOf(time) + values).joinToString(" · ")
}

/** The reading line for an agni label; null for unknown or an unrecognised label. */
fun agniReadingText(label: String): String? = when (label) {
    "sama" -> "Digestion reads as balanced"
    "tikshna" -> "Digestion reads as sharp"
    "manda" -> "Digestion reads as slow"
    "vishama" -> "Digestion reads as irregular"
    "mixed" -> "Digestion signs are mixed"
    else -> null
}

/** The reading line for a guṇa label; null for unknown or an unrecognised label. */
fun gunaReadingText(label: String): String? = when (label) {
    "rajas" -> "Mind leans rajas (energised, driven, restless)"
    "tamas" -> "Mind leans tamas (resting, heavy, slow)"
    "vata" -> "Restless, with vāta body signs"
    "kapha" -> "Slow, with kapha body signs"
    "pitta" -> "Warm / sharp signs (pitta)"
    "sattva" -> "Mind leans sattva (clear, steady)"
    "mixed" -> "Mind signs point several ways"
    else -> null
}

private fun labels(element: JsonElement?, vararg keys: String): List<String> {
    val array = element as? JsonArray ?: return emptyList()
    return array.mapNotNull { item ->
        when (item) {
            is JsonPrimitive -> item.takeIf { it.isString }?.content
            is JsonObject -> keys.firstNotNullOfOrNull { item.string(it) }
            else -> null
        }
    }.distinct()
}

/** Reads the `state.agni` result into the one line the state card shows. */
fun agniLine(result: JsonElement): AgniLine? {
    val obj = result as? JsonObject ?: return null
    val label = obj.string("label") ?: return null
    val text = agniReadingText(label) ?: return null
    val signs = (obj["signs"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    val known = signs.count { (it["known"] as? JsonPrimitive)?.booleanOrNull == true }
    val report = obj["input_report"] as? JsonObject
    val used = labels(report?.get("used"), "kind", "signal")
    val missing = labels(report?.get("missing"), "signal", "kind")
    return AgniLine(
        text = "$text (7 days, $known signs)",
        knownSigns = known,
        used = used,
        missing = missing,
    )
}

private val doshaNames = mapOf("vata" to "vāta", "pitta" to "pitta", "kapha" to "kapha")

private fun candidateDoshasText(element: JsonElement?): String? {
    val names = labels(element, "dosha", "id", "name")
        .map { doshaNames[it] ?: it }
        .filter { it.isNotBlank() }
    if (names.isEmpty()) return null
    return "Could be: ${names.joinToString(", ")}"
}

/** Reads `state.now` into the guṇa reading line and candidate doṣas; null when there is none. */
fun gunaLine(result: JsonElement): GunaLine? {
    val obj = result as? JsonObject ?: return null
    val guna = obj["guna"] as? JsonObject ?: return null
    val label = guna.string("label") ?: return null
    val text = gunaReadingText(label) ?: return null
    val band = obj.string("band")
    val candidates = if (band == "high" || band == "rising") {
        candidateDoshasText(obj["candidate_doshas"])
    } else {
        null
    }
    val report = guna["input_report"] as? JsonObject
    val used = labels(report?.get("used"), "kind", "signal", "id", "name")
    val missing = labels(report?.get("missing"), "signal", "kind", "id", "name")
    return GunaLine(text, candidates, used, missing)
}

/** Reads `state.kshaya` into one line per doṣa in `low`; unknown and not_low give none. */
fun kshayaLines(result: JsonElement): List<KshayaLine> {
    val obj = result as? JsonObject ?: return emptyList()
    val doshas = obj["doshas"] as? JsonObject ?: return emptyList()
    return labels(obj["low"]).mapNotNull { id ->
        val dosha = doshas[id] as? JsonObject ?: return@mapNotNull null
        if (dosha.string("label") != "low") return@mapNotNull null
        val pieces = (dosha["pieces"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val isKnown = { p: JsonObject -> (p["known"] as? JsonPrimitive)?.booleanOrNull == true }
        val known = pieces.filter(isKnown).mapNotNull { it.string("id") }
        val missing = pieces.filterNot(isKnown).mapNotNull { it.string("id") }
        val name = (doshaNames[id] ?: id).replaceFirstChar { it.uppercase() }
        val text = when (dosha.string("basis")) {
            "signs" -> "$name reads as low (signs: ${known.size})"
            "baseline" -> "$name reads as low (from your baseline)"
            else -> return@mapNotNull null
        }
        KshayaLine(id, text, known, missing)
    }
}

class HomeViewModel(
    private val engine: Engine,
    private val startup: suspend () -> StartupState,
    private val clock: () -> Instant = { Instant.now() },
    private val zoneFor: () -> ZoneId = { ZoneId.systemDefault() },
) : ViewModel() {
    private val mutableState = MutableStateFlow<HomeState>(HomeState.Loading)
    val state: StateFlow<HomeState> = mutableState.asStateFlow()

    /** Kind ids in the order the tiles were first shown; kept so tiles don't move under a finger. */
    private var tileOrder: List<String>? = null

    fun refresh() {
        viewModelScope.launch { mutableState.value = load() }
    }

    private suspend fun load(): HomeState {
        val started = startup()
        if (started is StartupState.Failed) return HomeState.Blocked(started.message)
        val kinds = when (val answer = engine.call("kinds.list")) {
            is EngineResult.Err -> return HomeState.Blocked("kinds.list: ${answer.message}")
            is EngineResult.Ok -> parseKinds(answer.result)
        } ?: return HomeState.Blocked("kinds.list gave no catalogue")
        val noPassive = buildJsonObject {
            put("exclude_passive", true)
            put("include_date_only", true)
        }
        val entries = when (val answer = engine.call("store.current", noPassive)) {
            is EngineResult.Err -> null
            is EngineResult.Ok -> parseEntries(answer.result, "entries")
        } ?: return HomeState.Ready(tiles(kinds, emptyList()), emptyList(), "Could not read entries")
        val byId = kinds.associateBy { it.id }
        val latest = entries.filter { it.source != "passive" }
            .sortedByDescending { it.occurred.start }
            .take(MAX_RECENT)
        val medicineNames = medicineNames(latest)
        val recent = latest.map {
            val kind = byId[it.kind]
            RecentRow(it.entryId, kind?.label ?: it.kind, recentDetail(kind, it, medicineNames))
        }
        val drafts = (engine.call("store.drafts") as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
        val agni = agniLineOrNull()
        val guna = gunaLineOrNull()
        val kshaya = kshayaLinesOrEmpty()
        val settingsResult = (engine.call("settings.get") as? EngineResult.Ok)?.result
        val (pinned, hidden) = settingsResult?.let { parseHomeTiles(it) }
            ?: (emptyList<String>() to emptyList())
        val savedOrder = settingsResult?.let { parseHomeTileOrder(it) }.orEmpty()
        if (savedOrder.isNotEmpty()) tileOrder = savedOrder
        val rollover = settingsResult?.let { parseRolloverHour(it) } ?: DEFAULT_ROLLOVER_HOUR
        val zone = zoneFor()
        // Evening check-in kinds only; morning sleep restedness, notes, and habits stay distinct.
        val checkInKinds = setOf("mood_moment", "phase_rating", "mind", "low_signs", "body_signs")
        val today = logicalDate(clock(), zone, rollover)
        val hasToday = entries.any {
            it.source == "manual" &&
                it.kind in checkInKinds &&
                it.occurred.day(zone, rollover) == today
        }
        val todayEntries = entries
            .filter { it.source != "passive" && it.kind !in PRIVATE_KINDS }
            .filter { it.occurred.day(zone, rollover) == today }
            .sortedByDescending { it.occurred.start }
        val todayNames = medicineNames(todayEntries)
        val todayRows = todayEntries.map {
            val kind = byId[it.kind]
            RecentRow(it.entryId, kind?.label ?: it.kind, recentDetail(kind, it, todayNames))
        }
        return HomeState.Ready(
            stableTiles(kinds, entries),
            recent,
            draftCount = drafts?.size ?: 0,
            agni = agni,
            guna = guna,
            kshaya = kshaya,
            pinnedKinds = pinned,
            hiddenKinds = hidden,
            orderedKinds = savedOrder,
            hasCheckInToday = hasToday,
            todaySoFar = todayRows.take(MAX_TODAY_SO_FAR),
            todayMore = (todayRows.size - MAX_TODAY_SO_FAR).coerceAtLeast(0),
        )
    }

    /** Saves pinned, hidden, and ordered Home tiles via `settings.set` and refreshes Home state. */
    fun saveTilePrefs(pinned: List<String>, hidden: List<String>, order: List<String> = emptyList()) {
        viewModelScope.launch {
            val args = buildJsonObject {
                put(
                    "home_tiles",
                    buildJsonObject {
                        put("pinned", JsonArray(pinned.distinct().map { JsonPrimitive(it) }))
                        put("hidden", JsonArray(hidden.distinct().map { JsonPrimitive(it) }))
                        if (order.isNotEmpty()) {
                            put("order", JsonArray(order.distinct().map { JsonPrimitive(it) }))
                        }
                    },
                )
            }
            if (engine.call("settings.set", args) is EngineResult.Ok) {
                if (order.isNotEmpty()) tileOrder = order.distinct()
                mutableState.value = load()
            }
        }
    }

    /** The kṣaya lines, or none when the engine can't give them; never an error. */
    private suspend fun kshayaLinesOrEmpty(): List<KshayaLine> = try {
        (engine.call("state.kshaya") as? EngineResult.Ok)?.let { kshayaLines(it.result) }.orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    /** The agni line, or null when the engine can't give one; a missing line is never an error. */
    private suspend fun agniLineOrNull(): AgniLine? = try {
        (engine.call("state.agni") as? EngineResult.Ok)?.let { agniLine(it.result) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The guṇa line, or null when the engine can't give one; a missing line is never an error. */
    private suspend fun gunaLineOrNull(): GunaLine? = try {
        (engine.call("state.now") as? EngineResult.Ok)?.let { gunaLine(it.result) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** [tiles] in persisted/initial order so tiles don't move under a finger or across restarts. */
    private fun stableTiles(kinds: List<KindSpec>, entries: List<EntryVersion>): List<Tile> {
        val sorted = tiles(kinds, entries)
        val order = tileOrder ?: sorted.map { it.kind }.also { tileOrder = it }
        val rank = order.withIndex().associate { it.value to it.index }
        return sorted.sortedBy { rank[it.kind] ?: Int.MAX_VALUE }
    }

    private suspend fun medicineNames(entries: List<EntryVersion>): Map<String, String> {
        if (entries.none { it.kind == MEDICINE_KIND }) return emptyMap()
        val answer = engine.call("pack.medicines") as? EngineResult.Ok ?: return emptyMap()
        return parseMedicines(answer.result).orEmpty().associate { it.id to it.name }
    }
}
