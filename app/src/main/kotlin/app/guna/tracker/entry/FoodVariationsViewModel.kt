package app.guna.tracker.entry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One comparison group (less, usual, more, spicy) for a dish, with descriptive counts only. */
data class VariationGroup(
    val category: String,
    val label: String,
    val meals: Int,
    val answered: Int,
    val missingFollowUp: Int,
    val heavy: Int,
    val effects: Map<String, Int>,
    val entryIds: List<String>,
) {
    /** Honest one-line summary with answered denominators and missing follow-ups kept apart. */
    fun describe(): String {
        val follow = if (answered == 0) {
            "no follow-ups yet"
        } else {
            "$answered with a follow-up ($heavy recorded heavy)"
        }
        return "$label: $meals meal(s); $follow; $missingFollowUp missing follow-up(s)"
    }
}

data class DishVariations(
    val dish: String,
    val labelledMeals: Int,
    val sparse: Boolean,
    val groups: List<VariationGroup>,
)

data class UnclearLinkUi(val entryId: String, val reason: String)

data class FoodVariationsState(
    val loading: Boolean = true,
    val dish: String? = null,
    val dishes: List<DishVariations> = emptyList(),
    val mixedMeals: List<String> = emptyList(),
    val conflicting: List<String> = emptyList(),
    val unclearLinks: List<UnclearLinkUi> = emptyList(),
    val note: String = "",
    val mealLabels: Map<String, String> = emptyMap(),
    val error: String? = null,
)

private val CATEGORY_LABELS = mapOf(
    "less" to "less spicy than usual",
    "usual" to "usual",
    "more" to "spicier than usual",
    "spicy" to "spicy",
)

private fun categoryLabel(category: String): String = CATEGORY_LABELS[category] ?: category

/** Descriptive count-only comparison of meals by dish and pungency, with linked after-meal effects. */
class FoodVariationsViewModel(
    private val engine: Engine,
    private val dish: String? = null,
    private val ready: suspend () -> Boolean = { true },
) : ViewModel() {
    private val mutableState = MutableStateFlow(FoodVariationsState(dish = dish))
    val state: StateFlow<FoodVariationsState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            if (!ready()) return@launch
            mutableState.value = load()
        }
    }

    private suspend fun load(): FoodVariationsState {
        val args = buildJsonObject { dish?.let { put("dish", it) } }
        val summary = when (val answer = engine.call("food.variation_summary", args)) {
            is EngineResult.Err -> return FoodVariationsState(
                loading = false, dish = dish, error = answer.message,
            )
            is EngineResult.Ok -> answer.result as? JsonObject
                ?: return FoodVariationsState(
                    loading = false, dish = dish, error = "The summary could not be read",
                )
        }
        val dishes = (summary["dishes"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj.string("dish") ?: return@mapNotNull null
            val groups = (obj["comparisons"] as? JsonArray).orEmpty().mapNotNull { raw ->
                val group = raw as? JsonObject ?: return@mapNotNull null
                val category = group.string("category") ?: return@mapNotNull null
                VariationGroup(
                    category = category,
                    label = categoryLabel(category),
                    meals = group.int("meals"),
                    answered = group.int("answered"),
                    missingFollowUp = group.int("missing_follow_up"),
                    heavy = group.int("heavy"),
                    effects = (group["effects"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                        val n = (v as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                        k to n
                    }.toMap(),
                    entryIds = (group["entry_ids"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.content },
                )
            }.filter { it.meals > 0 }
            DishVariations(
                dish = name,
                labelledMeals = obj.int("labelled_meals"),
                sparse = (obj["sparse"] as? JsonPrimitive)?.content == "true",
                groups = groups,
            )
        }
        val mixedIds = summary["mixed_meals"].textList("entry_id")
        val conflictIds = summary["conflicting"].textList("entry_id")
        val unclear = (summary["unclear_links"] as? JsonArray).orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.string("entry_id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            UnclearLinkUi(id, obj.string("reason") ?: "unknown")
        }
        val ids = (dishes.flatMap { d -> d.groups.flatMap { it.entryIds } } + mixedIds + conflictIds).toSet()
        return FoodVariationsState(
            loading = false,
            dish = summary.string("dish") ?: dish,
            dishes = dishes,
            mixedMeals = mixedIds,
            conflicting = conflictIds,
            unclearLinks = unclear,
            note = summary.string("note").orEmpty(),
            mealLabels = mealLabels(ids),
        )
    }

    private suspend fun mealLabels(ids: Set<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val args = buildJsonObject {
            put("kind", FOOD_KIND)
            put("exclude_passive", true)
            put("include_date_only", true)
        }
        val meals = (engine.call("store.current", args) as? EngineResult.Ok)
            ?.let { parseEntries(it.result, "entries") }
            .orEmpty()
            .filter { it.entryId in ids }
        return meals.associate { it.entryId to describeMeal(it) }
    }
}

private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0

/** Reads entry ids from a list of objects in a summary section. */
private fun JsonElement?.textList(key: String): List<String> =
    (this as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.string(key)?.takeIf { it.isNotBlank() }
    }
