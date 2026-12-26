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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
            "engine.info" to Fixtures.ok("""{"engine":"0.1.0","db_id":"db-test"}"""),
            "diary.save_meal" to Fixtures.ok(
                """{"action_id":"ok","entry_id":"m1","version":2,"current_version":2,"time_shape":"instant","replayed":false}""",
            ),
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
        engine.calls.filter { it.first == "store.record" || it.first == "diary.save_meal" }.map { it.second }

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

        val saves = engine.calls.filter { it.first == "diary.save_meal" }.map { it.second }
        assertEquals(2, saves.size)
        val (lunch, snack) = saves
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
        model.setRow(RecapRow(0, "", part = DayPart.EVENING, portion = "usual"))
        assertFalse(model.state.value.canSave)

        model.setRow(RecapRow(0, "Dish 1", part = DayPart.EVENING, portion = "usual"))
        assertTrue(model.state.value.canSave)

        model.setDate(LocalDate.of(2026, 1, 5))
        assertEquals(setOf(0), model.state.value.future)
        assertFalse(model.state.value.canSave)
    }

    @Test
    fun aRefusedRowStaysInTheRecap() {
        val engine = fake("diary.save_meal" to Fixtures.error("internal", "disk full"))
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
        val call = engine.calls.first { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive("db-test"), call["instance"])
        assertEquals(JsonPrimitive("edit"), call["intent"])
        assertEquals(JsonPrimitive("m1"), call["entry_id"])
        assertEquals(JsonPrimitive(1), call["expected_version"])
        val saved = call["payload"] as JsonObject
        val observations = (saved["variations"] as JsonObject)["observations"] as JsonArray
        assertEquals(1, observations.size)
        assertTrue(observations.toString().contains("\"comparison\":\"less\""))
        assertEquals(json("""{"k":["K1","K2"]}""")["k"], saved["item_keys"])
        assertTrue(engine.calls.none { it.first == "store.edit" })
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

        val call = engine.calls.first { it.first == "diary.save_meal" }.second
        val saved = call["payload"] as JsonObject
        assertEquals(json("""{"k":["K1","K2"]}""")["k"], saved["item_keys"])
        assertEquals(json("""{"k":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}""")["k"], saved["variations"])
        assertEquals(JsonPrimitive("large"), saved["portion"])
    }

    @Test
    fun recapPreservesRepeatedServingsAndDetectsBatchDuplicates() {
        val row = RecapRow(0, "Dal, Dal, dal", part = DayPart.MIDDAY, portion = "usual")
        assertEquals(listOf("Dal", "Dal", "dal"), row.itemList)
        val model = RecapViewModel(fake(), zone, clock)
        model.setRow(RecapRow(0, "Dal", part = DayPart.MORNING, portion = "small"))
        model.addRow()
        model.setRow(RecapRow(1, "Dal", part = DayPart.EVENING, portion = "usual"))
        assertEquals(setOf(0, 1), model.state.value.duplicates)
    }

    @Test
    fun duplicateServingAddsFreshKeyAndUnsupportedVariationsStayReadOnly() {
        val model = form(fake())
        model.addFoodItem("Dal")
        model.setFoodVariation("K1", FoodVariation("K1", comparison = VARIATION_MORE))
        model.duplicateFoodItem(0)
        assertEquals(listOf("Dal", "Dal"), model.state.value.input.list("items"))
        assertEquals(listOf("K1", "K2"), foodItemKeys(model.state.value.input))
        assertEquals(VARIATION_MORE, foodVariationFor(model.state.value.input, "K1")?.comparison)
        assertEquals(null, foodVariationFor(model.state.value.input, "K2"))

        val v2 = """{"items":["Rice"],"portion":"usual","item_keys":["K1"],""" +
            """"variations":{"version":2,"observations":[{"future":true}]}}"""
        val v2Input = inputFrom(kindFood(), json(v2))
        assertTrue(hasUnsupportedVariations(v2Input))
        val checked = checkPayload(kindFood(), v2Input)
        assertEquals(json(v2)["variations"], checked.payload["variations"])
        assertEquals(json(v2)["item_keys"], checked.payload["item_keys"])
    }

    @Test
    fun clearingLastVariationOnEditSetsExplicitClearFlag() {
        val payload = """{"items":["Stew"],"portion":"usual","item_keys":["K1"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K1","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry(id = "m1", kind = "food", payload = payload)),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        model.setFoodVariation("K1", null)
        model.save()
        val call = engine.calls.first { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive(true), call["clear_variations"])
    }

    @Test
    fun removingOneOfTwoObservationsIsExplicitButChangingALabelIsNot() {
        val payload = """{"items":["Rice","Stew"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K1","dimension":"pungency","comparison":"usual","scope":"item"},""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry(id = "m1", kind = "food", payload = payload)),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        model.removeFoodItem(0)
        model.save()
        val call = engine.calls.first { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive(true), call["clear_variations"])
        val saved = call["payload"] as JsonObject
        assertEquals(listOf("Stew"), (saved["items"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(listOf("K2"), (saved["item_keys"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(1, ((saved["variations"] as JsonObject)["observations"] as JsonArray).size)

        // Relabelling the same observation keeps identity, so no clear flag is sent.
        val one = """{"items":["Stew"],"portion":"usual","item_keys":["K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val relabelEngine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry(id = "m1", kind = "food", payload = one)),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val relabel = FormViewModel(relabelEngine, FOOD_KIND, "m1", zone, clock)
        relabel.setFoodVariation("K2", FoodVariation("K2", comparison = VARIATION_LESS))
        relabel.save()
        val relabelCall = relabelEngine.calls.first { it.first == "diary.save_meal" }.second
        assertNull(relabelCall["clear_variations"])
        val observations = ((relabelCall["payload"] as JsonObject)["variations"] as JsonObject)["observations"] as JsonArray
        assertTrue(observations.toString().contains("\"comparison\":\"less\""))
    }

    @Test
    fun unknownVariationsVersionStaysReadOnlyOnEdit() {
        val v2 = """{"items":["Rice"],"portion":"usual","item_keys":["K1"],""" +
            """"variations":{"version":2,"observations":[{"future":true}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries("versions", Fixtures.entry(id = "m1", kind = "food", payload = v2)),
            "store.edit" to Fixtures.ok(Fixtures.entry(kind = "food", version = 2)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        assertTrue(model.state.value.readOnlyUnsupported)
        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        assertFalse(model.state.value.canSave)
        model.save()
        assertTrue(engine.calls.none { it.first == "store.edit" || it.first == "diary.save_meal" })
        assertEquals(json(v2)["variations"], model.state.value.input.values["variations"])
    }

    @Test
    fun pendingFoodTextIsAddedOnceAndClearedByAdd() {
        val engine = fake()
        val model = form(engine)
        model.change("items") { it.withText("items", "Dal") }
        assertEquals(json("""{"items":["Dal"]}"""), model.state.value.check?.payload)
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        model.save()
        assertEquals(json("""{"items":["Dal"],"portion":"usual"}"""), records(engine)[0]["payload"])

        val added = form(fake())
        added.change("items") { it.withText("items", "Dal") }
        added.addFoodItem("Dal")
        assertEquals("", added.state.value.input.texts["items"])
        assertEquals(listOf("Dal"), added.state.value.input.list("items"))
    }

    @Test
    fun recapKeepsIntendedDuplicateServingsAsTwoEntries() {
        val engine = fake()
        val model = RecapViewModel(engine, zone, clock)
        model.setRow(RecapRow(0, "Dal", part = DayPart.MIDDAY, portion = "usual"))
        model.addRow()
        model.setRow(RecapRow(1, "Dal", part = DayPart.EVENING, portion = "usual"))
        assertEquals(setOf(0, 1), model.state.value.duplicates)
        assertTrue(model.state.value.canSave)
        model.save()
        val payloads = engine.calls.filter { it.first == "diary.save_meal" }.map { it.second["payload"] }
        assertEquals(2, payloads.size)
        assertEquals(json("""{"items":["Dal"],"portion":"usual"}"""), payloads[0])
        assertEquals(json("""{"items":["Dal"],"portion":"usual"}"""), payloads[1])
    }

    @Test
    fun foodDraftsForDifferentCalendarDaysStaySeparate() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake()
        val dayA = LocalDate.of(2026, 1, 4)
        val dayB = LocalDate.of(2026, 1, 5)
        val a = FormViewModel(engine, FOOD_KIND, null, zone, clock, date = dayA, draftStore = store)
        a.change("items") { it.withValue("items", json("""{"l":["Dal"]}""")["l"]).withText("items", "Dal") }
        val b = FormViewModel(engine, FOOD_KIND, null, zone, clock, date = dayB, draftStore = store)
        b.change("portion") { it.withValue("portion", JsonPrimitive("small")) }

        val a2 = FormViewModel(engine, FOOD_KIND, null, zone, clock, date = dayA, draftStore = store)
        val b2 = FormViewModel(engine, FOOD_KIND, null, zone, clock, date = dayB, draftStore = store)
        assertEquals(
            listOf("Dal"),
            (a2.state.value.pendingDraft?.values?.get("items") as? JsonArray)
                ?.map { (it as JsonPrimitive).content },
        )
        assertEquals(
            "small",
            (b2.state.value.pendingDraft?.values?.get("portion") as? JsonPrimitive)?.content,
        )
    }

    @Test
    fun newEntryDraftPreservesTargetDatePrecisionAndDoesNotOverwrite() {
        val store = MemoryUnsavedDraftStore()
        var now = Instant.parse("2026-01-04T23:55:00Z")
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", kind = "food", payload = """{"items":["Rice"],"portion":"usual"}"""),
            ),
        )
        val first = FormViewModel(
            engine, FOOD_AFTER_KIND, null, zone, { now }, aboutMeal("m1"), draftStore = store,
        )
        first.change("effects") { it.withValue("effects", Json.parseToJsonElement("""["heavy"]""")) }
        val keyM1 = "food_after|today|meal:m1"
        val keyM2 = "food_after|today|meal:m2"
        assertEquals("2026-01-04", store.loadForm(keyM1)?.logicalDay)

        // Next day: the pending draft is offered, not overwritten by typing in a new session.
        now = Instant.parse("2026-01-05T10:00:00Z")
        val reopened = FormViewModel(
            engine, FOOD_AFTER_KIND, null, zone, { now }, aboutMeal("m1"), draftStore = store,
        )
        assertNotNull(reopened.state.value.pendingDraft)
        reopened.change("effects") { it.withValue("effects", Json.parseToJsonElement("""["fine"]""")) }
        val draftsM1 = store.loadFormDrafts(keyM1)
        assertEquals(2, draftsM1.size)
        assertTrue(
            draftsM1.any {
                ((it.values["effects"] as? JsonArray)?.single() as? JsonPrimitive)?.content == "heavy"
            },
        )

        // A second linked pending entry stays separate; discarding one leaves the other.
        val other = FormViewModel(
            engine, FOOD_AFTER_KIND, null, zone, { now }, aboutMeal("m2"), draftStore = store,
        )
        other.change("effects") { it.withValue("effects", Json.parseToJsonElement("""["light"]""")) }
        assertNotNull(store.loadForm(keyM2))
        reopened.discardDraft()
        // Discarding the pending "heavy" draft removes only that draft; active "fine" stays intact.
        assertEquals(
            listOf("fine"),
            store.loadFormDrafts(keyM1).map {
                ((it.values["effects"] as? JsonArray)?.single() as? JsonPrimitive)?.content
            },
        )
        assertNotNull(store.loadForm(keyM2))

        // Resume a fresh copy of the first draft: target, time and backfilled state survive.
        val store2 = MemoryUnsavedDraftStore()
        val seeded = FormViewModel(
            engine, FOOD_AFTER_KIND, null, zone, { Instant.parse("2026-01-04T23:55:00Z") },
            aboutMeal("m1"), draftStore = store2,
        )
        seeded.change("effects") { it.withValue("effects", Json.parseToJsonElement("""["heavy"]""")) }
        val resumed = FormViewModel(
            engine, FOOD_AFTER_KIND, null, zone, { now }, aboutMeal("m1"), draftStore = store2,
        )
        resumed.resumeDraft()
        assertEquals("m1", (resumed.state.value.input.values["meal"] as? JsonPrimitive)?.content)
        assertEquals(listOf("heavy"), resumed.state.value.input.list("effects"))
        assertEquals(
            WhenChoice.Exact(java.time.LocalDateTime.of(2026, 1, 4, 23, 55)),
            resumed.state.value.choice,
        )
        assertTrue(resumed.state.value.defaultBackfilled)
        resumed.save()
        val call = records(engine).last()
        assertEquals("2026-01-04T23:55:00Z", ((call["occurred"] as JsonObject)["start"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive(true), call["backfilled"])
    }

    @Test
    fun savingNewMealPreservesUnresolvedDraftAndResumingKeepsUnsavedEdits() {
        val store = MemoryUnsavedDraftStore()
        val engine = fake()

        // Leave unfinished meal A.
        val first = FormViewModel(engine, FOOD_KIND, null, zone, clock, draftStore = store)
        first.addFoodItem("Meal A")

        // Reopen Food, ignore banner, enter and save meal B.
        val second = FormViewModel(engine, FOOD_KIND, null, zone, clock, draftStore = store)
        assertEquals(listOf("Meal A"), second.state.value.pendingDraft?.toFormInput()?.list("items"))
        second.addFoodItem("Meal B")
        second.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        second.save()

        // Restart: meal A must still be available.
        val third = FormViewModel(engine, FOOD_KIND, null, zone, clock, draftStore = store)
        assertEquals(listOf("Meal A"), third.state.value.pendingDraft?.toFormInput()?.list("items"))

        // Typing meal C then resuming meal A must NOT silently replace C's unsaved edits.
        third.addFoodItem("Meal C")
        third.resumeDraft()
        assertEquals(listOf("Meal A"), third.state.value.input.list("items"))
        assertEquals(listOf("Meal C"), third.state.value.pendingDraft?.toFormInput()?.list("items"))
        assertTrue(third.state.value.draftMessage.orEmpty().contains("another draft"))
    }

    @Test
    fun sharedParserPreservesUnicodeCasePunctuationOrderAndDuplicates() {
        assertEquals(listOf("A", "B", "B"), parseFoodItems("A, B\nB"))
        assertEquals(listOf("A", "B", "B"), parseFoodItems("  A , , B\r\n B \n  "))
        assertEquals(
            listOf("Crème brûlée (w/ chai-spice)", "Grandma's Soup", "दाळ"),
            parseFoodItems(" Crème brûlée (w/ chai-spice), Grandma's Soup\n दाळ "),
        )
        assertEquals(listOf("Rice, dal\nwith ghee"), parseFoodItems("  Rice, dal\nwith ghee  ", keepAsOne = true))
        assertEquals(emptyList<String>(), parseFoodItems("   ", keepAsOne = true))
        assertEquals(emptyList<String>(), parseFoodItems(" , \n , "))

        assertTrue(hasAmbiguousFoodSeparator("A, B"))
        assertTrue(hasAmbiguousFoodSeparator("A\nB"))
        assertTrue(hasAmbiguousFoodSeparator("A\r\nB"))
        assertFalse(hasAmbiguousFoodSeparator("Rice & Dal"))
        assertFalse(hasAmbiguousFoodSeparator("   "))
    }

    @Test
    fun duplicateServingsKeepTheirOwnKeysAcrossReorderRemoveUndoAndEdit() {
        val model = form(fake())
        model.addFoodItem("B")
        model.addFoodItem("B")
        model.setFoodVariation("K2", FoodVariation("K2", comparison = VARIATION_MORE))

        // Reorder: second serving (K2, more) moves to index 0, keeping K2 attached to it.
        model.moveFoodItem(1, 0)
        assertEquals(listOf("B", "B"), model.state.value.input.list("items"))
        assertEquals(listOf("K2", "K1"), foodItemKeys(model.state.value.input))
        assertEquals(VARIATION_MORE, foodVariationFor(model.state.value.input, "K2")?.comparison)
        assertNull(foodVariationFor(model.state.value.input, "K1"))

        // Remove the unlabelled serving (index 1 = K1); K2 keeps its observation.
        model.removeFoodItem(1)
        assertEquals(listOf("B"), model.state.value.input.list("items"))
        assertEquals(listOf("K2"), foodItemKeys(model.state.value.input))
        assertEquals(VARIATION_MORE, foodVariationFor(model.state.value.input, "K2")?.comparison)

        // Undo reinserts a fresh serving with a new key without touching K2's observation.
        model.undoRemoveFoodItem()
        assertEquals(listOf("B", "B"), model.state.value.input.list("items"))
        val keysAfterUndo = foodItemKeys(model.state.value.input)
        assertEquals("K2", keysAfterUndo[0])
        assertTrue(keysAfterUndo[1] != "K2")
        assertEquals(VARIATION_MORE, foodVariationFor(model.state.value.input, "K2")?.comparison)
        assertNull(foodVariationFor(model.state.value.input, keysAfterUndo[1]))

        // Remove K2 explicitly: observation is cleared and undo never resurrects it.
        model.removeFoodItem(0)
        assertTrue(foodVariations(model.state.value.input).isEmpty())
        assertEquals(listOf(keysAfterUndo[1]), foodItemKeys(model.state.value.input))
        model.undoRemoveFoodItem()
        assertTrue(foodVariations(model.state.value.input).isEmpty())
    }

    @Test
    fun addFoodItemsConsumesPendingTextExactlyOnceAndRespectsKeepAsOne() {
        val split = form(fake())
        split.change("items") { it.withText("items", "A, B\nB") }
        split.addFoodItems("A, B\nB", keepAsOne = false)
        assertEquals(listOf("A", "B", "B"), split.state.value.input.list("items"))
        assertEquals("", split.state.value.input.texts["items"])
        // Repeated IME Done / Add with empty pending text is a no-op.
        split.addFoodItems(split.state.value.input.texts["items"].orEmpty())
        assertEquals(listOf("A", "B", "B"), split.state.value.input.list("items"))

        val single = form(fake())
        single.change("items") { it.withText("items", "Rice, dal") }
        single.addFoodItems("Rice, dal", keepAsOne = true)
        assertEquals(listOf("Rice, dal"), single.state.value.input.list("items"))
        assertEquals("", single.state.value.input.texts["items"])
    }

    @Test
    fun repeatMealDropsVariationsKeysTimeAndLinks() {
        val model = form(fake())
        model.addFoodItem("Old")
        model.setFoodVariation("K1", FoodVariation("K1", comparison = VARIATION_MORE))
        model.change("hunger_before") { it.withValue("hunger_before", JsonPrimitive(2)) }
        model.change("liking") { it.withValue("liking", JsonPrimitive(1)) }
        model.setWhen(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING))

        model.applyMeal(RecentMeal(listOf("Idli", "Sambar"), "small", 5))
        val state = model.state.value
        assertEquals(listOf("Idli", "Sambar"), state.input.list("items"))
        assertEquals(JsonPrimitive("small"), state.input.values["portion"])
        assertTrue(foodItemKeys(state.input).isEmpty())
        assertTrue(foodVariations(state.input).isEmpty())
        assertNull(state.input.values["hunger_before"])
        assertNull(state.input.values["liking"])
        assertNull(state.input.values["meal"])
        assertEquals(WhenChoice.Part(LocalDate.of(2026, 1, 2), DayPart.EVENING), state.choice)
    }

    @Test
    fun manualFoodEditRoutesThroughDiarySaveMealWithExpectedVersionAndStableActionId() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var failNext = true
        val payload = """{"items":["Rice","Stew"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-1"}""")
                        "food.recent_items" -> Fixtures.ok("""{"items":[]}""")
                        "food.recent_meals" -> Fixtures.ok("""{"meals":[]}""")
                        "pack.dishes" -> Fixtures.ok("""{"items":[]}""")
                        "store.history" -> Fixtures.entries(
                            "versions",
                            Fixtures.entry(id = "m1", version = 3, kind = "food", payload = payload),
                        )
                        "diary.save_meal" -> if (failNext) {
                            failNext = false
                            Fixtures.error("internal", "temporary failure")
                        } else {
                            Fixtures.ok("""{"action_id":"ok","entry_id":"m1","version":4,"current_version":4,"time_shape":"instant","replayed":false}""")
                        }
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val model = FormViewModel(dynamic, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        model.setFoodVariation("K2", null)
        model.save()

        val firstCall = calls.filter { it.first == "diary.save_meal" }.single().second
        val firstActionId = (firstCall["action_id"] as JsonPrimitive).content
        assertEquals(JsonPrimitive("db-1"), firstCall["instance"])
        assertEquals(JsonPrimitive("edit"), firstCall["intent"])
        assertEquals(JsonPrimitive("m1"), firstCall["entry_id"])
        assertEquals(JsonPrimitive(3), firstCall["expected_version"])
        assertEquals(JsonPrimitive(true), firstCall["clear_variations"])
        assertTrue(calls.none { it.first == "store.edit" })
        assertFalse(model.state.value.saved)
        val persisted = pending.load("edit_m1_v3")
        assertNotNull(persisted)
        assertEquals(firstActionId, persisted?.actionId)
        assertEquals("db-1", persisted?.instance)
        assertEquals(true, persisted?.clearVariations)
        assertNotNull(persisted?.payloadJson)

        // Retrying the same unchanged edit reuses the exact same action_id.
        model.save()
        val secondCall = calls.filter { it.first == "diary.save_meal" }.last().second
        assertEquals(firstActionId, (secondCall["action_id"] as JsonPrimitive).content)
        assertTrue(model.state.value.saved)
        assertNull(pending.load("edit_m1_v3"))
    }

    @Test
    fun staleConflictOnManualFoodEditKeepsUserInput() {
        val engine = fake(
            "engine.info" to Fixtures.ok("""{"engine":"0.1.0","db_id":"db-1"}"""),
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", version = 2, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
            ),
            "diary.save_meal" to Fixtures.error("conflict", "entry m1 is at version 3, expected 2"),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        model.save()

        assertTrue(model.state.value.conflict)
        assertFalse(model.state.value.saved)
        assertEquals("This meal changed since you opened it. Your edits are kept below.", model.state.value.error)
        assertEquals(JsonPrimitive("large"), model.state.value.input.values["portion"])
    }

    @Test
    fun missingDbIdFailsSafelyWithoutFallingBackToStoreEdit() {
        val engine = fake(
            "engine.info" to Fixtures.ok("{}"),
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", version = 5, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
            ),
            "store.edit" to Fixtures.ok(Fixtures.entry(id = "m1", kind = "food", version = 6)),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        assertNull(model.state.value.reviewedInstance)
        model.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        model.save()

        assertFalse(model.state.value.saved)
        assertEquals("Not saved: could not verify database instance.", model.state.value.error)
        assertTrue(engine.calls.none { it.first == "store.edit" })
        assertTrue(engine.calls.none { it.first == "diary.save_meal" })
    }

    @Test
    fun reviewedInstanceIsBoundAtLoadTimeAndNotSwappedAtSaveTime() {
        var currentDbId = "db-1"
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"$currentDbId"}""")
                        "food.recent_items" -> Fixtures.ok("""{"items":[]}""")
                        "food.recent_meals" -> Fixtures.ok("""{"meals":[]}""")
                        "pack.dishes" -> Fixtures.ok("""{"items":[]}""")
                        "store.history" -> Fixtures.entries(
                            "versions",
                            Fixtures.entry(id = "m1", version = 2, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
                        )
                        "diary.save_meal" -> Fixtures.ok("""{"action_id":"ok","entry_id":"m1","version":3,"current_version":3,"time_shape":"instant","replayed":false}""")
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val model = FormViewModel(dynamic, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        assertEquals("db-1", model.state.value.reviewedInstance)

        // Simulate database restore AFTER load and BEFORE save.
        currentDbId = "db-2"
        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        model.save()

        val saveCall = calls.single { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive("db-1"), saveCall["instance"])
        assertTrue(calls.none { it.first == "store.edit" })
    }

    @Test
    fun pendingManualFoodEditRecoversInNewFormViewModelAndMintsFreshIdWhenChanged() {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var failNext = true
        val dynamic = object : Engine {
            override suspend fun call(op: String, args: JsonObject): EngineResult {
                calls += op to args
                return parseResponse(
                    when (op) {
                        "kinds.list" -> Fixtures.kinds
                        "settings.get" -> Fixtures.ok("""{"rollover_hour":3,"home_tiles":{"pinned":[],"hidden":[],"order":[]}}""")
                        "engine.info" -> Fixtures.ok("""{"engine":"0.1.0","db_id":"db-1"}""")
                        "food.recent_items" -> Fixtures.ok("""{"items":[]}""")
                        "food.recent_meals" -> Fixtures.ok("""{"meals":[]}""")
                        "pack.dishes" -> Fixtures.ok("""{"items":[]}""")
                        "store.history" -> Fixtures.entries(
                            "versions",
                            Fixtures.entry(id = "m1", version = 3, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
                        )
                        "diary.save_meal" -> if (failNext) {
                            failNext = false
                            Fixtures.error("internal", "network drop")
                        } else {
                            Fixtures.ok("""{"action_id":"ok","entry_id":"m1","version":4,"current_version":4,"time_shape":"instant","replayed":false}""")
                        }
                        else -> Fixtures.error("unknown_op", op)
                    },
                )
            }
        }
        val pending = MemoryPendingDiaryActionStore()
        val first = FormViewModel(dynamic, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        first.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        first.save()

        val firstActionId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content
        assertNotNull(pending.load("edit_m1_v3"))

        // Reopen in a brand-new FormViewModel: exact pending command is recovered and reuses action_id.
        val recovered = FormViewModel(dynamic, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        assertEquals(JsonPrimitive("large"), recovered.state.value.input.values["portion"])
        recovered.save()
        val recoveredActionId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content
        assertEquals(firstActionId, recoveredActionId)
        assertNull(pending.load("edit_m1_v3"))

        // Second scenario: user changes payload after failure -> mints a fresh action_id.
        failNext = true
        val third = FormViewModel(dynamic, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        third.change("portion") { it.withValue("portion", JsonPrimitive("usual")) }
        third.save()
        val oldId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content
        third.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        third.save()
        val newId = (calls.last { it.first == "diary.save_meal" }.second["action_id"] as JsonPrimitive).content
        assertTrue(newId != oldId)
    }

    @Test
    fun pendingActionSaveFailureAbortsDiarySaveMealDispatch() {
        val failingPending = MemoryPendingDiaryActionStore(failSaves = true)
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", version = 2, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
            ),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock, pendingActionStore = failingPending)
        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        model.save()

        assertFalse(model.state.value.saved)
        assertEquals("Could not save pending action safely. Nothing was sent.", model.state.value.error)
        assertTrue(engine.calls.none { it.first == "diary.save_meal" })
        assertTrue(engine.calls.none { it.first == "store.edit" })
    }

    @Test
    fun sparseManualFoodEditAllowsAddingItemWithoutInventingPortionAndKeepsEntryId() {
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m-quick", version = 1, kind = "food", payload = "{}"),
            ),
            "diary.save_meal" to Fixtures.ok(
                """{"action_id":"ok","entry_id":"m-quick","version":2,"current_version":2,"time_shape":"instant","replayed":false}""",
            ),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m-quick", zone, clock)
        assertTrue(model.state.value.allowSparseFood)
        assertTrue(model.state.value.canSave)

        model.addFoodItem("Dal")
        assertTrue(model.state.value.canSave)
        model.save()

        val call = engine.calls.single { it.first == "diary.save_meal" }.second
        assertEquals(JsonPrimitive("m-quick"), call["entry_id"])
        assertEquals(JsonPrimitive(1), call["expected_version"])
        assertEquals(json("""{"items":["Dal"]}"""), call["payload"])
        assertNull((call["payload"] as JsonObject)["portion"])
        assertTrue(model.state.value.saved)
    }

    @Test
    fun staleInstanceErrorOnManualFoodEditClearsPendingAndKeepsEdits() {
        val staleErr =
            """{"v":1,"id":"1","ok":false,"error":{"code":"conflict","message":"stale db","detail":{"reason":"stale_instance"}}}"""
        val pending = MemoryPendingDiaryActionStore()
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", version = 2, kind = "food", payload = """{"items":["Rice"],"portion":"small"}"""),
            ),
            "diary.save_meal" to staleErr,
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock, pendingActionStore = pending)
        model.change("portion") { it.withValue("portion", JsonPrimitive("large")) }
        model.save()

        assertTrue(model.state.value.conflict)
        assertFalse(model.state.value.saved)
        assertEquals(
            "The database changed since you opened this meal. Your edits are kept below.",
            model.state.value.error,
        )
        assertEquals(JsonPrimitive("large"), model.state.value.input.values["portion"])
        assertNull(pending.load("edit_m1_v2"))
    }

    @Test
    fun duplicateServingsReorderRemoveUndoAndEditSavesAlignedKeysThroughDiarySaveMeal() {
        val payload = """{"items":["B","B"],"portion":"usual","item_keys":["K1","K2"],""" +
            """"variations":{"version":1,"observations":[""" +
            """{"item_key":"K2","dimension":"pungency","comparison":"more","scope":"item"}]}}"""
        val engine = fake(
            "store.history" to Fixtures.entries(
                "versions",
                Fixtures.entry(id = "m1", version = 1, kind = "food", payload = payload),
            ),
        )
        val model = FormViewModel(engine, FOOD_KIND, "m1", zone, clock)
        model.moveFoodItem(1, 0)
        model.removeFoodItem(1)
        model.undoRemoveFoodItem()
        model.setFoodVariation("K2", FoodVariation("K2", comparison = VARIATION_LESS))
        model.save()

        val call = engine.calls.single { it.first == "diary.save_meal" }.second
        val saved = call["payload"] as JsonObject
        val savedKeys = (saved["item_keys"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals("K2", savedKeys[0])
        val obs = ((saved["variations"] as JsonObject)["observations"] as JsonArray).single() as JsonObject
        assertEquals(JsonPrimitive("K2"), obs["item_key"])
        assertEquals(JsonPrimitive(VARIATION_LESS), obs["comparison"])
    }
}
