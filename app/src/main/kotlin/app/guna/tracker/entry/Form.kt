package app.guna.tracker.entry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What has been filled in. [values] holds picked values by field name; [texts] holds typed text,
 * including the not-yet-added item of a string list.
 */
data class FormInput(
    val values: Map<String, JsonElement> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
) {
    fun withValue(name: String, value: JsonElement?): FormInput =
        copy(values = if (value == null) values - name else values + (name to value))

    fun withText(name: String, text: String): FormInput = copy(texts = texts + (name to text))

    /** The strings picked so far for a list field. */
    fun list(name: String): List<String> =
        (values[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
}

/** A payload and what still stops it from being saved. */
data class PayloadCheck(
    val payload: JsonObject,
    val invalid: Map<String, String>,
    val missing: Set<String>,
    val tooFew: Boolean,
) {
    val ok: Boolean get() = invalid.isEmpty() && missing.isEmpty() && !tooFew
}

/** Builds the payload for [kind]; empty fields are left out. The engine checks it again. */
fun checkPayload(kind: KindSpec, input: FormInput): PayloadCheck {
    val payload = mutableMapOf<String, JsonElement>()
    val invalid = mutableMapOf<String, String>()
    val activeFields = if (kind.id == "substance") substanceFields(kind, input) else kind.fields
    for (field in activeFields) {
        val name = field.name
        if (kind.id == FOOD_KIND && name in FOOD_MANAGED_FIELDS) continue
        when {
            field.typed -> {
                val text = input.texts[name].orEmpty()
                if (text.isBlank()) continue
                if (field.type == FieldType.STRING) {
                    payload[name] = JsonPrimitive(text)
                } else {
                    val number = parseNumber(field, text.trim())
                    if (number == null) invalid[name] = numberProblem(field) else payload[name] = number
                }
            }
            field.type == FieldType.STRING_LIST -> {
                val existing = input.list(name)
                val pending = input.texts[name]?.trim()?.takeIf { it.isNotEmpty() }
                // Repeated identical servings are allowed; pending text is added exactly once.
                val items = if (pending != null) existing + pending else existing
                if (items.isNotEmpty()) payload[name] = JsonArray(items.map { JsonPrimitive(it) })
            }
            else -> {
                val value = input.values[name] ?: continue
                // Keep explicit known-empty arrays for `interval_list` (e.g. `wake_bouts: []`).
                if (value is JsonArray && value.isEmpty() && field.type != FieldType.OTHER) continue
                payload[name] = value
            }
        }
    }
    val missing = activeFields
        .filter { it.required && it.name !in payload && it.name !in invalid }
        .map { it.name }
        .toSet()
    if (kind.id == FOOD_KIND && "items" in payload) {
        val finalItems = (payload["items"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        val pending = !input.texts["items"].isNullOrBlank()
        payload += foodManagedPayload(input, finalItems, pending)
    }
    return PayloadCheck(JsonObject(payload), invalid, missing, payload.size < kind.minFields)
}

/** The form as it stands for an entry that already has [payload]. */
fun inputFrom(kind: KindSpec, payload: JsonObject): FormInput {
    var input = FormInput()
    for (field in kind.fields) {
        val value = payload[field.name] ?: continue
        input = if (field.typed && value is JsonPrimitive) {
            input.withText(field.name, value.content)
        } else {
            input.withValue(field.name, value)
        }
    }
    return input
}

private fun parseNumber(field: FieldSpec, text: String): JsonPrimitive? {
    val whole = text.toLongOrNull()
    val value = whole?.toDouble() ?: text.toDoubleOrNull() ?: return null
    if (field.type == FieldType.INT && whole == null) return null
    // Written this way round so that NaN is refused too.
    val inRange = value >= (field.min ?: -Double.MAX_VALUE) && value <= (field.max ?: Double.MAX_VALUE)
    if (!inRange) return null
    return if (whole != null) JsonPrimitive(whole) else JsonPrimitive(value)
}

private fun numberProblem(field: FieldSpec): String {
    val label = if (field.type == FieldType.INT) "a whole number" else "a number"
    val min = field.min?.let { plain(it) }
    val max = field.max?.let { plain(it) }
    return if (min != null && max != null) "Enter $label from $min to $max" else "Enter $label"
}

private fun plain(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

/** The substance fields that apply to the picked substance; the others are hidden. */
fun substanceFields(kind: KindSpec, input: FormInput): List<FieldSpec> {
    val picked = (input.values["substance"] as? JsonPrimitive)?.content
    return kind.fields.filter { field ->
        when (field.name) {
            "volume_ml", "abv_percent" -> picked == "alcohol"
            "form", "share" -> picked == "cannabis"
            else -> true
        }
    }
}
