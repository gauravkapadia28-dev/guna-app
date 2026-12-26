package app.guna.tracker.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import app.guna.tracker.entry.DEFAULT_ROLLOVER_HOUR
import app.guna.tracker.entry.Occurred
import app.guna.tracker.entry.parseLocalDate
import app.guna.tracker.habits.parseRolloverHour
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

const val DIARY_SEARCH_SORT_OCCURRED = "occurred"
const val DIARY_SEARCH_SORT_RECENTLY_CHANGED = "logged_at"
const val DEFAULT_DIARY_SEARCH_LIMIT = 50

/** One private diary search result returned by `diary.search`. */
data class DiarySearchResult(
    val entryId: String,
    val version: Int,
    val kind: String,
    val source: String,
    val confirmed: Boolean,
    val retracted: Boolean,
    val occurred: Occurred,
    val loggedAt: Instant,
    val timeShape: String,
    val snippet: String?,
)

/** State for the on-device Private Diary Search screen (C2), separate from Guide search. */
data class DiarySearchState(
    val query: String = "",
    /** The text last searched for; typed but unsubmitted text stays in [query] only. */
    val submittedQuery: String = "",
    val sort: String = DIARY_SEARCH_SORT_OCCURRED,
    val limit: Int = DEFAULT_DIARY_SEARCH_LIMIT,
    val dayFilter: LocalDate? = null,
    val includeDrafts: Boolean = false,
    val includePassive: Boolean = false,
    val includeRetracted: Boolean = false,
    val privateMode: Boolean = false,
    val excludeKinds: Set<String> = emptySet(),
    val results: List<DiarySearchResult> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
    val staleInstance: Boolean = false,
    val boundInstance: String? = null,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
    /** True while the saved list position is waiting for results to load. */
    val restoreScroll: Boolean = false,
    val rolloverHour: Int = DEFAULT_ROLLOVER_HOUR,
)

/**
 * Private on-device diary search controller (C2).
 *
 * - Keeps search criteria and scroll offset across Detail/History navigation.
 * - Immediately drops cached private snippets when `privateMode` toggles, `excludeKinds` changes,
 *   or `engine.info`'s `db_id` rotates (restored database).
 * - Never logs queries, entry kinds, or snippets.
 */
class DiarySearchViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean = { true },
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val rolloverHour: () -> Int = { DEFAULT_ROLLOVER_HOUR },
    initialExcludeKinds: Set<String> = emptySet(),
    autoLoad: Boolean = true,
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        DiarySearchState(
            excludeKinds = initialExcludeKinds,
            rolloverHour = rolloverHour(),
        ),
    )
    val state: StateFlow<DiarySearchState> = mutableState.asStateFlow()

    private var requestSeq: Long = 0L
    private var settingsLoaded: Boolean = false
    private var hidden = false

    init {
        if (autoLoad) {
            search()
        }
    }

    fun setQuery(query: String) {
        mutableState.update { it.copy(query = query, error = null) }
    }

    fun clearQuery() {
        if (mutableState.value.query.isEmpty()) return
        mutableState.update {
            it.copy(
                query = "",
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun setSort(sort: String) {
        val normalized = when (sort) {
            DIARY_SEARCH_SORT_OCCURRED -> DIARY_SEARCH_SORT_OCCURRED
            DIARY_SEARCH_SORT_RECENTLY_CHANGED, "recently_changed" -> DIARY_SEARCH_SORT_RECENTLY_CHANGED
            else -> return
        }
        if (mutableState.value.sort == normalized) return
        mutableState.update {
            it.copy(
                sort = normalized,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun setDayFilter(day: LocalDate?) {
        if (mutableState.value.dayFilter == day) return
        mutableState.update {
            it.copy(
                dayFilter = day,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun setIncludeDrafts(enabled: Boolean) {
        if (mutableState.value.includeDrafts == enabled) return
        mutableState.update {
            it.copy(
                includeDrafts = enabled,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun setIncludePassive(enabled: Boolean) {
        if (mutableState.value.includePassive == enabled) return
        mutableState.update {
            it.copy(
                includePassive = enabled,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun setIncludeRetracted(enabled: Boolean) {
        if (mutableState.value.includeRetracted == enabled) return
        mutableState.update {
            it.copy(
                includeRetracted = enabled,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    /**
     * Toggles private mode and immediately clears cached previews so no sensitive snippet stays
     * visible or in memory while the new query runs.
     */
    fun setPrivateMode(enabled: Boolean) {
        if (mutableState.value.privateMode == enabled) return
        mutableState.update {
            it.copy(
                privateMode = enabled,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    fun toggleExcludeKind(kind: String) {
        val current = mutableState.value.excludeKinds
        val next = if (kind in current) current - kind else current + kind
        setExcludeKinds(next)
    }

    /**
     * Updates excluded kinds and immediately invalidates cached results before dispatching a new
     * search so newly excluded entries cannot linger on screen.
     */
    fun setExcludeKinds(kinds: Set<String>) {
        if (mutableState.value.excludeKinds == kinds) return
        mutableState.update {
            it.copy(
                excludeKinds = kinds,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        search()
    }

    /** Preserves list scroll offset when navigating away to Detail/History and returning. */
    fun updateScroll(index: Int, offset: Int) {
        if (mutableState.value.restoreScroll) return
        val safeIndex = index.coerceAtLeast(0)
        val safeOffset = offset.coerceAtLeast(0)
        val current = mutableState.value
        if (current.scrollIndex == safeIndex && current.scrollOffset == safeOffset) return
        mutableState.update { it.copy(scrollIndex = safeIndex, scrollOffset = safeOffset) }
    }

    /** The screen left: drop private previews and ignore any answer still on its way. */
    fun onHidden() {
        hidden = true
        ++requestSeq
        mutableState.update {
            it.copy(results = emptyList(), total = 0, loading = true, error = null, restoreScroll = true)
        }
    }

    /** The screen is showing. The first showing uses the initial search; a return searches again. */
    fun onShown() {
        if (!hidden) return
        hidden = false
        val seq = ++requestSeq
        viewModelScope.launch { executeSearch(seq = seq, rebindInstance = false) }
    }

    fun onScrollRestored() {
        mutableState.update { it.copy(restoreScroll = false) }
    }

    /** Runs a search against the currently bound database instance. */
    fun search(resetScroll: Boolean = false) {
        val seq = ++requestSeq
        mutableState.update {
            it.copy(
                submittedQuery = it.query,
                loading = true,
                error = null,
                scrollIndex = if (resetScroll) 0 else it.scrollIndex,
                scrollOffset = if (resetScroll) 0 else it.scrollOffset,
            )
        }
        viewModelScope.launch {
            executeSearch(seq = seq, rebindInstance = false)
        }
    }

    /** Rebinds to the current database instance after a restore/stale alert and searches fresh. */
    fun reloadAfterStale() {
        val seq = ++requestSeq
        mutableState.update {
            it.copy(
                submittedQuery = it.query,
                loading = true,
                staleInstance = false,
                results = emptyList(),
                total = 0,
                scrollIndex = 0,
                scrollOffset = 0,
                error = null,
            )
        }
        viewModelScope.launch {
            executeSearch(seq = seq, rebindInstance = true)
        }
    }

    private suspend fun executeSearch(seq: Long, rebindInstance: Boolean) {
        if (!ready()) {
            if (seq != requestSeq) return
            mutableState.update {
                it.copy(
                    loading = false,
                    results = emptyList(),
                    total = 0,
                    error = "The diary is not ready yet. Try again shortly.",
                )
            }
            return
        }

        val infoAnswer = engine.call("engine.info")
        if (seq != requestSeq) return
        val currentDbId = when (infoAnswer) {
            is EngineResult.Ok -> (infoAnswer.result as? JsonObject)?.string("db_id")
                ?.takeIf { it.isNotBlank() }
            is EngineResult.Err -> {
                if (infoAnswer.code == "unknown_op") {
                    null
                } else {
                    mutableState.update {
                        it.copy(
                            loading = false,
                            results = emptyList(),
                            total = 0,
                            error = "Could not reach your diary: ${infoAnswer.message}",
                        )
                    }
                    return
                }
            }
        }

        val previouslyBound = mutableState.value.boundInstance
        if (!rebindInstance && previouslyBound != null && currentDbId != previouslyBound) {
            mutableState.update {
                it.copy(
                    loading = false,
                    staleInstance = true,
                    results = emptyList(),
                    total = 0,
                    scrollIndex = 0,
                    scrollOffset = 0,
                    error = null,
                )
            }
            return
        }

        val nextBound = if (rebindInstance) currentDbId else (previouslyBound ?: currentDbId)
        val activeRollover = if (!settingsLoaded || rebindInstance) {
            val loaded = (engine.call("settings.get") as? EngineResult.Ok)
                ?.let { parseRolloverHour(it.result, rolloverHour()) }
                ?: rolloverHour()
            if (seq != requestSeq) return
            settingsLoaded = true
            loaded
        } else {
            mutableState.value.rolloverHour
        }

        val snapshot = mutableState.value.copy(
            boundInstance = nextBound,
            rolloverHour = activeRollover,
        )
        mutableState.update {
            it.copy(
                boundInstance = nextBound,
                rolloverHour = activeRollover,
                staleInstance = false,
            )
        }

        val args = buildSearchArgs(snapshot)
        val answer = engine.call("diary.search", args)
        if (seq != requestSeq) return

        when (answer) {
            is EngineResult.Err -> {
                val isStale = answer.code == "conflict" &&
                    answer.detail?.string("reason") == "stale_instance"
                mutableState.update {
                    it.copy(
                        loading = false,
                        staleInstance = isStale,
                        results = emptyList(),
                        total = 0,
                        error = if (isStale) null else "Could not search diary: ${answer.message}",
                    )
                }
            }
            is EngineResult.Ok -> {
                val parsed = parseDiarySearchResponse(answer.result)
                if (parsed == null) {
                    mutableState.update {
                        it.copy(
                            loading = false,
                            results = emptyList(),
                            total = 0,
                            error = "Search results could not be read.",
                        )
                    }
                    return
                }
                val (items, total) = parsed
                mutableState.update { current ->
                    // Extra defense: never surface snippets if private mode turned on before update.
                    val sanitized = if (current.privateMode) {
                        items.map { item -> item.copy(snippet = null) }
                    } else {
                        items
                    }
                    current.copy(
                        loading = false,
                        staleInstance = false,
                        results = sanitized,
                        total = total,
                        error = null,
                    )
                }
            }
        }
    }

    private fun buildSearchArgs(snapshot: DiarySearchState): JsonObject = buildJsonObject {
        put("query", snapshot.submittedQuery)
        put("sort", snapshot.sort)
        put("limit", snapshot.limit)
        put("tz", zone().id)
        put("include_drafts", snapshot.includeDrafts)
        put("include_passive", snapshot.includePassive)
        put("include_retracted", snapshot.includeRetracted)
        put("private_mode", snapshot.privateMode)
        if (snapshot.excludeKinds.isNotEmpty()) {
            put(
                "exclude_kinds",
                JsonArray(snapshot.excludeKinds.sorted().map { JsonPrimitive(it) }),
            )
        }
        snapshot.dayFilter?.let { day ->
            put("day", day.toString())
            put("rollover_hour", snapshot.rolloverHour)
            put("half_open", true)
        }
    }
}

/** Parses `{total, results: [...]}` from `diary.search`, or null if malformed. */
fun parseDiarySearchResponse(result: JsonElement): Pair<List<DiarySearchResult>, Int>? {
    val obj = result as? JsonObject ?: return null
    val list = obj["results"] as? JsonArray ?: return null
    val items = list.mapNotNull { parseDiarySearchResult(it) }
    val total = (obj["total"] as? JsonPrimitive)?.intOrNull ?: items.size
    return items to total
}

private fun parseDiarySearchResult(element: JsonElement): DiarySearchResult? {
    val obj = element as? JsonObject ?: return null
    val occ = obj["occurred"] as? JsonObject ?: return null
    fun instant(raw: String?) = raw?.let { runCatching { Instant.parse(it) }.getOrNull() }
    return DiarySearchResult(
        entryId = obj.string("entry_id") ?: return null,
        version = (obj["version"] as? JsonPrimitive)?.intOrNull ?: return null,
        kind = obj.string("kind") ?: return null,
        source = obj.string("source") ?: "manual",
        confirmed = (obj["confirmed"] as? JsonPrimitive)?.booleanOrNull ?: true,
        retracted = (obj["retracted"] as? JsonPrimitive)?.booleanOrNull ?: false,
        occurred = Occurred(
            start = instant(occ.string("start")) ?: return null,
            end = instant(occ.string("end")) ?: return null,
            precision = occ.string("precision") ?: "exact",
            tz = occ.string("tz") ?: "UTC",
            localDate = parseLocalDate(obj.string("local_date")),
        ),
        loggedAt = instant(obj.string("logged_at")) ?: return null,
        timeShape = obj.string("time_shape") ?: "instant",
        snippet = obj.string("snippet"),
    )
}
