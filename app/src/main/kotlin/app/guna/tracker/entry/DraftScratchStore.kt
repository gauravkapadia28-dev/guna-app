package app.guna.tracker.entry

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private val VALID_RACING_OBJECTS = setOf("about_something", "about_nothing", "unsure")

/**
 * Device-local unsaved draft storage (`W1-6`, `B1-1`). Stored strictly in private
 * SharedPreferences excluded from Android backup/device transfer; never enters SQLite
 * `guna.db`, `export.dump`, `BackupManager` snapshots, logs, or exception messages.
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
    fun loadToday(): TodayDraft?
    fun saveToday(draft: TodayDraft)
    fun clearToday()

    fun loadForm(storageKey: String): FormDraft?
    fun saveForm(draft: FormDraft)
    fun clearForm(storageKey: String)
}

class MemoryUnsavedDraftStore : UnsavedDraftStore {
    private var today: TodayDraft? = null
    private val forms = mutableMapOf<String, FormDraft>()

    override fun loadToday(): TodayDraft? = today

    override fun saveToday(draft: TodayDraft) {
        today = if (draft.isEmpty) null else draft
    }

    override fun clearToday() {
        today = null
    }

    override fun loadForm(storageKey: String): FormDraft? = forms[storageKey]

    override fun saveForm(draft: FormDraft) {
        if (draft.isEmpty) forms.remove(draft.storageKey) else forms[draft.storageKey] = draft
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
}.toString()

fun decodeTodayDraft(raw: String?): TodayDraft? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        fun intIn(k: String, range: IntRange): Int? =
            (o[k] as? JsonPrimitive)?.intOrNull?.takeIf { it in range }
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val logicalDay = str("logical_day")?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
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
        )
        draft.takeUnless { it.isEmpty }
    }.getOrNull()
}

fun encodeFormDraft(draft: FormDraft): String = buildJsonObject {
    put("kind_id", draft.kindId)
    put("values", JsonObject(draft.values))
    put("texts", JsonObject(draft.texts.mapValues { JsonPrimitive(it.value) }))
    draft.date?.let { put("date", it) }
    if (draft.presetKey.isNotEmpty()) put("preset_key", draft.presetKey)
    draft.whenEncoded?.let { put("when_encoded", it) }
    draft.logicalDay?.let { put("logical_day", it) }
}.toString()

fun decodeFormDraft(raw: String?): FormDraft? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val o = Json.parseToJsonElement(raw) as? JsonObject ?: return null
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
        FormDraft(kindId, values, texts, date, presetKey, whenEncoded, logicalDay)
            .takeUnless { it.isEmpty }
    }.getOrNull()
}

/** Private non-backed-up SharedPreferences backing for transient unsaved drafts. */
class PrefsUnsavedDraftStore(context: Context) : UnsavedDraftStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadToday(): TodayDraft? = decodeTodayDraft(prefs.getString(KEY_TODAY, null))

    override fun saveToday(draft: TodayDraft) {
        if (draft.isEmpty) {
            clearToday()
        } else {
            prefs.edit().putString(KEY_TODAY, encodeTodayDraft(draft)).apply()
        }
    }

    override fun clearToday() {
        prefs.edit().remove(KEY_TODAY).apply()
    }

    override fun loadForm(storageKey: String): FormDraft? =
        decodeFormDraft(prefs.getString("$KEY_FORM_PREFIX$storageKey", null))

    override fun saveForm(draft: FormDraft) {
        val key = "$KEY_FORM_PREFIX${draft.storageKey}"
        if (draft.isEmpty) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, encodeFormDraft(draft)).apply()
        }
    }

    override fun clearForm(storageKey: String) {
        prefs.edit().remove("$KEY_FORM_PREFIX$storageKey").apply()
    }

    companion object {
        const val PREFS_NAME = "unsaved_drafts"
        private const val KEY_TODAY = "today"
        private const val KEY_FORM_PREFIX = "form:"
    }
}
