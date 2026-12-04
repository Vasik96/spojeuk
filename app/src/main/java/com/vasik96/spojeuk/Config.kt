package com.vasik96.spojeuk

// Všechny ladicí konstanty na jednom místě. Polohy vozidel čte appka jen z vlastního serveru (SERVER_IP, API v2).

/** Jednotná verze aplikace (BuildConfig.VERSION_NAME z build.gradle.kts / gradle.properties). */
val APP_VERSION: String get() = BuildConfig.VERSION_NAME

val USER_AGENT = "spojeuk/$APP_VERSION (Android)"

// ── jízdní řády: jediný zdroj je release "gtfs" ve spojeuk-data ──
/** Hotová databáze a GTFS zipy (workflow region-gtfs.yml ve spojeuk-data). */
const val REGION_BASE_URL = "https://github.com/Vasik96/spojeuk-data/releases/download/gtfs"

// ── vyhledávání spojení ──
const val FOOT_MAX_M = 250.0          // max. pěší přesun mezi zastávkami
const val WALK_MS = 1.1               // rychlost chůze v m/s
const val MIN_TRANSFER = 120          // min. čas na přestup v s
const val NEXT_DAY_CUTOFF = 6 * 3600  // spoje po půlnoci, které se ještě berou jako "dnešní noc"

// ── DPMÚL ──
/** Části názvu dopravce (bez diakritiky, malými písmeny), podle kterých se pozná MHD v Ústí. */
val DPMUL_AGENCY_KEYWORDS = listOf("dopravni podnik mesta usti", "dpmul")

const val SERVER_IP = "https://feed.spojeuk.duckdns.org"

/**
 * Záložní IP serveru poloh, použije se jen když systémové DNS pro [SERVER_IP] nestihne odpovědět nebo selže
 * (DuckDNS / Private DNS / mobilní síť po startu). Drž ji v souladu s A záznamem v DuckDNS.
 */
val FEED_FALLBACK_IPS = listOf("37.46.211.70")

/** Všechna vozidla sloučená ze zdrojů (DPMÚL, DÚK, Správa železnic). */
const val API_VEHICLES_URL = "$SERVER_IP/api/vehicles"