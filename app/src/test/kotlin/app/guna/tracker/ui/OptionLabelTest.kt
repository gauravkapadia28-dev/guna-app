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

    @Test
    fun companyOptionsFallBackToTheReadableId() {
        assertEquals("Alone", optionLabel("company", "with", "alone"))
        assertEquals("Housemates", optionLabel("company", "with", "housemates"))
        assertEquals("Strangers", optionLabel("company", "with", "strangers"))
    }

    @Test
    fun daylightOptionsFallBackToTheReadableId() {
        assertEquals("None", optionLabel("daylight", "room_daylight", "none"))
        assertEquals("Dim", optionLabel("daylight", "room_daylight", "dim"))
        assertEquals("Bright", optionLabel("daylight", "room_daylight", "bright"))
    }
}
