package app.guna.tracker.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.settings.MIN_PASSPHRASE_LENGTH
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BackupState(
    val busy: Boolean = false,
    val message: String? = null,
    val hasKey: Boolean = false,
    val files: List<BackupFile> = emptyList(),
    /** The file whose passphrase is being asked for. */
    val asking: String? = null,
    /** An opened backup waiting for his yes. */
    val preview: Preview? = null,
)

/** The backup part of Settings. Every action starts with a tap of his. */
class BackupViewModel(
    private val manager: BackupManager,
    private val ready: suspend () -> Boolean,
) : ViewModel() {
    private val mutableState = MutableStateFlow(BackupState(busy = true))
    val state: StateFlow<BackupState> = mutableState.asStateFlow()

    init {
        run(null) { null }
    }

    /** Reads the folder again, for instance after he picked another one. */
    fun refresh() = run(null) { null }

    fun setPassphrase(first: String, second: String): Boolean {
        val problem = when {
            state.value.busy -> return false
            first.isEmpty() -> "Enter a passphrase."
            first.length < MIN_PASSPHRASE_LENGTH -> "Use at least $MIN_PASSPHRASE_LENGTH characters."
            first != second -> "The two passphrases differ."
            else -> null
        }
        if (problem != null) {
            mutableState.update { it.copy(message = problem) }
            return false
        }
        run("Setting the passphrase...") {
            manager.setPassphrase(first)
            "Passphrase set. Keep it safe: another phone needs it to restore."
        }
        return true
    }

    fun backUpNow() = run("Backing up...") {
        manager.backUp()
        "Backed up."
    }

    fun setKept(name: String, kept: Boolean) = run(null) {
        manager.setKept(name, kept)
        null
    }

    /** Opens a backup to show what it holds. */
    fun open(name: String, passphrase: String? = null) = run("Opening...") {
        when (val opened = manager.open(name, passphrase)) {
            Opened.NeedsPassphrase -> mutableState.update { it.copy(asking = name) }
            is Opened.Ready -> mutableState.update { it.copy(asking = null, preview = opened.preview) }
        }
        null
    }

    fun restore() {
        val preview = state.value.preview ?: return
        run("Restoring...") {
            mutableState.update { it.copy(preview = null) }
            manager.restore(preview)?.let { "Restored. $it" } ?: "Restored."
        }
    }

    fun cancelRestore() {
        if (state.value.busy) return
        manager.discard()
        mutableState.update { it.copy(asking = null, preview = null, message = "Nothing was replaced.") }
    }

    /** One action at a time. Leaving the screen does not cut a write or a restore in half. */
    private fun run(progress: String?, action: suspend () -> String?) {
        // The first load starts while the state still says busy.
        if (state.value.busy && progress != null) return
        mutableState.update { it.copy(busy = true, message = progress ?: it.message) }
        viewModelScope.launch {
            withContext(NonCancellable) {
                val message = attempt {
                    if (!ready()) throw BackupException("The engine is not running.")
                    action()
                }
                var hasKey = false
                var files = emptyList<BackupFile>()
                val listing = attempt {
                    hasKey = manager.hasKey()
                    files = manager.list()
                    null
                }
                mutableState.update {
                    it.copy(busy = false, message = message ?: listing, hasKey = hasKey, files = files)
                }
            }
        }
    }

    private suspend fun attempt(block: suspend () -> String?): String? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }
}
