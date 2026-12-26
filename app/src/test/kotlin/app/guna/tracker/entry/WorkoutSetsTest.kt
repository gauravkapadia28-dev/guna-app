package app.guna.tracker.entry

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutSetsTest {
    private val exercise = parseKinds(
        Json.parseToJsonElement(File("../data/kinds/entry_kinds.json").readText()),
    )!!.first { it.id == "exercise" }

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private val base = FormInput(
        values = mapOf("type" to JsonPrimitive("strength"), "intensity" to JsonPrimitive("moderate")),
    )

    @Test
    fun theCatalogueFieldIsASetList() {
        assertEquals(FieldType.SET_LIST, exercise.fields.first { it.name == SETS_FIELD }.type)
    }

    @Test
    fun blankRowsAreDroppedAndZeroRepsKept() {
        val rows = listOf(
            SetRow(exercise = " Example lift ", reps = "0", load = "42.5", unit = "kg"),
            SetRow(),
            SetRow(seconds = "30", rest = "0"),
        )
        val check = checkPayload(exercise, base.withSetRows(SETS_FIELD, rows))

        assertEquals(
            json(
                """{"s":[{"exercise":"Example lift","reps":0,"load":42.5,"load_unit":"kg"},
                {"seconds":30,"rest_seconds":0}]}""",
            )["s"],
            check.payload[SETS_FIELD],
        )
        val blank = checkPayload(exercise, base.withSetRows(SETS_FIELD, listOf(SetRow())))
        assertNull(blank.payload[SETS_FIELD])
        assertEquals(emptyMap<String, String>(), blank.invalid)
    }

    @Test
    fun badSetsBlockSavingAndNameTheSet() {
        val bad = listOf(
            SetRow(load = "40"),
            SetRow(unit = "lb"),
            SetRow(rest = "60"),
            SetRow(reps = "1001"),
            SetRow(reps = "1.5"),
            SetRow(load = "NaN", unit = "kg"),
            SetRow(seconds = "0"),
            SetRow(reps = "1", rest = "7201"),
            SetRow(exercise = "x".repeat(81)),
        )
        for (row in bad) {
            assertNotNull(row.toString(), setProblem(row))
            val check = checkPayload(exercise, base.withSetRows(SETS_FIELD, listOf(SetRow(reps = "1"), row)))
            assertEquals(row.toString(), "Set 2: ${setProblem(row)}", check.invalid[SETS_FIELD])
        }
    }

    @Test
    fun sameAgainCopiesTheLastSetAndAddIsBlank() {
        val rows = listOf(SetRow(reps = "8"), SetRow(reps = "6", rest = "90"))
        assertEquals(rows.last(), sameAgain(rows).last())
        assertEquals(SetRow(), addSet(rows).last())
        assertNull(base.withSetRows(SETS_FIELD, emptyList()).values[SETS_FIELD])
    }

    @Test
    fun anEditRoundTripsUnchanged() {
        val payload = json(
            """{"type":"strength","intensity":"light","sets":[{"reps":8,"load":40.0,"load_unit":"kg"},
            {"exercise":"Example hold","seconds":30},{"reps":0,"rest_seconds":90}]}""",
        )
        val again = checkPayload(exercise, inputFrom(exercise, payload)).payload

        assertEquals(payload, again)
        val without = inputFrom(exercise, payload).withSetRows(SETS_FIELD, emptyList())
        assertNull(checkPayload(exercise, without).payload[SETS_FIELD])
    }

    @Test
    fun halfTypedSetsSurviveADraft() {
        val rows = listOf(SetRow(exercise = "Example ", load = "4."), SetRow())
        val input = base.withSetRows(SETS_FIELD, rows)
        val draft = FormDraft(kindId = "exercise", values = input.values, texts = input.texts)

        val restored = decodeFormDraft(encodeFormDraft(draft))!!.toFormInput()
        assertEquals(rows, restored.setRows(SETS_FIELD))
    }

    @Test
    fun setsAreDescribedAsPlainLines() {
        val sets = json(
            """{"sets":[{"exercise":"Example lift","reps":8,"load":40,"load_unit":"kg","rest_seconds":90},
            {"reps":0},{"seconds":30}]}""",
        )
        assertEquals(
            listOf("Set 1: Example lift, 8 reps, 40 kg, rest 90 s", "Set 2: 0 reps", "Set 3: 30 s"),
            describePayload(sets),
        )
        assertEquals(3, (sets[SETS_FIELD] as JsonArray).size)
    }
}
