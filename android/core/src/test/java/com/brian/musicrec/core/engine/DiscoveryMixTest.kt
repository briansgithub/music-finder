package com.brian.musicrec.core.engine

import com.brian.musicrec.core.Recommendation
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryMixTest {
    private fun addTrack(store: EngineStore, artist: String, title: String, vararg tags: String): Candidate =
        Candidate(artist, title, tags = tags.toList(), sourceSignals = linkedMapOf("deezer" to 0.9, "artist_overlap" to 0.7))
            .also { store.putCandidate("proven", it) }

    @Test
    fun mixPresetsContainTheAdvertisedPicks() {
        assertEquals(6, DiscoveryMix.BALANCED.picks.count { it == DiscoveryPick.CLOSE })
        assertEquals(3, DiscoveryMix.BALANCED.picks.count { it == DiscoveryPick.BRIDGE })
        assertEquals(1, DiscoveryMix.BALANCED.picks.count { it == DiscoveryPick.WILDCARD })
        assertEquals(10, DiscoveryMix.CLOSER.picks.size)
        assertEquals(3, DiscoveryMix.BOLDER.picks.count { it == DiscoveryPick.WILDCARD })
    }

    @Test
    fun wildcardChoosesAmongTopInStyleWithPreviews() {
        val tracks = (1..10).map {
            Candidate("Artist $it", "Single $it", popularity = it.toDouble(), previewUrl = "preview")
        } + Candidate("No Preview", "Popular Single", popularity = 1000.0)
        val rng = Random(42)
        val picks = (1..30).map { RandomExplorer.pickStandout(tracks, rng) }
        assertTrue(picks.all { it.previewUrl.isNotEmpty() && it.popularity!! >= 6.0 })
        assertTrue(picks.distinctBy { it.key() }.size > 1)
    }

    @Test
    fun alreadyKnownRejectsPreparedCardsWithoutTeachingAndUndoRemovesTheMark() {
        val store = InMemoryEngineStore()
        val track = addTrack(store, "Lunar Hours", "Blue Moon", "jazz")
        val engine = LocalEngine(store)
        val pending = engine.prepareWildcard()!!
        val weights = store.allWeightRows()
        engine.markAlreadyKnown(pending.rec, love = false)
        assertEquals(weights, store.allWeightRows())
        assertTrue(store.ratings(10).isEmpty())
        assertNull(engine.servePreparedWildcard(pending))
        assertFalse(track.key() in engine.readyPoolKeys())
        assertNotKnownAfterUndo(engine, store)

        engine.markAlreadyKnown(pending.rec, love = true)
        assertEquals("love", engine.ratedHistory().single().rating)
        assertTrue(engine.ratedHistory("surprise_favorites").isEmpty())
        assertNotKnownAfterUndo(engine, store)
        assertTrue(store.ratings(10).isEmpty())
    }

    private fun assertNotKnownAfterUndo(engine: LocalEngine, store: EngineStore) {
        checkNotNull(engine.undo())
        assertTrue(store.feedbackRows("already_known").isEmpty())
    }

    @Test
    fun surpriseFavoritesRequiresLoveFromWildcardAndSupportsUndo() {
        val store = InMemoryEngineStore()
        addTrack(store, "Lunar Hours", "Blue Moon", "jazz")
        val engine = LocalEngine(store)
        val wildcard = engine.tossRandomWildcard()!!
        engine.rateInActiveScope(wildcard, "love")
        assertEquals(wildcard.title, engine.ratedHistory("surprise_favorites").single().rec.title)
        engine.undo()
        assertTrue(engine.ratedHistory("surprise_favorites").isEmpty())
    }

    @Test
    fun traitDetourRequiresSharedTraitAndDifferentGenre() {
        val store = InMemoryEngineStore()
        addTrack(store, "Lunar Hours", "Blue Moon", "jazz", "dreamy")
        addTrack(store, "Copper Atlas", "Fog Line", "post-rock", "dreamy")
        addTrack(store, "Northern Bell", "Still Water", "post-rock")
        val engine = LocalEngine(store)
        val seed = Recommendation(artist = "Round Glass", title = "Sky Blue", tags = listOf("jazz", "dreamy"))
        val pick = engine.nextDiscoveryPick("proven", null, anchor = seed, trait = DiscoveryTrait.ATMOSPHERE)
        assertEquals("Fog Line", pick?.title)
        assertEquals("trait", pick?.slot)
        assertNull(engine.nextDiscoveryPick("proven", null, anchor = seed, trait = DiscoveryTrait.ATMOSPHERE))
    }
}
