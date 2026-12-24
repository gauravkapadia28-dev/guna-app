package app.guna.tracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guna.tracker.GunaApp
import app.guna.tracker.analysis.ForecastSection
import app.guna.tracker.analysis.ForecastViewModel
import app.guna.tracker.backup.BackupSection
import app.guna.tracker.backup.BackupViewModel
import app.guna.tracker.calendar.CalendarScreen
import app.guna.tracker.calendar.CalendarViewModel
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
import app.guna.tracker.entry.FoodVariationsViewModel
import app.guna.tracker.entry.FormInput
import app.guna.tracker.entry.FormViewModel
import app.guna.tracker.entry.HomeViewModel
import app.guna.tracker.entry.RecapViewModel
import app.guna.tracker.entry.STAY_KIND
import app.guna.tracker.entry.aboutExposure
import app.guna.tracker.entry.aboutMeal
import app.guna.tracker.guide.GuideViewModel
import app.guna.tracker.habits.HabitsScreen
import app.guna.tracker.habits.HabitsViewModel
import app.guna.tracker.health.HealthConnectCheckScreen
import app.guna.tracker.health.HealthPermissionsScreen
import app.guna.tracker.hunch.HunchFormScreen
import app.guna.tracker.hunch.HunchFormViewModel
import app.guna.tracker.hunch.HunchResultsScreen
import app.guna.tracker.hunch.HunchResultsViewModel
import app.guna.tracker.hypothesis.HypothesisScreen
import app.guna.tracker.hypothesis.HypothesisViewModel
import app.guna.tracker.intake.IntakeSettingsViewModel
import app.guna.tracker.intake.IntakeViewModel
import app.guna.tracker.medicines.MedicinesScreen
import app.guna.tracker.medicines.MedicinesViewModel
import app.guna.tracker.menu.SuggestionsScreen
import app.guna.tracker.menu.SuggestionsViewModel
import app.guna.tracker.menu.WarningsSection
import app.guna.tracker.menu.WarningsViewModel
import app.guna.tracker.patterns.PatternsScreen
import app.guna.tracker.patterns.PatternsViewModel
import app.guna.tracker.phone.PhoneSignalsScreen
import app.guna.tracker.practice.PracticeLinksSection
import app.guna.tracker.practice.PracticeLinksViewModel
import app.guna.tracker.pulse.PulseScreen
import app.guna.tracker.pulse.PulseViewModel
import app.guna.tracker.quick.QuickAction
import app.guna.tracker.quick.QuickMarksScreen
import app.guna.tracker.quick.QuickMarksViewModel
import app.guna.tracker.quick.QuickNotification
import app.guna.tracker.quick.QuickOutcome
import app.guna.tracker.quick.QuickSettingsSection
import app.guna.tracker.quick.markDate
import app.guna.tracker.quick.markZone
import app.guna.tracker.review.WeeklyReviewScreen
import app.guna.tracker.review.WeeklyReviewViewModel
import app.guna.tracker.search.DiarySearchScreen
import app.guna.tracker.search.DiarySearchViewModel
import app.guna.tracker.settings.DisplaySettingsSection
import app.guna.tracker.settings.HomeLandSection
import app.guna.tracker.settings.HomeLandViewModel
import app.guna.tracker.settings.SettingsScreen
import app.guna.tracker.settings.SettingsViewModel
import app.guna.tracker.settings.SourcePreferenceSection
import app.guna.tracker.settings.SourcePreferenceViewModel
import app.guna.tracker.similar.SimilarScreen
import app.guna.tracker.similar.SimilarViewModel
import app.guna.tracker.sleep.SleepActionsSection
import app.guna.tracker.sleep.SleepActionsViewModel
import app.guna.tracker.sleep.SleepNightSection
import app.guna.tracker.sleep.SleepNightViewModel
import app.guna.tracker.sleep.WakeBoutSection
import app.guna.tracker.sleep.WakeBoutSettingsViewModel
import app.guna.tracker.today.TodaySection
import app.guna.tracker.today.TodayViewModel
import app.guna.tracker.widget.GunaWidget
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Pulse : Screen
    data object Patterns : Screen
    data object More : Screen
    data object Habits : Screen
    data object WeeklyReview : Screen
    data object HypothesisLab : Screen
    data object Suggestions : Screen
    data object EngineDetails : Screen
    data object HealthConnectCheck : Screen
    data object HealthPermissions : Screen
    data object Drafts : Screen
    data object DiarySearch : Screen
    data object PhoneSignals : Screen
    data object Settings : Screen
    data object Medicines : Screen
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
        val date: LocalDate? = null,
        /** Optional prefilled form input when opening a proposal in the ordinary editor. */
        val preset: FormInput? = null,
        /** The kept time this new entry starts at; resolved once it is saved. */
        val mark: String? = null,
    ) : Screen
    data object Calendar : Screen

    /** The calendar with [date] open. */
    data class CalendarDay(val date: LocalDate) : Screen
    /** Picks the kind of a new entry for [date], from the calendar's day sheet. */
    data class AddForDay(val date: LocalDate, val mark: String? = null) : Screen
    /** Times kept from the quick-recording notification. */
    data object QuickMarks : Screen
    /** The searchable picker for a new entry today (Home's Record something and All). */
    data object RecordPicker : Screen
    data object HunchForm : Screen
    data object HunchResults : Screen
    data object Recap : Screen
    data class Detail(val entryId: String) : Screen
    /** The past-exposure view of one entry (ADR-010 section 3). */
    data class Similar(val entryId: String) : Screen
    /** Descriptive spice and after-meal comparison for one dish or all dishes (W2-4). */
    data class FoodVariations(val dish: String? = null) : Screen
    /** Bundled offline guide, optionally opened at one page (W4-3). */
    data class Guide(val pageId: String? = null) : Screen
    /** Local AI intake composer/review, off by default (W5). */
    data object Intake : Screen
}

private val TOP_LEVEL_TABS = listOf(
    Screen.Home to "Today",
    Screen.Pulse to "Pulse",
    Screen.Patterns to "Patterns",
    Screen.More to "More",
)

/** A screen on the back stack, with ViewModels that live exactly as long as it does. */
class StackEntry(val screen: Screen) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** The back stack; it survives configuration changes. */
class NavViewModel : ViewModel() {
    val stack = mutableStateListOf(StackEntry(Screen.Home))

    /** True once the permission explanation Health Connect asked for has been opened. */
    var explainedHealth = false

    /** The earlier day an entry was just saved for from Home, until he opens or dismisses it. */
    var savedFor by mutableStateOf<LocalDate?>(null)

    /** Closes the form [entry] after a save, keeping its earlier day in words on Home. */
    fun closeSaved(entry: StackEntry, savedFor: LocalDate?) {
        close(entry)
        // Coming from a calendar day he is back on it already.
        if (stack.last().screen == Screen.Home) this.savedFor = savedFor
    }

    fun open(screen: Screen) {
        stack.add(StackEntry(screen))
    }

    /** Switches top-level tab cleanly without growing the back stack unnecessarily. */
    fun selectTab(screen: Screen) {
        if (stack.last().screen == screen) return
        if (screen == Screen.Home) {
            while (stack.size > 1) {
                stack.removeAt(stack.lastIndex).viewModelStore.clear()
            }
            return
        }
        while (stack.size > 1) {
            stack.removeAt(stack.lastIndex).viewModelStore.clear()
        }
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

/** Says which earlier day an entry went to, with the way there. */
@Composable
private fun SavedForRow(day: LocalDate, openDay: () -> Unit, dismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Saved for $day",
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = openDay, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open day") }
        TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
    }
}

/** The screen a picked kind opens: the hunch form, or the ordinary editor on [date]. */
private fun pickedScreen(kind: String, date: LocalDate?, mark: String? = null): Screen =
    if (kind == "hunch") {
        Screen.HunchForm
    } else {
        // A stay is whole days, with no exact time to start from, so it keeps the mark.
        Screen.Form(kind, date = date, mark = mark.takeIf { kind != STAY_KIND })
    }

/** A note holding the words the person typed in the picker; nothing is saved until Save. */
private fun keptWordsScreen(words: String, date: LocalDate?, mark: String? = null): Screen =
    Screen.Form("note", date = date, preset = FormInput(texts = mapOf("text" to words)), mark = mark)

@Composable
fun AppScreen(
    explainHealth: Boolean = false,
    openToday: Boolean = false,
    openKind: String? = null,
    onTodayOpened: () -> Unit = {},
    onKindOpened: () -> Unit = {},
    openQuickMarks: Boolean = false,
    onQuickMarksOpened: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as GunaApp
    val nav: NavViewModel = viewModel()
    val scope = rememberCoroutineScope()
    val display = app.displayPreferences
    val hapticsEnabled by display.hapticsEnabled.collectAsState()
    val animationsEnabled by display.animationsEnabled.collectAsState()

    LaunchedEffect(explainHealth) {
        if (explainHealth && !nav.explainedHealth) {
            nav.explainedHealth = true
            nav.open(Screen.HealthPermissions)
        }
    }
    LaunchedEffect(openToday) {
        if (openToday) {
            nav.selectTab(Screen.Home)
            onTodayOpened()
        }
    }
    LaunchedEffect(openKind) {
        if (openKind != null) {
            nav.selectTab(Screen.Home)
            nav.open(Screen.Form(openKind))
            onKindOpened()
        }
    }
    LaunchedEffect(openQuickMarks) {
        if (openQuickMarks) {
            // On top of whatever is open, so an unsaved form stays.
            if (nav.stack.last().screen != Screen.QuickMarks) nav.open(Screen.QuickMarks)
            onQuickMarksOpened()
        }
    }
    val top = nav.stack.last()
    val showBottomBar = TOP_LEVEL_TABS.any { it.first == top.screen }
    BackHandler(enabled = nav.stack.size > 1) { nav.close(top) }

    Surface(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.safeDrawingPadding(),
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar {
                        TOP_LEVEL_TABS.forEach { (tabScreen, label) ->
                            val glyph = when (tabScreen) {
                                Screen.Home -> "◉"
                                Screen.Pulse -> "≈"
                                Screen.Patterns -> "◇"
                                else -> "⋯"
                            }
                            NavigationBarItem(
                                selected = top.screen == tabScreen,
                                onClick = { nav.selectTab(tabScreen) },
                                icon = { Text(glyph) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                key(top) {
                    when (val screen = top.screen) {
                        Screen.Home -> {
                            val homeModel: HomeViewModel = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer { HomeViewModel(app.engine, { app.startup.await() }) }
                                },
                            )
                            val todayModel: TodayViewModel = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        TodayViewModel(
                                            engine = app.engine,
                                            ready = { app.startup.await() is StartupState.Ready },
                                            initialMoreSignsExpanded = display.todayMoreSignsExpanded.value,
                                            onMoreSignsChanged = display::setTodayMoreSignsExpanded,
                                            onSavedCallback = {
                                                homeModel.refresh()
                                                scope.launch { GunaWidget.syncFromEngine(app, app.engine) }
                                            },
                                            draftStore = app.unsavedDraftStore,
                                            pendingDiaryActions = app.pendingDiaryActionStore,
                                        )
                                    }
                                },
                            )
                            LaunchedEffect(Unit) { todayModel.refresh() }
                            val quick by app.quickMarks.state.collectAsState()
                            HomeScreen(
                                model = homeModel,
                                open = nav::open,
                                keptTimes = quick.marks.any { !it.trial },
                                today = {
                                    TodaySection(
                                        model = todayModel,
                                        hapticsEnabled = hapticsEnabled,
                                        animationsEnabled = animationsEnabled,
                                        onOpenHabits = { nav.open(Screen.Habits) },
                                        onOpenCalendar = { nav.open(Screen.Calendar) },
                                        onOpenRecap = { nav.open(Screen.Recap) },
                                        onEditEntry = { entryId -> nav.open(Screen.Detail(entryId)) },
                                        onOpenGuide = { pageId -> nav.open(Screen.Guide(pageId)) },
                                        onOpenEntry = { entryId -> nav.open(Screen.Detail(entryId)) },
                                    )
                                },
                                warnings = {
                                    nav.savedFor?.let { day ->
                                        SavedForRow(
                                            day = day,
                                            openDay = {
                                                nav.savedFor = null
                                                nav.open(Screen.CalendarDay(day))
                                            },
                                            dismiss = { nav.savedFor = null },
                                        )
                                    }
                                    WarningsSection(
                                        model = viewModel(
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
                                },
                                forecast = {
                                    ForecastSection(
                                        model = viewModel(
                                            viewModelStoreOwner = top,
                                            factory = viewModelFactory {
                                                initializer {
                                                    ForecastViewModel(app.engine) {
                                                        app.startup.await() is StartupState.Ready
                                                    }
                                                }
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                        Screen.Pulse -> PulseScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        PulseViewModel(app.engine, { app.startup.await() is StartupState.Ready })
                                    }
                                },
                            ),
                            display = display,
                            onOpenEntry = { entryId -> nav.open(Screen.Detail(entryId)) },
                        )
                        Screen.Patterns -> PatternsScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        PatternsViewModel(app.engine, { app.startup.await() is StartupState.Ready })
                                    }
                                },
                            ),
                            display = display,
                        )
                        Screen.More -> MoreScreen(open = nav::open, backupError = app.backupPreferences.error)
                        Screen.Habits -> HabitsScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        HabitsViewModel(
                                            engine = app.engine,
                                            ready = { app.startup.await() is StartupState.Ready },
                                            onChanged = {
                                                scope.launch { GunaWidget.syncFromEngine(app, app.engine) }
                                            },
                                        )
                                    }
                                },
                            ),
                        )
                        Screen.WeeklyReview -> WeeklyReviewScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        WeeklyReviewViewModel(app.engine, { app.startup.await() is StartupState.Ready })
                                    }
                                },
                            ),
                            open = nav::open,
                        )
                        Screen.HypothesisLab -> HypothesisScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        HypothesisViewModel(app.engine, { app.startup.await() is StartupState.Ready })
                                    }
                                },
                            ),
                        )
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
                            onOpenMedicines = { nav.open(Screen.Medicines) },
                            sources = {
                                DisplaySettingsSection(
                                    display = display,
                                    engine = app.engine,
                                    ready = { app.startup.await() is StartupState.Ready },
                                )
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
                                IntakeSettingsSection(
                                    model = viewModel(
                                        viewModelStoreOwner = top,
                                        factory = viewModelFactory {
                                            initializer { IntakeSettingsViewModel(app.intakeSettings) }
                                        },
                                    ),
                                )
                                QuickSettingsSection(
                                    model = viewModel(
                                        viewModelStoreOwner = top,
                                        factory = viewModelFactory {
                                            initializer {
                                                QuickMarksViewModel(app.quickMarks, QuickNotification(app))
                                            }
                                        },
                                    ),
                                )
                                GuideLinksSection(openGuide = { pageId -> nav.open(Screen.Guide(pageId)) })
                            },
                        ) {
                            BackupSection(
                                model = viewModel(
                                    viewModelStoreOwner = top,
                                    factory = viewModelFactory {
                                        initializer {
                                            BackupViewModel(app.backups) {
                                                app.startup.await() is StartupState.Ready
                                            }
                                        }
                                    },
                                ),
                                preferences = app.backupPreferences,
                            )
                        }
                        Screen.Medicines -> MedicinesScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer { MedicinesViewModel(app.engine) }
                                },
                            ),
                        )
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
                            onOpenGuide = { pageId -> nav.open(Screen.Guide(pageId)) },
                        )
                        Screen.QuickMarks -> QuickMarksScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        QuickMarksViewModel(app.quickMarks, QuickNotification(app))
                                    }
                                },
                            ),
                            sayWhat = { mark -> nav.open(Screen.AddForDay(markDate(mark), mark.id)) },
                        )
                        is Screen.Form -> FormScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        val mark = app.quickMarks.state.value.marks
                                            .firstOrNull { it.id == screen.mark && !it.trial }
                                        FormViewModel(
                                            app.engine,
                                            screen.kind,
                                            screen.entryId,
                                            preset = screen.preset
                                                ?: screen.meal?.let { aboutMeal(it) }
                                                ?: screen.exposure?.let { aboutExposure(it) }
                                                ?: FormInput(),
                                            levels = PreferenceLevelStore(app),
                                            date = screen.date,
                                            draftStore = app.unsavedDraftStore,
                                            pendingActionStore = app.pendingDiaryActionStore,
                                            zone = mark?.let { { markZone(it) } } ?: ZoneId::systemDefault,
                                            markedAt = mark?.at,
                                            markId = mark?.id,
                                        )
                                    }
                                },
                            ),
                            done = { savedFor ->
                                // A failed write leaves the kept time listed (it was not removed); retry once.
                                screen.mark?.let { id ->
                                    if (app.quickMarks.apply(QuickAction.Resolve(id)).outcome == QuickOutcome.Failed) {
                                        app.quickMarks.apply(QuickAction.Resolve(id))
                                    }
                                }
                                nav.closeSaved(top, savedFor)
                            },
                            recap = { nav.replace(top, Screen.Recap) },
                            onOpenGuide = { pageId -> nav.open(Screen.Guide(pageId)) },
                        )
                        Screen.Calendar, is Screen.CalendarDay -> CalendarScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        CalendarViewModel(
                                            app.engine,
                                            pendingActions = app.pendingDiaryActionStore,
                                        ).also { calendar ->
                                            (screen as? Screen.CalendarDay)?.let { calendar.showDay(it.date) }
                                        }
                                    }
                                },
                            ),
                            openEntry = { id -> nav.open(Screen.Detail(id)) },
                            addForDay = { date -> nav.open(Screen.AddForDay(date)) },
                        )
                        is Screen.AddForDay -> RecordPickerScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer { HomeViewModel(app.engine, { app.startup.await() }) }
                                },
                            ),
                            date = screen.date,
                            open = { kind -> nav.replace(top, pickedScreen(kind, screen.date, screen.mark)) },
                            keepWords = { words ->
                                nav.replace(top, keptWordsScreen(words, screen.date, screen.mark))
                            },
                        )
                        Screen.RecordPicker -> RecordPickerScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer { HomeViewModel(app.engine, { app.startup.await() }) }
                                },
                            ),
                            date = null,
                            open = { kind -> nav.replace(top, pickedScreen(kind, null)) },
                            keepWords = { words -> nav.replace(top, keptWordsScreen(words, null)) },
                        )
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
                                    initializer {
                                        RecapViewModel(
                                            app.engine,
                                            pendingActionStore = app.pendingDiaryActionStore,
                                        )
                                    }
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
                        is Screen.FoodVariations -> FoodVariationsScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        FoodVariationsViewModel(
                                            app.engine,
                                            screen.dish,
                                            ready = { app.startup.await() is StartupState.Ready },
                                        )
                                    }
                                },
                            ),
                            openEntry = { id -> nav.open(Screen.Detail(id)) },
                        )
                        Screen.Intake -> IntakeScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        IntakeViewModel(
                                            engine = app.engine,
                                            settings = app.intakeSettings,
                                            transport = app.intakeTransport,
                                            ready = { app.startup.await() is StartupState.Ready },
                                        )
                                    }
                                },
                            ),
                            onOpenInEditor = { kind, preset ->
                                nav.open(Screen.Form(kind, preset = preset))
                            },
                        )
                        is Screen.Guide -> GuideScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        GuideViewModel(
                                            app.engine,
                                            screen.pageId,
                                            ready = { app.startup.await() is StartupState.Ready },
                                        )
                                    }
                                },
                            ),
                            close = { nav.close(top) },
                        )
                        Screen.DiarySearch -> DiarySearchScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        DiarySearchViewModel(
                                            engine = app.engine,
                                            ready = { app.startup.await() is StartupState.Ready },
                                        )
                                    }
                                },
                            ),
                            onOpenEntry = { entryId -> nav.open(Screen.Detail(entryId)) },
                            onBack = { nav.close(top) },
                        )
                        is Screen.Detail -> DetailScreen(
                            model = viewModel(
                                viewModelStoreOwner = top,
                                factory = viewModelFactory {
                                    initializer {
                                        DetailViewModel(
                                            app.engine,
                                            screen.entryId,
                                            pendingDiaryActions = app.pendingDiaryActionStore,
                                        )
                                    }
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
                            compareVariations = { dish -> nav.open(Screen.FoodVariations(dish)) },
                            sleepSources = { refresh ->
                                SleepNightSection(
                                    model = viewModel(
                                        viewModelStoreOwner = top,
                                        factory = viewModelFactory {
                                            initializer {
                                                SleepNightViewModel(
                                                    app.engine,
                                                    screen.entryId,
                                                    app.wakeBoutSettings,
                                                )
                                            }
                                        },
                                    ),
                                    saved = refresh,
                                )
                            },
                            sleepActions = { refresh ->
                                SleepActionsSection(
                                    model = viewModel(
                                        viewModelStoreOwner = top,
                                        factory = viewModelFactory {
                                            initializer { SleepActionsViewModel(app.engine, screen.entryId) }
                                        },
                                    ),
                                    saved = refresh,
                                    open = { id -> nav.open(Screen.Detail(id)) },
                                )
                            },
                            practiceLinks = { refresh ->
                                PracticeLinksSection(
                                    model = viewModel(
                                        viewModelStoreOwner = top,
                                        factory = viewModelFactory {
                                            initializer { PracticeLinksViewModel(app.engine, screen.entryId) }
                                        },
                                    ),
                                    saved = refresh,
                                    open = { id -> nav.open(Screen.Detail(id)) },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
