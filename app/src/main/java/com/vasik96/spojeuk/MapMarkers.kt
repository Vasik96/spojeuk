package com.vasik96.spojeuk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import java.util.concurrent.ConcurrentHashMap
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withScale
import androidx.core.graphics.drawable.toDrawable

// Ikony vozů a šipky na trase pro Google Maps. Až přibudou další mapové providery,
// bitmapy se dají použít beze změny, jen BitmapDescriptor je specifický pro Google.

private val markerIconCache = ConcurrentHashMap<String, BitmapDrawable>()

// ── štítky vozidel: bitmapa se kreslí na pozadí (prerenderMarker), overlay na mapě si bere hotové (cachedMarkerBitmap) ──

internal fun labelKey(
    line: String, style: VehicleStyle, phase: Int, late: Int = 0, christmas: Boolean = false, terminus: Boolean = false,
    simple: Boolean = MarkerPrefs.simplified,
): String {
    // zvýrazněné štítky závisí na barvách motivu: verze palety v klíči, ať se po změně motivu nevezme stará bitmapa
    val base = if (phase != 0) "$line:${style.name}:$phase:p${HighlightPalette.version}" else "$line:${style.name}:$phase"
    val xmas = (if (christmas) ":xmas" else "") + (if (terminus) ":term" else "")
    val key = if (late > 0) "$base:late$xmas" else "$base$xmas"
    return if (simple) "$key:simple" else key
}

/**
 * Volba "Zjednodušené markery vozů na mapě" (nastavuje ji [SpojeAppState]): štítky jako ve verzích před 6.4.0,
 * tedy kapsle bez šipky směru a zeleného obrysu (žlutý obrys zustává). Zpožděný autobus a trolejbus je
 * celý červený, zpožděná tramvaj a metro mají červený rámeček.
 */
internal object MarkerPrefs {
    @Volatile var simplified = false
}

/** Barevná skupina vozu na mapě (ve zjednodušeném vzhledu má zpožděný autobus / trolejbus červenou výplň). */
internal fun markerStyle(v: Vehicle): VehicleStyle {
    val style = vehicleStyle(v)
    if (!MarkerPrefs.simplified || v.delay <= LATE_THRESHOLD_MIN) return style
    return when (style) {
        VehicleStyle.BUS -> VehicleStyle.BUS_LATE
        VehicleStyle.TROLLEYBUS -> VehicleStyle.TROLLEYBUS_LATE
        else -> style
    }
}

/** Zpoždění pro rámeček markeru (ve zjednodušeném vzhledu jen u tramvají a metra). */
internal fun markerLate(v: Vehicle): Int {
    if (!MarkerPrefs.simplified) return lateMinutes(v)
    return when (vehicleStyle(v)) {
        VehicleStyle.TRAM, VehicleStyle.METRO, VehicleStyle.METRO_A, VehicleStyle.METRO_B, VehicleStyle.METRO_C -> lateMinutes(v)
        else -> 0
    }
}

/** Točna (žlutý obrys a tečka), v obou vzhledech markerů. */
internal fun markerTerminus(v: Vehicle): Boolean = v.atTerminus

/**
 * Barvy zvýraznění hledaného vozu (pulzování po "Mapa"): z Material You motivu (dynamické barvy),
 * fáze 1 = primary, fáze 2 = tertiary, obrys v barvě plochy. Nastavuje je MapScreen podle aktuálního motivu.
 */
internal object HighlightPalette {
    @Volatile var bg1 = 0xFFFFD54F.toInt(); private set
    @Volatile var fg1 = 0xFF000000.toInt(); private set
    @Volatile var bg2 = 0xFFFF6D00.toInt(); private set
    @Volatile var fg2 = 0xFFFFFFFF.toInt(); private set
    @Volatile var stroke = 0xFFFFFFFF.toInt(); private set
    @Volatile var version = 0; private set

    fun update(bg1: Int, fg1: Int, bg2: Int, fg2: Int, stroke: Int) {
        if (bg1 == this.bg1 && fg1 == this.fg1 && bg2 == this.bg2 && fg2 == this.fg2 && stroke == this.stroke) return
        this.bg1 = bg1; this.fg1 = fg1; this.bg2 = bg2; this.fg2 = fg2; this.stroke = stroke
        version++
    }
}

/**
 * Zpoždění pro obrys štítku: > 3 min = červený obrys (jinak zelený), u všech druhů dopravy. Výplň zůstává v barvě
 * druhu (dřív byl zpožděný autobus celý červený). 0 = včas.
 */
internal fun lateMinutes(v: Vehicle): Int = if (v.delay > LATE_THRESHOLD_MIN) v.delay.coerceAtMost(99) else 0

/** Od kolika minut zpoždění (víc než) je vůz "zpožděný" (červený obrys, stejně jako odznak v detailu). */
internal const val LATE_THRESHOLD_MIN = 3

/** Obrys štítku vozu, který jede včas (světlá zelená, odliší se i od tmavě zelené výplně autobusu). */
internal const val ONTIME_COLOR = 0xFF4CE05A.toInt()

/** Hotová bitmapa štítku, nebo null (nic nekreslí). */
internal fun cachedMarkerBitmap(key: String): Bitmap? = markerIconCache[key]?.bitmap

/** Nakreslí bitmapu štítku do cache. Bezpečné volat mimo hlavní vlákno. */
internal fun prerenderMarker(ctx: Context, line: String, style: VehicleStyle, phase: Int, late: Int = 0, christmas: Boolean = false, terminus: Boolean = false) {
    createLineMarkerDrawable(ctx, line, style, phase, late, christmas, terminus)
}

internal fun markerBitmap(ctx: Context, line: String, style: VehicleStyle, phase: Int, late: Int = 0, christmas: Boolean = false, terminus: Boolean = false): Bitmap =
    createLineMarkerDrawable(ctx, line, style, phase, late, christmas, terminus).bitmap

private val OS_NUMBER = Regex("""^Os\s+\d+$""")

/**
 * Text štítku na mapě: u osobních vlaků ("Os 12345") jen "Os", ostatní vlaky ("R 1322", "LE 1234") celé označení
 * zmenšeným písmem (vejde se do kruhu). Celé označení je v detailu vozu. Linky (U1, S4, 451) beze změny.
 */
internal fun mapLabelText(v: Vehicle): String {
    if (!v.train) return v.line
    return if (OS_NUMBER.matches(v.line.trim())) "Os" else v.line
}

/** Obrys štítku vozu stojícího v točně (a výplň jeho tečky při oddálení, kde obrys není vidět). */
internal const val TERMINUS_COLOR = 0xFFFDD835.toInt()

/** Barva tečky / výplně vozu: v točně žlutá, jinak podle druhu. */
internal fun vehicleFill(v: Vehicle, style: VehicleStyle): Int = if (markerTerminus(v) && !v.christmas) TERMINUS_COLOR else vehicleColor(style, 0)

/**
 * Barevná skupina vozu (štítek i tečka). Autobusy podle zpoždění, ostatní druhy dopravy vlastní barvou
 * (zpoždění vlaku / tramvaje / metra je vidět v detailu), metro v barvách linek A / B / C.
 */
internal enum class VehicleStyle(
    val color: Int,
    /** Barva trasy spoje na světlé mapě: tmavší odstín barvy vozu (stejně jako na webu). */
    val route: Int,
    /** Barva trasy na tmavé mapě: světlejší odstín. */
    val routeDark: Int,
    val darkText: Boolean = false,
) {
    BUS(0xFF2E7D32.toInt(), 0xFF1B5E20.toInt(), 0xFF66BB6A.toInt()),
    BUS_LATE(0xFFC62828.toInt(), 0xFF1B5E20.toInt(), 0xFF66BB6A.toInt()),   // trasa zpožděného autobusu je autobusová
    TRAIN(0xFF0277BD.toInt(), 0xFF01579B.toInt(), 0xFF4FC3F7.toInt()),
    TRAM(0xFFEF6C00.toInt(), 0xFFC25400.toInt(), 0xFFFFB74D.toInt()),       // oranžová (dřív fialová)
    TROLLEYBUS(0xFF009688.toInt(), 0xFF00695C.toInt(), 0xFF4DB6AC.toInt()), // tyrkysová
    TROLLEYBUS_LATE(0xFFC62828.toInt(), 0xFF00695C.toInt(), 0xFF4DB6AC.toInt()), // trasa zpožděného trolejbusu je trolejbusová
    METRO_A(0xFF00A562.toInt(), 0xFF007A48.toInt(), 0xFF4CD08F.toInt()),
    METRO_B(0xFFF8B322.toInt(), 0xFFC68A00.toInt(), 0xFFFFD36B.toInt(), darkText = true),
    METRO_C(0xFFD6006F.toInt(), 0xFFA10054.toInt(), 0xFFF0609F.toInt()),     // malinová: červená C splývala se zpožděnými autobusy
    METRO(0xFF37474F.toInt(), 0xFF263238.toInt(), 0xFF90A4AE.toInt()),
    FERRY(0xFF1565C0.toInt(), 0xFF0D47A1.toInt(), 0xFF64B5F6.toInt()),
    FUNICULAR(0xFF6D4C41.toInt(), 0xFF4E342E.toInt(), 0xFFA1887F.toInt()),
    CHRISTMAS(0xFF800000.toInt(), 0xFF800000.toInt(), 0xFFEF5350.toInt()),
}

/**
 * Druh dopravy spoje z jízdního řádu (kategorie + linka metra) jako styl vozu. Trolejbusy a tramvaje mimo Prahu
 * jízdní řád nezná: ty doplní [LineKinds] podle druhu, který server posílá u živých vozů téže linky.
 */
internal fun tripStyle(category: MapCategory, line: String, agency: String = ""): VehicleStyle {
    if (category == MapCategory.BUS || category == MapCategory.TRAM) {
        when (LineKinds.modeOf(agency, line)) {
            "trolleybus" -> return VehicleStyle.TROLLEYBUS
            "tram" -> return VehicleStyle.TRAM
            "ferry" -> return VehicleStyle.FERRY
            "funicular" -> return VehicleStyle.FUNICULAR
            "metro" -> return tripStyleOfCategory(MapCategory.METRO, line)
        }
    }
    return tripStyleOfCategory(category, line)
}

private fun tripStyleOfCategory(category: MapCategory, line: String): VehicleStyle = when (category) {
    MapCategory.TRAIN -> VehicleStyle.TRAIN
    MapCategory.BUS -> VehicleStyle.BUS
    MapCategory.TRAM -> VehicleStyle.TRAM
    MapCategory.METRO -> when (line.trim().uppercase()) {
        "A" -> VehicleStyle.METRO_A; "B" -> VehicleStyle.METRO_B; "C" -> VehicleStyle.METRO_C
        else -> VehicleStyle.METRO
    }
}

/** Druh dopravy: ze serveru (`mode`), u starších odpovědí odvozený z PID uid ("g0:…" tramvaj) a linek metra. */
internal fun vehicleStyle(v: Vehicle): VehicleStyle {
    if (v.christmas) return VehicleStyle.CHRISTMAS
    val mode = v.mode.ifEmpty {
        val rt = if (v.source == SourceIds.PID && v.serverUid.startsWith("g")) v.serverUid.substring(1).substringBefore(':') else ""
        when {
            v.train -> "train"
            rt == "0" -> "tram"
            rt == "4" -> "ferry"
            rt == "7" -> "funicular"
            v.source == SourceIds.PID && isMetroLine(v.line) -> "metro"
            else -> "bus"
        }
    }

    return when (mode) {
        "trolleybus" -> VehicleStyle.TROLLEYBUS   // zpoždění ukazuje obrys štítku ([lateMinutes]), ne výplň
        "train" -> VehicleStyle.TRAIN
        "tram" -> VehicleStyle.TRAM
        "ferry" -> VehicleStyle.FERRY
        "funicular" -> VehicleStyle.FUNICULAR
        "metro" -> when (v.line.trim().uppercase()) {
            "A" -> VehicleStyle.METRO_A
            "B" -> VehicleStyle.METRO_B
            "C" -> VehicleStyle.METRO_C
            else -> VehicleStyle.METRO
        }
        else -> if (v.train) VehicleStyle.TRAIN else VehicleStyle.BUS
    }
}

/** Druh dopravy pro filtr mapy. Trolejbusy (a přívozy, lanovka) patří k autobusům. */
enum class MapCategory(@androidx.annotation.StringRes internal val labelRes: Int, internal val style: VehicleStyle) {
    BUS(R.string.mode_bus, VehicleStyle.BUS),
    TRAM(R.string.mode_tram, VehicleStyle.TRAM),
    METRO(R.string.mode_metro, VehicleStyle.METRO_A),
    TRAIN(R.string.mode_train, VehicleStyle.TRAIN),
}

internal fun mapCategory(v: Vehicle): MapCategory = when (vehicleStyle(v)) {
    VehicleStyle.TRAIN -> MapCategory.TRAIN
    VehicleStyle.TRAM -> MapCategory.TRAM
    VehicleStyle.METRO, VehicleStyle.METRO_A, VehicleStyle.METRO_B, VehicleStyle.METRO_C -> MapCategory.METRO
    else -> MapCategory.BUS
}

/** Barva markeru vozidla (stejná pro štítek i pro tečku při oddálení); fáze zvýraznění mají vlastní barvy. */
internal fun vehicleColor(style: VehicleStyle, phase: Int = 0): Int = when (phase) {
    1 -> HighlightPalette.bg1
    2 -> HighlightPalette.bg2
    else -> style.color
}

// ───────────── malé tečky pro oddálenou mapu (bez čísla linky) ─────────────

private val dotBitmapCache = ConcurrentHashMap<Long, Bitmap>()

/** Červená zpoždění (stejná jako u zpožděných autobusů), pro okraj tečky a odznak tramvají / metra. */
internal const val LATE_COLOR = 0xFFD32F2F.toInt()

/**
 * Malá tečka (cca 9 dp) v barvě vozidla s jemným světlým okrajem, aby šla vidět na tmavé i světlé mapě.
 * [late] (tramvaj / metro se zpožděním): okraj červený a silnější.
 * [christmas] (vánoční vůz): přidané vánoční zdobení.
 */
internal fun dotBitmap(ctx: Context, color: Int, late: Boolean = false, christmas: Boolean = false): Bitmap =
    dotBitmapCache.getOrPut((color.toLong() shl 2) or (if (late) 1L else 0L) or (if (christmas) 2L else 0L)) {
        val density = ctx.resources.displayMetrics.density
        val baseSize = if (late) 11 else 9
        val sizeW = (baseSize * density).toInt().coerceAtLeast(9)
        val sizeH = (baseSize * density).toInt().coerceAtLeast(9)
        val bmp = createBitmap(sizeW, sizeH)
        val c = Canvas(bmp)
        val r = (baseSize * density) / 2f
        val cx = sizeW / 2f
        val cy = sizeH / 2f
        val dotColor = if (christmas && !late) 0xFF800000.toInt() else color
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = if (late) LATE_COLOR else 0xCCFFFFFF.toInt() })
        c.drawCircle(cx, cy, r - (if (late) 2.2f else 1.2f) * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = dotColor })
        bmp
    }

/** phase: 0 = normální, 1 = zvýraznění A (primary, velká), 2 = zvýraznění B (tertiary, menší); viz [HighlightPalette]. */
private fun createLineMarkerDrawable(
    context: Context, line: String, vs: VehicleStyle, phase: Int, late: Int = 0, christmas: Boolean = false,
    terminus: Boolean = false,
): BitmapDrawable {
    val simple = MarkerPrefs.simplified   // jednou: klíč i kresba musí patřit ke stejnému vzhledu
    val key = labelKey(line, vs, phase, late, christmas, terminus, simple)
    markerIconCache[key]?.let { return it }

    val density = context.resources.displayMetrics.density
    val highlighted = phase != 0

    val textSizeDp = if (simple) when (phase) { 1 -> 17f; 2 -> 15f; else -> 13f }
    else when (phase) { 1 -> 15.5f; 2 -> 13.5f; else -> 12f }
    // každý štítek je kruh (se šipkou směru na obvodu); delší linka (vlaky, "X12") se vejde zmenšeným písmem
    val circleDp = when (phase) { 1 -> 36; 2 -> 31; else -> 25 }
    val strokePx = if (highlighted) 2.5f * density else 0f

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = when (phase) {
            1 -> HighlightPalette.fg1
            2 -> HighlightPalette.fg2
            else -> if (vs.darkText) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        textSize = textSizeDp * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    // Linka se nikdy neořezává: písmo se zmenší, dokud se text nevejde do kruhu (s okrajem, kruh je kulatý a text
    // rovný, takže je potřeba víc místa pro šířku i výšku řádku).
    val displayLine = line
    val maxTextPx = (circleDp - 6) * density
    val pillWidthPx: Int
    val pillHeightPx: Int
    if (simple) {
        // zjednodušený vzhled: kapsle, která se roztáhne do šířky; písmo se zmenší až nad maximální šířkou
        var padDp = if (highlighted) 26 else 18
        if (displayLine.length > 3) {
            padDp = if (highlighted) 20 else 12
            val maxPx = ((if (highlighted) 84 else 72) - padDp) * density
            val fullPx = textPaint.measureText(displayLine)
            if (fullPx > maxPx) textPaint.textSize = maxOf(8f * density, textPaint.textSize * maxPx / fullPx)
        }
        pillWidthPx = maxOf((36 * density).toInt(), (textPaint.measureText(displayLine) + padDp * density).toInt())
        pillHeightPx = ((when (phase) { 1 -> 38; 2 -> 32; else -> 26 }) * density).toInt()
    } else {
        val wPx = textPaint.measureText(displayLine)
        if (wPx > maxTextPx) textPaint.textSize = maxOf(6f * density, textPaint.textSize * maxTextPx / wPx)
        pillWidthPx = (circleDp * density).toInt()
        pillHeightPx = pillWidthPx
    }

    val xmasTopPx = if (christmas) (10 * density).toInt() else 0
    // obrys KOLEM štítku: žlutý = stojí v točně, jinak zelený = včas / červený = zpoždění (bitmapa se o něj zvětší,
    // barevná část zůstane stejně velká)
    val lateRing = when {
        highlighted -> 0
        // zjednodušený vzhled: žádný zelený obrys, jen žlutý (točna / neznámý směr) a červený
        simple -> when {
            terminus -> kotlin.math.round(2f * density).toInt().coerceAtLeast(1)
            late > 0 -> (4f * density).toInt()
            else -> 0
        }
        else -> kotlin.math.round(2f * density).toInt().coerceAtLeast(1)
    }
    val ringColor = when {
        terminus -> TERMINUS_COLOR
        late > 0 -> LATE_COLOR
        else -> ONTIME_COLOR
    }
    val widthPx = pillWidthPx + 2 * lateRing
    val heightPx = pillHeightPx + 2 * lateRing + xmasTopPx

    val bitmap = createBitmap(widthPx, heightPx)
    val canvas = Canvas(bitmap)

    // Vánoční bus / vůz používá tmavě červené dárkové pozadí (jako v aplikaci DPMÚL)
    val bgColor = if (christmas && !highlighted) 0xFF800000.toInt() else vehicleColor(vs, phase)

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = bgColor
        style = Paint.Style.FILL
    }
    val inset = strokePx / 2f
    val pillTop = lateRing + xmasTopPx + inset
    val rect = RectF(
        lateRing + inset,
        pillTop,
        lateRing + pillWidthPx - inset,
        pillTop + pillHeightPx - inset
    )
    val radius = rect.height() / 2f
    if (lateRing > 0) {
        val outer = RectF(0f, xmasTopPx.toFloat(), (pillWidthPx + 2 * lateRing).toFloat(), heightPx.toFloat())
        canvas.drawRoundRect(outer, outer.height() / 2f, outer.height() / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ringColor })
    }
    canvas.drawRoundRect(rect, radius, radius, bgPaint)

    if (highlighted) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = HighlightPalette.stroke
            style = Paint.Style.STROKE
            strokeWidth = strokePx
        }
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    if (christmas) {
        // Zlatá dárková mašle na horním okraji dárkového balíčku (nižší a širší, dle DPMÚL)
        val centerX = lateRing + pillWidthPx / 2f
        val knotY = pillTop + 0.5f * density

        val d = density
        val yellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFC107.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * d
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val yellowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFC107.toInt()
            style = Paint.Style.FILL
        }

        // Levá smyčka mašle (široká do strany, nižší na výšku, tlustý ribbon)
        val leftLoop = android.graphics.Path().apply {
            moveTo(centerX - 0.5f * d, knotY - 0.5f * d)
            cubicTo(
                centerX - 6f * d, knotY,
                centerX - 13f * d, knotY - 2.5f * d,
                centerX - 10f * d, knotY - 7.0f * d
            )
            cubicTo(
                centerX - 7f * d, knotY - 8.5f * d,
                centerX - 2f * d, knotY - 4.5f * d,
                centerX - 0.5f * d, knotY - 0.5f * d
            )
            close()
        }

        // Pravá smyčka mašle (široká do strany, nižší na výšku, tlustý ribbon)
        val rightLoop = android.graphics.Path().apply {
            moveTo(centerX + 0.5f * d, knotY - 0.5f * d)
            cubicTo(
                centerX + 6f * d, knotY,
                centerX + 13f * d, knotY - 2.5f * d,
                centerX + 10f * d, knotY - 7.0f * d
            )
            cubicTo(
                centerX + 7f * d, knotY - 8.5f * d,
                centerX + 2f * d, knotY - 4.5f * d,
                centerX + 0.5f * d, knotY - 0.5f * d
            )
            close()
        }

        // Stužky (nožičky mašle) přes horní okraj dárkové krabičky
        val leftTail = android.graphics.Path().apply {
            moveTo(centerX - 0.5f * d, knotY)
            lineTo(centerX - 7.5f * d, knotY + 6.5f * d)
            lineTo(centerX - 3.2f * d, knotY + 7.8f * d)
            lineTo(centerX + 0.5f * d, knotY + 1.2f * d)
            close()
        }

        val rightTail = android.graphics.Path().apply {
            moveTo(centerX + 0.5f * d, knotY)
            lineTo(centerX + 7.5f * d, knotY + 6.5f * d)
            lineTo(centerX + 3.2f * d, knotY + 7.8f * d)
            lineTo(centerX - 0.5f * d, knotY + 1.2f * d)
            close()
        }

        // 1. Stužky dolů přes červenou krabičku
        canvas.drawPath(leftTail, yellowFillPaint)
        canvas.drawPath(rightTail, yellowFillPaint)

        // 2. Široké, nižší a tlusté smyčky mašle nahoře
        canvas.drawPath(leftLoop, yellowPaint)
        canvas.drawPath(rightLoop, yellowPaint)

        // 3. Středový uzlík
        canvas.drawCircle(centerX, knotY - 1.2f * d, 3.5f * d, yellowFillPaint)
    }

    val textY = pillTop + (rect.height() / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
    canvas.drawText(displayLine, lateRing + pillWidthPx / 2f, textY, textPaint)

    // obrys pro šipku směru: vnější tvar (i s červeným rámečkem zpoždění), střed vůči středu bitmapy
    // zjednodušený štítek tvar neregistruje => overlay u něj šipku nekreslí
    if (!simple) markerShapes[bitmap] = MarkerShape(
        halfW = pillWidthPx / 2f + lateRing,
        radius = pillHeightPx / 2f + lateRing,
        cyOff = (lateRing + xmasTopPx + pillHeightPx / 2f) - heightPx / 2f,
        nubColor = if (lateRing > 0) ringColor else bgColor,   // šipka v barvě obrysu, plynule na něj navazuje
    )

    val drawable = bitmap.toDrawable(context.resources)
    markerIconCache[key] = drawable
    return drawable
}

// ───────────────────────── šipka směru jízdy ─────────────────────────

/**
 * Tvar štítku (kruh nebo kapsle) pro přilepení šipky směru: [halfW] = polovina šířky, [radius] = poloměr oblouku
 * (u kruhu halfW == radius), [cyOff] = posun středu tvaru od středu bitmapy (vánoční mašle nahoře), vše v px.
 */
internal class MarkerShape(val halfW: Float, val radius: Float, val cyOff: Float, val nubColor: Int) {
    /**
     * Vzdálenost od středu tvaru k jeho okraji ve směru (ux, uy) (jednotkový vektor na obrazovce). Kapsle = úsečka
     * s poloměrem: rovná část nahoře / dole, jinak půlkruh na konci.
     */
    fun edgeDistance(ux: Float, uy: Float): Float {
        val flat = halfW - radius
        if (flat <= 0.5f) return radius
        val ay = kotlin.math.abs(uy)
        if (ay > 1e-4f) {
            val t = radius / ay
            if (kotlin.math.abs(t * ux) <= flat) return t
        }
        val cx = if (ux >= 0f) flat else -flat
        val dc = ux * cx
        return dc + kotlin.math.sqrt((dc * dc - cx * cx + radius * radius).coerceAtLeast(0f))
    }
}

private val markerShapes = ConcurrentHashMap<Bitmap, MarkerShape>()

/** Tvar štítku [bmp] (jen pro bitmapy z [markerBitmap] / [prerenderMarker]); null = neznámý (bez šipky). */
internal fun markerShapeOf(bmp: Bitmap): MarkerShape? = markerShapes[bmp]

private val nubCache = ConcurrentHashMap<Long, Nub>()

/** Jak daleko za obvod štítku sahá špička šipky směru (běžný / zvýrazněný štítek). */
private const val NUB_REACH_DP = 8.26f
private const val NUB_REACH_BIG_DP = 10.16f

/** Šipka směru: bitmapa (špička nahoru) a vzdálenost jejího středu od středu štítku v px. */
internal class Nub(val bitmap: Bitmap, val dist: Float)

/** Tvar šipky: kde bok šipky vychází z kruhu (úhel od osy) a poloviční úhel špičky; bok je plynulý oblouk. */
private const val NUB_BASE_DEG = 35.0
private const val NUB_TIP_DEG = 33.0

/**
 * Šipka směru pro kruhový štítek s vnějším poloměrem [radius] px, v barvě obrysu štítku (bez obrysu v barvě štítku).
 * Bok vychází z obrysu kousek od osy (šipka zůstává vepředu, nesahá do stran) ve směru tečny ke kruhu a plynulou
 * křivkou přechází do rovné hrany ke špičce, takže na obrys navazuje bez zlomu. Základna leží kousek uvnitř kruhu,
 * štítek nakreslený navrch ji zakryje. Overlay šipku otočí podle směru jízdy.
 */
internal fun nubBitmap(ctx: Context, color: Int, radius: Float, big: Boolean): Nub {
    val rq = kotlin.math.round(radius * 4f).toLong()
    return nubCache.getOrPut(((color.toLong() and 0xFFFFFFFFL) shl 24) or (rq shl 1) or (if (big) 1L else 0L)) {
        val d = ctx.resources.displayMetrics.density
        val r = radius
        val reach = (if (big) NUB_REACH_BIG_DP else NUB_REACH_DP) * d
        val t = r + reach                               // špička od středu štítku
        val unit = reach / 8.26f                        // délky křivky úměrně velikosti šipky
        val a0 = Math.toRadians(NUB_BASE_DEG).toFloat()
        val b = Math.toRadians(NUB_TIP_DEG).toFloat()
        val sa = kotlin.math.sin(a0); val ca = kotlin.math.cos(a0)
        val sb = kotlin.math.sin(b); val cb = kotlin.math.cos(b)
        val tipPad = 0.6f * d
        val w = kotlin.math.ceil(2f * r * sa + 2f).toInt()
        val cx = w / 2f
        val cy = tipPad + t                             // střed štítku v souřadnicích bitmapy (pod ní)
        val h = kotlin.math.ceil(cy - 0.9f * r * ca).toInt()
        // body v souřadnicích štítku (x doprava, y ke špičce) → bitmapa
        fun bx(x: Float) = cx + x
        fun by(y: Float) = cy - y
        val path = android.graphics.Path()
        // m = -1 levý bok (od kruhu ke špičce), +1 pravý (od špičky ke kruhu)
        val p0x = r * sa; val p0y = r * ca             // výstup z kruhu (pravý bok)
        val ex = sb * 1.6f * unit; val ey = t - cb * 1.6f * unit   // konec boku před zaoblenou špičkou
        val k1 = 3.5f * unit; val k2 = 4f * unit
        val p1x = p0x - ca * k1; val p1y = p0y + sa * k1             // tečna ke kruhu v bodě výstupu
        val p2x = ex + sb * k2; val p2y = ey - cb * k2               // rovná hrana ke špičce
        path.moveTo(bx(-p0x * 0.9f), by(p0y * 0.9f))
        path.lineTo(bx(-p0x), by(p0y))
        path.cubicTo(bx(-p1x), by(p1y), bx(-p2x), by(p2y), bx(-ex), by(ey))
        path.quadTo(bx(0f), by(t), bx(ex), by(ey))
        path.cubicTo(bx(p2x), by(p2y), bx(p1x), by(p1y), bx(p0x), by(p0y))
        path.lineTo(bx(p0x * 0.9f), by(p0y * 0.9f))
        path.close()
        val bmp = createBitmap(w, h)
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        })
        Nub(bmp, cy - h / 2f)
    }
}

// ───────────────────────── šipky na trase ─────────────────────────

internal data class RouteArrow(
    val position: LatLng,
    val bearing: Float
)

private fun bearingBetween(start: LatLng, end: LatLng): Float {
    val lat1 = Math.toRadians(start.latitude)
    val lat2 = Math.toRadians(end.latitude)
    val dLon = Math.toRadians(end.longitude - start.longitude)

    val y = kotlin.math.sin(dLon) * kotlin.math.cos(lat2)
    val x = kotlin.math.cos(lat1) * kotlin.math.sin(lat2) -
            kotlin.math.sin(lat1) * kotlin.math.cos(lat2) *
            kotlin.math.cos(dLon)

    return (Math.toDegrees(kotlin.math.atan2(y, x)).toFloat() + 360f) % 360f
}

private val arrowDescCache = ConcurrentHashMap<String, BitmapDescriptor>()
private val arrowBitmapCache = ConcurrentHashMap<String, Bitmap>()

internal fun routeArrowDescriptor(primaryColor: Int, scale: Float): BitmapDescriptor {
    val size = (96 * scale).toInt().coerceAtLeast(18)
    return arrowDescCache.getOrPut("$primaryColor:$size") {
        BitmapDescriptorFactory.fromBitmap(routeArrowBitmap(primaryColor, scale))
    }
}

/** Šipka na trase jako holá bitmapa (míří nahoru), pro kreslení do Canvasu nad Google mapou. */
internal fun routeArrowBitmap(primaryColor: Int, scale: Float): Bitmap {
    val size = (96 * scale).toInt().coerceAtLeast(18)
    return arrowBitmapCache.getOrPut("$primaryColor:$size") {
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)

        // Souřadnice se škálují společně s bitmapou.
        canvas.withScale(size / 72f, size / 72f) {
            val path = android.graphics.Path().apply {
                moveTo(13f, 43f)
                lineTo(36f, 15f)
                lineTo(59f, 43f)
            }

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = 18f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
            drawPath(path, borderPaint)

            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryColor
                style = Paint.Style.STROKE
                strokeWidth = 11f
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            }
            drawPath(path, arrowPaint)

        }

        bitmap
    }
}

internal fun arrowSizeForZoom(zoom: Float): Float = when {
    zoom >= 18f -> 1.4f
    zoom >= 16f -> 1.15f
    zoom >= 14f -> 0.9f
    zoom >= 12f -> 0.65f
    zoom >= 10f -> 0.45f
    else -> 0.3f
}

/**
 * Rozestup šipek na trase v metrech tak, aby byly na obrazovce zhruba [ARROW_GAP_DP] od sebe při jakémkoli zoomu
 * (dřív pevné metry: při oddálení se šipky slévaly, na zoomu 9 byly ~8 dp od sebe). Počítá se z celé úrovně zoomu,
 * takže se mění jen na hranicích úrovní (žádná rekompozice při plynulém zoomu).
 */
internal fun arrowSpacingForZoom(zoom: Float): Float {
    val metersPerDp = 156_543.03 * kotlin.math.cos(Math.toRadians(50.0)) / Math.pow(2.0, kotlin.math.floor(zoom.toDouble()))
    return (ARROW_GAP_DP * metersPerDp).toFloat().coerceAtLeast(150f)
}

private const val ARROW_GAP_DP = 90.0

/** Šipky podél trasy v lineárním čase (kumulativní vzdálenosti + binární vyhledávání). */
internal fun createRouteArrows(route: List<LatLng>, spacingMeters: Float = 300f): List<RouteArrow> {
    val n = route.size
    if (n < 2) return emptyList()

    val cum = DoubleArray(n)
    for (i in 1 until n) cum[i] = cum[i - 1] + distanceMeters(route[i - 1], route[i]).toDouble()
    val total = cum[n - 1]
    if (total < 100.0) return emptyList()

    fun at(d: Double): LatLng {
        val dd = d.coerceIn(0.0, total)
        var idx = java.util.Arrays.binarySearch(cum, dd)
        if (idx < 0) idx = -idx - 2
        idx = idx.coerceIn(0, n - 2)
        val seg = cum[idx + 1] - cum[idx]
        val t = if (seg <= 1e-9) 0.0 else (dd - cum[idx]) / seg
        return LatLng(
            route[idx].latitude + (route[idx + 1].latitude - route[idx].latitude) * t,
            route[idx].longitude + (route[idx + 1].longitude - route[idx].longitude) * t
        )
    }

    val out = ArrayList<RouteArrow>()
    // První šipka přibližně uprostřed prvního rozestupu.
    var d = spacingMeters / 2.0
    while (d < total - 20.0) {
        // Směr z bodů těsně před a za šipkou, omezí chybné natočení v ostrých zatáčkách.
        out += RouteArrow(at(d), bearingBetween(at(d - 15.0), at(d + 15.0)))
        d += spacingMeters
    }
    return out
}

// ───────────────────────── kruhy pro začátek, konec a zastávky ─────────────────────────

private var startDesc: BitmapDescriptor? = null
private var endDesc: BitmapDescriptor? = null
private val stopDescs = HashMap<Int, BitmapDescriptor>()
private var cachedStartBitmap: Bitmap? = null
private var cachedEndBitmap: Bitmap? = null

/** Kruh pro začátek trasy (zelený s bílým okrajem a bodem). */
internal fun routeStartDescriptor(ctx: Context): BitmapDescriptor {
    startDesc?.let { return it }
    val desc = BitmapDescriptorFactory.fromBitmap(routeStartBitmap(ctx))
    startDesc = desc
    return desc
}

internal fun routeStartBitmap(ctx: Context): Bitmap {
    cachedStartBitmap?.let { return it }
    val density = ctx.resources.displayMetrics.density
    val sizePx = (24 * density).toInt()
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)

    val strokePx = 3f * density
    val center = sizePx / 2f
    val radius = (sizePx - strokePx) / 2f

    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40000000.toInt()
        style = Paint.Style.STROKE
        strokeWidth = strokePx + 2f
    }
    canvas.drawCircle(center, center, radius, shadowPaint)

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    canvas.drawCircle(center, center, radius, borderPaint)

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2E7D32.toInt() // Zelená (start)
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, radius - strokePx / 2f, fillPaint)

    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, 3.5f * density, dotPaint)

    cachedStartBitmap = bitmap
    return bitmap
}

/** Kruh pro konec trasy (červený s bílým okrajem a bodem). */
internal fun routeEndDescriptor(ctx: Context): BitmapDescriptor {
    endDesc?.let { return it }
    val desc = BitmapDescriptorFactory.fromBitmap(routeEndBitmap(ctx))
    endDesc = desc
    return desc
}

internal fun routeEndBitmap(ctx: Context): Bitmap {
    cachedEndBitmap?.let { return it }
    val density = ctx.resources.displayMetrics.density
    val sizePx = (24 * density).toInt()
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)

    val strokePx = 3f * density
    val center = sizePx / 2f
    val radius = (sizePx - strokePx) / 2f

    val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40000000.toInt()
        style = Paint.Style.STROKE
        strokeWidth = strokePx + 2f
    }
    canvas.drawCircle(center, center, radius, shadowPaint)

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    canvas.drawCircle(center, center, radius, borderPaint)

    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC62828.toInt() // Červená (konec)
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, radius - strokePx / 2f, fillPaint)

    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, 3.5f * density, dotPaint)

    cachedEndBitmap = bitmap
    return bitmap
}

/** Kruh pro mezilehlé zastávky na trase: bílý s okrajem a bodem v barvě trasy (druhu dopravy). */
internal fun routeStopDescriptor(ctx: Context, color: Int): BitmapDescriptor =
    stopDescs.getOrPut(color) { BitmapDescriptorFactory.fromBitmap(routeStopBitmap(ctx, color)) }

private val cachedStopBitmaps = HashMap<Int, Bitmap>()

internal fun routeStopBitmap(ctx: Context, routeColor: Int): Bitmap {
    cachedStopBitmaps[routeColor]?.let { return it }
    val density = ctx.resources.displayMetrics.density
    val sizePx = (16 * density).toInt()
    val bitmap = createBitmap(sizePx, sizePx)
    val canvas = Canvas(bitmap)

    val strokePx = 2.5f * density
    val center = sizePx / 2f
    val radius = (sizePx - strokePx) / 2f

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, radius, bgPaint)

    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = routeColor
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    canvas.drawCircle(center, center, radius, strokePaint)

    val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = routeColor
        style = Paint.Style.FILL
    }
    canvas.drawCircle(center, center, 2.5f * density, dotPaint)

    cachedStopBitmaps[routeColor] = bitmap
    return bitmap
}