package org.bobine.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A page enters once (#300): each page's content takes its placeholders' place through the one
 * transition the pages share ([Arriving]), never one of its own, whose default grows the content.
 */
class OneEntranceTest {
    private val sources = File("src/main/java/org/bobine/app")

    @Test
    fun each_page_changes_through_the_shared_transition() {
        for (page in PAGES) {
            val text = File(sources, page).readText()
            assertFalse("$page has a transition of its own", text.contains("AnimatedContent("))
            assertTrue("$page does not use the shared transition", text.contains("Arriving("))
        }
    }

    private companion object {
        val PAGES = listOf(
            "HomeScreen.kt",
            "FilmScreen.kt",
            "SeriesScreen.kt",
            "PersonScreen.kt",
            "CollectionScreens.kt",
            "SeerrScreens.kt",
            "GridScreens.kt",
            "ListsScreens.kt",
        )
    }
}
