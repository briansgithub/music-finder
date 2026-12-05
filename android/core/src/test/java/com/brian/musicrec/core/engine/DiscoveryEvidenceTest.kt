package com.brian.musicrec.core.engine

import com.brian.musicrec.core.Recommendation
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryEvidenceTest {
    private val date = LocalDate.of(2026, 12, 5)
    private var time = 1_700_000_000.0

    private fun engine(store: InMemoryEngineStore) =
        LocalEngine(store, clock = { ++time }, today = { date }, random = Random(42))

    private fun track(artist: String, title: String, vararg tags: String) = Candidate(
        artist, title, tags = tags.toList(),
        sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7),
    )

    @Test
    fun thirdDistinctSkipHidesArtistAndInvalidatesPreparedPicksUntilUndo() {
        val store = InMemoryEngineStore()
        val e = engine(store)
        store.putCandidate("proven", track("Copper Atlas", "Fog Line", "rock"))
        e.rate("Copper Atlas", "First", "skip")
        e.rate("copper atlas", "First", "skip")
        e.rate("Copper Atlas", "Second", "skip")
        assertFalse(e.isAutoSkippedArtist("Copper Atlas"))
        val prefetched = e.prefetchNext(videoWaitMs = 0)!!
        val wildcard = e.prepareWildcard()!!
        e.rate("COPPER ATLAS", "Third", "skip")
        assertTrue(e.isAutoSkippedArtist("Copper Atlas"))
        assertNotNull(e.prefetchInvalidReason(prefetched))
        assertNull(e.servePreparedWildcard(wildcard))
        assertNull(e.next())
        assertTrue(e.dailyPicks().isEmpty())
        assertTrue(engine(store).isAutoSkippedArtist("Copper Atlas"))

        assertNotNull(e.undo())
        assertFalse(e.isAutoSkippedArtist("Copper Atlas"))
        assertEquals("Fog Line", e.next()?.title)
    }

    @Test
    fun allowingArtistAgainRetainsExplorationAndRequiresThreeNewDistinctSkips() {
        val store = InMemoryEngineStore()
        val e = engine(store)
        repeat(3) { e.rate("Copper Atlas", "Earlier $it", "skip") }
        e.allowSkippedArtist("copper atlas")
        val restored = engine(store)
        assertFalse(restored.isAutoSkippedArtist("Copper Atlas"))
        val familiar = RecommendationCriteria(artistFamiliarity = ArtistFamiliarity.EXPLORED, artistStrength = CriterionStrength.MUST_MATCH)
        assertTrue(restored.saveRecommendationCriteria(restored.activeScope, familiar))
        store.putCandidate("proven", track("Copper Atlas", "Fog Line", "rock"))
        store.putCandidate("proven", track("Lunar Hours", "Blue Moon", "jazz"))
        assertEquals(listOf("Fog Line"), restored.dailyPicks().map { it.title })
        repeat(2) { restored.rate("Copper Atlas", "Later $it", "skip") }
        assertFalse(restored.isAutoSkippedArtist("Copper Atlas"))
        restored.rate("Copper Atlas", "Later 2", "skip")
        assertTrue(restored.isAutoSkippedArtist("Copper Atlas"))
    }

    @Test
    fun preferredMoodOutweighsGenreAndUnknownTagsCannotProveDifferentSound() {
        val evidence = DiscoveryEvidence(taste = MusicalTaste(setOf("dreamy"), setOf("jazz")))
        val close = RecommendationCriteria(musicalFit = MusicalFit.CLOSE, fitStrength = CriterionStrength.STRONGLY_PREFER)
        val sameMood = track("Copper Atlas", "Fog Line", "rock", "dreamy")
        val sameGenre = track("Northern Bell", "Still Water", "jazz", "energetic")
        val evaluator = close.evaluator(date, evidence)
        assertTrue(evaluator.evaluate(sameMood).bonus > evaluator.evaluate(sameGenre).bonus)
        assertTrue(evaluator.explanation(sameMood).single().contains("Familiar mood (dreamy)"))

        val different = close.copy(musicalFit = MusicalFit.DIFFERENT, fitStrength = CriterionStrength.MUST_MATCH)
            .evaluator(date, evidence)
        assertFalse(different.evaluate(track("Lunar Hours", "Blue Moon", "rock")).eligible)
        assertTrue(different.evaluate(track("Lunar Hours", "Blue Moon", "rock", "energetic")).eligible)
        assertFalse(close.copy(musicalFit = MusicalFit.DIFFERENT, fitStrength = CriterionStrength.MUST_MATCH)
            .evaluator(date).evaluate(sameMood).eligible)
    }

    @Test
    fun unfamiliarArtistCanMatchTheListenersMoodAcrossGenres() {
        val store = InMemoryEngineStore()
        val e = engine(store)
        val seed = Recommendation(artist = "Clara Tempo", title = "Long Night", tags = listOf("jazz", "dreamy"))
        e.rate(seed.artist, seed.title, "love", shown = seed)
        store.putCandidate("proven", track("Clara Tempo", "Blue Moon", "jazz", "dreamy"))
        store.putCandidate("proven", track("Copper Atlas", "Fog Line", "rock", "dreamy"))
        store.putCandidate("proven", track("Northern Bell", "Still Water", "jazz", "energetic"))
        val criteria = RecommendationCriteria(
            artistFamiliarity = ArtistFamiliarity.NEW, artistStrength = CriterionStrength.MUST_MATCH,
            musicalFit = MusicalFit.CLOSE, fitStrength = CriterionStrength.MUST_MATCH,
        )
        assertTrue(e.saveRecommendationCriteria(e.activeScope, criteria))
        assertEquals(listOf("Fog Line"), e.dailyPicks().map { it.title })
        assertEquals("Fog Line", e.tossRandomWildcard()?.title)
    }

    @Test
    fun versionOneCriteriaRetainRulesAndMigrateArtistBias() {
        val old = """
            {"version":1,"genres":["jazz"],"genre_strength":"MUST_MATCH","release_window":"DAYS_90",
            "release_strength":"PREFER","proven_only":false}
        """.trimIndent()
        val legacy = RecommendationCriteria.fromLegacy(null, "auto", expand90 = false, discoveryBias = 0.85f)
        val migrated = RecommendationCriteria.fromJson(old, legacy)!!
        assertEquals(setOf("jazz"), migrated.genres)
        assertEquals(ReleaseWindow.DAYS_90, migrated.releaseWindow)
        assertEquals(ArtistFamiliarity.NEW, migrated.artistFamiliarity)
        assertEquals(CriterionStrength.STRONGLY_PREFER, migrated.artistStrength)
        assertEquals(migrated, RecommendationCriteria.fromJson(migrated.toJson()))
    }
}
