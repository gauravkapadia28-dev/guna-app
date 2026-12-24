package app.guna.tracker.quick

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickContentTest {
    private val canary = "CANARY-7731"
    private val marks = List(3) { Mark("$canary-$it", Instant.parse("2031-07-31T13:57:00Z"), canary, true, false) }

    private val titles = setOf("Quick recording", "Quick recording (trial)")
    private val texts = setOf("Ready", "Time kept", "Full. Open to sort them", "Couldn't keep that time")
    private val labels = setOf("Mark", "Undo", "Mark again", "Open")

    @Test
    fun onlyFixedWordsWhateverTheStateHolds() {
        for (trial in listOf(false, true)) {
            for (allow in listOf(false, true)) {
                for (outcome in QuickOutcome.entries) {
                    for (sdk in listOf(28, 34)) {
                        val state = QuickState(
                            enabled = true,
                            allowLocked = allow,
                            trial = trial,
                            marks = marks,
                            token = canary,
                            lastMarkId = marks.last().id,
                        )
                        val content = quickContent(state, outcome, sdk)
                        assertTrue(content.title in titles)
                        assertTrue(content.text in texts)
                        assertTrue(content.buttons.size <= 3)
                        assertTrue(content.buttons.all { it.label in labels })
                        assertTrue(canary !in content.toString())
                    }
                }
            }
        }
    }

    @Test
    fun buttonsFollowTheLastOutcome() {
        val state = QuickState(enabled = true)
        assertEquals(listOf(QuickButton.Mark, QuickButton.Open), quickContent(state, QuickOutcome.None, 34).buttons)
        assertEquals(
            listOf(QuickButton.Undo, QuickButton.Again, QuickButton.Open),
            quickContent(state, QuickOutcome.Kept, 34).buttons,
        )
    }

    @Test
    fun beforeAndroid12OnlyOpenUnlessLockedMarkingIsAllowed() {
        val state = QuickState(enabled = true)
        assertEquals(listOf(QuickButton.Open), quickContent(state, QuickOutcome.Kept, 30).buttons)
        assertEquals(
            listOf(QuickButton.Mark, QuickButton.Open),
            quickContent(state.copy(allowLocked = true), QuickOutcome.None, 30).buttons,
        )
    }
}
