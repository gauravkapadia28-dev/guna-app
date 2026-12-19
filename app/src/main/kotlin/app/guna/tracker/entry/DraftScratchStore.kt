package app.guna.tracker.entry

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Device-local unsaved draft storage (`W1-6`). Stored strictly in private SharedPreferences
 * excluded from Android backup/device transfer; never enters SQLite `guna.db`, `export.dump`,
 * `BackupManager` snapshots, logs, or exception messages.
 */
data class TodayDraft(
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
            phase, mood, energy, wanting, irritation, inertia,
            racing, racingObject, fog, slowStart, thermal, dryness, thirst, heaviness,
        ).all { it == null } && noteText.isBlank()
}

data class FormDraft(
    val kindId: String,
    val values: Map<String, JsonElement>,
    val texts: Map<String, String>,
) {
    val isEmpty: Boolean get() = values.isEmpty() && texts.values.all { it.isBlank() }

    fun toFormInput(): FormInput = FormInput(values = values, texts = texts)
}

interface UnsavedDraftStore {
    fun loadToday(): TodayDraft?
    fun saveToday(draft: TodayDraft)
    fun clearToday()

    fun loadForm(kindId: String): FormDraft?
    fun saveForm(draft: FormDraft)
    fun clearForm(kindId: String)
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

    override fun loadForm(kindId: String): FormDraft? = forms[kindId]

    override fun saveForm(draft: FormDraft) {
        if (draft.isEmpty) forms.remove(draft.kindId) else forms[draft.kindId] = draft
    }

    override fun clearForm(kindId: String) {
        forms.remove(kindId)
    }
}

fun encodeTodayDraft(draft: TodayDraft): String = buildJsonObject {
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
        fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val draft = TodayDraft(
            phase = int("phase"),
            mood = int("mood"),
            energy = int("energy"),
            wanting = int("wanting"),
            irritation = int("irritation"),
            inertia = int("inertia"),
            prefilledCalm = (o["prefilled_calm"] as? JsonPrimitive)?.booleanOrNull ?: false,
            racing = int("racing"),
            racingObject = str("racing_object"),
            fog = int("fog"),
            slowStart = int("slow_start"),
            thermal = int("thermal"),
            dryness = int("dryness"),
            thirst = int("thirst"),
            heaviness = int("heaviness"),
            noteText = str("note_text").orEmpty(),
        )
        draft.takeUnless { it.isEmpty }
    }.getOrNull()
}

fun encodeFormDraft(draft: FormDraft): String = buildJsonObject {
    put("kind_id", draft.kindId)
    put("values", JsonObject(draft.values))
    put("texts", JsonObject(draft.texts.mapValues { JsonPrimitive(it.value) }))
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
        FormDraft(kindId, values, texts).takeUnless { it.isEmpty }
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

    override fun loadForm(kindId: String): FormDraft? =
        decodeFormDraft(prefs.getString("$KEY_FORM_PREFIX$kindId", null))

    override fun saveForm(draft: FormDraft) {
        val key = "$KEY_FORM_PREFIX${draft.kindId}"
        if (draft.isEmpty) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, encodeFormDraft(draft)).apply()
        }
    }

    override fun clearForm(kindId: String) {
        prefs.edit().remove("$KEY_FORM_PREFIX$kindId").apply()
    }

    companion object {
        const val PREFS_NAME = "unsaved_drafts"
        private const val KEY_TODAY = "today"
        private const val KEY_FORM_PREFIX = "form:"
    }
}
