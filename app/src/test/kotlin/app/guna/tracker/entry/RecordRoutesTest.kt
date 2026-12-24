package app.guna.tracker.entry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordRoutesTest {
    private val catalogueTiles: List<Tile> by lazy {
        val result = Json.parseToJsonElement(Fixtures.kinds).jsonObject["result"]!!
        tiles(requireNotNull(parseKinds(result)), emptyList())
    }
    private val routes by lazy { recordRoutes(catalogueTiles) }

    @Test
    fun everyCatalogueTileAppearsOnceInAKnownGroup() {
        for (tile in catalogueTiles) {
            val matches = routes.filter { it.kind == tile.kind }
            assertEquals("kind ${tile.kind}", 1, matches.size)
            assertFalse("kind ${tile.kind} in Other", matches.single().group == "Other")
        }
        assertTrue(routes.none { it.group == "Other" })
        assertEquals(1, routes.count { it.kind == "hunch" })
    }

    @Test
    fun explanatoryRowsCannotBeOpenedAndSayHowToReachTheirParent() {
        val afterMeal = routes.single { it.kind == "food_after" }
        val outcome = routes.single { it.kind == "hunch_outcome" }
        assertEquals("Open the meal, then choose How did it sit?", afterMeal.note)
        assertEquals("Open the hunch, then answer it.", outcome.note)
        assertTrue(routes.filter { it.note == null }.none { it.kind == "food_after" })
    }

    @Test
    fun everydayWordsFindTheirKinds() {
        fun kindsFor(query: String) = filterRoutes(routes, query).map { it.kind }
        assertTrue("food" in kindsFor("I ate"))
        assertTrue("exercise" in kindsFor("walked"))
        assertTrue("bowel" in kindsFor("gas"))
        assertTrue("sleep" in kindsFor("rested"))
        assertTrue("effect_check" in kindsFor("felt different"))
        assertTrue("note" in kindsFor("felt different"))
    }

    @Test
    fun blankQueryReturnsEveryPublicRoute() {
        val all = filterRoutes(routes, "   ")
        assertEquals(routes.size - routes.count { it.private }, all.size)
    }

    @Test
    fun privateKindsAreHiddenByDefaultFoundByNameAndShownOnRequest() {
        val privateKinds = setOf("libido", "sexual_activity")
        assertTrue(routes.filter { it.private }.map { it.kind }.toSet() == privateKinds)
        assertTrue(filterRoutes(routes, "").none { it.kind in privateKinds })
        assertTrue(filterRoutes(routes, "", showPrivate = true).map { it.kind }.containsAll(privateKinds))
        assertTrue("libido" in filterRoutes(routes, "libido").map { it.kind })
        assertTrue("sexual_activity" in filterRoutes(routes, "Sexual activity").map { it.kind })
        // A few letters on the way to another word never bring one up.
        for (start in listOf("li", "se", "sexual act")) {
            assertTrue(start, filterRoutes(routes, start).none { it.kind in privateKinds })
        }
        // A private route is not found through its group name.
        assertFalse("libido" in filterRoutes(routes, "feelings").map { it.kind })
    }

    @Test
    fun unmatchedWordsFindNoRoute() {
        assertTrue(filterRoutes(routes, "zzqq").isEmpty())
        assertNotNull(routes.firstOrNull { it.kind == "note" })
    }
}
