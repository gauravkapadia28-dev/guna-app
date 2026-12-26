package app.guna.tracker.guide

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class GuideState(
    val loading: Boolean = true,
    val pages: List<GuidePage> = emptyList(),
    val intentWords: Map<String, Set<String>> = emptyMap(),
    val query: String = "",
    val results: List<GuidePage> = emptyList(),
    val selected: GuidePage? = null,
    val error: String? = null,
)

/** Searchable bundled offline guide. Reads only `guide.list`; no remote help or AI. */
class GuideViewModel(
    private val engine: Engine,
    private val initialPageId: String? = null,
    private val ready: suspend () -> Boolean = { true },
) : ViewModel() {
    private val mutableState = MutableStateFlow(GuideState())
    val state: StateFlow<GuideState> = mutableState.asStateFlow()
    private var data = GuideData(emptyList(), emptyMap())

    init {
        viewModelScope.launch {
            if (!ready()) return@launch
            val answer = engine.call("guide.list")
            when (answer) {
                is EngineResult.Err -> mutableState.value = GuideState(
                    loading = false,
                    error = "The bundled guide could not be read: ${answer.message}",
                )
                is EngineResult.Ok -> {
                    val loaded = parseGuide(answer.result)
                    if (loaded == null) {
                        mutableState.value = GuideState(
                            loading = false, error = "The bundled guide could not be read",
                        )
                    } else {
                        data = loaded
                        val selected = initialPageId?.let { id -> loaded.pages.firstOrNull { it.id == id } }
                        mutableState.value = GuideState(
                            loading = false,
                            pages = loaded.pages,
                            intentWords = loaded.intentWords,
                            results = loaded.pages,
                            selected = selected,
                        )
                    }
                }
            }
        }
    }

    fun setQuery(query: String) {
        val results = searchGuide(data, query)
        mutableState.value = mutableState.value.copy(query = query, results = results, selected = null)
    }

    fun select(pageId: String?) {
        val page = pageId?.let { id -> data.pages.firstOrNull { it.id == id } }
        mutableState.value = mutableState.value.copy(selected = page)
    }

    fun backToList() {
        mutableState.value = mutableState.value.copy(selected = null)
    }
}
