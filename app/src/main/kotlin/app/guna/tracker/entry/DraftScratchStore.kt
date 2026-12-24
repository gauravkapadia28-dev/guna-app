package app.guna.tracker.entry

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private val VALID_RACING_OBJECTS = setOf("about_something", "about_nothing", "unsure")

fun newDraftId(): String = UUID.randomUUID().toString()

/**
 * Device-local unsaved draft storage (`W1-6`, `B1-1`, de06204 #3). Stored strictly in private
 * SharedPreferences excluded from Android backup/device transfer; never enters SQLite
 * `guna.db`, `export.dump`, `BackupManager` snapshots, logs, or exception messages.
 *
 * Each draft carries its own [draftId] and monotonic [revision] so saving or discarding one
 * draft uses compare-and-clear and never erases an unrelated unresolved draft.
 */
data class TodayDraft(
    val logicalDay: String? = null,
    val morningQuality: Int? = null,
    val phase: Int? = null,
    val mood: Int? = null,
    val energy: Int? = null,
    val wanting: Int? = null,
    val irritation: Int? = null,
    val inertia: Int? = null,
    val prefilledCalm: Boolean = false,
    val racing: Int? = null,
    val racingObject: String? = null,
    val fog: Int? = null,
    val slowStart: Int? = null,
    val thermal: Int? = null,
    val dryness: Int? = null,
    val thirst: Int? = null,
    val heaviness: Int? = null,
    val noteText: String = "",
    val draftId: String = "default",
    val revision: Long = 0L,
) {
    val isEmpty: Boolean
        get() = listOf<Any?>(
            morningQuality, phase, mood, energy, wanting, irritation, inertia,
            racing, racingObject, fog, slowStart, thermal, dryness, thirst, heaviness,
        ).all { it == null } && noteText.isBlank()
}

data class FormDraft(
    val kindId: String,
    val values: Map<String, JsonElement>,
    val texts: Map<String, String>,
    val date: String? = null,
    val presetKey: String = "",
    val whenEncoded: String? = null,
    /** Logical day the pending entry belongs to, so recovery never relabels it (B1-1). */
    val logicalDay: String? = null,
    val draftId: String = "default",
    val revision: Long = 0L,
) {
    val isEmpty: Boolean
        get() = values.isEmpty() && texts.values.all { it.isBlank() } && whenEncoded == null

    /** Separates pending drafts by kind, logical date, and linked target preset (B1-1). */
    val storageKey: String
        get() = formDraftKey(kindId, date, presetKey)

    fun toFormInput(): FormInput = FormInput(values = values, texts = texts)
}

fun formDraftKey(kindId: String, date: String? = null, presetKey: String = ""): String =
    when {
        date == null && presetKey.isEmpty() -> kindId
        else -> "$kindId|${date ?: "today"}|$presetKey"
    }

fun formPresetKey(preset: FormInput): String {
    val meal = (preset.values["meal"] as? JsonPrimitive)?.content
    if (!meal.isNullOrBlank()) return "meal:$meal"
    val exposure = (preset.values["exposure"] as? JsonPrimitive)?.content
    if (!exposure.isNullOrBlank()) return "exposure:$exposure"
    return ""
}

fun encodeWhenChoice(choice: WhenChoice): String? = when (choice) {
    WhenChoice.Now -> "now"
    WhenChoice.Unchanged -> null
    is WhenChoice.Exact -> "exact:${choice.at}"
    is WhenChoice.Around -> "around:${choice.at}"
    is WhenChoice.Part -> "part:${choice.date}:${choice.part.name}"
    is WhenChoice.Interval ->
        "interval:${choice.endDate}:${choice.from ?: ""}|${choice.to ?: ""}:${choice.approximate}"
    is WhenChoice.DayRange ->
        "day_range:${choice.startDate}:${choice.endDate}:" +
            "${choice.arrival?.name ?: ""}:${choice.departure?.name ?: ""}"
    is WhenChoice.Span -> "span:${choice.from}:${choice.to}"
    is WhenChoice.DateOnly -> "date_only:${choice.date}"
}

fun decodeWhenChoice(raw: String?): WhenChoice? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        when {
            raw == "now" -> WhenChoice.Now
            raw.startsWith("exact:") ->
                WhenChoice.Exact(LocalDateTime.parse(raw.removePrefix("exact:")))
            raw.startsWith("around:") ->
                WhenChoice.Around(LocalDateTime.parse(raw.removePrefix("around:")))
            raw.startsWith("part:") -> {
                val p = raw.removePrefix("part:").split(':')
                require(p.size == 2)
                WhenChoice.Part(LocalDate.parse(p[0]), DayPart.valueOf(p[1]))
            }
            raw.startsWith("interval:") -> {
                // interval:<endDate>:<from>|<to>:<approximate>
                val rest = raw.removePrefix("interval:")
                val dateEnd = rest.indexOf(':')
                require(dateEnd > 0)
                val date = LocalDate.parse(rest.substring(0, dateEnd))
                val tail = rest.substring(dateEnd + 1)
                val roughStart = tail.lastIndexOf(':')
                require(roughStart > 0)
                val rough = tail.substring(roughStart + 1).toBooleanStrict()
                val times = tail.substring(0, roughStart).split('|')
                require(times.size == 2)
                val from = times[0].takeIf { it.isNotBlank() }?.let(LocalTime::parse)
                val to = times[1].takeIf { it.isNotBlank() }?.let(LocalTime::parse)
                WhenChoice.Interval(date, from, to, rough)
            }
            raw.startsWith("day_range:") -> {
                val p = raw.removePrefix("day_range:").split(':')
                require(p.size == 4)
                val arrival = p[2].takeIf { it.isNotBlank() }?.let(DayPart::valueOf)
                val departure = p[3].takeIf { it.isNotBlank() }?.let(DayPart::valueOf)
                WhenChoice.DayRange(
                    LocalDate.parse(p[0]),
                    LocalDate.parse(p[1]),
                    arrival,
                    departure,
                )
            }
            raw.startsWith("date_only:") ->
                WhenChoice.DateOnly(LocalDate.parse(raw.removePrefix("date_only:")))
            raw.startsWith("span:") -> {
                val p = raw.removePrefix("span:").split(':')
                require(p.size == 2)
                WhenChoice.Span(LocalDate.parse(p[0]), LocalDate.parse(p[1]))
            }
            else -> null
        }
    }.getOrNull()
}

interface UnsavedDraftStore {
    fun loadTodayDrafts(): List<TodayDraft> = listOfNotNull(loadToday())
    fun saveTodayDraft(draft: TodayDraft): TodayDraft {
        saveToday(draft)
        return draft.copy(revision = draft.revision + 1L)
    }
    fun clearTodayDraft(draftId: String, expectedRevision: Long? = null): Boolean {
        clearToday()
        return true
    }

    fun loadFormDrafts(storageKey: String): List<FormDraft> = listOfNotNull(loadForm(storageKey))
    fun saveFormDraft(draft: FormDraft): FormDraft {
        saveForm(draft)
        return draft.copy(revision = draft.revision + 1L)
    }
    fun clearFormDraft(
        storageKey: String,
        draftId: String,
        expectedRevision: Long? = null,
    ): Boolean {
        clearForm(storageKey)
        return true
    }

    fun loadToday(): TodayDraft?
    fun saveToday(draft: TodayDraft)
    fun clearToday()

    fun loadForm(storageKey: String): FormDraft?
    fun saveForm(draft: FormDraft)
    fun clearForm(storageKey: String)
}

class MemoryUnsavedDraftStore : UnsavedDraftStore {
    private val today = linkedMapOf<String, TodayDraft>()
    private val forms = mutableMapOf<String, LinkedHashMap<String, FormDraft>>()

    override fun loadTodayDrafts(): List<TodayDraft> = today.values.toList()

    override fun saveTodayDraft(draft: TodayDraft): TodayDraft {
        if (draft.isEmpty) {
            today.remove(draft.draftId)
            return draft
        }
        val prev = today[draft.draftId]
        val saved = draft.copy(revision = (prev?.revision ?: 0L) + 1L)
        today.remove(draft.draftId)
        today[draft.draftId] = saved
        return saved
    }

    override fun clearTodayDraft(draftId: String, expectedRevision: Long?): Boolean {
        val current = today[draftId] ?: return false
        if (expectedRevision != null && current.revision != expectedRevision) return false
        today.remove(draftId)
        return true
    }

    override fun loadToday(): TodayDraft? = today.values.lastOrNull()

    override fun saveToday(draft: TodayDraft) {
        saveTodayDraft(draft)
    }

    override fun clearToday() {
        today.clear()
    }

    override fun loadFormDrafts(storageKey: String): List<FormDraft> =
        forms[storageKey]?.values?.toList().orEmpty()

    override fun saveFormDraft(draft: FormDraft): FormDraft {
        val bucket = forms.getOrPut(draft.storageKey) { linkedMapOf() }
        if (draft.isEmpty) {
            bucket.remove(draft.draftId)
            if (bucket.isEmpty()) forms.remove(draft.storageKey)
            return draft
        }
        val prev = bucket[draft.draftId]
        val saved = draft.copy(revision = (prev?.revision ?: 0L) + 1L)
        bucket.remove(draft.draftId)
        bucket[draft.draftId] = saved
        return saved
    }

    override fun clearFormDraft(
        storageKey: String,
        draftId: String,
        expectedRevision: Long?,
    ): Boolean {
        val bucket = forms[storageKey] ?: return false
        val current = bucket[draftId] ?: return false
        if (expectedRevision != null && current.revision != expectedRevision) return false
        bucket.remove(draftId)
        if (bucket.isEmpty()) forms.remove(storageKey)
        return true
    }

    override fun loadForm(storageKey: String): FormDraft? = forms[storageKey]?.values?.lastOrNull()

    override fun saveForm(draft: FormDraft) {
        saveFormDraft(draft)
    }

    override fun clearForm(storageKey: String) {
        forms.remove(storageKey)
    }
}

fun encodeTodayDraft(draft: TodayDraft): String = buildJsonObject {
    draft.logicalDay?.let { put("logical_day", it) }
    draft.morningQuality?.let { put("morning_quality", it) }
    draft.phase?.let { put("phase", it) }
    draft.mood?.let { put("mood", it) }
    draft.energy?.let { put("energy", it) }
    draft.wanting?.let { put("wanting", it) }
    draft.irritation?.let { put("irritation", it) }
    draft.inertia?.let { put("inertia", it) }
    if (draft.prefilledCalm) put("prefilled_calm", true)
    draft.racing?.let { put("racing", it) }
    draft.racingObject?.let { put("racing_object", it) }
    draft.fog?.let { put("fog", it) }
    draft.slowStart?.let { put("slow_start", it) }
    draft.thermal?.let { put("thermal", it) }
    draft.dryness?.let { put("dryness", it) }
    draft.thirst?.let { put("thirst", it) }
    draft.heaviness?.let { put("heaviness", it) }
    if (draft.noteText.isNotEmpty()) put("note_text", draft.noteText)
    put("draft_id", draft.draftId)
    put("revision", draft.revision)
}.toString()

private fun decodeTodayDraftObject(o: JsonObject, fallbackId: String = "default"): TodayDraft? {
    fun intIn(k: String, range: IntRange): Int? =
        (o[k] as? JsonPrimitive)?.intOrNull?.takeIf { it in range }
    fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val logicalDay = str("logical_day")?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val draftId = str("draft_id")?.takeIf { it.isNotBlank() } ?: fallbackId
    val revision = (o["revision"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0L) ?: 0L
    val draft = TodayDraft(
        logicalDay = logicalDay,
        morningQuality = intIn("morning_quality", 1..5),
        phase = intIn("phase", -4..4),
        mood = intIn("mood", -3..3),
        energy = intIn("energy", -3..3),
        wanting = intIn("wanting", 0..3),
        irritation = intIn("irritation", 0..3),
        inertia = intIn("inertia", 0..3),
        prefilledCalm = (o["prefilled_calm"] as? JsonPrimitive)?.booleanOrNull ?: false,
        racing = intIn("racing", 0..3),
        racingObject = str("racing_object")?.takeIf { it in VALID_RACING_OBJECTS },
        fog = intIn("fog", 0..3),
        slowStart = intIn("slow_start", 0..3),
        thermal = intIn("thermal", -3..3),
        dryness = intIn("dryness", 0..3),
        thirst = intIn("thirst", 0..3),
        heaviness = intIn("heaviness", 0..3),
        noteText = str("note_text").orEmpty(),
        draftId = draftId,
        revision = revision,
    )
    return draft.takeUnless { it.isEmpty }
}

fun decodeTodayDraft(raw: String?): TodayDraft? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        decodeTodayDraftObject(o)
    }.getOrNull()
}

private fun decodeTodayDraftList(raw: String?): List<TodayDraft> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        when (val el = Json.parseToJsonElement(raw)) {
            is JsonArray -> el.mapNotNull { item ->
                (item as? JsonObject)?.let { decodeTodayDraftObject(it) }
            }
            is JsonObject -> listOfNotNull(
                decodeTodayDraftObject(el, fallbackId = "legacy-today")?.let {
                    if (it.revision == 0L) it.copy(revision = 1L) else it
                },
            )
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}

private fun encodeTodayDraftList(drafts: List<TodayDraft>): String =
    buildJsonArray {
        drafts.forEach { add(Json.parseToJsonElement(encodeTodayDraft(it))) }
    }.toString()

fun encodeFormDraft(draft: FormDraft): String = buildJsonObject {
    put("kind_id", draft.kindId)
    put("values", JsonObject(draft.values))
    put("texts", JsonObject(draft.texts.mapValues { JsonPrimitive(it.value) }))
    draft.date?.let { put("date", it) }
    if (draft.presetKey.isNotEmpty()) put("preset_key", draft.presetKey)
    draft.whenEncoded?.let { put("when_encoded", it) }
    draft.logicalDay?.let { put("logical_day", it) }
    put("draft_id", draft.draftId)
    put("revision", draft.revision)
}.toString()

private fun decodeFormDraftObject(o: JsonObject, fallbackId: String = "default"): FormDraft? {
    val kindId = (o["kind_id"] as? JsonPrimitive)?.content ?: return null
    val values = (o["values"] as? JsonObject)?.toMap().orEmpty()
    val texts = (o["texts"] as? JsonObject)?.mapNotNull { (k, v) ->
        (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { k to it }
    }?.toMap().orEmpty()
    val date = (o["date"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val presetKey = (o["preset_key"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    val whenEncoded = (o["when_encoded"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val logicalDay = (o["logical_day"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val draftId = (o["draft_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.isNotBlank() } ?: fallbackId
    val revision = (o["revision"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0L) ?: 0L
    return FormDraft(kindId, values, texts, date, presetKey, whenEncoded, logicalDay, draftId, revision)
        .takeUnless { it.isEmpty }
}

fun decodeFormDraft(raw: String?): FormDraft? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        decodeFormDraftObject(o)
    }.getOrNull()
}

private fun decodeFormDraftList(raw: String?, storageKey: String): List<FormDraft> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        when (val el = Json.parseToJsonElement(raw)) {
            is JsonArray -> el.mapNotNull { item ->
                (item as? JsonObject)?.let { decodeFormDraftObject(it) }
            }
            is JsonObject -> listOfNotNull(
                decodeFormDraftObject(el, fallbackId = "legacy-$storageKey")?.let {
                    if (it.revision == 0L) it.copy(revision = 1L) else it
                },
            )
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}

private fun encodeFormDraftList(drafts: List<FormDraft>): String =
    buildJsonArray {
        drafts.forEach { add(Json.parseToJsonElement(encodeFormDraft(it))) }
    }.toString()

/**
 * Private non-backed-up SharedPreferences backing for transient unsaved drafts.
 * Stores draft lists with per-draft identity and revision using synchronous `.commit()`
 * so saving or discarding one draft never erases another and survives process death.
 */
class PrefsUnsavedDraftStore(context: Context) : UnsavedDraftStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadTodayDrafts(): List<TodayDraft> =
        decodeTodayDraftList(prefs.getString(KEY_TODAY, null))

    override fun saveTodayDraft(draft: TodayDraft): TodayDraft {
        val current = loadTodayDrafts()
        if (draft.isEmpty) {
            val rest = current.filterNot { it.draftId == draft.draftId }
            writeTodayList(rest)
            return draft
        }
        val prev = current.firstOrNull { it.draftId == draft.draftId }
        val saved = draft.copy(revision = (prev?.revision ?: 0L) + 1L)
        val next = current.filterNot { it.draftId == draft.draftId } + saved
        writeTodayList(next)
        return saved
    }

    override fun clearTodayDraft(draftId: String, expectedRevision: Long?): Boolean {
        val current = loadTodayDrafts()
        val match = current.firstOrNull { it.draftId == draftId } ?: return false
        if (expectedRevision != null && match.revision != expectedRevision) return false
        writeTodayList(current.filterNot { it.draftId == draftId })
        return true
    }

    override fun loadToday(): TodayDraft? = loadTodayDrafts().lastOrNull()

    override fun saveToday(draft: TodayDraft) {
        saveTodayDraft(draft)
    }

    override fun clearToday() {
        prefs.edit().remove(KEY_TODAY).commit()
    }

    override fun loadFormDrafts(storageKey: String): List<FormDraft> =
        decodeFormDraftList(prefs.getString("$KEY_FORM_PREFIX$storageKey", null), storageKey)

    override fun saveFormDraft(draft: FormDraft): FormDraft {
        val key = draft.storageKey
        val current = loadFormDrafts(key)
        if (draft.isEmpty) {
            writeFormList(key, current.filterNot { it.draftId == draft.draftId })
            return draft
        }
        val prev = current.firstOrNull { it.draftId == draft.draftId }
        val saved = draft.copy(revision = (prev?.revision ?: 0L) + 1L)
        val next = current.filterNot { it.draftId == draft.draftId } + saved
        writeFormList(key, next)
        return saved
    }

    override fun clearFormDraft(
        storageKey: String,
        draftId: String,
        expectedRevision: Long?,
    ): Boolean {
        val current = loadFormDrafts(storageKey)
        val match = current.firstOrNull { it.draftId == draftId } ?: return false
        if (expectedRevision != null && match.revision != expectedRevision) return false
        writeFormList(storageKey, current.filterNot { it.draftId == draftId })
        return true
    }

    override fun loadForm(storageKey: String): FormDraft? = loadFormDrafts(storageKey).lastOrNull()

    override fun saveForm(draft: FormDraft) {
        saveFormDraft(draft)
    }

    override fun clearForm(storageKey: String) {
        prefs.edit().remove("$KEY_FORM_PREFIX$storageKey").commit()
    }

    private fun writeTodayList(drafts: List<TodayDraft>) {
        val editor = prefs.edit()
        if (drafts.isEmpty()) editor.remove(KEY_TODAY) else editor.putString(KEY_TODAY, encodeTodayDraftList(drafts))
        editor.commit()
    }

    private fun writeFormList(storageKey: String, drafts: List<FormDraft>) {
        val key = "$KEY_FORM_PREFIX$storageKey"
        val editor = prefs.edit()
        if (drafts.isEmpty()) editor.remove(key) else editor.putString(key, encodeFormDraftList(drafts))
        editor.commit()
    }

    companion object {
        const val PREFS_NAME = "unsaved_drafts"
        private const val KEY_TODAY = "today"
        private const val KEY_FORM_PREFIX = "form:"
    }
}
