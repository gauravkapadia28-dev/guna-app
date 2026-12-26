package app.guna.tracker.guide

import app.guna.tracker.engine.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One bundled offline guide page, as `guide.list` returns it. */
data class GuidePage(
    val id: String,
    val title: String,
    val intents: List<String>,
    val destination: String,
    val destinationLabel: String,
    val tapPath: List<String>,
    val minimumAnswers: String,
    val exampleKind: String,
    val examplePayload: String,
    val getsSaved: String,
    val staysUnknown: String,
    val howToRepair: String,
    val retention: String,
    val privacyNotes: String,
    val relatedFields: List<String>,
    val relatedPermissions: List<String>,
)

data class GuideData(
    val pages: List<GuidePage>,
    val intentWords: Map<String, Set<String>>,
)

private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }

/** Reads the bridge result of `guide.list`; null when it is not the expected shape. */
fun parseGuide(result: JsonElement): GuideData? {
    val root = result as? JsonObject ?: return null
    val pagesJson = root["pages"] as? JsonArray ?: return null
    val pages = pagesJson.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = obj.string("id") ?: return@mapNotNull null
        val title = obj.string("title") ?: return@mapNotNull null
        val example = obj["example"] as? JsonObject
        GuidePage(
            id = id,
            title = title,
            intents = obj.strings("intents"),
            destination = obj.string("destination").orEmpty(),
            destinationLabel = obj.string("destination_label").orEmpty(),
            tapPath = obj.strings("tap_path"),
            minimumAnswers = obj.string("minimum_answers").orEmpty(),
            exampleKind = example?.string("kind").orEmpty(),
            examplePayload = example?.get("payload")?.toString().orEmpty(),
            getsSaved = obj.string("gets_saved").orEmpty(),
            staysUnknown = obj.string("stays_unknown").orEmpty(),
            howToRepair = obj.string("how_to_repair").orEmpty(),
            retention = obj.string("retention").orEmpty(),
            privacyNotes = obj.string("privacy_notes").orEmpty(),
            relatedFields = obj.strings("related_fields"),
            relatedPermissions = obj.strings("related_permissions"),
        )
    }
    val intents = (root["intents"] as? JsonArray).orEmpty().mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = obj.string("id") ?: return@mapNotNull null
        id to obj.strings("words").map { it.lowercase() }.toSet()
    }.toMap()
    return GuideData(pages, intents)
}

private fun pageText(page: GuidePage): String = listOf(
    page.title, page.tapPath.joinToString(" "), page.minimumAnswers, page.getsSaved,
    page.staysUnknown, page.howToRepair, page.retention, page.privacyNotes, page.destinationLabel,
).joinToString(" ").lowercase()

/** The same local ranking as the engine: title, then intents, then body; no model or network. */
fun searchGuide(data: GuideData, query: String): List<GuidePage> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return data.pages
    val scored = data.pages.mapIndexedNotNull { index, page ->
        val title = page.title.lowercase()
        val intentTerms = page.intents.flatMap { data.intentWords[it].orEmpty() }.toSet()
        val body = pageText(page)
        var score = 0
        for (word in words) {
            if (word in title) score += 6
            if (intentTerms.any { it.contains(word) || word.contains(it) }) score += 4
            if (word in body) score += 1
        }
        if (score == 0) null else Triple(-score, index, page)
    }
    return scored.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
}
