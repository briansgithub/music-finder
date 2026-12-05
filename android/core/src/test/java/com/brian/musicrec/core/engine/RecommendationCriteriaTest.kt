package com.brian.musicrec.core.engine

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationCriteriaTest {
    private val today = LocalDate.of(2026, 12, 4)

    private fun track(
        artist: String, title: String, genre: String, date: String = "", original: String = "",
    ) = Candidate(
        artist, title, tags = listOf(genre), releaseDate = date,
        externalIds = linkedMapOf("original_date" to original),
        sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7),
    )

    private fun newEngine(store: InMemoryEngineStore, vararg tracks: Candidate, net: NetFetcher? = null): LocalEngine {
        tracks.forEach { store.putCandidate("proven", it) }
        return LocalEngine(store, today = { today }, random = Random(42), net = net)
    }

    @Test
    fun oneNamedWeightChangesRankingAndStrongIsTwicePrefer() {
        val soul = track("Copper Lights", "Night Train", "soul")
        val jazz = track("Clara Tempo", "Moon Glow", "jazz")
        val engine = newEngine(InMemoryEngineStore(), soul, jazz)
        val profile = RecommendationCriteria(genres = setOf("jazz"), genreStrength = CriterionStrength.PREFER)
        assertEquals("Night Train", engine.previewRecommendationCriteria(engine.activeScope, RecommendationCriteria()).tracks.first().title)
        assertEquals("Moon Glow", engine.previewRecommendationCriteria(engine.activeScope, profile).tracks.first().title)
        assertEquals(0.10, profile.evaluator(today).evaluate(jazz).bonus, 0.0001)
        val strong = profile.copy(genreStrength = CriterionStrength.STRONGLY_PREFER)
        assertEquals(0.20, strong.evaluator(today).evaluate(jazz).bonus, 0.0001)
        assertTrue(strong.evaluator(today).evaluate(soul).eligible)
    }

    @Test
    fun releaseRulesHandleUnknownDatesReissuesFutureAndOriginalDates() {
        val criteria = RecommendationCriteria(releaseWindow = ReleaseWindow.DAYS_30)
        val required = criteria.evaluator(today)
        assertTrue(required.evaluate(track("Clara Tempo", "Moon Glow", "jazz", "2026-11-04")).eligible)
        assertFalse(required.evaluate(track("Clara Tempo", "Moon Glow", "jazz", "2026-11-03")).eligible)
        assertFalse(required.evaluate(track("Clara Tempo", "Moon Glow", "jazz", "2026-11")).eligible)
        assertFalse(required.evaluate(track("Clara Tempo", "Moon Glow", "jazz", "2026-12-05")).eligible)
        assertFalse(required.evaluate(track("Clara Tempo", "Moon Glow (Remastered)", "jazz", "2026-11-20")).eligible)
        val old = track("Clara Tempo", "Moon Glow", "jazz", "2026-11-20", "1986-11-20")
        assertFalse(required.evaluate(old).eligible)
        assertTrue(criteria.copy(releaseStrength = CriterionStrength.PREFER).evaluator(today).evaluate(old).eligible)
    }

    @Test
    fun persistedProfilesStayWithTheirFeedAndLegacyFreshWindowMigrates() {
        val store = InMemoryEngineStore()
        val legacy = RecommendationCriteria.fromLegacy(setOf("jazz"), "fresh", expand90 = true)
        val engine = newEngine(store)
        engine.initializeRecommendationCriteria(legacy)
        assertEquals(ReleaseWindow.DAYS_90, engine.recommendationCriteria()?.releaseWindow)
        val other = LocalEngine.FeedScope.Bucket(engine.createPlaylist("Late Night").id)
        engine.activeScope = other
        val own = RecommendationCriteria(genres = setOf("soul"), genreStrength = CriterionStrength.STRONGLY_PREFER)
        assertTrue(engine.saveRecommendationCriteria(other, own))
        assertFalse(engine.saveRecommendationCriteria(LocalEngine.FeedScope.Global, own))
        val restarted = newEngine(store)
        restarted.initializeRecommendationCriteria(RecommendationCriteria())
        assertEquals(legacy, restarted.recommendationCriteria())
        restarted.activeScope = restarted.resolveFeedScope(other.key())
        assertEquals(own, restarted.recommendationCriteria())
    }

    @Test
    fun previewsDoNotServeAndTighterCriteriaInvalidatePreparedPicksAcrossPaths() {
        val old = track("Copper Lights", "Night Train", "soul", "2023-01-01")
        val jazz = track("Clara Tempo", "Moon Glow", "bossa nova", "2026-11-22")
        val store = InMemoryEngineStore()
        val engine = newEngine(store, old, jazz)
        val scope = engine.activeScope
        val hard = RecommendationCriteria(genres = setOf("jazz"), releaseWindow = ReleaseWindow.DAYS_30)
        val initialWild = engine.prepareWildcard()!!
        val before = store.logCount()
        val preview = engine.previewRecommendationCriteria(scope, hard)
        assertEquals(listOf("Moon Glow"), preview.tracks.map { it.title })
        assertEquals(before, store.logCount())
        val prefetch = engine.prefetchNext(videoWaitMs = 0)!!
        assertTrue(engine.saveRecommendationCriteria(scope, hard))
        assertNotNull(engine.prefetchInvalidReason(prefetch))
        assertNull(engine.servePreparedWildcard(initialWild))
        assertEquals(listOf("Moon Glow"), engine.dailyPicks().map { it.title })
        val pick = engine.next()
        assertEquals("Moon Glow", pick?.title)
        assertTrue(pick!!.criteriaDetails.any { it.contains("2026-11-22") })
        assertNull(engine.prepareWildcard())
    }

    @Test
    fun wildcardSearchQueryAloneCannotSatisfyRequiredGenre() {
        val local = track("Clara Tempo", "Moon Glow", "jazz")
        val net = NetFetcher { url, _ ->
            if ("api.deezer.com/search/track" in url) {
                """{"data":[{"id":740,"title":"Steel Roads","rank":99999,"artist":{"id":90,"name":"Copper Lights"}}]}"""
            } else """{"data":[]}"""
        }
        val engine = newEngine(InMemoryEngineStore(), local, net = net)
        assertTrue(engine.saveRecommendationCriteria(engine.activeScope, RecommendationCriteria(genres = setOf("jazz"))))
        assertEquals("Moon Glow", engine.prepareWildcard()?.rec?.title)
    }
}
