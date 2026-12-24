package org.bobine.app

import org.bobine.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the pages show the mark (#346): which pose, from the state and the seconds it moved. */
class ReelingTest {
    @Test
    fun pulling_a_little_and_letting_go_unwinds_the_mark() {
        val little = pullPose(0.3f, PullPhase.Pulling, seconds = 1f)
        assertEquals("the arc follows the finger", 108f, little.sweep, 0.001f)
        assertEquals("the holes too", -72f, little.holesTurn, 0.001f)
        assertEquals(listOf(0.3f, 0.3f, 0.3f), little.holes)
        assertEquals("it shows as it comes", 0.5f, little.alpha, 0.001f)
        assertEquals("smaller", 0.72f, pullScale(0.3f, PullPhase.Pulling), 0.001f)
        // Let go: Material takes the pull back to nothing, and the mark with it.
        val gone = pullPose(0f, PullPhase.Pulling, seconds = 1f)
        assertEquals(0f, gone.sweep, 0f)
        assertEquals(0f, gone.alpha, 0f)
    }

    @Test
    fun pulling_whole_and_letting_go_waits_then_goes_with_the_page() {
        val whole = pullPose(1f, PullPhase.Pulling, seconds = null)
        assertEquals("whole where letting go refreshes", 360f, whole.sweep, 0f)
        assertEquals(1f, whole.alpha, 0f)
        assertEquals(1f, pullScale(1f, PullPhase.Pulling), 0f)
        assertEquals("further, it stays whole", 1f, pullScale(1.4f, PullPhase.Pulling), 0f)
        assertEquals("it waits", waitingPose(0.6f), pullPose(1f, PullPhase.Waiting, 0.6f))
        assertEquals("the end", endPose(0.1f), pullPose(1f, PullPhase.Ending, 0.1f))
        val leaving = pullPose(0.4f, PullPhase.Leaving, seconds = null)
        assertEquals("whole as it goes up with the page", 360f, leaving.sweep, 0f)
        assertEquals(0.4f, leaving.alpha, 0.001f)
        assertEquals(1f, pullScale(0.4f, PullPhase.Leaving), 0f)
    }

    @Test
    fun with_the_featured_picture_on_top_the_mark_waits_whole_below_the_status_bar() {
        // 80 the threshold, 30 the status bar, 40 the mark, in pixels.
        assertEquals("the page goes down by the threshold and the inset", 110f, pullShift(1f, 80f, 30f), 0.001f)
        assertEquals("by the pull's share of them", 55f, pullShift(0.5f, 80f, 30f), 0.001f)
        val top = pullMarkTop(1f, 80f, 30f, 40f)
        assertEquals("its middle halfway down the room below the inset", 50f, top, 0.001f)
        assertTrue("under the bar", top >= 30f)
        assertTrue("above the page", top + 40f <= pullShift(1f, 80f, 30f))
        // Under the title row, no inset: as before.
        assertEquals(80f, pullShift(1f, 80f, 0f), 0f)
        assertEquals(20f, pullMarkTop(1f, 80f, 0f, 40f), 0f)
    }

    @Test
    fun a_title_downloads_its_arc_follows_a_hole_at_each_third_then_the_sign_of_a_title_on_the_phone() {
        assertEquals(DownloadShows.ARROW, downloadShows(null, ending = false))
        assertEquals(DownloadShows.MARK, downloadShows(DownloadState.Queued, ending = false))
        assertEquals(DownloadShows.MARK, downloadShows(DownloadState.Downloading, ending = false))
        val coming = downloadPose(DownloadState.Downloading, 0.75f, seconds = 2f)
        assertEquals(270f, coming.sweep, 0.01f)
        assertEquals("two holes lit", listOf(1f, 1f, 0.22f), coming.holesAlpha.map { Math.round(it * 100) / 100f })
        assertEquals("the end jumps where it came", DownloadShows.MARK, downloadShows(DownloadState.Done, ending = true))
        assertEquals(DownloadShows.ON_PHONE, downloadShows(DownloadState.Done, ending = false))
        assertEquals(DownloadShows.ARROW, downloadShows(DownloadState.Paused("Paused"), ending = false))
    }

    @Test
    fun only_the_row_downloading_now_moves() {
        assertTrue(downloadMoves(DownloadState.Downloading, offline = false, animations = true))
        assertFalse("queued", downloadMoves(DownloadState.Queued, offline = false, animations = true))
        assertFalse("paused", downloadMoves(DownloadState.Paused("Paused"), offline = false, animations = true))
        assertFalse("failed", downloadMoves(DownloadState.Failed("Failed"), offline = false, animations = true))
        assertFalse("with no server nothing comes", downloadMoves(DownloadState.Downloading, offline = true, animations = true))
        // Still, its arc where it stopped and its holes as lit.
        val paused = downloadPose(DownloadState.Paused("Paused"), 0.4f, seconds = 3f)
        assertEquals(144f, paused.sweep, 0.01f)
        assertEquals(0f, paused.holesTurn, 0f)
        assertEquals(1f, paused.holesAlpha[0], 0.001f)
        assertEquals(0f, downloadPose(DownloadState.Queued, 0f, seconds = 3f).holesTurn, 0f)
    }

    @Test
    fun the_start_with_a_server_slow_to_answer_waits() {
        assertEquals(waitingPose(1.2f), unreachablePose(asking = true, back = false, seconds = 1.2f))
        assertEquals(Float.POSITIVE_INFINITY, unreachableMoves(asking = true), 0f)
    }

    @Test
    fun no_server_the_ball_falls_and_try_again_brings_it_back() {
        assertEquals(lostPose(0.8f), unreachablePose(asking = false, back = false, seconds = 0.8f))
        assertEquals("it stops once still", LOST_STILL_S, unreachableMoves(asking = false), 0f)
        assertEquals("Try again: the ball climbs back", backPose(0.2f), unreachablePose(asking = true, back = true, seconds = 0.2f))
    }

    @Test
    fun with_the_animations_off_nothing_moves_and_each_state_still_reads() {
        assertFalse(downloadMoves(DownloadState.Downloading, offline = false, animations = false))
        assertEquals("waiting: the plain mark", ReelPose(), unreachablePose(asking = true, back = true, seconds = null))
        val lost = unreachablePose(asking = false, back = false, seconds = null)
        assertEquals("lost: the arc empty", 0f, lost.sweep, 0f)
        assertEquals("the ball at the bottom", 90f, lost.ball!!, 0f)
        assertEquals("the holes dimmed", listOf(0.25f, 0.25f, 0.25f), lost.holesAlpha)
        val coming = downloadPose(DownloadState.Downloading, 0.5f, seconds = null)
        assertEquals("the arc the progress", 180f, coming.sweep, 0.01f)
        assertEquals(0f, coming.holesTurn, 0f)
        assertEquals(ReelPose(), pullPose(1f, PullPhase.Waiting, seconds = null))
        assertEquals(360f, pullPose(1f, PullPhase.Ending, seconds = null).sweep, 0f)
    }
}
