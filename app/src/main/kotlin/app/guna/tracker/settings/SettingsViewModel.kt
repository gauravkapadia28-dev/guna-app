package app.guna.tracker.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull

data class SettingsState(val busy: Boolean = false, val message: String? = null)

/** The shortest passphrase he may set for a new export or backup key. */
const val MIN_PASSPHRASE_LENGTH = 8

private val SECTIONS = listOf(
    "medicines" to "Medicines",
    "phase_history" to "Phase history",
    "dishes" to "Dishes",
)

/**
 * The two ways data crosses the phone's edge (ADR-001 sections 4 and 6). Both start from a
 * file he picks; neither the picked pack nor the passphrase is kept.
 */
class SettingsViewModel(
    private val engine: Engine,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val mutableState = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = mutableState.asStateFlow()

    // Held in memory only, from typing it until the file is written.
    private var passphrase: String? = null

    /** Imports the pack that [read] gives. */
    fun importPack(read: suspend () -> ByteArray) {
        if (state.value.busy) return
        mutableState.value = SettingsState(busy = true, message = "Importing...")
        viewModelScope.launch {
            mutableState.value = SettingsState(message = importMessage(read))
        }
    }

    /** True if the two entries make a usable passphrase, so a save location may be asked for. */
    fun preparePassphrase(first: String, second: String): Boolean {
        val problem = when {
            state.value.busy -> return false
            first.isEmpty() -> "Enter a passphrase."
            first.length < MIN_PASSPHRASE_LENGTH -> "Use at least $MIN_PASSPHRASE_LENGTH characters."
            first != second -> "The two passphrases differ."
            else -> null
        }
        passphrase = first.takeIf { problem == null }
        mutableState.value = SettingsState(message = problem)
        return problem == null
    }

    /** He left the picker without choosing a place. */
    fun cancelExport() {
        passphrase = null
        mutableState.value = SettingsState(message = "Nothing was exported.")
    }

    /**
     * Writes the encrypted export through [write]. If anything fails, [discard] removes the
     * file the picker created.
     */
    fun export(write: suspend (ByteArray) -> Unit, discard: suspend () -> Unit) {
        val secret = passphrase
        passphrase = null
        mutableState.value = SettingsState(busy = true, message = "Exporting...")
        viewModelScope.launch {
            // Leaving the screen must not leave half a file behind.
            withContext(NonCancellable) {
                val failure = exportFailure(secret, write)
                if (failure != null) runCatching { discard() }
                mutableState.value = SettingsState(message = failure ?: "Exported.")
            }
        }
    }

    private suspend fun exportFailure(secret: String?, write: suspend (ByteArray) -> Unit): String? {
        if (secret == null) return "Nothing was exported. Enter the passphrase again."
        return try {
            when (val answer = engine.call("export.dump")) {
                is EngineResult.Err -> "Nothing was exported: ${answer.message}"
                is EngineResult.Ok -> {
                    val blob = withContext(background) {
                        ExportCrypto.encrypt(answer.result.toString().encodeToByteArray(), secret)
                    }
                    write(blob)
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Nothing was exported: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun importMessage(read: suspend () -> ByteArray): String {
        val pack = try {
            val bytes = read()
            withContext(background) {
                val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
                Json.parseToJsonElement(text) as? JsonObject
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return "Not imported: the file could not be read as a JSON object."
        return when (val answer = engine.call("pack.import", buildJsonObject { put("pack", pack) })) {
            // The engine's message starts with the path of the first bad field.
            is EngineResult.Err -> "Not imported: ${answer.message}"
            is EngineResult.Ok -> counts(answer.result as? JsonObject)
        }
    }

    private fun counts(result: JsonObject?): String {
        val sections = result?.get("by_section") as? JsonObject
        val lines = SECTIONS.map { (key, label) ->
            "$label: ${describe(sections?.get(key) as? JsonObject)}"
        }
        return (listOf("Imported: ${describe(result)}") + lines).joinToString("\n")
    }

    private fun describe(counts: JsonObject?): String =
        listOf("added", "updated", "unchanged").joinToString(", ") {
            "${(counts?.get(it) as? JsonPrimitive)?.intOrNull ?: "?"} $it"
        }
}
