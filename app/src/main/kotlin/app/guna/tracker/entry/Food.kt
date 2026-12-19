package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val FOOD_KIND = "food"
const val FOOD_AFTER_KIND = "food_after"

/** The most suggestions shown under the items field. */
const val MAX_SUGGESTIONS = 8

/** The capture levels of the design's Food tab; each adds its [fields] to the one before. */
enum class FoodLevel(val fields: Set<String>) {
    MINIMAL(setOf("items", "portion")),
    STANDARD(setOf("hunger_before", "previous_digested")),
    FULL(
        setOf(
            "temperature",
            "processing",
            "ingredient_tags",
            "eaten_with",
            "amount",
            "since_last_meal",
            "place",
            "company",
            "liking",
        ),
    ),
}

/** Remembers the level last chosen. */
interface LevelStore {
    fun load(): FoodLevel
    fun save(level: FoodLevel)
}

class MemoryLevelStore(private var level: FoodLevel = FoodLevel.MINIMAL) : LevelStore {
    override fun load() = level

    override fun save(level: FoodLevel) {
        this.level = level
    }
}

/** Fields the food form owns itself rather than showing as generic inputs (G-MIG-3). */
val FOOD_MANAGED_FIELDS = setOf("item_keys", "variations")

/** The fields to show at [level]; a field that already has an answer is never hidden. */
fun foodFields(kind: KindSpec, level: FoodLevel, input: FormInput): List<FieldSpec> {
    val asked = FoodLevel.entries.take(level.ordinal + 1).flatMap { it.fields }.toSet()
    return kind.fields.filter {
        it.name !in FOOD_MANAGED_FIELDS &&
            (it.name in asked || it.name in input.values || !input.texts[it.name].isNullOrBlank())
    }
}

/** Items from [all] that match what is typed and aren't picked yet. */
fun suggestions(all: List<String>, picked: List<String>, typed: String): List<String> {
    val taken = picked.map { it.lowercase() }.toSet()
    val wanted = typed.trim()
    return all.filter { it.lowercase() !in taken && it.contains(wanted, ignoreCase = true) }
        .take(MAX_SUGGESTIONS)
}

/** A repeat-ready confirmed meal: items and portion only (no subjective/context/exception copy). */
data class RecentMeal(val items: List<String>, val portion: String, val count: Int)

/** Earlier items, most used first, then the pack's dishes. A failed call just suggests less. */
suspend fun loadFoodItems(engine: Engine): List<String> {
    suspend fun items(op: String): List<JsonElement> {
        val answer = engine.call(op) as? EngineResult.Ok ?: return emptyList()
        return ((answer.result as? JsonObject)?.get("items") as? JsonArray).orEmpty()
    }
    val recent = items("food.recent_items").mapNotNull { (it as? JsonPrimitive)?.content }
    val dishes = items("pack.dishes").mapNotNull { (it as? JsonObject)?.string("name") }
    return (recent + dishes).distinctBy { it.lowercase() }
}

/** Recent confirmed meals from `food.recent_meals`, keeping only items and portion. */
suspend fun loadRecentMeals(engine: Engine): List<RecentMeal> {
    val answer = engine.call("food.recent_meals") as? EngineResult.Ok ?: return emptyList()
    val rows = ((answer.result as? JsonObject)?.get("meals") as? JsonArray).orEmpty()
    return rows.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val items = (obj["items"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
        val portion = obj.string("portion") ?: return@mapNotNull null
        val count = ((obj["count"] as? JsonPrimitive)?.content?.toIntOrNull()) ?: 1
        if (items.isEmpty()) null else RecentMeal(items, portion, count)
    }
}

/** Applies a repeated meal cleanly: sets only `items` and `portion`, leaving all else blank. */
fun applyRecentMeal(meal: RecentMeal): FormInput = FormInput(
    values = mapOf(
        "items" to JsonArray(meal.items.map { JsonPrimitive(it) }),
        "portion" to JsonPrimitive(meal.portion),
    ),
)

/** What a new `food_after` form starts with: the meal it is about. */
fun aboutMeal(entryId: String) = FormInput(values = mapOf("meal" to JsonPrimitive(entryId)))

/** A meal in a few words: what was eaten, or when if that isn't known. */
fun describeMeal(meal: EntryVersion): String {
    val items = (meal.payload["items"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
    val what = items.joinToString(", ").ifEmpty { "meal" }
    return "$what (${describeOccurred(meal.occurred)})"
}
