package app.guna.tracker.claims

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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One rule on the falsification ledger, as the engine words it. */
data class Claim(
    val state: String,
    val text: String,
    val tier: String?,
    val n: Int?,
    val mapping: String?,
    val source: String?,
)

/** A heading and the claims under it. */
data class ClaimGroup(val heading: String, val claims: List<Claim>)

sealed interface ClaimsState {
    data object Loading : ClaimsState
    data object Empty : ClaimsState
    data class Shown(val groups: List<ClaimGroup>) : ClaimsState
    data class Failed(val message: String) : ClaimsState
}

const val NO_CLAIMS = "No claims yet. They appear after the monthly check."
const val OTHER_HEADING = "Other"

/** Known ledger states, in the order they are shown, with their headings. */
private val HEADINGS = listOf(
    "holding" to "Holding for you so far",
    "weakening" to "Weakening",
    "reversed" to "Reversed for you",
    "inconclusive" to "Inconclusive",
    "open" to "Still open",
)

private fun JsonObject.primitive(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** The claims in a `claims.list` answer; none if it doesn't have that shape. */
fun parseClaims(result: JsonElement): List<Claim> {
    val claims = (result as? JsonObject)?.get("claims") as? JsonArray ?: return emptyList()
    return claims.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val text = obj.primitive("text") ?: return@mapNotNull null
        Claim(
            state = obj.primitive("state") ?: "",
            text = text,
            tier = obj.primitive("tier"),
            n = (obj["n"] as? JsonPrimitive)?.intOrNull,
            mapping = obj.primitive("mapping"),
            source = obj.primitive("source"),
        )
    }
}

/** Claims under their state's heading, skipping empty groups; unknown states go last under "Other". */
fun groupClaims(claims: List<Claim>): List<ClaimGroup> {
    val known = HEADINGS.map { (state, heading) ->
        ClaimGroup(heading, claims.filter { it.state == state })
    }
    val other = claims.filter { claim -> HEADINGS.none { it.first == claim.state } }
    return (known + ClaimGroup(OTHER_HEADING, other)).filter { it.claims.isNotEmpty() }
}

/** The words for a claim's mapping; an unknown value is shown as it came. */
fun mappingWords(mapping: String?): String? = when (mapping) {
    null -> null
    "classical" -> "classical mapping"
    "ours" -> "our mapping"
    else -> mapping
}

/** The small line under a claim, such as "Tier B · n = 14 · our mapping". */
fun claimDetail(claim: Claim): String = listOfNotNull(
    claim.tier?.let { "Tier $it" },
    claim.n?.let { "n = $it" },
    mappingWords(claim.mapping),
).joinToString(" · ")

/** What the falsification ledger says, read when he opens the screen. */
class ClaimsViewModel(
    private val engine: Engine,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow<ClaimsState>(ClaimsState.Loading)
    val state: StateFlow<ClaimsState> = mutableState.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            if (!ready()) return@launch
            mutableState.value = when (val answer = engine.call("claims.list")) {
                is EngineResult.Ok -> claimsState(parseClaims(answer.result))
                is EngineResult.Err -> ClaimsState.Failed("Claims aren't available: ${answer.message}")
            }
        }
    }
}

fun claimsState(claims: List<Claim>): ClaimsState =
    if (claims.isEmpty()) ClaimsState.Empty else ClaimsState.Shown(groupClaims(claims))
