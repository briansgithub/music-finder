package com.brian.musicrec.core.engine

enum class DiscoveryPick { CLOSE, BRIDGE, WILDCARD }

enum class DiscoveryMix(val label: String, val picks: List<DiscoveryPick> = emptyList()) {
    OFF("Off"),
    BALANCED("6 close · 3 bridges · 1 random", spread(close = 6, bridge = 3)),
    CLOSER("8 close · 1 bridge · 1 random", spread(close = 8, bridge = 1)),
    BOLDER("3 close · 4 bridges · 3 random", spread(close = 3, bridge = 4)),
}

private fun spread(close: Int, bridge: Int): List<DiscoveryPick> {
    var remainingClose = close
    var remainingBridge = bridge
    var remainingRandom = 10 - close - bridge
    return buildList {
        while (size < 10) {
            if (remainingClose > 0) { add(DiscoveryPick.CLOSE); remainingClose-- }
            if (remainingBridge > 0) { add(DiscoveryPick.BRIDGE); remainingBridge-- }
            if (remainingClose > 0) { add(DiscoveryPick.CLOSE); remainingClose-- }
            if (remainingRandom > 0) { add(DiscoveryPick.WILDCARD); remainingRandom-- }
        }
    }
}

/** Traits inferred only from tags that explicitly describe the sound. */
enum class DiscoveryTrait(val label: String, private vararg val tags: String) {
    GROOVE("Groove", "groovy", "funky", "syncopated"),
    VOCALS("Vocals", "vocal", "vocals", "harmony vocals", "a cappella"),
    ATMOSPHERE("Atmosphere", "atmospheric", "dreamy", "ethereal");

    fun matches(trackTags: List<String>): Boolean =
        trackTags.any { Py.casefold(it).trim() in tags }
}
