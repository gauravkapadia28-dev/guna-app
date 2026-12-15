package app.guna.tracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guna.tracker.GunaApp
import app.guna.tracker.backup.BackupSection
import app.guna.tracker.backup.BackupViewModel
import app.guna.tracker.calendar.CalendarScreen
import app.guna.tracker.calendar.CalendarViewModel
import app.guna.tracker.analysis.ForecastSection
import app.guna.tracker.analysis.ForecastViewModel
import app.guna.tracker.claims.ClaimsScreen
import app.guna.tracker.claims.ClaimsViewModel
import app.guna.tracker.comparison.ComparisonDetailScreen
import app.guna.tracker.comparison.ComparisonDetailViewModel
import app.guna.tracker.comparison.ComparisonSetupScreen
import app.guna.tracker.comparison.ComparisonSetupViewModel
import app.guna.tracker.comparison.ComparisonsScreen
import app.guna.tracker.comparison.ComparisonsViewModel
import app.guna.tracker.debug.DebugScreen
import app.guna.tracker.engine.StartupState
import app.guna.tracker.entry.DetailViewModel
import app.guna.tracker.entry.DraftsViewModel
import app.guna.tracker.entry.EFFECT_CHECK_KIND
import app.guna.tracker.entry.FOOD_AFTER_KIND
import app.guna.tracker.entry.FormInput
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.HomeViewModel
import app.guna.tracker.entry.RecapViewModel
import app.guna.tracker.entry.aboutExposure
import app.guna.tracker.entry.aboutMeal
import app.guna.tracker.health.HealthConnectCheckScreen
import app.guna.tracker.health.HealthPermissionsScreen
import app.guna.tracker.hunch.HunchFormScreen
import app.guna.tracker.hunch.HunchFormViewModel
import app.guna.tracker.hunch.HunchResultsScreen
import app.guna.tracker.hunch.HunchResultsViewModel
import app.guna.tracker.menu.SuggestionsScreen
import app.guna.tracker.menu.SuggestionsViewModel
import app.guna.tracker.menu.WarningsSection
import app.guna.tracker.menu.WarningsViewModel
import app.guna.tracker.phone.PhoneSignalsScreen
import app.guna.tracker.settings.HomeLandSection
import app.guna.tracker.settings.HomeLandViewModel
import app.guna.tracker.settings.SettingsScreen
import app.guna.tracker.settings.SettingsViewModel
import app.guna.tracker.settings.SourcePreferenceSection
import app.guna.tracker.settings.SourcePreferenceViewModel
import app.guna.tracker.similar.SimilarScreen
import app.guna.tracker.similar.SimilarViewModel
import app.guna.tracker.sleep.SleepNightSection
import app.guna.tracker.sleep.SleepNightViewModel
import app.guna.tracker.sleep.WakeBoutSection
import app.guna.tracker.sleep.WakeBoutSettingsViewModel

sealed interface Screen {
    data object Home : Screen
    data object Suggestions : Screen
    data object EngineDetails : Screen
    data object HealthConnectCheck : Screen
    data object HealthPermissions : Screen
    data object Drafts : Screen
    data object PhoneSignals : Screen
    data object Settings : Screen
    data object Claims : Screen
    data object Comparisons : Screen
    data object ComparisonSetup : Screen
    data class ComparisonDetail(val comparisonId: String) : Screen
    /** [date] presets a new entry's day, as from the calendar. */
    data class Form(
        val kind: String,
        val entryId: String? = null,
        val meal: String? = null,
        /** The entry a new effect check rates. */
        val exposure: String? = null,
        val date: java.time.LocalDate? = null,
    ) : Screen
    data object Calendar : Screen
    /** Picks the kind of a new entry for [date]. */
    data class AddForDay(val date: java.time.LocalDate) : Screen
    data object HunchForm : Screen
    data object HunchResults : Screen
    data object Recap : Screen
    data class Detail(val entryId: String) : Screen
    /** The past-exposure view of one entry (ADR-010 section 3). */
    data class Similar(val entryId: String) : Screen
}

/** A screen on the back stack, with ViewModels that live exactly as long as it does. */
class StackEntry(val screen: Screen) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** The back stack; it survives configuration changes. */
class NavViewModel : ViewModel() {
    val stack = mutableStateListOf(StackEntry(Screen.Home))

    /** True once the permission explanation Health Connect asked for has been opened. */
    var explainedHealth = false

    fun open(screen: Screen) {
        stack.add(StackEntry(screen))
    }

    /** Opens [screen] in place of [entry], if that is still on top. */
    fun replace(entry: StackEntry, screen: Screen) {
        if (stack.size > 1 && stack.last() === entry) {
            close(entry)
            open(screen)
        }
    }

    /** Leaves [entry] if it is still on top, so a repeated call does nothing. */
    fun close(entry: StackEntry) {
        if (stack.size > 1 && stack.last() === entry) {
            stack.removeAt(stack.lastIndex).viewModelStore.clear()
        }
    }

    override fun onCleared() {
        stack.forEach { it.viewModelStore.clear() }
    }
}

@Composable
fun AppScreen(explainHealth: Boolean = false) {
    val app = LocalContext.current.applicationContext as GunaApp
    val nav: NavViewModel = viewModel()
    LaunchedEffect(explainHealth) {
        if (explainHealth && !nav.explainedHealth) {
            nav.explainedHealth = true
            nav.open(Screen.HealthPermissions)
        }
    }
    val top = nav.stack.last()
    BackHandler(enabled = nav.stack.size > 1) { nav.close(top) }
    Surface(Modifier.fillMaxSize()) {
        Surface(Modifier.safeDrawingPadding()) {
            key(top) {
                when (val screen = top.screen) {
                    Screen.Home -> HomeScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { HomeViewModel(app.engine, { app.startup.await() }) }
                            },
                        ),
                        open = nav::open,
                    ) {
                        WarningsSection(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        WarningsViewModel(app.engine) { app.startup.await() is StartupState.Ready }
                                    }
                                },
                            ),
                        )
                        ForecastSection(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        ForecastViewModel(app.engine) { app.startup.await() is StartupState.Ready }
                                    }
                                },
                            ),
                        )
                    }
                    Screen.Suggestions -> SuggestionsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    SuggestionsViewModel(
                                        app.engine,
                                        ready = { app.startup.await() is StartupState.Ready },
                                    )
                                }
                            },
                        ),
                        warnings = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    WarningsViewModel(app.engine) {
                                        app.startup.await() is StartupState.Ready
                                    }
                                }
                            },
                        ),
                    )
                    Screen.EngineDetails -> DebugScreen()
                    Screen.HealthConnectCheck -> HealthConnectCheckScreen()
                    Screen.HealthPermissions -> HealthPermissionsScreen()
                    Screen.PhoneSignals -> PhoneSignalsScreen()
                    Screen.Settings -> SettingsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { SettingsViewModel(app.engine) }
                            },
                        ),
                        sources = {
                            SourcePreferenceSection(
                                model = viewModel(
                                    viewModelStoreOwner = top,
                                    factory = viewModelFactory {
                                        initializer {
                                            SourcePreferenceViewModel(app.engine) {
                                                app.startup.await() is StartupState.Ready
                                            }
                                        }
                                    },
                                ),
                            )
                            WakeBoutSection(
                                model = viewModel(
                                    viewModelStoreOwner = top,
                                    factory = viewModelFactory {
                                        initializer { WakeBoutSettingsViewModel(app.wakeBoutSettings) }
                                    },
                                ),
                            )
                            HomeLandSection(
                                model = viewModel(
                                    viewModelStoreOwner = top,
                                    factory = viewModelFactory {
                                        initializer {
                                            HomeLandViewModel(app.engine) {
                                                app.startup.await() is StartupState.Ready
                                            }
                                        }
                                    },
                                ),
                            )
                        },
                    ) {
                        BackupSection(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        BackupViewModel(app.backups) { app.startup.await() is StartupState.Ready }
                                    }
                                },
                            ),
                            preferences = app.backupPreferences,
                        )
                    }
                    Screen.Claims -> ClaimsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    ClaimsViewModel(app.engine) { app.startup.await() is StartupState.Ready }
                                }
                            },
                        ),
                    )
                    Screen.Comparisons -> ComparisonsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    ComparisonsViewModel(app.engine) {
                                        app.startup.await() is StartupState.Ready
                                    }
                                }
                            },
                        ),
                        open = { id -> nav.open(Screen.ComparisonDetail(id)) },
                    )
                    Screen.ComparisonSetup -> ComparisonSetupScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    ComparisonSetupViewModel(
                                        app.engine,
                                        ready = { app.startup.await() is StartupState.Ready },
                                    )
                                }
                            },
                        ),
                        started = { id -> nav.replace(top, Screen.ComparisonDetail(id)) },
                    )
                    is Screen.ComparisonDetail -> ComparisonDetailScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    ComparisonDetailViewModel(app.engine, screen.comparisonId) {
                                        app.startup.await() is StartupState.Ready
                                    }
                                }
                            },
                        ),
                    )
                    Screen.Drafts -> DraftsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { DraftsViewModel(app.engine) }
                            },
                        ),
                        edit = { kind, entryId -> nav.open(Screen.Form(kind, entryId)) },
                    )
                    is Screen.Form -> FormScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    FormViewModel(
                                        app.engine,
                                        screen.kind,
                                        screen.entryId,
                                        preset = screen.meal?.let { aboutMeal(it) }
                                            ?: screen.exposure?.let { aboutExposure(it) }
                                            ?: FormInput(),
                                        levels = PreferenceLevelStore(app),
                                        date = screen.date,
                                    )
                                }
                            },
                        ),
                        done = { nav.close(top) },
                        recap = { nav.replace(top, Screen.Recap) },
                    )
                    Screen.Calendar -> CalendarScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { CalendarViewModel(app.engine) }
                            },
                        ),
                        openEntry = { id -> nav.open(Screen.Detail(id)) },
                        addForDay = { date -> nav.open(Screen.AddForDay(date)) },
                    )
                    is Screen.AddForDay -> AddForDayScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { HomeViewModel(app.engine, { app.startup.await() }) }
                            },
                        ),
                        date = screen.date,
                    ) { kind -> nav.replace(top, Screen.Form(kind, date = screen.date)) }
                    Screen.HunchForm -> HunchFormScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { HunchFormViewModel(app.engine) }
                            },
                        ),
                        done = { nav.close(top) },
                    )
                    Screen.HunchResults -> HunchResultsScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    HunchResultsViewModel(app.engine) {
                                        app.startup.await() is StartupState.Ready
                                    }
                                }
                            },
                        ),
                        open = { id -> nav.open(Screen.Detail(id)) },
                    )
                    Screen.Recap -> RecapScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { RecapViewModel(app.engine) }
                            },
                        ),
                        done = { nav.close(top) },
                    )
                    is Screen.Similar -> SimilarScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer {
                                    SimilarViewModel(
                                        app.engine,
                                        screen.entryId,
                                        ready = { app.startup.await() is StartupState.Ready },
                                    )
                                }
                            },
                        ),
                    )
                    is Screen.Detail -> DetailScreen(
                        model = viewModel(
                            viewModelStoreOwner = top,
                            factory = viewModelFactory {
                                initializer { DetailViewModel(app.engine, screen.entryId) }
                            },
                        ),
                        edit = { kind -> nav.open(Screen.Form(kind, screen.entryId)) },
                        howDidItSit = {
                            nav.open(Screen.Form(FOOD_AFTER_KIND, meal = screen.entryId))
                        },
                        effectCheck = {
                            nav.open(Screen.Form(EFFECT_CHECK_KIND, exposure = screen.entryId))
                        },
                        earlierTimes = { nav.open(Screen.Similar(screen.entryId)) },
                        sleepSources = { refresh ->
                            SleepNightSection(
                                model = viewModel(
                                    viewModelStoreOwner = top,
                                    factory = viewModelFactory {
                                        initializer {
                                            SleepNightViewModel(app.engine, screen.entryId, app.wakeBoutSettings)
                                        }
                                    },
                                ),
                                saved = refresh,
                            )
                        },
                    )
                }
            }
        }
    }
}
