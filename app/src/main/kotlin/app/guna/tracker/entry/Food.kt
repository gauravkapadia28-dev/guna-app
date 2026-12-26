package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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

/** The first item string of a food entry, for opening its variation comparison. */
fun firstFoodItem(entry: EntryVersion): String? =
    (entry.payload["items"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
        .firstOrNull()

// -- Per-occurrence variations (G-MIG-3, W2-3) --------------------------------------------

const val PUNGENCY_DIMENSION = "pungency"
const val VARIATION_USUAL = "usual"
const val VARIATION_LESS = "less"
const val VARIATION_MORE = "more"
const val VARIATION_SPICY = "spicy"

/** Relative spiciness comparisons versus what is usual for this dish or meal. */
val VARIATION_COMPARISON_OPTIONS: List<Pair<String, String>> = listOf(
    VARIATION_LESS to "Less spicy",
    VARIATION_USUAL to "Usual spice",
    VARIATION_MORE to "More spicy",
)

/** Distinct absolute spiciness option (independent of comparison to usual). */
val VARIATION_ABSOLUTE_OPTIONS: List<Pair<String, String>> = listOf(
    VARIATION_SPICY to "Spicy",
)

/** All pungency labels offered beside each dish and for the whole meal. */
val VARIATION_OPTIONS: List<Pair<String, String>> =
    VARIATION_COMPARISON_OPTIONS + VARIATION_ABSOLUTE_OPTIONS

/** One observation for this meal only: a comparison to the user's expectation, or "spicy". */
data class FoodVariation(
    val itemKey: String?,
    val comparison: String? = null,
    val absolute: String? = null,
) {
    val category: String get() = comparison ?: absolute.orEmpty()
    val isMealScope: Boolean get() = itemKey == null

    /** The words shown after the item or "Whole meal". */
    val phrase: String
        get() = when (comparison) {
            VARIATION_LESS -> "less spicy than usual"
            VARIATION_USUAL -> "usual"
            VARIATION_MORE -> "spicier than usual"
            else -> if (absolute == VARIATION_SPICY) "spicy" else ""
        }
}

/** True when a food payload carries an unsupported future `variations.version` (A1-1). */
fun hasUnsupportedVariations(input: FormInput): Boolean {
    val raw = input.values["variations"] as? JsonObject ?: return false
    val version = (raw["version"] as? JsonPrimitive)?.content?.toIntOrNull()
    return version != 1
}

/** The meal-local item keys held on [input], in item order. */
fun foodItemKeys(input: FormInput): List<String> =
    (input.values["item_keys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }

/** The readable observations held on [input]; malformed entries are ignored. */
fun foodVariations(input: FormInput): List<FoodVariation> {
    val raw = input.values["variations"] as? JsonObject ?: return emptyList()
    if ((raw["version"] as? JsonPrimitive)?.content?.toIntOrNull() != 1) return emptyList()
    val keys = foodItemKeys(input).toSet()
    return (raw["observations"] as? JsonArray).orEmpty().mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        if (obj.string("dimension") != PUNGENCY_DIMENSION) return@mapNotNull null
        val scope = obj.string("scope")
        val comparison = obj.string("comparison")
        val absolute = obj.string("absolute")
        if ((comparison == null) == (absolute == null)) return@mapNotNull null
        if (comparison != null && comparison !in setOf(VARIATION_LESS, VARIATION_USUAL, VARIATION_MORE)) {
            return@mapNotNull null
        }
        if (absolute != null && absolute != VARIATION_SPICY) return@mapNotNull null
        val key = if (scope == "item") obj.string("item_key") else null
        if (scope == "item" && (key == null || key !in keys)) return@mapNotNull null
        if (scope == "meal" && obj.string("item_key") != null) return@mapNotNull null
        if (scope != "item" && scope != "meal") return@mapNotNull null
        FoodVariation(key, comparison, absolute)
    }
}

/** The observation for [key] (null = whole meal), if any. */
fun foodVariationFor(input: FormInput, key: String?): FoodVariation? =
    foodVariations(input).firstOrNull { it.itemKey == key }

/** Plain-language lines such as `Stew · spicier than usual` for review, history and edit. */
fun variationLines(
    items: List<String>,
    keys: List<String>,
    variations: List<FoodVariation>,
): List<String> {
    val byKey = keys.withIndex().associate { (i, key) -> key to items.getOrNull(i) }
    return variations.mapNotNull { obs ->
        val phrase = obs.phrase.ifEmpty { return@mapNotNull null }
        if (obs.isMealScope) {
            "Whole meal · $phrase"
        } else {
            val name = byKey[obs.itemKey]?.trim()?.takeIf { it.isNotEmpty() } ?: "Item"
            "$name · $phrase"
        }
    }
}

/** Plain-language variations read directly from a stored payload, for history and review. */
fun variationLines(payload: JsonObject): List<String> {
    val items = (payload["items"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
    val keys = (payload["item_keys"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content }
    return variationLines(items, keys, foodVariations(FormInput(values = payload)))
}

/** A fresh unique key after the keys already used. */
fun nextItemKey(used: Collection<String>): String {
    val taken = used.toSet()
    var n = used.size + 1
    while ("K$n" in taken) n++
    return "K$n"
}

private val KEY_PATTERN = Regex("^[A-Za-z0-9_-]{1,24}$")

private fun keysAligned(keys: List<String>, itemCount: Int): Boolean =
    keys.size == itemCount && keys.all { KEY_PATTERN.matches(it) } && keys.toSet().size == keys.size

private fun inputWithKeys(input: FormInput, keys: List<String>): FormInput =
    input.withValue("item_keys", JsonArray(keys.map { JsonPrimitive(it) }))

private fun withVariationsJson(input: FormInput, variations: List<FoodVariation>): FormInput {
    if (variations.isEmpty()) return input.withValue("variations", null)
    val observations = variations.map { obs ->
        buildJsonObject {
            if (obs.itemKey != null) put("item_key", obs.itemKey)
            put("dimension", PUNGENCY_DIMENSION)
            if (obs.comparison != null) put("comparison", obs.comparison)
            if (obs.absolute != null) put("absolute", obs.absolute)
            put("scope", if (obs.itemKey == null) "meal" else "item")
        }
    }
    return input.withValue(
        "variations",
        buildJsonObject {
            put("version", 1)
            put("observations", JsonArray(observations))
        },
    )
}

private fun generateKeys(count: Int): List<String> = (1..count).map { "K$it" }

private val FOOD_ITEM_SPLIT = Regex("[,\\r\\n]+")

/**
 * True when trimmed [raw] contains a comma or newline that could mean either multiple items
 * or punctuation inside a single dish name.
 */
fun hasAmbiguousFoodSeparator(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.contains(',') || trimmed.contains('\n') || trimmed.contains('\r')
}

/**
 * Shared ordered food-item parser for Form and Recap.
 *
 * - When [keepAsOne] is true, returns `[raw.trim()]` (if non-blank), preserving commas/newlines
 *   inside a single dish name.
 * - When [keepAsOne] is false, splits on `,`, `\r\n`, `\n`, and `\r`, trims outer whitespace
 *   only, drops empty segments, and preserves Unicode, case, internal punctuation, order, and
 *   duplicate servings (`"A, B\nB"` -> `["A", "B", "B"]`).
 */
fun parseFoodItems(raw: String, keepAsOne: Boolean = false): List<String> {
    if (keepAsOne) {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
    }
    return raw.split(FOOD_ITEM_SPLIT)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

/** Appends [name] to the meal's items, giving it a fresh key when keys are already in use. */
fun addFoodItem(input: FormInput, name: String): FormInput {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return input
    val items = input.list("items") + trimmed
    val oldKeys = foodItemKeys(input)
    val keys = when {
        oldKeys.isEmpty() && input.values["variations"] == null -> emptyList()
        keysAligned(oldKeys, items.size - 1) -> oldKeys + nextItemKey(oldKeys)
        else -> generateKeys(items.size)
    }
    val next = input.withValue("items", JsonArray(items.map { JsonPrimitive(it) }))
        .withText("items", "")
    return if (keys.isEmpty()) next else inputWithKeys(next, keys)
}

/**
 * Parses [raw] using [parseFoodItems] and appends each item once, clearing pending `"items"`
 * text so IME Done or Add never appends twice.
 */
fun addFoodItems(input: FormInput, raw: String, keepAsOne: Boolean = false): FormInput {
    val parsed = parseFoodItems(raw, keepAsOne = keepAsOne)
    if (parsed.isEmpty()) return input.withText("items", "")
    var next = input
    for (item in parsed) {
        next = addFoodItem(next, item)
    }
    return next.withText("items", "")
}

/**
 * Moves the item at [fromIndex] to [toIndex], keeping each serving's own `item_key` and
 * observation attached even when item names repeat (`["B", "B"]`).
 */
fun moveFoodItem(input: FormInput, fromIndex: Int, toIndex: Int): FormInput {
    val items = input.list("items")
    if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
        return input
    }
    val nextItems = items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    val next = input.withValue("items", JsonArray(nextItems.map { JsonPrimitive(it) }))
    val oldKeys = foodItemKeys(input)
    if (!keysAligned(oldKeys, items.size)) return next
    val nextKeys = oldKeys.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    return inputWithKeys(next, nextKeys)
}

/** Duplicates the item at [index] with a fresh key and blank observation (A2/A3-1). */
fun duplicateFoodItem(input: FormInput, index: Int): FormInput {
    val items = input.list("items")
    if (index !in items.indices) return input
    val name = items[index]
    val nextItems = items.toMutableList().apply { add(index + 1, name) }
    val oldKeys = foodItemKeys(input)
    val next = input.withValue("items", JsonArray(nextItems.map { JsonPrimitive(it) }))
    val keys = when {
        oldKeys.isEmpty() && input.values["variations"] == null -> emptyList()
        keysAligned(oldKeys, items.size) -> oldKeys.toMutableList().apply {
            add(index + 1, nextItemKey(oldKeys))
        }
        else -> generateKeys(nextItems.size)
    }
    return if (keys.isEmpty()) next else inputWithKeys(next, keys)
}

/** Reinserts a removed dish name at [index] (clamped) for inline undo recovery (A2/A3-1). */
fun insertFoodItem(input: FormInput, index: Int, name: String): FormInput {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return input
    val items = input.list("items")
    val at = index.coerceIn(0, items.size)
    val nextItems = items.toMutableList().apply { add(at, trimmed) }
    val oldKeys = foodItemKeys(input)
    val next = input.withValue("items", JsonArray(nextItems.map { JsonPrimitive(it) }))
    val keys = when {
        oldKeys.isEmpty() && input.values["variations"] == null -> emptyList()
        keysAligned(oldKeys, items.size) -> oldKeys.toMutableList().apply {
            add(at, nextItemKey(oldKeys))
        }
        else -> generateKeys(nextItems.size)
    }
    return if (keys.isEmpty()) next else inputWithKeys(next, keys)
}

/**
 * Removes the item at [index]. Its own key and observations go; other items keep theirs.
 * Replacing a dish is a removal plus an addition, so its observations are cleared.
 */
fun removeFoodItem(input: FormInput, index: Int): FormInput {
    val items = input.list("items")
    if (index !in items.indices) return input
    val remaining = items.filterIndexed { i, _ -> i != index }
    if (remaining.isEmpty()) {
        return input
            .withValue("items", null)
            .withValue("item_keys", null)
            .withValue("variations", null)
    }
    val next = input.withValue("items", JsonArray(remaining.map { JsonPrimitive(it) }))
    val oldKeys = foodItemKeys(input)
    if (!keysAligned(oldKeys, items.size)) {
        return next.withValue("item_keys", null).withValue("variations", null)
    }
    val keys = oldKeys.filterIndexed { i, _ -> i != index }
    val keptKeys = keys.toSet()
    val variations = foodVariations(input).filter { obs -> obs.itemKey == null || obs.itemKey in keptKeys }
    val withKeys = inputWithKeys(next, keys)
    return withVariationsJson(withKeys, variations)
}

/**
 * Sets (or clears) the [variation] for [key] (null = whole meal). Selecting another option
 * replaces the same key's observation; everything else stays untouched.
 */
fun setFoodVariation(input: FormInput, key: String?, variation: FoodVariation?): FormInput {
    val items = input.list("items")
    if (items.isEmpty()) return input
    var keys = foodItemKeys(input)
    if (!keysAligned(keys, items.size)) keys = generateKeys(items.size)
    if (key != null && key !in keys) return input
    val current = foodVariations(input).filterNot { it.itemKey == key }
    val next = if (variation == null) current else current + variation.copy(itemKey = key)
    return withVariationsJson(inputWithKeys(input, keys), next)
}

/**
 * The `item_keys` and `variations` fields for the saved food payload. Keys are emitted only
 * when observations exist or an edit already carries them, so legacy and plain meals stay
 * byte-for-byte as before. A pending typed item gets a key aligned with the others.
 */
fun foodManagedPayload(
    input: FormInput,
    finalItems: List<String>,
    pendingText: Boolean,
): Map<String, kotlinx.serialization.json.JsonElement> {
    // Preserve unsupported future variation versions verbatim (read-only) rather than dropping.
    if (hasUnsupportedVariations(input)) {
        return buildMap {
            input.values["item_keys"]?.let { put("item_keys", it) }
            input.values["variations"]?.let { put("variations", it) }
        }
    }
    val storedKeys = foodItemKeys(input)
    val variations = foodVariations(input)
    val hadKeys = input.values.containsKey("item_keys")
    if (variations.isEmpty() && !hadKeys) return emptyMap()
    val committedItems = input.list("items")
    val keys = when {
        keysAligned(storedKeys, committedItems.size) && storedKeys.size == finalItems.size -> storedKeys
        keysAligned(storedKeys, committedItems.size) && pendingText && finalItems.size > committedItems.size -> {
            val extra = finalItems.size - committedItems.size
            var used = storedKeys
            val added = mutableListOf<String>()
            repeat(extra) {
                val key = nextItemKey(used)
                added += key
                used = used + key
            }
            storedKeys + added
        }
        else -> generateKeys(finalItems.size)
    }
    val result = mutableMapOf<String, kotlinx.serialization.json.JsonElement>(
        "item_keys" to JsonArray(keys.map { JsonPrimitive(it) }),
    )
    val valid = variations.filter { obs -> obs.itemKey == null || obs.itemKey in keys }
    if (valid.isNotEmpty()) {
        val withVariations = withVariationsJson(FormInput(values = mapOf("item_keys" to result.getValue("item_keys"))), valid)
        withVariations.values["variations"]?.let { result["variations"] = it }
    }
    return result
}
