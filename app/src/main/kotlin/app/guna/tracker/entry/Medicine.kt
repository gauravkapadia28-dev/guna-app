package app.guna.tracker.entry

import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val MEDICINE_KIND = "medicine_dose"

/**
 * A medicine of the personal pack, as far as logging a dose needs it. The app only records what
 * was taken; it never suggests changing, skipping or retiming a medicine (gate G3).
 */
data class Medicine(val id: String, val name: String, val amount: String?, val unit: String?)

/** Reads a `pack.medicines` result, or null if it isn't one. Amount and unit are the first dose's. */
fun parseMedicines(result: JsonElement): List<Medicine>? {
    val items = (result as? JsonObject)?.get("items") as? JsonArray ?: return null
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val id = item.string("id") ?: return@mapNotNull null
        val dose = (item["doses"] as? JsonArray)?.firstOrNull() as? JsonObject
        Medicine(
            id = id,
            name = item.string("name") ?: id,
            amount = (dose?.get("amount") as? JsonPrimitive)?.content,
            unit = dose?.string("unit"),
        )
    }
}

/** The form after picking [medicine]; picking the chosen one again keeps what was typed. */
fun FormInput.withMedicine(medicine: Medicine): FormInput =
    if (texts["medicine_id"] == medicine.id) {
        this
    } else {
        withText("medicine_id", medicine.id)
            .withText("amount", medicine.amount.orEmpty())
            .withText("unit", medicine.unit.orEmpty())
            .withValue("taken", null)
            .withValue("skip_reason", null)
    }
