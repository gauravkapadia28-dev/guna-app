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

class FormTest {
    private val kinds = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!

    private fun kind(id: String) = kinds.first { it.id == id }

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test
    fun theCatalogueHasOnlyKnownFieldTypesApartFromReferences() {
        // Fields the generic form shows read-only until their own screens exist.
        val raw = Json.parseToJsonElement(java.io.File("../data/kinds/entry_kinds.json").readText())
            as JsonObject
        val rawTypes = (raw["kinds"] as kotlinx.serialization.json.JsonArray).flatMap { kind ->
            ((kind as JsonObject)["fields"] as kotlinx.serialization.json.JsonArray).map { field ->
                ((field as JsonObject)["type"] as JsonPrimitive).content
            }
        }
        val known = FieldType.entries.filter { it != FieldType.OTHER }.map { it.name.lowercase() }
        val readOnlyTypes = setOf("entry_ref", "interval_list", "date", "variations")
        assertTrue(rawTypes.all { it in known || it in readOnlyTypes })
        assertTrue(kind("phase_rating").fields.single().segmented)
        assertTrue(kind("sleep").fields.first { it.name == "awakenings" }.typed)
    }

    @Test
    fun requiredFieldsHoldBackSaving() {
        val mood = kind("mood_moment")
        val half = FormInput().withValue("mood", JsonPrimitive(1))

        assertEquals(setOf("energy"), checkPayload(mood, half).missing)
        val full = checkPayload(mood, half.withValue("energy", JsonPrimitive(-2)))
        assertTrue(full.ok)
        assertEquals(json("""{"mood":1,"energy":-2}"""), full.payload)
    }

    @Test
    fun aKindWithAMinimumNeedsOneField() {
        assertTrue(checkPayload(kind("body_signs"), FormInput()).tooFew)
        assertFalse(checkPayload(kind("laughing"), FormInput()).tooFew)
    }

    @Test
    fun typedNumbersAreParsedAndRangeChecked() {
        val air = kind("fresh_air")
        val base = FormInput().withValue("source", JsonPrimitive("walk"))

        assertEquals(
            json("""{"source":"walk","minutes":20}"""),
            checkPayload(air, base.withText("minutes", " 20 ")).payload,
        )
        for (bad in listOf("1441", "2.5", "NaN", "x")) {
            assertFalse(bad, checkPayload(air, base.withText("minutes", bad)).ok)
        }
    }

    @Test
    fun anUnaddedListItemIsNotLost() {
        val input = FormInput()
            .withText("items", "Dish 2")
            .withValue("items", json("""{"l":["Dish 1"]}""")["l"])
            .withValue("portion", JsonPrimitive("usual"))

        assertEquals(
            json("""{"items":["Dish 1","Dish 2"],"portion":"usual"}"""),
            checkPayload(kind("food"), input).payload,
        )
    }

    @Test
    fun anExistingPayloadRoundTrips() {
        val payload = json("""{"substance":"other","amount":1.5,"unit":"cup"}""")
        val substance = kind("substance")

        assertEquals(payload, checkPayload(substance, inputFrom(substance, payload)).payload)
    }

    @Test
    fun theSubstanceFormShowsOnlyTheFieldsOfThePickedSubstance() {
        val substance = kind("substance")
        fun names(picked: String?) = substanceFields(
            substance,
            picked?.let { FormInput().withValue("substance", JsonPrimitive(it)) } ?: FormInput(),
        ).map { it.name }

        assertEquals(
            listOf("substance", "stomach", "amount", "unit", "volume_ml", "abv_percent"),
            names("alcohol"),
        )
        assertEquals(
            listOf(
                "substance", "stomach", "amount", "unit", "strength", "strength_unit", "form", "share",
            ),
            names("cannabis"),
        )
        val caffeine = listOf("substance", "stomach", "amount", "unit", "strength", "strength_unit")
        assertEquals(caffeine, names("caffeine"))
        assertEquals(caffeine, names(null))
    }

    @Test
    fun alcoholAndCannabisStrengthFieldsRoundTrip() {
        val substance = kind("substance")
        val alcohol = json("""{"substance":"alcohol","volume_ml":330,"abv_percent":5}""")
        assertEquals(alcohol, checkPayload(substance, inputFrom(substance, alcohol)).payload)
        val cannabis = json("""{"substance":"cannabis","form":"joint_mixed","share":1.5}""")
        assertEquals(cannabis, checkPayload(substance, inputFrom(substance, cannabis)).payload)
    }

    @Test
    fun theStomachFieldRoundTrips() {
        val substance = kind("substance")
        val payload = json("""{"substance":"caffeine","stomach":"empty"}""")
        assertEquals(payload, checkPayload(substance, inputFrom(substance, payload)).payload)
    }

    @Test
    fun laughingContextIsOptionalAndRoundTrips() {
        val laughing = kind("laughing")
        assertTrue(checkPayload(laughing, FormInput()).ok)
        assertEquals(json("{}"), checkPayload(laughing, FormInput()).payload)
        for (value in listOf("conversation", "watching_reading", "alone_thinking", "other")) {
            val payload = json("""{"context":"$value"}""")
            assertEquals(payload, checkPayload(laughing, inputFrom(laughing, payload)).payload)
        }
    }

    @Test
    fun daylightFieldsAreAllOptionalAndRoundTrip() {
        val daylight = kind("daylight")
        assertTrue(checkPayload(daylight, FormInput()).ok)
        assertEquals(json("{}"), checkPayload(daylight, FormInput()).payload)
        val payload = json(
            """{"minutes_outdoors":30,"morning_light":true,"room_daylight":"bright"}"""
        )
        assertEquals(payload, checkPayload(daylight, inputFrom(daylight, payload)).payload)
    }

    @Test
    fun daylightMinutesAreRangeChecked() {
        val daylight = kind("daylight")
        for (bad in listOf("1441", "2.5", "NaN", "x")) {
            val check = checkPayload(daylight, FormInput().withText("minutes_outdoors", bad))
            assertFalse(bad, check.ok)
        }
    }

    @Test
    fun companyFieldsAreAllOptionalAndRoundTrip() {
        val company = kind("company")
        assertTrue(checkPayload(company, FormInput()).ok)
        assertEquals(json("{}"), checkPayload(company, FormInput()).payload)
        val payload = json("""{"with":"friends","minutes":45}""")
        assertEquals(payload, checkPayload(company, inputFrom(company, payload)).payload)
    }

    @Test
    fun stayCompanyIsOptionalAndRoundTrips() {
        val stay = kind("stay")
        val base = FormInput().withValue("land", JsonPrimitive("dry"))
        assertEquals(json("""{"land":"dry"}"""), checkPayload(stay, base).payload)
        val payload = json("""{"land":"dry","company":"alone"}""")
        assertEquals(payload, checkPayload(stay, inputFrom(stay, payload)).payload)
    }

    @Test
    fun switchingSubstanceDropsHiddenFieldsFromPayload() {
        val substance = kind("substance")
        val input = FormInput()
            .withValue("substance", JsonPrimitive("caffeine"))
            .withText("volume_ml", "330")
            .withText("abv_percent", "5")
            .withValue("form", JsonPrimitive("vape"))
            .withText("share", "1")
        assertEquals(json("""{"substance":"caffeine"}"""), checkPayload(substance, input).payload)
    }

    @Test
    fun pendingStringListItemIsAddedOnceAndRepeatedServingsAreAllowed() {
        val input = FormInput()
            .withValue("items", json("""{"l":["Stew"]}""")["l"])
            .withText("items", " stew ")
            .withValue("portion", JsonPrimitive("usual"))
        assertEquals(
            json("""{"items":["Stew","stew"],"portion":"usual"}"""),
            checkPayload(kind("food"), input).payload,
        )
        val blankPending = input.withText("items", "   ")
        assertEquals(
            json("""{"items":["Stew"],"portion":"usual"}"""),
            checkPayload(kind("food"), blankPending).payload,
        )
    }

    @Test
    fun explicitEmptyIntervalListIsPreserved() {
        val sleep = kind("sleep")
        val empty = json("""{"wake_bouts":[]}""")
        assertEquals(empty, checkPayload(sleep, inputFrom(sleep, empty)).payload)
        assertEquals(json("{}"), checkPayload(sleep, FormInput()).payload)
    }

    @Test
    fun emptyGenericFoodFormCannotBeSaved() {
        val check = checkPayload(kind("food"), FormInput())
        assertFalse(check.ok)
        assertEquals(setOf("items", "portion"), check.missing)
        assertFalse(check.tooFew)
    }

    @Test
    fun sparseManualFoodEditAllowsEmptyOrItemsOnlyWithoutInventingPortion() {
        val food = kind("food")
        val empty = checkPayload(food, FormInput(), allowSparseFood = true)
        assertTrue(empty.ok)
        assertEquals(json("{}"), empty.payload)
        assertTrue(empty.missing.isEmpty())
        assertFalse(empty.tooFew)

        val itemsOnly = checkPayload(
            food,
            FormInput().withText("items", "Dal"),
            allowSparseFood = true,
        )
        assertTrue(itemsOnly.ok)
        assertEquals(json("""{"items":["Dal"]}"""), itemsOnly.payload)
        assertTrue(itemsOnly.missing.isEmpty())
        assertFalse(itemsOnly.tooFew)

        // Strict validation still applies when allowSparseFood is false (new generic form).
        val strictItemsOnly = checkPayload(
            food,
            FormInput().withText("items", "Dal"),
            allowSparseFood = false,
        )
        assertFalse(strictItemsOnly.ok)
        assertEquals(setOf("portion"), strictItemsOnly.missing)

        // Numeric range validation stays strict even when allowSparseFood is true.
        val foodWithNumber = food.copy(
            fields = food.fields + FieldSpec("grams", FieldType.NUMBER, required = false, min = 0.0, max = 500.0),
        )
        val badNumber = checkPayload(
            foodWithNumber,
            FormInput().withText("grams", "not-a-number"),
            allowSparseFood = true,
        )
        assertFalse(badNumber.ok)
        assertTrue("grams" in badNumber.invalid)
    }

    @Test
    fun pendingFoodTextUsesSharedParserAndKeepsExistingKeys() {
        var input = FormInput()
            .withValue("items", json("""{"l":["Rice"]}""")["l"])
            .withValue("portion", JsonPrimitive("usual"))
        input = setFoodVariation(input, "K1", FoodVariation("K1", comparison = VARIATION_MORE))
        input = input.withText("items", "A, B\nB")

        val check = checkPayload(kind("food"), input)
        assertTrue(check.ok)
        assertEquals(
            json("""{"l":["Rice","A","B","B"]}""")["l"],
            check.payload["items"],
        )
        assertEquals(
            json("""{"k":["K1","K2","K3","K4"]}""")["k"],
            check.payload["item_keys"],
        )
    }

    @Test
    fun hisOwnEntriesMayLeaveOutWhatHeDoesNotKnow() {
        fun check(id: String, payload: String) = kind(id).forManual().let { checkPayload(it, inputFrom(it, json(payload))) }

        assertTrue(check("mood_moment", """{"mood":1}""").ok)
        assertTrue(check("mood_moment", """{"energy":-1}""").ok)
        assertTrue(check("mood_moment", "{}").tooFew)
        assertTrue(check("bowel", """{"gas":true}""").ok)
        assertTrue(check("bowel", "{}").tooFew)
        assertTrue(check("exercise", """{"type":"walk"}""").ok)
        assertEquals(setOf("type"), check("exercise", """{"minutes":20}""").missing)
        assertTrue(check("fresh_air", "{}").ok)
        assertTrue(check("stay", "{}").ok)
        // Drafts keep asking for everything.
        assertEquals(setOf("intensity"), checkPayload(kind("exercise"), FormInput().withValue("type", JsonPrimitive("walk"))).missing)
    }

    @Test
    fun anAttemptHasNoFormAndASecondFormNeedsAFirst() {
        val both = FormInput().withBristol(3).withValue("bristol_2", JsonPrimitive(6))
        assertFalse(bowelFieldHidden("bowel", "bristol_2", both))
        assertEquals(FormInput(), both.withBristol(null))
        val attempt = both.withFlag("attempt", true)
        assertEquals(setOf("attempt"), attempt.values.keys)
        assertTrue(bowelFieldHidden("bowel", "bristol", attempt))
        assertTrue(bowelFieldHidden("bowel", "bristol_2", FormInput()))
        assertEquals(FormInput(), attempt.withFlag("attempt", false))
        assertFalse(bowelFieldHidden("exercise", "bristol", attempt))
    }
}
