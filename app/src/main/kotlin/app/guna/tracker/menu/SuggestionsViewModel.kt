package app.guna.tracker.menu

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** What he logged about one menu item. */
const val STATUS_DONE = "done"

/** The other half of the choice: he did not do it. */
const val STATUS_NOT_DONE = "not_done"

/** The entry kind for one menu item he marked. */
const val MEASURE_LOG_KIND = "measure_log"

/** One source behind a member: a classical line with its verse, or a modern study. */
sealed interface Source {
    data class Classical(val text: String, val verse: String) : Source
    data class Study(val study: String, val url: String) : Source
}

/** Something a member needs first, with the reason the engine gives. */
data class Dependency(val needs: String, val note: String?)

/** One item inside a set, with what it is for. */
data class Member(
    val id: String,
    val english: String,
    val role: String,
    val stepText: String?,
    val note: String?,
    val sources: List<Source>,
    val dependencies: List<Dependency>,
    val watchDays: Int?,
)

/** One option set, in the slot the engine drew it for, with its purity line. */
data class MenuSet(val slot: Int, val members: List<Member>, val purityText: String? = null)

/** A measure held back today because it lowers a doṣa read as low (kṣaya, ADR-013 §5). */
data class HeldBack(val measureId: String, val dosha: String) {
    val label: String get() = measureId.replace('_', ' ')
    val reason: String get() = "lowers ${doshaName(dosha)}, which reads as low"
}

private fun doshaName(id: String): String = if (id == "vata") "vāta" else id

/** Today's menu: the state line, the sets in slot order, and the input report's gaps. */
data class Menu(
    val stateText: String?,
    val sets: List<MenuSet>,
    val missing: List<String>,
    val heldBack: List<HeldBack> = emptyList(),
)

/** Today's menu from a `menu.today` answer; null when the answer is not an object. */
fun parseMenu(result: JsonElement): Menu? {
    val root = result as? JsonObject ?: return null
    val sets = (root["sets"] as? JsonArray).orEmpty()
        .mapNotNull(::parseSet)
        .sortedBy { it.slot }
    return Menu(
        stateText = (root["state"] as? JsonObject)?.string("text"),
        sets = sets,
        missing = missingSignals(root["input_report"]),
        heldBack = parseHeldBack(root["held_back"]),
    )
}

private fun parseHeldBack(element: JsonElement?): List<HeldBack> =
    (element as? JsonArray).orEmpty().mapNotNull { item ->
        val row = item as? JsonObject ?: return@mapNotNull null
        val id = row.string("measure_id") ?: return@mapNotNull null
        val dosha = row.string("dosha") ?: return@mapNotNull null
        HeldBack(id, dosha)
    }

private fun parseSet(element: JsonElement): MenuSet? {
    val set = element as? JsonObject ?: return null
    // The engine lists a set's dependencies once, each naming the member it belongs to (`of`).
    val byMember = parseDependencies(set["dependencies"])
    return MenuSet(
        slot = set.int("slot") ?: 0,
        members = (set["members"] as? JsonArray).orEmpty().mapNotNull { parseMember(it, byMember) },
        purityText = set.string("purity_text"),
    )
}

private fun parseMember(element: JsonElement, dependencies: Map<String, List<Dependency>>): Member? {
    val member = element as? JsonObject ?: return null
    val id = member.string("id") ?: member.string("measure_id") ?: return null
    val english = member.string("english") ?: return null
    return Member(
        id = id,
        english = english,
        role = member.string("role").orEmpty(),
        stepText = member.string("step_text"),
        note = member.string("note"),
        sources = parseSources(member["sources"]),
        dependencies = dependencies[id].orEmpty(),
        watchDays = member.int("watch_days"),
    )
}

private fun parseSources(element: JsonElement?): List<Source> =
    (element as? JsonArray).orEmpty().mapNotNull { item ->
        val source = item as? JsonObject ?: return@mapNotNull null
        val study = source.string("study")
        val url = source.string("url")
        if (study != null && url != null) {
            Source.Study(study, url)
        } else {
            source.string("text")?.let { Source.Classical(it, source.string("verse").orEmpty()) }
        }
    }

private fun parseDependencies(element: JsonElement?): Map<String, List<Dependency>> =
    (element as? JsonArray).orEmpty().mapNotNull { item ->
        val dependency = item as? JsonObject ?: return@mapNotNull null
        val of = dependency.string("of") ?: return@mapNotNull null
        val needs = dependency.string("needs") ?: return@mapNotNull null
        of to Dependency(needs, dependency.string("note"))
    }.groupBy({ it.first }, { it.second })

private fun missingSignals(element: JsonElement?): List<String> =
    ((element as? JsonObject)?.get("missing") as? JsonArray).orEmpty().mapNotNull(::signalName)

private fun signalName(element: JsonElement): String? = when (element) {
    is JsonPrimitive -> element.contentOrNull
    is JsonObject -> element.string("signal")?.let { name ->
        element.string("reason")?.let { "$name:$it" } ?: name
    }
    else -> null
}

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

/** What the suggestions screen shows. */
sealed interface SuggestionsState {
    data object Loading : SuggestionsState
    data class Ready(val menu: Menu, val logged: Map<String, String>) : SuggestionsState
    data class Failed(val message: String) : SuggestionsState
}

/**
 * Today's menu, and the two taps that log what he did. Nothing is pre-filled as done and
 * nothing is read back from the store: a tap is his entry (hard rule 3).
 */
class SuggestionsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
    private val now: () -> Instant = { Instant.now() },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : ViewModel() {
    private val mutableState = MutableStateFlow<SuggestionsState>(SuggestionsState.Loading)
    val state: StateFlow<SuggestionsState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            val logged = (mutableState.value as? SuggestionsState.Ready)?.logged.orEmpty()
            mutableState.value = when (val answer = engine.call("menu.today")) {
                is EngineResult.Ok -> parseMenu(answer.result)
                    ?.let { SuggestionsState.Ready(it, logged) }
                    ?: SuggestionsState.Failed("the answer was not a menu")
                is EngineResult.Err -> SuggestionsState.Failed(answer.message)
            }
        }
    }

    /** Records one tap: `status` is [STATUS_DONE] or [STATUS_NOT_DONE]. */
    fun log(memberId: String, status: String) {
        viewModelScope.launch {
            val current = mutableState.value as? SuggestionsState.Ready ?: return@launch
            val args = logArgs(memberId, status, now(), zone())
            if (engine.call("store.record", args) is EngineResult.Ok) {
                mutableState.value = current.copy(logged = current.logged + (memberId to status))
            }
        }
    }
}

/** The `store.record` arguments for one menu item: two clocks, his tap (hard rule 4). */
private fun logArgs(memberId: String, status: String, at: Instant, zone: ZoneId): JsonObject =
    buildJsonObject {
        put("kind", MEASURE_LOG_KIND)
        put(
            "payload",
            buildJsonObject {
                put("measure_id", memberId)
                put("status", status)
            },
        )
        put(
            "occurred",
            buildJsonObject {
                put("at", at.toString())
                put("precision", "exact")
                put("zone", zone.id)
            },
        )
        put("source", "manual")
    }
