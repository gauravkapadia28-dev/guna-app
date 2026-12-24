package app.guna.tracker.entry

/**
 * One row of the record picker. [kind] is the entry kind it opens; [note] marks an explanatory
 * row that can't be opened directly. [private] routes stay out of the plain list.
 */
data class RecordRoute(
    val kind: String,
    val label: String,
    val group: String,
    val aliases: List<String>,
    val private: Boolean = false,
    val note: String? = null,
)

/** Picker groups, in the order they are shown. */
private val GROUP_ORDER = listOf(
    "Eating and drinking",
    "Sleep and rest",
    "Feelings and body",
    "Movement and surroundings",
    "Practices",
    "Notes and reflections",
    "Other",
)

private val GROUP_OF = mapOf(
    "food" to "Eating and drinking",
    "substance" to "Eating and drinking",
    "sleep" to "Sleep and rest",
    "medicine_dose" to "Sleep and rest",
    "mood_moment" to "Feelings and body",
    "phase_rating" to "Feelings and body",
    "mind" to "Feelings and body",
    "low_signs" to "Feelings and body",
    "body_signs" to "Feelings and body",
    "bowel" to "Feelings and body",
    "cravings" to "Feelings and body",
    "libido" to "Feelings and body",
    "sexual_activity" to "Feelings and body",
    "laughing" to "Feelings and body",
    "effect_check" to "Feelings and body",
    "exercise" to "Movement and surroundings",
    "fresh_air" to "Movement and surroundings",
    "daylight" to "Movement and surroundings",
    "ac_fan" to "Movement and surroundings",
    "stay" to "Movement and surroundings",
    "season_mark" to "Movement and surroundings",
    "company" to "Movement and surroundings",
    "measure_log" to "Practices",
    "note" to "Notes and reflections",
    "hunch" to "Notes and reflections",
)

/** Kinds kept out of the plain picker list, the default shortcuts and Today so far. */
internal val PRIVATE_KINDS = setOf("libido", "sexual_activity")

/** Plain-word aliases the picker searches, by kind. Hand-written; no classifier. */
private val ALIASES = mapOf(
    "food" to listOf("i ate", "ate", "meal", "breakfast", "lunch", "dinner", "snack"),
    "substance" to listOf("coffee", "tea", "drink", "alcohol"),
    "sleep" to listOf("rested", "slept", "nap", "woke"),
    "medicine_dose" to listOf("medicine", "dose", "tablet", "took"),
    "mood_moment" to listOf("energy", "low", "tired", "feeling"),
    "phase_rating" to listOf("phase"),
    "mind" to listOf("restless", "calm"),
    "low_signs" to listOf("weak", "drained"),
    "body_signs" to listOf("body", "appetite", "skin"),
    "bowel" to listOf("gas", "stool", "poo", "tried", "constipated"),
    "cravings" to listOf("craving", "craved"),
    "laughing" to listOf("laughed", "laugh"),
    "effect_check" to listOf("felt different", "how strongly"),
    "exercise" to listOf("walked", "walk", "run", "gym", "yoga"),
    "fresh_air" to listOf("outside", "outdoors"),
    "ac_fan" to listOf("fan on", "air conditioning", "fan"),
    "daylight" to listOf("sun", "sunlight"),
    "stay" to listOf("away", "land"),
    "season_mark" to listOf("season"),
    "company" to listOf("wanted quiet", "people", "alone", "social"),
    "measure_log" to listOf("practice", "measure", "done", "skipped"),
    "note" to listOf("felt different", "write", "journal", "words"),
    "hunch" to listOf("guess", "idea", "suspect"),
)

/**
 * Routes for every tile the app offers, plus Hunch and two explanatory rows. An unknown kind
 * goes to "Other". Explanatory rows say how to reach their parent and can't be opened.
 */
fun recordRoutes(tiles: List<Tile>): List<RecordRoute> {
    val routes = tiles.map { tile ->
        RecordRoute(
            kind = tile.kind,
            label = tile.label,
            group = GROUP_OF[tile.kind] ?: "Other",
            aliases = ALIASES[tile.kind].orEmpty(),
            private = tile.kind in PRIVATE_KINDS,
        )
    } + RecordRoute("hunch", "Hunch", "Notes and reflections", ALIASES.getValue("hunch")) +
        RecordRoute(
            kind = "food_after",
            label = "After a meal",
            group = "Eating and drinking",
            aliases = listOf("after meal", "how did it sit"),
            note = "Open the meal, then choose How did it sit?",
        ) +
        RecordRoute(
            kind = "hunch_outcome",
            label = "Hunch outcome",
            group = "Notes and reflections",
            aliases = listOf("turned out"),
            note = "Open the hunch, then answer it.",
        )
    return routes.sortedBy { GROUP_ORDER.indexOf(it.group) }
}

/**
 * The routes matching [query]: trimmed and case-insensitive, on label, group and aliases. A match
 * is a substring either way, or a whole-word alias of three or more letters inside the query.
 * A blank query lists every route except private ones, unless [showPrivate]. A private route
 * matches only when its own name is typed in full, so a few letters never bring it up.
 */
fun filterRoutes(routes: List<RecordRoute>, query: String, showPrivate: Boolean = false): List<RecordRoute> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return routes.filter { !it.private || showPrivate }
    return routes.filter { route ->
        if (route.private && !showPrivate) return@filter namesInFull(route, needle)
        matchesName(route, needle) || route.group.lowercase().let { it.contains(needle) || needle.contains(it) }
    }
}

private fun matchesName(route: RecordRoute, needle: String): Boolean {
    val names = listOf(route.label.lowercase()) + route.aliases.map { it.lowercase() }
    return names.any { name ->
        name.contains(needle) || needle.contains(name) && name.length >= MIN_ALIAS_LETTERS && wholeWordIn(name, needle)
    }
}

private fun namesInFull(route: RecordRoute, needle: String): Boolean =
    (route.aliases + route.label).any { wholeWordIn(it.lowercase(), needle) }

/** True if [word] appears in [text] as whole words, so "gas" is not found in "gasket". */
private fun wholeWordIn(word: String, text: String): Boolean =
    Regex("(^|\\W)${Regex.escape(word)}(\\W|$)").containsMatchIn(text)

private const val MIN_ALIAS_LETTERS = 3
