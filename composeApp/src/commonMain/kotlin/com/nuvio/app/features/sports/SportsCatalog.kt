package com.nuvio.app.features.sports

/**
 * Every team-sport league in the source pack's SportsCatalog that has an ESPN
 * scoreboard, plus the event leagues this app already showed.
 *
 * The list is generated from the pack. The fetch plan sends the base leagues and
 * the leagues of followed teams first. Other leagues load when the user shows them
 * in Edit League List, so a full catalog does not mean a hundred requests at start.
 */
internal object SportsCatalog {
    val leagues: List<SportsLeague> = listOf(
        SportsLeague("football/nfl", "American football", "NFL", "NFL"),
        SportsLeague("football/college-football", "American football", "College Football", "NCAAF", espnQuery = "&groups=80"),
        SportsLeague("football/cfl", "American football", "CFL", "CFL"),
        SportsLeague("basketball/nba", "Basketball", "NBA", "NBA"),
        SportsLeague("basketball/wnba", "Basketball", "WNBA", "WNBA"),
        SportsLeague("basketball/mens-college-basketball", "Basketball", "Men's College Basketball", "NCAAM", espnQuery = "&groups=50"),
        SportsLeague("basketball/womens-college-basketball", "Basketball", "Women's College Basketball", "NCAAW", espnQuery = "&groups=50"),
        SportsLeague("basketball/nba-development", "Basketball", "NBA G League", "G LEAGUE"),
        SportsLeague("baseball/mlb", "Baseball", "MLB", "MLB"),
        SportsLeague("hockey/nhl", "Hockey", "NHL", "NHL"),
        SportsLeague("soccer/eng.1", "Football", "Premier League", "EPL", homeFirst = true),
        SportsLeague("soccer/esp.1", "Football", "LaLiga", "LALIGA", homeFirst = true),
        SportsLeague("soccer/ita.1", "Football", "Serie A", "SERIE A", homeFirst = true),
        SportsLeague("soccer/ger.1", "Football", "Bundesliga", "BUNDES", homeFirst = true),
        SportsLeague("soccer/fra.1", "Football", "Ligue 1", "LIGUE 1", homeFirst = true),
        SportsLeague("soccer/uefa.champions", "Football", "Champions League", "UCL", homeFirst = true),
        SportsLeague("soccer/usa.1", "Football", "MLS", "MLS", homeFirst = true),
        SportsLeague("soccer/usa.nwsl", "Football", "NWSL", "NWSL", homeFirst = true),
        SportsLeague("soccer/mex.1", "Football", "Liga MX", "LIGA MX", homeFirst = true),
        SportsLeague("soccer/eng.2", "Football", "Championship", "EFL", homeFirst = true),
        SportsLeague("soccer/sco.1", "Football", "Scottish Premiership", "SPFL", homeFirst = true),
        SportsLeague("cricket/8048", "Cricket", "Indian Premier League", "IPL", homeFirst = true),
        SportsLeague("rugby/180659", "Rugby", "Six Nations", "6N", homeFirst = true, nationalGroup = "Rugby|m"),
        SportsLeague("rugby-league/3", "Rugby", "NRL", "NRL", homeFirst = true),
        SportsLeague("racing/f1", "Racing", "Formula 1", "F1", teamSport = false),
        SportsLeague("mma/ufc", "Fighting", "UFC", "UFC", teamSport = false),
        SportsLeague("tennis/atp", "Tennis", "ATP Tour", "ATP", teamSport = false),
        SportsLeague("tennis/wta", "Tennis", "WTA Tour", "WTA", teamSport = false),
        SportsLeague("golf/pga", "Golf", "PGA Tour", "PGA", teamSport = false),
        SportsLeague("golf/ntw", "Golf", "Korn Ferry Tour", "KFT", teamSport = false),
        SportsLeague("mma/pfl", "Fighting", "PFL", "PFL", teamSport = false),
        SportsLeague("racing/nascar-secondary", "Racing", "NASCAR O'Reilly Series", "NXS", teamSport = false),
        SportsLeague("racing/nascar-truck", "Racing", "NASCAR Truck Series", "TRUCKS", teamSport = false),
        SportsLeague("golf/liv", "Golf", "LIV Golf", "LIV", teamSport = false),
        SportsLeague("golf/champions-tour", "Golf", "PGA Tour Champions", "CHAMPS", teamSport = false),
        SportsLeague("guide/boxing", "Fighting", "Boxing", "BOXING", teamSport = false),
        SportsLeague("guide/wwe", "Wrestling", "WWE", "WWE", teamSport = false),
        SportsLeague("guide/aew", "Wrestling", "AEW", "AEW", teamSport = false),
        SportsLeague("guide/wrestling", "Wrestling", "Wrestling", "WRESTLING", teamSport = false),
        SportsLeague("racing/nascar-premier", "Racing", "NASCAR Cup", "NASCAR", teamSport = false),
        SportsLeague("racing/irl", "Racing", "IndyCar", "INDY", teamSport = false),
        SportsLeague("guide/motogp", "Racing", "MotoGP", "MOTOGP", teamSport = false),
        SportsLeague("golf/eur", "Golf", "DP World Tour", "DPWT", teamSport = false),
        SportsLeague("golf/lpga", "Golf", "LPGA Tour", "LPGA", teamSport = false),
        SportsLeague("guide/rugby-union", "Rugby", "Rugby Union", "RUGBY", teamSport = false),
        SportsLeague("guide/rugby-league", "Rugby", "Rugby League", "RL", teamSport = false),
        SportsLeague("guide/cricket", "Cricket", "Cricket", "CRICKET", teamSport = false),
        SportsLeague("guide/darts", "Darts", "Darts", "DARTS", teamSport = false),
        SportsLeague("guide/snooker", "Snooker", "Snooker", "SNOOKER", teamSport = false),
        SportsLeague("guide/horse-racing", "Other", "Horse Racing", "RACING", teamSport = false),
        SportsLeague("guide/cycling", "Other", "Cycling", "CYCLING", teamSport = false),
        SportsLeague("soccer/eng.3", "Football", "League One", "L1", homeFirst = true),
        SportsLeague("soccer/eng.4", "Football", "League Two", "L2", homeFirst = true),
        SportsLeague("soccer/eng.fa", "Football", "FA Cup", "FA CUP", homeFirst = true),
        SportsLeague("soccer/eng.league_cup", "Football", "Carabao Cup", "EFL CUP", homeFirst = true),
        SportsLeague("soccer/eng.w.1", "Football", "Women's Super League", "WSL", homeFirst = true),
        SportsLeague("soccer/uefa.europa", "Football", "Europa League", "UEL", homeFirst = true),
        SportsLeague("soccer/uefa.europa.conf", "Football", "Conference League", "UECL", homeFirst = true),
        SportsLeague("soccer/fifa.world", "Football", "World Cup", "WORLD CUP", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/uefa.euro", "Football", "European Championship", "EURO", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/uefa.nations", "Football", "Nations League", "UNL", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.worldq.uefa", "Football", "World Cup Qualifying (Europe)", "WCQ", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/uefa.euroq", "Football", "Euro Qualifying", "EURO Q", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.friendly", "Football", "International Friendlies", "FRIENDLY", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.worldq.concacaf", "Football", "World Cup Qualifying (CONCACAF)", "WCQ", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/concacaf.nations.league", "Football", "CONCACAF Nations League", "CNL", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/concacaf.gold", "Football", "Gold Cup", "GOLD CUP", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/conmebol.america", "Football", "Copa América", "COPA", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("rugby/289234", "Rugby", "Rugby Test Matches", "TESTS", homeFirst = true, nationalGroup = "Rugby|m"),
        SportsLeague("rugby/244293", "Rugby", "The Rugby Championship", "TRC", homeFirst = true, nationalGroup = "Rugby|m"),
        SportsLeague("rugby/164205", "Rugby", "Rugby World Cup", "RWC", homeFirst = true, nationalGroup = "Rugby|m"),
        SportsLeague("rugby/17567", "Rugby", "Nations Championship", "NATIONS", homeFirst = true, nationalGroup = "Rugby|m"),
        SportsLeague("rugby/289237", "Rugby", "Women's Rugby World Cup", "WRWC", homeFirst = true, nationalGroup = "Rugby|w"),
        SportsLeague("rugby/267979", "Rugby", "Premiership Rugby", "PREM", homeFirst = true),
        SportsLeague("rugby/270557", "Rugby", "United Rugby Championship", "URC", homeFirst = true),
        SportsLeague("rugby/271937", "Rugby", "Champions Cup", "EPCR", homeFirst = true),
        SportsLeague("rugby/272073", "Rugby", "Challenge Cup", "CHALL", homeFirst = true),
        SportsLeague("rugby/270559", "Rugby", "Top 14", "TOP 14", homeFirst = true),
        SportsLeague("rugby/242041", "Rugby", "Super Rugby Pacific", "SUPER", homeFirst = true),
        SportsLeague("rugby/270563", "Rugby", "NPC (New Zealand)", "NPC", homeFirst = true),
        SportsLeague("rugby/270555", "Rugby", "Currie Cup", "CURRIE", homeFirst = true),
        SportsLeague("rugby/289262", "Rugby", "Major League Rugby", "MLR", homeFirst = true),
        SportsLeague("cricket/8044", "Cricket", "Big Bash League", "BBL", homeFirst = true),
        SportsLeague("cricket/21275", "Cricket", "SA20", "SA20", homeFirst = true),
        SportsLeague("cricket/21266", "Cricket", "Major League Cricket", "MLC", homeFirst = true),
        SportsLeague("australian-football/afl", "Aussie Rules", "AFL", "AFL", homeFirst = true),
        SportsLeague("soccer/eng.5", "Football", "National League", "NL", homeFirst = true),
        SportsLeague("soccer/eng.trophy", "Football", "EFL Trophy", "EFL TR", homeFirst = true),
        SportsLeague("soccer/eng.w.fa", "Football", "Women's FA Cup", "WFA", homeFirst = true),
        SportsLeague("soccer/eng.w.league_cup", "Football", "Women's League Cup", "WLC", homeFirst = true),
        SportsLeague("soccer/sco.2", "Football", "Scottish Championship", "SCO 2", homeFirst = true),
        SportsLeague("soccer/sco.tennents", "Football", "Scottish Cup", "SCO CUP", homeFirst = true),
        SportsLeague("soccer/sco.cis", "Football", "Scottish League Cup", "SCO LC", homeFirst = true),
        SportsLeague("soccer/uefa.wchampions", "Football", "Women's Champions League", "UWCL", homeFirst = true),
        SportsLeague("soccer/esp.2", "Football", "LaLiga 2", "LALIGA2", homeFirst = true),
        SportsLeague("soccer/ita.2", "Football", "Serie B", "SERIE B", homeFirst = true),
        SportsLeague("soccer/ger.2", "Football", "2. Bundesliga", "BUNDES2", homeFirst = true),
        SportsLeague("soccer/fra.2", "Football", "Ligue 2", "LIGUE 2", homeFirst = true),
        SportsLeague("soccer/ned.1", "Football", "Eredivisie", "ERE", homeFirst = true),
        SportsLeague("soccer/por.1", "Football", "Primeira Liga", "POR", homeFirst = true),
        SportsLeague("soccer/bel.1", "Football", "Belgian Pro League", "BEL", homeFirst = true),
        SportsLeague("soccer/tur.1", "Football", "Süper Lig", "TUR", homeFirst = true),
        SportsLeague("soccer/gre.1", "Football", "Greek Super League", "GRE", homeFirst = true),
        SportsLeague("soccer/aut.1", "Football", "Austrian Bundesliga", "AUT", homeFirst = true),
        SportsLeague("soccer/den.1", "Football", "Danish Superliga", "DEN", homeFirst = true),
        SportsLeague("soccer/swe.1", "Football", "Allsvenskan", "SWE", homeFirst = true),
        SportsLeague("soccer/nor.1", "Football", "Eliteserien", "NOR", homeFirst = true),
        SportsLeague("soccer/rus.1", "Football", "Russian Premier League", "RUS", homeFirst = true),
        SportsLeague("soccer/ksa.1", "Football", "Saudi Pro League", "SPL", homeFirst = true),
        SportsLeague("soccer/esp.copa_del_rey", "Football", "Copa del Rey", "CDR", homeFirst = true),
        SportsLeague("soccer/ger.dfb_pokal", "Football", "DFB-Pokal", "POKAL", homeFirst = true),
        SportsLeague("soccer/ita.coppa_italia", "Football", "Coppa Italia", "COPPA", homeFirst = true),
        SportsLeague("soccer/fra.coupe_de_france", "Football", "Coupe de France", "CDF", homeFirst = true),
        SportsLeague("soccer/ned.cup", "Football", "KNVB Cup", "KNVB", homeFirst = true),
        SportsLeague("soccer/por.taca.portugal", "Football", "Taça de Portugal", "TACA", homeFirst = true),
        SportsLeague("soccer/uefa.super_cup", "Football", "UEFA Super Cup", "SUPER C", homeFirst = true),
        SportsLeague("soccer/eng.charity", "Football", "Community Shield", "SHIELD", homeFirst = true),
        SportsLeague("soccer/fifa.cwc", "Football", "Club World Cup", "CWC", homeFirst = true),
        SportsLeague("soccer/bra.1", "Football", "Brasileirão", "BRA", homeFirst = true),
        SportsLeague("soccer/arg.1", "Football", "Liga Profesional (Argentina)", "ARG", homeFirst = true),
        SportsLeague("soccer/col.1", "Football", "Colombian Primera A", "COL", homeFirst = true),
        SportsLeague("soccer/chi.1", "Football", "Chilean Primera", "CHI", homeFirst = true),
        SportsLeague("soccer/conmebol.libertadores", "Football", "Copa Libertadores", "LIBERT", homeFirst = true),
        SportsLeague("soccer/conmebol.sudamericana", "Football", "Copa Sudamericana", "SUDAM", homeFirst = true),
        SportsLeague("soccer/usa.usl.1", "Football", "USL Championship", "USL", homeFirst = true),
        SportsLeague("soccer/usa.usl.l1", "Football", "USL League One", "USL1", homeFirst = true),
        SportsLeague("soccer/usa.w.usl.1", "Football", "USL Super League", "USLS", homeFirst = true),
        SportsLeague("soccer/usa.open", "Football", "U.S. Open Cup", "USOC", homeFirst = true),
        SportsLeague("soccer/concacaf.champions", "Football", "CONCACAF Champions Cup", "CCC", homeFirst = true),
        SportsLeague("soccer/concacaf.leagues.cup", "Football", "Leagues Cup", "LGS CUP", homeFirst = true),
        SportsLeague("soccer/mex.w.1", "Football", "Liga MX Femenil", "MX FEM", homeFirst = true),
        SportsLeague("soccer/jpn.1", "Football", "J1 League", "J1", homeFirst = true),
        SportsLeague("soccer/chn.1", "Football", "Chinese Super League", "CSL", homeFirst = true),
        SportsLeague("soccer/ind.1", "Football", "Indian Super League", "ISL", homeFirst = true),
        SportsLeague("soccer/aus.1", "Football", "A-League Men", "ALM", homeFirst = true),
        SportsLeague("soccer/aus.w.1", "Football", "A-League Women", "ALW", homeFirst = true),
        SportsLeague("soccer/afc.champions", "Football", "AFC Champions League Elite", "ACL", homeFirst = true),
        SportsLeague("soccer/caf.champions", "Football", "CAF Champions League", "CAF CL", homeFirst = true),
        SportsLeague("soccer/rsa.1", "Football", "South African Premiership", "PSL", homeFirst = true),
        SportsLeague("soccer/fifa.wwc", "Football", "Women's World Cup", "WWC", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/uefa.weuro", "Football", "Women's Euro", "WEURO", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/uefa.w.nations", "Football", "Women's Nations League", "WUNL", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/fifa.friendly.w", "Football", "Women's International Friendlies", "W FRIEND", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/concacaf.womens.championship", "Football", "CONCACAF W Championship", "W CHAMP", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/bra.camp.paulista", "Football", "Campeonato Paulista", "PAULISTA", homeFirst = true),
        SportsLeague("soccer/bra.camp.carioca", "Football", "Campeonato Carioca", "CARIOCA", homeFirst = true),
        SportsLeague("soccer/bra.camp.mineiro", "Football", "Campeonato Mineiro", "MINEIRO", homeFirst = true),
        SportsLeague("soccer/bra.camp.gaucho", "Football", "Campeonato Gaúcho", "GAUCHO", homeFirst = true),
        SportsLeague("soccer/fifa.worldq.conmebol", "Football", "World Cup Qualifying (South America)", "WCQ SA", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.worldq.afc", "Football", "World Cup Qualifying (Asia)", "WCQ AS", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.worldq.caf", "Football", "World Cup Qualifying (Africa)", "WCQ AF", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.worldq.ofc", "Football", "World Cup Qualifying (Oceania)", "WCQ OC", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/caf.nations", "Football", "Africa Cup of Nations", "AFCON", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/caf.nations_qual", "Football", "AFCON Qualifying", "AFCON Q", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/afc.asian.cup", "Football", "AFC Asian Cup", "ASIAN", homeFirst = true, nationalGroup = "Football|m"),
        SportsLeague("soccer/fifa.olympics", "Football", "Olympic Football", "OLY", homeFirst = true),
        SportsLeague("soccer/club.friendly", "Football", "Club Friendlies", "FRIENDLY", homeFirst = true),
        SportsLeague("soccer/eng.fa_qual", "Football", "FA Cup Qualifying", "FA Q", homeFirst = true),
        SportsLeague("soccer/sco.challenge", "Football", "Scottish Challenge Cup", "SCO CC", homeFirst = true),
        SportsLeague("soccer/ned.2", "Football", "Eerste Divisie", "NED 2", homeFirst = true),
        SportsLeague("soccer/esp.w.1", "Football", "Liga F", "LIGA F", homeFirst = true),
        SportsLeague("soccer/fra.w.1", "Football", "Première Ligue (Women)", "FRA W", homeFirst = true),
        SportsLeague("soccer/ned.w.1", "Football", "Vrouwen Eredivisie", "NED W", homeFirst = true),
        SportsLeague("soccer/esp.copa_de_la_reina", "Football", "Copa de la Reina", "REINA", homeFirst = true),
        SportsLeague("soccer/uefa.w.europa", "Football", "Women's Europa Cup", "UWEC", homeFirst = true),
        SportsLeague("soccer/can.w.nsl", "Football", "Northern Super League", "NSL", homeFirst = true),
        SportsLeague("soccer/bra.2", "Football", "Brasileirão Série B", "BRA 2", homeFirst = true),
        SportsLeague("soccer/bra.copa_do_brazil", "Football", "Copa do Brasil", "CDB", homeFirst = true),
        SportsLeague("soccer/arg.2", "Football", "Primera Nacional (Argentina)", "ARG 2", homeFirst = true),
        SportsLeague("soccer/arg.3", "Football", "Primera B (Argentina)", "ARG 3", homeFirst = true),
        SportsLeague("soccer/arg.copa", "Football", "Copa Argentina", "COPA ARG", homeFirst = true),
        SportsLeague("soccer/col.copa", "Football", "Copa Colombia", "COPA COL", homeFirst = true),
        SportsLeague("soccer/chi.copa_chi", "Football", "Copa Chile", "COPA CHI", homeFirst = true),
        SportsLeague("soccer/per.1", "Football", "Liga 1 (Peru)", "PER", homeFirst = true),
        SportsLeague("soccer/par.1", "Football", "Paraguayan Primera", "PAR", homeFirst = true),
        SportsLeague("soccer/par.1.supercopa", "Football", "Supercopa Paraguay", "SUPERCOPA", homeFirst = true),
        SportsLeague("soccer/uru.1", "Football", "Liga AUF (Uruguay)", "URU", homeFirst = true),
        SportsLeague("soccer/ecu.1", "Football", "LigaPro (Ecuador)", "ECU", homeFirst = true),
        SportsLeague("soccer/bol.1", "Football", "Bolivian Primera", "BOL", homeFirst = true),
        SportsLeague("soccer/ven.1", "Football", "Venezuelan Primera", "VEN", homeFirst = true),
        SportsLeague("soccer/mex.2", "Football", "Liga de Expansión MX", "MX 2", homeFirst = true),
        SportsLeague("soccer/gua.1", "Football", "Liga Nacional (Guatemala)", "GUA", homeFirst = true),
        SportsLeague("soccer/hon.1", "Football", "Liga Nacional (Honduras)", "HON", homeFirst = true),
        SportsLeague("soccer/crc.1", "Football", "Primera División (Costa Rica)", "CRC", homeFirst = true),
        SportsLeague("soccer/slv.1", "Football", "Primera División (El Salvador)", "SLV", homeFirst = true),
        SportsLeague("soccer/concacaf.central.american.cup", "Football", "Concacaf Central American Cup", "CAC", homeFirst = true),
        SportsLeague("soccer/ksa.kings.cup", "Football", "King's Cup (Saudi)", "KINGS", homeFirst = true),
        SportsLeague("soccer/ind.2", "Football", "I-League", "I-LEAGUE", homeFirst = true),
        SportsLeague("soccer/afc.cup", "Football", "AFC Champions League Two", "ACL2", homeFirst = true),
        SportsLeague("soccer/caf.confed", "Football", "CAF Confederation Cup", "CAF CC", homeFirst = true),
        SportsLeague("soccer/fifa.world.u17", "Football", "U-17 World Cup", "U17 WC", homeFirst = true),
        SportsLeague("soccer/fifa.wworld.u17", "Football", "Women's U-17 World Cup", "WU17", homeFirst = true),
        SportsLeague("soccer/uefa.euro_u21_qual", "Football", "U-21 Euro Qualifying", "U21 Q", homeFirst = true),
        SportsLeague("soccer/fifa.wworldq.uefa", "Football", "Women's World Cup Qualifying (Europe)", "WWCQ", homeFirst = true, nationalGroup = "Football|w"),
        SportsLeague("soccer/usa.ncaa.m.1", "Football", "Men's College Soccer", "NCAAS", homeFirst = true),
        SportsLeague("soccer/usa.ncaa.w.1", "Football", "Women's College Soccer", "NCAAWS", homeFirst = true),
        SportsLeague("basketball/nbl", "Basketball", "NBL (Australia)", "NBL"),
        SportsLeague("hockey/mens-college-hockey", "Hockey", "Men's College Hockey", "NCAAH"),
        SportsLeague("football/ufl", "American football", "UFL", "UFL"),
        SportsLeague("baseball/college-baseball", "Baseball", "College Baseball", "NCAAB"),
        SportsLeague("volleyball/womens-college-volleyball", "Volleyball", "Women's College Volleyball", "NCAAV"),
        SportsLeague("lacrosse/pll", "Lacrosse", "Premier Lacrosse League", "PLL"),
        SportsLeague("lacrosse/nll", "Lacrosse", "National Lacrosse League", "NLL"),
        SportsLeague("hockey/womens-college-hockey", "Hockey", "Women's College Hockey", "NCAAWH"),
        SportsLeague("baseball/college-softball", "Baseball", "College Softball", "NCAASB"),
        SportsLeague("volleyball/mens-college-volleyball", "Volleyball", "Men's College Volleyball", "NCAAMV"),
        SportsLeague("lacrosse/mens-college-lacrosse", "Lacrosse", "Men's College Lacrosse", "NCAAL"),
        SportsLeague("lacrosse/womens-college-lacrosse", "Lacrosse", "Women's College Lacrosse", "NCAAWL"),
        SportsLeague("hockey/olympics-mens-ice-hockey", "Hockey", "Olympic Hockey", "OLY", nationalGroup = "Hockey|m"),
        SportsLeague("hockey/olympics-womens-ice-hockey", "Hockey", "Olympic Women's Hockey", "OLY W", nationalGroup = "Hockey|w"),
        SportsLeague("baseball/world-baseball-classic", "Baseball", "World Baseball Classic", "WBC", nationalGroup = "Baseball|m"),
        SportsLeague("baseball/dominican-winter-league", "Baseball", "Dominican Winter League", "LIDOM"),
        SportsLeague("baseball/puerto-rican-winter-league", "Baseball", "Puerto Rican Winter League", "LBPRC"),
        SportsLeague("baseball/venezuelan-winter-league", "Baseball", "Venezuelan Winter League", "LVBP"),
        SportsLeague("baseball/mexican-winter-league", "Baseball", "Mexican Pacific League", "LMP"),
        SportsLeague("baseball/caribbean-series", "Baseball", "Caribbean Series", "SERIE C"),
        SportsLeague("field-hockey/womens-college-field-hockey", "Other", "College Field Hockey", "NCAAFH"),
        SportsLeague("baseball/llb", "Baseball", "Little League World Series", "LLWS"),
        // International cricket uses ESPN's daily score panel, not a league scoreboard.
        SportsLeague("cricket/panel", "Cricket", "International Cricket", "INTL", homeFirst = true),
        // Hockey below the NHL and juniors: the leagues' own HockeyTech live scores.
        SportsLeague("hockeytech/ahl", "Hockey", "AHL", "AHL"),
        SportsLeague("hockeytech/pwhl", "Hockey", "PWHL", "PWHL"),
        SportsLeague("hockeytech/echl", "Hockey", "ECHL", "ECHL"),
        SportsLeague("hockeytech/ohl", "Hockey", "OHL", "OHL"),
        SportsLeague("hockeytech/whl", "Hockey", "WHL", "WHL"),
        SportsLeague("hockeytech/lhjmq", "Hockey", "QMJHL", "QMJHL"),
        SportsLeague("hockeytech/ushl", "Hockey", "USHL", "USHL"),
        // Minor League Baseball: MLB's own live scores.
        SportsLeague("milb/11", "Baseball", "Triple-A", "AAA"),
        SportsLeague("milb/12", "Baseball", "Double-A", "AA"),
        SportsLeague("milb/13", "Baseball", "High-A", "HIGH-A"),
        SportsLeague("milb/14", "Baseball", "Single-A", "A"),
    )

    private val byId = leagues.associateBy { it.id }

    fun league(id: String): SportsLeague? = byId[id]

    private val UEFA_CLUB = listOf("soccer/uefa.champions", "soccer/uefa.europa", "soccer/uefa.europa.conf")
    private val EURO_MORE = setOf(
        "soccer/ned.1", "soccer/por.1", "soccer/bel.1", "soccer/tur.1", "soccer/gre.1",
        "soccer/aut.1", "soccer/den.1", "soccer/swe.1", "soccer/nor.1",
    )
    private val DOMESTIC_CUPS = mapOf(
        "soccer/esp.1" to listOf("soccer/esp.copa_del_rey"),
        "soccer/esp.2" to listOf("soccer/esp.copa_del_rey"),
        "soccer/ger.1" to listOf("soccer/ger.dfb_pokal"),
        "soccer/ger.2" to listOf("soccer/ger.dfb_pokal"),
        "soccer/ita.1" to listOf("soccer/ita.coppa_italia"),
        "soccer/ita.2" to listOf("soccer/ita.coppa_italia"),
        "soccer/fra.1" to listOf("soccer/fra.coupe_de_france"),
        "soccer/fra.2" to listOf("soccer/fra.coupe_de_france"),
        "soccer/ned.1" to listOf("soccer/ned.cup"),
        "soccer/por.1" to listOf("soccer/por.taca.portugal"),
        "soccer/usa.1" to listOf("soccer/usa.open", "soccer/concacaf.champions", "soccer/concacaf.leagues.cup"),
        "soccer/mex.1" to listOf("soccer/concacaf.champions", "soccer/concacaf.leagues.cup"),
        "soccer/usa.usl.1" to listOf("soccer/usa.open"),
        "soccer/usa.usl.l1" to listOf("soccer/usa.open"),
        "soccer/bra.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana", "soccer/bra.copa_do_brazil"),
        "soccer/bra.2" to listOf("soccer/bra.copa_do_brazil"),
        "soccer/arg.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana", "soccer/arg.copa"),
        "soccer/arg.2" to listOf("soccer/arg.copa"),
        "soccer/col.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana", "soccer/col.copa"),
        "soccer/chi.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana", "soccer/chi.copa_chi"),
        "soccer/per.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana"),
        "soccer/par.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana", "soccer/par.1.supercopa"),
        "soccer/uru.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana"),
        "soccer/ecu.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana"),
        "soccer/bol.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana"),
        "soccer/ven.1" to listOf("soccer/conmebol.libertadores", "soccer/conmebol.sudamericana"),
        "soccer/esp.w.1" to listOf("soccer/esp.copa_de_la_reina", "soccer/uefa.wchampions"),
        "soccer/jpn.1" to listOf("soccer/afc.champions", "soccer/afc.cup"),
        "soccer/ksa.1" to listOf("soccer/afc.champions", "soccer/afc.cup", "soccer/ksa.kings.cup"),
        "soccer/chn.1" to listOf("soccer/afc.champions"),
        "soccer/aus.1" to listOf("soccer/afc.champions"),
        "soccer/rsa.1" to listOf("soccer/caf.champions"),
        "rugby/267979" to listOf("rugby/271937", "rugby/272073"),
        "rugby/270557" to listOf("rugby/271937", "rugby/272073"),
        "rugby/270559" to listOf("rugby/271937", "rugby/272073"),
    )
    private val EURO_TOP = setOf(
        "soccer/esp.1", "soccer/ita.1", "soccer/ger.1", "soccer/fra.1", "soccer/sco.1",
    ) + UEFA_CLUB

    /**
     * Other competitions a team in [leagueId] plays in. This is the pack's rule:
     * national teams cover their group, a club covers its cups and European games.
     */
    fun relatedLeagues(leagueId: String): List<String> {
        val found = league(leagueId) ?: return emptyList()
        val out = when {
            found.nationalGroup.isNotBlank() ->
                leagues.filter { it.nationalGroup == found.nationalGroup }.map { it.id }
            leagueId.startsWith("soccer/eng.w") ->
                listOf("soccer/eng.w.fa", "soccer/eng.w.league_cup", "soccer/uefa.wchampions")
            leagueId in setOf("soccer/eng.2", "soccer/eng.3", "soccer/eng.4", "soccer/eng.5") ->
                listOf("soccer/eng.fa", "soccer/eng.league_cup", "soccer/eng.trophy")
            leagueId.startsWith("soccer/eng.") ->
                UEFA_CLUB + listOf(
                    "soccer/eng.fa", "soccer/eng.league_cup", "soccer/uefa.super_cup",
                    "soccer/eng.charity", "soccer/fifa.cwc",
                )
            leagueId.startsWith("soccer/sco.") ->
                UEFA_CLUB + listOf("soccer/sco.tennents", "soccer/sco.cis")
            else ->
                (if (leagueId in EURO_TOP || leagueId in EURO_MORE) {
                    UEFA_CLUB + listOf("soccer/uefa.super_cup", "soccer/fifa.cwc")
                } else {
                    emptyList()
                }) + DOMESTIC_CUPS[leagueId].orEmpty()
        }
        return out.filter { it != leagueId }
    }

    /**
     * Base leagues first, then the followed leagues and the competitions they play in.
     * The rest are listed but not fetched until the user shows them.
     */
    fun fetchPlan(
        follows: List<SportsFollow>,
        extraLeagueIds: Collection<String> = emptyList(),
    ): SportsFetchPlan {
        val priorityIds = LinkedHashSet<String>()
        priorityIds.addAll(SportsRegions.defaults)
        follows.forEach { follow ->
            if (byId.containsKey(follow.leagueId)) priorityIds += follow.leagueId
            relatedLeagues(follow.leagueId).forEach { related ->
                if (byId.containsKey(related)) priorityIds += related
            }
        }
        extraLeagueIds.forEach { id ->
            if (byId.containsKey(id)) priorityIds += id
        }
        return SportsFetchPlan(
            priority = priorityIds.mapNotNull { byId[it] },
            others = leagues.filterNot { it.id in priorityIds },
        )
    }
}

internal data class SportsFetchPlan(
    val priority: List<SportsLeague>,
    val others: List<SportsLeague>,
)
