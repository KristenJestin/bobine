package org.bobine.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.percentOffset
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.png
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A library's sort, filters and alphabet (#239), on the real app and the real Rust core over the
 * fake server: the pills, a sheet, a filtered grid, the alphabet under a finger, nothing matches.
 * The server filters; the fake answers each filter's request with what Jellyfin would.
 */
class LibraryToolsOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(text: String, timeoutMs: Long = 20_000): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { shown(text) } }
        return shown(text)
    }

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs, condition) }
        return condition()
    }

    /** Taps [text] in the sheet, drawn over the rest. */
    private fun choose(text: String) = rule.onAllNodes(hasText(text)).onLast().performClick()

    private fun signIn(server: FakeServer): Boolean {
        rule.waitUntil(20_000) { tagged("address") }
        // The field holds the last test's server.
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        return waitFor("Continue watching")
    }

    private fun countShown(total: Int) =
        rule.onAllNodes(hasTestTag("count") and hasText("$total")).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun a_library_is_sorted_filtered_and_jumped_through() {
        FakeServer(LIBRARY).use { server ->
            assertTrue("the Home never came", signIn(server))
            rule.onNodeWithTag("library-Films").performClick()
            assertTrue("the library has no tools", waitUntil { tagged("sort") })
            assertTrue("the library shows no poster", waitFor(TITLES.first()))
            assertTrue("the count is not the library's", waitUntil { countShown(TITLES.size) })
            val pills = screenshot("tools")
            assertTrue("no alphabet beside a grid by title", tagged("alphabet"))

            rule.onNodeWithTag("chip-genre").performClick()
            assertTrue("the genres never came", waitFor("Western"))
            val sheet = screenshotAfter("sheet", pills)
            choose("Drama")
            assertTrue("the dramas never came", waitUntil { countShown(DRAMAS.size) })
            rule.onNodeWithTag("chip-decade").performClick()
            assertTrue("the decades never came", waitFor("1990s"))
            choose("1990s")
            assertTrue("the nineties' dramas never came", waitUntil { countShown(NINETIES_DRAMAS.size) })
            assertTrue("the genre's chip does not name it", rule.onAllNodes(hasTestTag("chip-genre") and hasText("Drama")).fetchSemanticsNodes().isNotEmpty())
            val filtered = screenshotAfter("filtered", sheet)
            assertTrue("a title outside the filters is shown", !shown(TITLES.first { it !in NINETIES_DRAMAS }))

            rule.onNodeWithTag("remove-genre").performClick()
            rule.onNodeWithTag("remove-decade").performClick()
            assertTrue("the crosses do not show the library again", waitUntil { countShown(TITLES.size) })

            // A finger on M: the grid goes to the first title of M, the letter large beside it.
            val m = (LETTERS.indexOf('M') + 0.5f) / LETTERS.size
            rule.onNodeWithTag("alphabet").performTouchInput { down(percentOffset(0.5f, m)) }
            assertTrue("the letter is not shown under the finger", waitUntil(5_000) { tagged("letter") })
            assertTrue("the grid did not go to M", waitFor(FIRST_OF_M))
            screenshotAfter("alphabet", filtered)
            rule.onNodeWithTag("alphabet").performTouchInput { up() }
            assertTrue("the letter stays once the finger left", waitUntil(5_000) { !tagged("letter") })

            rule.onNodeWithTag("chip-genre").performClick()
            assertTrue(waitFor("Western"))
            choose("Western")
            assertTrue("nothing says no title matches", waitFor("Nothing matches these filters."))
            val nothing = screenshot("nothing-matches")
            rule.onNodeWithTag("clear-filters").performClick()
            assertTrue("Clear does not show the library again", waitUntil { countShown(TITLES.size) })

            rule.onNodeWithTag("sort").performClick()
            assertTrue(waitFor("Release year"))
            screenshotAfter("sort", nothing)
            choose("Rating")
            assertTrue("the line does not say the sort", waitUntil { rule.onAllNodes(hasTestTag("sorted") and hasText("Best rated first")).fetchSemanticsNodes().isNotEmpty() })
            assertTrue("the alphabet stays under another sort", waitUntil(5_000) { !tagged("alphabet") })
            assertTrue(
                "the best rated are not asked first",
                server.requests.any { it.contains("sortBy=CommunityRating", ignoreCase = true) && it.contains("Descending") },
            )
        }
    }

    companion object {
        /** Invented titles, from A to Z. */
        val TITLES = listOf(
            "Amber Fields", "Arrow Creek", "Bell Harbour", "Black Pines", "Cinder Lane", "Copper Sky", "Dune Lantern",
            "Ember Road", "Fallow Moon", "Glass River", "Granite Bay", "Hollow Tide", "Iron Meadow", "Juniper Gate",
            "Kestrel Point", "Lantern Hill", "Linen Coast", "Marsh Light", "Moss Valley", "North Wind", "Oak Hollow",
            "Pale Shore", "Quarry Bell", "Quiet Harbour", "Raven Gate", "Salt Marsh", "Silver Reed", "Stone Pier",
            "Thistle Down", "Tide Mill", "Umber Hill", "Velvet Dusk", "Willow Ford", "Winter Quay", "Yarrow Field",
            "Zephyr Line",
        ).sorted()
        /** A genre whose chip is longer than a narrow phone with the largest font (#301). */
        const val LONG_GENRE = "Science Fiction and Fantasy Adventures"
        val FIRST_OF_M = TITLES.first { it.startsWith("M") }
        private val BEFORE_M = TITLES.count { it.lowercase() < "m" }

        private fun id(at: Int) = "f1" + at.toString().padStart(31, '0')
        private fun year(at: Int) = 1950 + at * 7 % 70
        private fun drama(at: Int) = at % 3 == 0
        private fun json(at: Int) = film(id(at), TITLES[at], year(at), ""","Genres":["${if (drama(at)) "Drama" else "Mystery"}"]""")

        val DRAMAS = TITLES.indices.filter(::drama).map { TITLES[it] }
        val NINETIES = TITLES.indices.filter { year(it) in 1990..1999 }.map { TITLES[it] }
        val NINETIES_DRAMAS = TITLES.indices.filter { drama(it) && year(it) in 1990..1999 }.map { TITLES[it] }

        private fun page(at: List<Int>, total: Int = at.size) =
            """{"Items":[${at.joinToString(",") { json(it) }}],"TotalRecordCount":$total}"""

        val LIBRARY: Map<String, Any> = ROUTES + mapOf(
            "/Items?ParentId=$FILMS" to page(TITLES.indices.toList()),
            "/Items?ParentId=$FILMS&NameLessThan=m" to page(listOf(0), BEFORE_M),
            "/Items?ParentId=$FILMS&StartIndex=$BEFORE_M" to page(TITLES.indices.drop(BEFORE_M), TITLES.size),
            "/Items?ParentId=$FILMS&Genres=Drama" to page(TITLES.indices.filter(::drama)),
            "/Items?ParentId=$FILMS&Genres=Drama&Years=*" to page(TITLES.indices.filter { drama(it) && year(it) in 1990..1999 }),
            "/Items?ParentId=$FILMS&Years=*" to page(TITLES.indices.filter { year(it) in 1990..1999 }),
            "/Items?ParentId=$FILMS&Genres=Western" to items(),
            "/Genres" to items(
                """{"Name":"Drama","Id":"g1"}""",
                """{"Name":"Mystery","Id":"g2"}""",
                """{"Name":"Western","Id":"g3"}""",
                """{"Name":"$LONG_GENRE","Id":"g4"}""",
            ),
            "/Items/Filters" to """{"Genres":[],"Tags":[],"OfficialRatings":[],"Years":[${TITLES.indices.map(::year).distinct().sorted().joinToString(",")}]}""",
        ) + TITLES.indices.map { "/Items/${id(it)}/Images/Primary" to png(it * 10f) }
    }
}
