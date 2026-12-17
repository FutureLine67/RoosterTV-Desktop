package com.nuvio.app.features.sports

// Region membership ported from Rooster TV Android TV SportsCatalog. A league
// outside these defaults can always be added from Edit League List or by following.
internal object SportsRegions {
    var country: () -> String = { "US" }
    val defaults: Set<String> get() = forCountry(country())

    fun forCountry(country: String): Set<String> = byRegion[when (country.uppercase()) {
        "US", "PR" -> "US"
        "GB", "UK" -> "UK"
        "IE" -> "IE"
        "CA" -> "CA"
        "NZ", "AU" -> "AU"
        else -> "OTHER"
    }].orEmpty()

    private val byRegion: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        fun addGroup(regions: String, vararg leagues: String) {
            for (region in regions.split(" ")) getOrPut(region) { linkedSetOf() }.addAll(leagues)
        }
        addGroup("US CA",
            "football/nfl", "football/college-football", "basketball/nba",
            "basketball/wnba", "soccer/usa.1", "soccer/fifa.worldq.concacaf",
            "soccer/concacaf.nations.league", "soccer/concacaf.gold", "hockeytech/ahl",
            "hockeytech/pwhl",
        )
        addGroup("US",
            "basketball/mens-college-basketball", "basketball/womens-college-basketball", "soccer/usa.nwsl",
            "soccer/mex.1", "rugby/289262", "cricket/21266",
            "soccer/usa.usl.1", "soccer/usa.open", "soccer/concacaf.champions",
            "soccer/concacaf.leagues.cup", "racing/nascar-premier", "racing/irl",
            "golf/lpga",
        )
        addGroup("US CA OTHER",
            "hockey/nhl", "baseball/mlb",
        )
        addGroup("US UK IE CA AU OTHER",
            "soccer/eng.1", "soccer/uefa.champions", "soccer/esp.1",
            "soccer/fifa.world", "mma/ufc", "guide/boxing",
            "guide/wwe", "guide/aew", "racing/f1",
            "golf/pga", "tennis/atp", "tennis/wta",
        )
        addGroup("UK IE",
            "soccer/eng.2", "soccer/eng.3", "soccer/eng.4",
            "soccer/eng.fa", "soccer/eng.league_cup", "soccer/sco.1",
            "soccer/eng.w.1", "soccer/uefa.europa.conf", "rugby/267979",
            "rugby/270557", "soccer/eng.5", "soccer/sco.tennents",
            "soccer/sco.cis",
        )
        addGroup("UK IE US OTHER",
            "soccer/uefa.europa",
        )
        addGroup("UK IE US AU OTHER",
            "soccer/ita.1", "soccer/ger.1",
        )
        addGroup("UK IE OTHER",
            "soccer/fra.1", "soccer/uefa.euro", "soccer/uefa.nations",
            "soccer/fifa.worldq.uefa", "soccer/uefa.euroq", "rugby/180659",
            "rugby/271937", "golf/eur", "guide/snooker",
            "guide/cycling",
        )
        addGroup("US OTHER",
            "soccer/conmebol.america", "soccer/conmebol.libertadores", "soccer/concacaf.central.american.cup",
        )
        addGroup("UK IE AU OTHER",
            "rugby/289234", "rugby/17567", "cricket/8048",
            "cricket/panel", "guide/motogp", "guide/rugby-union",
            "guide/cricket", "guide/darts", "guide/horse-racing",
        )
        addGroup("AU OTHER",
            "rugby/244293",
        )
        addGroup("UK IE AU US OTHER",
            "rugby/164205",
        )
        addGroup("OTHER",
            "rugby/270559", "soccer/ned.1", "soccer/por.1",
            "soccer/bra.1", "soccer/arg.1",
        )
        addGroup("AU",
            "rugby/242041", "rugby/270563", "rugby-league/3",
            "cricket/8044", "australian-football/afl", "soccer/aus.1",
            "soccer/aus.w.1", "basketball/nbl",
        )
        addGroup("UK IE US",
            "soccer/uefa.wchampions",
        )
        addGroup("CA",
            "soccer/can.w.nsl", "football/cfl",
        )
        addGroup("US CA UK OTHER",
            "guide/wrestling",
        )
        addGroup("UK AU OTHER",
            "guide/rugby-league",
        )
    }
}

internal val SportsUiState.pinnedLeagues: Set<String>
    get() = leagueFollows + follows.map { it.leagueId }

// Same override format as TV. Bare IDs hide defaults, +id opts into extra leagues.
internal val SportsUiState.eventLeagueIds: Set<String>
    get() = (SportsRegions.defaults - hiddenLeagues) +
        hiddenLeagues.filter { it.startsWith("+") }.map { it.drop(1) } + pinnedLeagues

internal fun SportsUiState.eventLeagueChanges(id: String): Set<String> {
    if (id in pinnedLeagues) return hiddenLeagues
    val key = if (id in SportsRegions.defaults) id else "+$id"
    return if (key in hiddenLeagues) hiddenLeagues - key else hiddenLeagues + key
}

internal fun SportsUiState.includesEvent(game: SportsGame, ids: Set<String>): Boolean =
    game.league.id in ids || game.league.id == "guide/names" ||
        SportsCatalog.league(game.league.id) == null && game.league.id !in hiddenLeagues
