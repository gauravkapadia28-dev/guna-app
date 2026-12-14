package app.guna.tracker.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class OptionLabelTest {
    @Test
    fun laughingContextUsesTheSpecLabels() {
        assertEquals("In conversation", optionLabel("laughing", "context", "conversation"))
        assertEquals("Watching or reading", optionLabel("laughing", "context", "watching_reading"))
        assertEquals("On my own", optionLabel("laughing", "context", "alone_thinking"))
        assertEquals("Other", optionLabel("laughing", "context", "other"))
    }

    @Test
    fun otherOptionsFallBackToTheReadableId() {
        assertEquals("Empty stomach", optionLabel("substance", "stomach", "empty_stomach"))
    }
}
