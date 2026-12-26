package app.guna.tracker.entry

import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** The field types of the entry-kinds catalogue. [OTHER] values are kept but not editable. */
enum class FieldType { INT, NUMBER, BOOL, ENUM, ENUM_LIST, STRING, STRING_LIST, SET_LIST, OTHER }

/** The widest int range still shown as one segment per value. */
const val MAX_SEGMENTS = 9

data class FieldSpec(
    val name: String,
    val type: FieldType,
    val required: Boolean,
    val min: Double? = null,
    val max: Double? = null,
    val values: List<String> = emptyList(),
    val help: String? = null,
    /** The kinds an `entry_ref` field may point at; empty when it takes any (or is no reference). */
    val refKinds: List<String> = emptyList(),
) {
    /** True for an int small enough to pick by segment; other numbers are typed. */
    val segmented: Boolean
        get() = type == FieldType.INT && min != null && max != null && max - min < MAX_SEGMENTS

    /** True if the form keeps this field's input as typed text. */
    val typed: Boolean
        get() = type == FieldType.STRING || type == FieldType.NUMBER ||
            (type == FieldType.INT && !segmented)
}

data class KindSpec(
    val id: String,
    val label: String,
    val minFields: Int,
    val fields: List<FieldSpec>,
    /** True if he can enter this kind as a from–to interval. */
    val interval: Boolean = false,
    /** The span modes it takes (`holds`, `typical`); empty when it takes no spans (ADR-008 §2). */
    val spanModes: List<String> = emptyList(),
    /** The field whose unit a `typical` span's low and high are in, or null for none. */
    val spanAmountField: String? = null,
    /** The required fields an entry of his own may leave out when he doesn't know them. */
    val manualOptional: Set<String> = emptySet(),
    /** How many fields an entry of his own needs at least. */
    val manualMinFields: Int = 0,
) {
    /** The kind as it applies to his own entries; drafts and other sources stay strict. */
    fun forManual(): KindSpec = copy(
        minFields = maxOf(minFields, manualMinFields),
        fields = fields.map { if (it.name in manualOptional) it.copy(required = false) else it },
    )
}

/** Reads a `kinds.list` result, or null if it isn't one. */
fun parseKinds(result: JsonElement): List<KindSpec>? {
    val kinds = (result as? JsonObject)?.get("kinds") as? JsonArray ?: return null
    return kinds.mapNotNull { element ->
        val kind = element as? JsonObject ?: return@mapNotNull null
        val id = kind.string("id") ?: return@mapNotNull null
        val manual = kind["manual"] as? JsonObject
        KindSpec(
            id = id,
            label = kind.string("label") ?: id,
            minFields = kind.number("min_fields")?.toInt() ?: 0,
            fields = (kind["fields"] as? JsonArray).orEmpty().mapNotNull { parseField(it) },
            interval = (kind["interval"] as? JsonPrimitive)?.booleanOrNull ?: false,
            spanModes = (kind["span_modes"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content },
            spanAmountField = kind.string("span_amount_field"),
            manualOptional = (manual?.get("optional") as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
            manualMinFields = manual?.number("min_fields")?.toInt() ?: 0,
        )
    }
}

private fun parseField(element: JsonElement): FieldSpec? {
    val field = element as? JsonObject ?: return null
    val name = field.string("name") ?: return null
    return FieldSpec(
        name = name,
        type = FieldType.entries.firstOrNull { it.name.lowercase() == field.string("type") }
            ?: FieldType.OTHER,
        required = (field["required"] as? JsonPrimitive)?.booleanOrNull ?: false,
        min = field.number("min"),
        max = field.number("max"),
        values = (field["values"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content },
        help = field.string("help"),
        refKinds = (field["ref_kinds"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content },
    )
}

private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

/** `not_yet` becomes `Not yet`. */
fun humanise(id: String): String = id.replace('_', ' ').replaceFirstChar { it.uppercase() }
