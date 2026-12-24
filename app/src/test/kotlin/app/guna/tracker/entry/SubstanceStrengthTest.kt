package app.guna.tracker.entry

import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubstanceStrengthTest {
    private val kinds = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!

    private val substance get() = kinds.first { it.id == "substance" }

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun input(payload: JsonObject) = inputFrom(substance, payload)

    @Test
    fun strengthIsOptionalForEverySubstanceButAlcohol() {
        for (name in listOf("caffeine", "nicotine", "cannabis", "other")) {
            val picked = FormInput().withValue("substance", JsonPrimitive(name))
            val fields = substanceFields(substance, picked).associateBy { it.name }
            assertFalse(fields.getValue("strength").required)
            assertFalse(fields.getValue("strength_unit").required)
        }
        val alcohol = FormInput().withValue("substance", JsonPrimitive("alcohol"))
        assertFalse(substanceFields(substance, alcohol).any { it.name.startsWith("strength") })
    }

    @Test
    fun strengthComesRightAfterTheAmountUnit() {
        val names = substanceFields(substance, FormInput()).map { it.name }
        assertEquals(listOf("strength", "strength_unit"), names.subList(names.indexOf("unit") + 1, names.indexOf("unit") + 3))
    }

    @Test
    fun aValidPairIsSaved() {
        val payload = json(
            """{"substance":"caffeine","amount":2,"unit":"mg","strength":12,"strength_unit":"mg_per_ml"}""",
        )
        val check = checkPayload(substance, input(payload))
        assertTrue(check.ok)
        assertEquals(payload, check.payload)
    }

    @Test
    fun aLoneStrengthOrUnitBlocksSaving() {
        val lone = checkPayload(
            substance,
            input(json("""{"substance":"caffeine","strength":12}""")),
        )
        assertEquals("Add the unit", lone.invalid["strength_unit"])
        assertFalse(lone.ok)

        val unit = checkPayload(
            substance,
            input(json("""{"substance":"caffeine","strength_unit":"percent"}""")),
        )
        assertEquals("Add the strength", unit.invalid["strength"])
        assertFalse(unit.ok)
    }

    @Test
    fun aPercentOverAHundredBlocksSaving() {
        val check = checkPayload(
            substance,
            input(json("""{"substance":"caffeine","strength":120,"strength_unit":"percent"}""")),
        )
        assertTrue(check.invalid.containsKey("strength"))
        assertFalse(check.ok)
    }

    @Test
    fun typedStrengthIsDroppedWhenTheSubstanceIsAlcohol() {
        var form = FormInput()
            .withValue("substance", JsonPrimitive("caffeine"))
            .withText("strength", "12")
            .withValue("strength_unit", JsonPrimitive("mg_per_ml"))
        form = form.withValue("substance", JsonPrimitive("alcohol"))
        val check = checkPayload(substance, form)
        assertFalse(check.payload.containsKey("strength"))
        assertFalse(check.payload.containsKey("strength_unit"))
        assertTrue(check.ok)
    }

    @Test
    fun describePayloadShowsOneStrengthLine() {
        val payload = json(
            """{"substance":"caffeine","strength":12,"strength_unit":"mg_per_ml"}""",
        )
        assertTrue(describePayload(payload).contains("Strength: 12 mg per ml"))
        assertEquals(1, describePayload(payload).count { it.startsWith("Strength") })
        val percent = json("""{"substance":"other","strength":40,"strength_unit":"percent"}""")
        assertTrue(describePayload(percent).contains("Strength: 40%"))
    }
}
