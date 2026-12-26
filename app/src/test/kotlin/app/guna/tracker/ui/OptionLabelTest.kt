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
    fun strengthUnitsUseTheSpecLabels() {
        assertEquals("%", optionLabel("substance", "strength_unit", "percent"))
        assertEquals("mg each", optionLabel("substance", "strength_unit", "mg_each"))
        assertEquals("mg per ml", optionLabel("substance", "strength_unit", "mg_per_ml"))
        assertEquals("mg per g", optionLabel("substance", "strength_unit", "mg_per_g"))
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

    @Test
    fun mindRacingObjectUsesTheSpecLabels() {
        assertEquals("About something", optionLabel("mind", "racing_object", "about_something"))
        assertEquals(
            "About nothing in particular",
            optionLabel("mind", "racing_object", "about_nothing"),
        )
        assertEquals("Not sure", optionLabel("mind", "racing_object", "unsure"))
    }
}
