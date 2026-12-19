package app.guna.tracker.entry

import app.guna.tracker.engine.Engine
import app.guna.tracker.engine.EngineFake
import app.guna.tracker.engine.EngineResult
import app.guna.tracker.engine.parseResponse
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FoodTest {
    private val zone = { ZoneId.of("UTC") }
    private val clock = { Instant.parse("2026-01-05T10:00:00Z") }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun fake(vararg answers: Pair<String, String>) = EngineFake(
        mapOf(
            "kinds.list" to Fixtures.kinds,
            "settings.get" to Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}"""),
            "food.recent_items" to Fixtures.ok("""{"items":["Item one","item two"]}"""),
            "food.recent_meals" to Fixtures.ok("""{"meals":[]}"""),
            "store.current" to Fixtures.entries("entries"),
            "pack.dishes" to Fixtures.ok(
                """{"items":[{"id":"d1","name":"Dish 1"},{"id":"d2","name":"item one"}]}""",
            ),
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "food")),
            *answers,
        ),
    )

    private fun form(engine: EngineFake, levels: LevelStore = MemoryLevelStore()) =
        FormViewModel(engine, FOOD_KIND, null, zone, clock, levels = levels)

    private fun records(engine: EngineFake) =
        engine.calls.filter { it.first == "store.record" }.map { it.second }

    @Test
    fun aMinimalEntryNeedsOnlyItemsAndPortion() {
        val engine = fake()
        val model = form(engine)
        val state = model.state.value
        assertEquals(
            listOf("items", "portion"),
            foodFields(state.kind!!, state.level, state.input).map { it.name },
        )

        model.change("items") { it.withText("items", "Dish 1") }
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        model.save()

        assertEquals(json("""{"items":["Dish 1"],"portion":"usual"}"""), records(engine)[0]["payload"])
    }

    @Test
    fun theLevelIsRememberedAndAnsweredFieldsStayShown() {
        val levels = MemoryLevelStore()
        form(fake(), levels).setLevel(FoodLevel.STANDARD)

        val model = form(fake(), levels)
        val state = model.state.value
        assertEquals(FoodLevel.STANDARD, state.level)
        assertEquals(
            listOf("items", "portion", "hunger_before", "previous_digested"),
            foodFields(state.kind!!, state.level, state.input).map { it.name },
        )

        model.change("liking") { it.withValue("liking", JsonPrimitive(2)) }
        model.setLevel(FoodLevel.MINIMAL)
        val after = model.state.value
        assertEquals(
            listOf("items", "portion", "liking"),
            foodFields(after.kind!!, after.level, after.input).map { it.name },
        )
    }

    @Test
    fun theMealFactorsShowOnlyInTheFullLevelUntilAnswered() {
        val factors = listOf("ingredient_tags", "eaten_with", "amount", "since_last_meal")
        val model = form(fake())
        fun shown() = model.state.value.let { state ->
            foodFields(state.kind!!, state.level, state.input).map { it.name }
        }

        model.setLevel(FoodLevel.STANDARD)
        assertTrue(shown().none { it in factors })
        model.setLevel(FoodLevel.FULL)
        assertTrue(shown().containsAll(factors))

        model.change("amount") { it.withText("amount", "one bowl") }
        model.change("eaten_with") { it.withText("eaten_with", "item two") }
        model.setLevel(FoodLevel.MINIMAL)
        assertEquals(listOf("items", "portion", "eaten_with", "amount"), shown())
    }

    @Test
    fun suggestionsJoinEarlierItemsAndDishes() {
        val all = form(fake()).state.value.foodItems

        assertEquals(listOf("Item one", "item two", "Dish 1"), all)
        assertEquals(listOf("item two"), suggestions(all, listOf("item ONE"), "item"))
    }

    @Test
    fun foodAfterIsLinkedToItsMeal() {
        val engine = fake(
            "store.record" to Fixtures.ok(Fixtures.entry(kind = "food_after")),
            "store.history" to Fixtures.entries("versions", Fixtures.entry(id = "m1", kind = "food", payload = """{"items":["Rice"],"portion":"usual"}""")),
        )
        val model = FormViewModel(engine, FOOD_AFTER_KIND, null, zone, clock, aboutMeal("m1"))
        assertFalse(model.state.value.canSave)

        model.change("effects") { it.withValue("effects", Json.parseToJsonElement("""["light"]""")) }
        model.save()

        assertEquals(json("""{"meal":"m1","effects":["light"]}"""), records(engine)[0]["payload"])
    }

    @Test
    fun aFoodAfterEntryShowsItsMeal() {
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(kind = "food_after", payload = """{"meal":"m1"}"""),
            ),
        )
        val model = DetailViewModel(engine, "a1")
        model.refresh()

        val state = model.state.value as DetailState.Ready
        assertTrue(state.mealNames.containsKey("m1"))
    }

    @Test
    fun aRecapOfTwoRowsMakesTwoBackDatedEntries() {
        val engine = fake()
        val model = RecapViewModel(engine, zone, clock)
        assertEquals(LocalDate.of(2026, 1, 4), model.state.value.date)

        model.setRow(RecapRow(0, "Dish 1, item two", part = DayPart.MIDDAY, portion = "usual"))
        model.addRow()
        model.setRow(RecapRow(1, "Item one", time = LocalTime.of(23, 0), portion = "small"))
        model.addRow()
        model.save()

        val (lunch, snack) = records(engine)
        assertEquals(2, records(engine).size)
        assertEquals(json("""{"items":["Dish 1","item two"],"portion":"usual"}"""), lunch["payload"])
        assertEquals(
            json(
                """{"start":"2026-01-04T12:00:00Z","end":"2026-01-04T16:00:00Z",""" +
                    """"precision":"part_of_day","tz":"UTC"}""",
            ),
            lunch["occurred"],
        )
        assertEquals(
            json(
                """{"start":"2026-01-04T22:45:00Z","end":"2026-01-04T23:15:00Z",""" +
                    """"precision":"within_30min","tz":"UTC"}""",
            ),
            snack["occurred"],
        )
        assertTrue(model.state.value.saved)
    }

    @Test
    fun anUnfinishedOrFutureRowBlocksTheRecap() {
        val model = RecapViewModel(fake(), zone, clock)
        model.setRow(RecapRow(0, "Dish 1", part = DayPart.EVENING))
        assertFalse(model.state.value.canSave)

        model.setRow(RecapRow(0, "Dish 1", part = DayPart.EVENING, portion = "usual"))
        assertTrue(model.state.value.canSave)

        model.setDate(LocalDate.of(2026, 1, 5))
        assertEquals(setOf(0), model.state.value.future)
        assertFalse(model.state.value.canSave)
    }

    @Test
    fun aRefusedRowStaysInTheRecap() {
        val engine = fake("store.record" to Fixtures.error("internal", "disk full"))
        val model = RecapViewModel(engine, zone, clock)
        model.setRow(RecapRow(0, "Dish 1", part = DayPart.MORNING, portion = "usual"))
        model.save()

        assertEquals(1, model.state.value.rows.size)
        assertEquals("Not saved: disk full", model.state.value.error)
        assertFalse(model.state.value.saved)
    }

    @Test
    fun repeatedIdenticalServingsStayRepeatedThroughPendingText() {
        val engine = fake()
        val model = form(engine)
        model.change("items") {
            it.withValue("items", json("""{"l":["Dish 1"]}""")["l"]).withText("items", "Dish 1")
        }
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        model.save()

        assertEquals(
            json("""{"items":["Dish 1","Dish 1"],"portion":"usual"}"""),
            records(engine)[0]["payload"],
        )
    }

    private fun kindFood() = parseKinds((parseResponse(Fixtures.kinds) as EngineResult.Ok).result)!!
        .first { it.id == FOOD_KIND }

    @Test
    fun tappingAnItemAndSpicierSavesAlignedKeysAndVariant() {
        val engine = fake()
        val model = form(engine)
        model.addFoodItem("Rice")
        model.addFoodItem("Stew")
        model.setFoodVariation("K2", FoodVariation(null, comparison = VARIATION_MORE))
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        val state = model.state.value
        assertEquals(
            listOf("Stew · spicier than usual"),
            variationLines(state.input.list("items"), foodItemKeys(state.input), foodVariations(state.input)),
        )
        model.save()

        assertEquals(
            json(
                """{"items":["Rice","Stew"],"portion":"usual","item_keys":["K1","K2"],""" +
                    """"variations":{"version":1,"observations":[{"item_key":"K2",""" +
                    """"dimension":"pungency","comparison":"more","scope":"item"}]}}""",
            ),
            records(engine)[0]["payload"],
        )
    }

    @Test
    fun variationsCanBeDirectSpicyWithoutAComparisonAndWholeMealScope() {
        val engine = fake()
        val model = form(engine)
        model.addFoodItem("Dish 1")
        model.setFoodVariation("K1", FoodVariation("K1", absolute = VARIATION_SPICY))
        model.addFoodItem("Dish 2")
        model.setFoodVariation(null, FoodVariation(null, comparison = VARIATION_USUAL))
        model.change("portion") { it.withValue("portion", JsonPrimitive("small")) }
        model.save()

        val payload = records(engine)[0]["payload"] as JsonObject
        val observations = (payload["variations"] as JsonObject)["observations"] as JsonArray
        assertEquals(2, observations.size)
        assertEquals(listOf("Dish 1 · spicy", "Whole meal · usual"), variationLines(payload))
    }

    @Test
    fun repeatedMealStartsCleanWithoutKeysObservationsOrTiming() {
        val engine = fake()
        val model = form(engine)
        model.applyMeal(RecentMeal(listOf("Rice", "Stew"), "usual", 3))
        val state = model.state.value
        assertTrue(foodItemKeys(state.input).isEmpty())
        assertTrue(foodVariations(state.input).isEmpty())
        model.save()
        assertEquals(
            json("""{"items":["Rice","Stew"],"portion":"usual"}"""),
            records(engine)[0]["payload"],
        )
    }

    @Test
    fun removingOneItemDropsOnlyItsKeyAndObservation() {
        var input = FormInput()
            .withValue("items", JsonArray(listOf("Rice", "Stew").map { JsonPrimitive(it) }))
        input = setFoodVariation(input, "K1", FoodVariation("K1", comparison = VARIATION_USUAL))
        input = setFoodVariation(input, "K2", FoodVariation("K2", comparison = VARIATION_MORE))
        val after = removeFoodItem(input, 0)
        assertEquals(listOf("Stew"), after.list("items"))
        assertEquals(listOf("K2"), foodItemKeys(after))
        val kept = foodVariations(after).single()
        assertEquals("K2", kept.itemKey)
        assertEquals(VARIATION_MORE, kept.comparison)
    }

    @Test
    fun replacingADishClearsItsObservationButKeepsOtherDishesIntact() {
        var input = FormInput()
            .withValue("items", JsonArray(listOf("Rice", "Stew").map { JsonPrimitive(it) }))
        input = setFoodVariation(input, "K2", FoodVariation("K2", comparison = VARIATION_MORE))
        val replaced = addFoodItem(removeFoodItem(input, 1), "Curry")
        assertEquals(listOf("Rice", "Curry"), replaced.list("items"))
        assertEquals(listOf("K1", "K2"), foodItemKeys(replaced))
        assertTrue(foodVariations(replaced).isEmpty())
        val checked = checkPayload(kindFood(), replaced.withValue("portion", JsonPrimitive("usual")))
        assertEquals(json("""{"k":["K1","K2"]}""")["k"], checked.payload["item_keys"])
    }

    @Test
    fun editingVariationsReplacesTheSameItemsLabelAndHistoryReadsPlainWords() {
        val payload = """{"items":["Rice","Stew"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", kind = "food", payload = payload),
            ),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        val before = model.state.value
        assertEquals(listOf("Rice", "Stew"), before.input.list("items"))
        assertTrue(foodFields(before.kind!!, before.level, before.input).none { it.name in FOOD_MANAGED_FIELDS })
        val stored = Json.parseToJsonElement(payload) as JsonObject
        assertEquals(listOf("Stew · spicier than usual"), variationLines(stored))
        val lines = describePayload(stored)
        assertTrue(lines.contains("Stew · spicier than usual"))
        assertTrue(lines.none { it.startsWith("Item keys") })

        model.setFoodVariation("K2", FoodVariation("K2", comparison = VARIATION_LESS))
        model.save()
        val changes = engine.calls.first { it.first == "store.edit" }.second["changes"] as JsonObject
        val saved = changes["payload"] as JsonObject
        val observations = (saved["variations"] as JsonObject)["observations"] as JsonArray
        assertEquals(1, observations.size)
        assertTrue(observations.toString().contains("\"comparison\":\"less\""))
        assertEquals(json("""{"k":["K1","K2"]}""")["k"], saved["item_keys"])
    }

    @Test
    fun aBrokenLegacyMealLinkIsExplainedAndCanBeRelinked() {
        var historyCalls = 0
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "store.history" -> {
                            historyCalls++
                            if (historyCalls == 1) {
                                Fixtures.entries(
                                    "versions",
                                    Fixtures.entry(
                                        kind = "food_after",
                                        payload = """{"meal":"gone","effects":["heavy"]}""",
                                    ),
                                )
                            } else {
                                Fixtures.error("not_found", "no such entry")
                            }
                        }
                        "store.current" -> Fixtures.entries(
                            "entries",
                            Fixtures.entry(
                                id = "m2", kind = "food",
                                payload = """{"items":["Rice"],"portion":"usual"}""",
                            ),
                        )
                        "store.edit" -> Fixtures.ok(Fixtures.entry(kind = "food_after", version = 2))
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val model = DetailViewModel(dynamic, "a1")
        model.refresh()
        val state = model.state.value as DetailState.Ready
        assertTrue(state.mealProblem.orEmpty().contains("no longer exists"))
        assertEquals(listOf("m2"), state.mealChoices.map { it.entryId })
        assertTrue(state.mealChoices.single().description.startsWith("Rice"))

        model.fixMealRef("m2")
        val edit = calls.last { it.first == "store.edit" }.second
        val payload = (edit["changes"] as JsonObject)["payload"] as JsonObject
        assertEquals("m2", (payload["meal"] as JsonPrimitive).content)
        assertEquals("[\"heavy\"]", payload["effects"].toString())
    }

    @Test
    fun variationSummaryParsesCountsSparseEntriesAndLabels() {
        val summary = """{"version":1,"dish":"Stew","dishes":[{"dish":"Stew","labelled_meals":1,""" +
            """"sparse":true,"comparisons":[{"category":"less","meals":0,"answered":0,""" +
            """"missing_follow_up":0,"heavy":0,"effects":{},"entry_ids":[]},""" +
            """{"category":"more","meals":1,"answered":0,"missing_follow_up":1,"heavy":0,""" +
            """"effects":{},"entry_ids":["m1"]}]}],"mixed_meals":[],"conflicting":[],""" +
            """"unclear_links":[],"note":"Descriptive only; nothing here is causal."}"""
        val engine = fake(
            "food.variation_summary" to Fixtures.ok(summary),
            "store.current" to Fixtures.entries(
                "entries",
                Fixtures.entry(id = "m1", kind = "food", payload = """{"items":["Stew"],"portion":"usual"}"""),
            ),
        )
        val model = FoodVariationsViewModel(engine, "Stew")
        val state = model.state.value
        assertEquals("Stew", state.dish)
        val dish = state.dishes.single()
        assertTrue(dish.sparse)
        assertEquals(1, dish.groups.size)
        assertEquals(
            "spicier than usual: 1 meal(s); no follow-ups yet; 1 missing follow-up(s)",
            dish.groups.single().describe(),
        )
        assertTrue(state.mealLabels["m1"].orEmpty().startsWith("Stew"))
        assertTrue(state.note.contains("causal"))
        val args = engine.calls.first { it.first == "food.variation_summary" }.second
        assertEquals("Stew", (args["dish"] as JsonPrimitive).content)
    }

    @Test
    fun editingAMealKeepsItsVariationFieldsHiddenButIntact() {
        val payload = """{"items":["Rice","Stew"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", kind = "food", payload = payload),
            ),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        val state = model.state.value
        assertTrue(foodFields(state.kind!!, state.level, state.input).none { it.name in FOOD_MANAGED_FIELDS })

        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        model.save()

        val changes = engine.calls.first { it.first == "store.edit" }.second["changes"] as JsonObject
        val saved = changes["payload"] as JsonObject
        assertEquals(json("""{"k":["K1","K2"]}""")["k"], saved["item_keys"])
        assertEquals(json("""{"k":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}""")["k"], saved["variations"])
        assertEquals(JsonPrimitive("large"), saved["portion"])
    }
}
