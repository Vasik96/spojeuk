<div align="center">

# 🚌 Spoje UK

**Vyhledávání spojení a živá mapa vozidel pro Dopravu Ústeckého kraje (DÚK)**

![Platform](https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Material 3](https://img.shields.io/badge/Material%203-Expressive-6750A4)
![Status](https://img.shields.io/badge/stav-osobn%C3%AD%20projekt-orange)

Hledání spojů funguje **offline** nad lokální databází jízdních řádů.
Polohy autobusů se zobrazují **živě**, včetně zpoždění, a nemizí, když zdroj dat na chvíli vypadne.


<img src="docs/spojeuk_main.png" width="260"> <img src="docs/spojeuk_mapa.png" width="260"> <img src="docs/spojeuk_mapa_details.png" width="260">

</div>

---

## ✨ Funkce

### 🔎 Vyhledávání spojení
- Jednou se stáhnou JŘ, dále jde hledat offline
- Přímé spoje i **přestupy**, s minimální dobou přestupu a **pěšími přesuny** mezi zastávkami do 250 m
- Načítání **dřívějších** (tlačítko) i **pozdějších** spojů (automaticky při posunu seznamu) a pull-to-refresh
- Zpoždění z živých dat přímo u výsledku hledání
- Zobrazení spoje na mapě jedním klepnutím

### 🧠 Chytré napovídání zastávek
- Řazení: **1. podle používání → 2. podle vzdálenosti od tebe → 3. zbytek**, takže „Divadlo" najdeš nejdřív v Ústí, ne v Teplicích
- **Předvyplnění odkud / kam** při startu: appka si pamatuje, kam jsi jel naposledy, a podle polohy navrhne poslední jízdu z nejbližší zastávky
- Tlačítko **✕** pro odebrání zastávky ze seznamu často používaných
- Tlačítko **Moje poloha** najde nejbližší zastávku (vzdálenost po silnici)
- Historie se ukládá **jen v zařízení**

### 🗺️ Živá mapa vozidel
- Polohy autobusů, MHD a vlaků na mapě (OpenStreetMap, Mapy.com nebo Google Maps), označené číslem linky; **červeně** při zpoždění nad 3 minuty
- Detail vozidla: zpoždění, dopravce, **příští a konečná zastávka**, klimatizace, nízkopodlažnost
- **Stáří polohy** u každého vozidla („Aktuální poloha" / „Poloha stará 2 min 10 s")
- **Celá trasa spoje** po klepnutí na vozidlo (předpočítané tvary tras, jinak dopočet po silnicích přes OSRM)
- **Zastávky na mapě** s odjezdy (podle směru / nástupiště)
- Upozornění, když zdroj dat nedodává víc než 18 vozidel najednou

---

| Vrstva | Co dělá |
|---|---|
| `TransitRepository` | Fasáda: načtení jízdních řádů, hledání, polohy, trasy, aktualizace dat |
| `TimetableStore` | Stažení hotové databáze jízdních řádů (release `gtfs`), aktualizace na pozadí a nasazení bez restartu |
| `Timetable` | Zastávky, spoje, kalendář provozu, párování vozidel se spoji |
| `Net` / `Planner` | RAPTOR, sestavení spojení, stránkování po časových oknech |
| `GtfsImporter` | Převod GTFS → kompaktní SQLite (časy jako BLOB); záloha, když hotová databáze není k dispozici |
| `ShapeStore` | Předpočítané tvary tras (release `shapes`: autobusy, vlaky, PID), párování i pro spoje nové verze linky |
| `StopMap` | Zastávky na mapě (sloučení nástupišť do míst, směry) a odjezdy |
| `VehicleApi` | Stahování poloh, filtrování nesmyslných záznamů |
| `OsrmClient` | Záložní trasy po silnicích, vzdálenosti po silnici, cache na disku |
| `TripHistory` | Poslední jízdy pro předvyplnění |
| [`spojeuk-server`](https://github.com/Vasik96/spojeuk-server) | Server (Rust), který slučuje polohy z více zdrojů a drží poslední polohy, když zdroj vypadne |

### Proč vlastní server?
Zdroj poloh občas **na desítky sekund až minuty vynechá vozidla**, hlavně MHD. Mobilní appka přitom neběží celý den, takže si výpadek nemá jak pamatovat. Malý server na VPS stahuje zdroje každých pár sekund a vrací ho ve stejném formátu, jen vozidla, která zmizela, dál drží s poslední známou polohou (**MHD až 5 min, ostatní 3 min**) a u každého vozidla posílá stáří polohy. Appka tak ukáže nejaktuálnější možná data hned po otevření.

Když DNS adresy serveru nejde přeložit, appka použije poslední známou nebo záložní IP serveru.

---

## 📡 Zdroje dat

| Data | Zdroj | Poznámka |
|---|---|---|
| Polohy a zpoždění | `tabule.portabo.cz` (GetTraffic, DÚK) a další veřejné mapy dopravců (SŽ, DPMÚL, DPMD, IDOL, DPKV, PMDP, PID Golemio), sloučené na [spojeuk-server](https://github.com/Vasik96/spojeuk-server) | Většinou **neoficiální** zdroje bez podmínek použití, mohou se změnit |
| Jízdní řády | Oficiální data [CIS JŘ](https://portal.cisjr.cz/pub/) (JDF + CZPTT), PID a IDS JMK GTFS přeložená kompilátorem [jrutil-rs](https://github.com/Sap1k/jrutil-rs): primárně hotové buildy [Sap1k/obehy](https://github.com/Sap1k/obehy), při jejich výpadku vlastní build ve [spojeuk-data](https://github.com/Vasik96/spojeuk-data) | Appka stahuje jen release `gtfs` ze spojeuk-data (hotová SQLite, ~15 MB), denně nový |
| Trasy spojů | Předpočítané z jízdních řádů a OpenStreetMap při buildu dat (release `shapes` ve spojeuk-data, `.sqlite.gz`), s ručními úpravami | Stahují se na pozadí, jen když se změní |
| Záložní trasy po silnicích | [OSRM](https://project-osrm.org/) (veřejné demo) a data OpenStreetMap | Jen pro spoje bez předpočítané trasy; profil pro auto, nezná objížďky |
| Mapa | OpenStreetMap (MapLibre, styl CARTO), Mapy.com nebo Google Maps | Klíče v `local.properties` |

> ⚠️ **Neoficiální projekt.** Aplikace nemá žádnou spojitost s Dopravou Ústeckého kraje, DPmÚL, CHAPS ani Ministerstvem dopravy. Data mohou být neúplná nebo zpožděná, na kritické cesty se spoléhej na oficiální zdroje.

---

## 🚀 Spuštění

### Android appka

1. Otevři projekt v **Android Studiu**
2. Do `local.properties` doplň klíče map podle toho, které chceš: `CARTO_API_KEY`, `MAPYCZ_API_KEY`, `MAPS_API_KEY` (Google). Klíče **nikdy necommituj**
3. Adresa serveru s polohami je `SERVER_IP` v `Config.kt`
4. Pro offline start přibal databázi jízdních řádů jako `app/src/main/assets/static.sqlite`. Pokud chybí, stáhne se při prvním spuštění z release `gtfs` ve [spojeuk-data](https://github.com/Vasik96/spojeuk-data)

### Server s polohami (volitelné)

Server je samostatný projekt [spojeuk-server](https://github.com/Vasik96/spojeuk-server) (Rust). Popis zdrojů, endpointů a proměnných prostředí je v hlavičce `src/main.rs`, příklad konfigurace v `env.example`.

---|---|---|
| `POLL_S` | `10` | Jak často stahovat zdroj (s) |
| `HOLD_MHD_S` | `300` | Jak dlouho držet zmizelé MHD (s) |
| `HOLD_OTHER_S` | `180` | Jak dlouho držet ostatní vozidla (s) |
| `BIND` | `127.0.0.1` | Adresa poslechu |
| `PORT` | `8787` | Port |
| `STATE_FILE` | `/var/lib/spoje-feed/state.json` | Uložený stav přežije restart |

Endpointy: `GET /traffic` (sloučený feed) a `GET /health` (stav).

> 🔒 Android od API 28 blokuje nešifrované HTTP. Pro veřejné použití dej před server reverzní proxy s HTTPS (např. Caddy), jinak povol HTTP jen pro svou adresu přes `network_security_config`.

---

## 🛠️ Technologie

Kotlin · Jetpack Compose · Material 3 (Expressive) · Coroutines · OkHttp · SQLite · MapLibre · Google Maps Compose · Fused Location · OSRM · Rust (server) · Python + GitHub Actions (data)

---

## 🗺️ Plány

- [x] Vlastní import oficiálních dat **CIS JŘ** (záloha, když Oběhy nestaví)
- [x] Trasy **předpočítané při buildu**, bez dotazů na veřejný server (OSRM jen jako záloha)
- [x] Automatická aktualizace jízdních řádů
- [ ] HTTPS pro feed server a rate limit
- [x] Odjezdy ze zastávky
- [ ] Hledání podle poloh vozidel i s ohledem na objížďky (živá stopa vozidla přes plánovanou trasu)

---

## 📄 Licence a poděkování

Licence: [MIT](LICENSE)

Díky patří projektům [JrUtil](https://gitlab.com/dvdkon/jrutil) a [obehy.cz / Sap1k](https://github.com/Sap1k/obehy) (jrutil-rs, jrunify-ext-geodata) za zpracování jízdních řádů, přispěvatelům [OpenStreetMap](https://www.openstreetmap.org/copyright) a otevřeným datům CIS JŘ.
