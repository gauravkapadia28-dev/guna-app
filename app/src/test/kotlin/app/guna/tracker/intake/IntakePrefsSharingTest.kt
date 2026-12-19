package app.guna.tracker.intake

import android.content.Context
import app.guna.tracker.engine.EngineFake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class IntakePrefsSharingTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun settingsAndComposerShareOneRealPersistedAuthority() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(PrefsIntakeSettings.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        val settings = PrefsIntakeSettings(context)
        val settingsModel = IntakeSettingsViewModel(settings)
        val composer = IntakeViewModel(EngineFake(emptyMap()), settings, NoIntakeTransport())
        assertFalse(composer.state.value.enabled)

        settingsModel.acknowledge()
        assertTrue(settingsModel.state.value.enabled)
        assertTrue(composer.state.value.enabled)
        assertTrue(PrefsIntakeSettings(context).enabled)

        settingsModel.disable()
        assertFalse(settingsModel.state.value.enabled)
        assertFalse(composer.state.value.enabled)
        assertFalse(PrefsIntakeSettings(context).enabled)

        // A second observer of the same preferences sees the authority change too.
        val other = PrefsIntakeSettings(context)
        settings.enabled = true
        assertTrue(other.capability.value.enabled)
    }
}