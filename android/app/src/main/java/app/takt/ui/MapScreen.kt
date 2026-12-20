package app.takt.ui

import app.takt.data.ModeFilter
import android.content.Context
import android.graphics.RectF
import android.view.ViewGroup
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.SatelliteAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.TripOrigin
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.takt.TaktApp
import app.takt.data.SavedPlace
import app.takt.data.Station
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/**
 * One MapView for the whole activity: it survives tab switches, so coming back to the map
 * is instant and the style/tiles are not loaded again.
 */
class MapHolder(ctx: Context) {
    val view: MapView = MapView(ctx).apply { onCreate(null) }
    var map by mutableStateOf<MapLibreMap?>(null); private set
    var style by mutableStateOf<Style?>(null); private set
    private var styleDark: Boolean? = null
    private var styleSat: Boolean? = null
    var onStationClick: (String?) -> Unit = {}
    /** A platform dot was tapped: station id and the platform key (its stop ids). */
    var onPlatformClick: (String, String) -> Unit = { _, _ -> }
    var onVehicleClick: (trip: String, line: String) -> Unit = { _, _ -> }
    private var stationsLoaded = false
    /** Map is shown once stations are in it (or after a timeout), so tiles and stops appear together. */
    var revealed by mutableStateOf(false)
    /** True once the camera was moved by the user or centred on the position. */
    var cameraSettled = false

    init {
        view.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            val l = Position.loc
            m.cameraPosition = CameraPosition.Builder()
                .target(if (l != null) LatLng(l.latitude, l.longitude) else LatLng(51.3397, 12.3731))
                .zoom(15.0).build()
            if (l != null) cameraSettled = true
            m.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) cameraSettled = true }
            m.addOnMapClickListener { ll ->
                val p = m.projection.toScreenLocation(ll)
                // a live vehicle near the finger wins over the stops (generous: the dots move)
                m.queryRenderedFeatures(RectF(p.x - 48f, p.y - 48f, p.x + 48f, p.y + 48f), "veh-dot").firstOrNull()?.let { f ->
                    val trip = f.getStringProperty("trip")
                    if (!trip.isNullOrBlank()) { onVehicleClick(trip, f.getStringProperty("line") ?: ""); return@addOnMapClickListener true }
                }
                val r = 30f
                val hit = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), "st-dot", "pl-dot")
                val best = hit.minByOrNull {
                    val pt = it.geometry() as Point
                    val sp = m.projection.toScreenLocation(LatLng(pt.latitude(), pt.longitude()))
                    (sp.x - p.x) * (sp.x - p.x) + (sp.y - p.y) * (sp.y - p.y)
                }
                val pk = best?.takeIf { it.hasProperty("plat") }?.getStringProperty("pk")
                if (best != null && pk != null) onPlatformClick(best.getStringProperty("id"), pk)
                else onStationClick(best?.getStringProperty("id"))
                true
            }
            map = m
            TaktApp.mark("map ready")
            view.addOnSourceChangedListener { id -> if (id == "stations") { stationsLoaded = true; TaktApp.mark("source stations loaded") } }
            view.addOnDidFinishRenderingFrameListener { _, _, _ -> if (stationsLoaded && !revealed) revealed = true }
        }
    }

    /** Sets the base style (bundled, no network round trip) together with the station layers. */
    // points only: tiling to z14 is enough, MapLibre overzooms above that
    private val geoOpts = org.maplibre.android.style.sources.GeoJsonOptions().withMaxZoom(14).withBuffer(32).withTolerance(0f)

    /** From this zoom on, stations with several platforms show one dot per platform instead of one for the station. */
    val PLAT_ZOOM = 16f

    /** Dot size of stations and platforms ("big" = rail or tram). */
    private fun dotRadius() = interpolate(linear(), zoom(),
        stop(10, sum(literal(1.6), product(literal(1.2), get("big")))),
        stop(14, sum(literal(4.5), product(literal(2), get("big")))),
        stop(17, sum(literal(8), product(literal(2), get("big")))))

    /** Station data version currently in the map source. */
    var shownVersion: String? = null
    /** accent colour for the selection ring and the journey's start ("#RRGGBB") */
    var accent = "#3DDC97"
    fun applyAccent(hex: String) {
        accent = hex
        (style?.getLayer("sel-ring") as? CircleLayer)?.setProperties(circleColor(hex), circleStrokeColor(hex))
    }

    fun applyStyle(dark: Boolean, geojson: String?, sat: Boolean = false) {
        val m = map ?: return
        if (styleDark == dark && styleSat == sat && style != null) return
        styleDark = dark
        styleSat = sat
        style = null
        val st = TaktApp.instance.stations
        val fileVersion = st.geoFileVersion()
        val source = when {
            geojson != null -> { shownVersion = st.version; GeoJsonSource("stations", geojson, geoOpts) }
            fileVersion != null -> { shownVersion = fileVersion; GeoJsonSource("stations", java.net.URI("file://" + st.geoFile.absolutePath), geoOpts) }
            else -> GeoJsonSource("stations", geoOpts)
        }
        val stroke = if (dark) "#0D0F12" else "#FFFFFF"
        val b = Style.Builder().fromUri(if (dark) "asset://style-dark.json" else "asset://style-positron.json")
            .withSource(source)
            .withSource(GeoJsonSource("sel"))
            .withSource(GeoJsonSource("pl-live"))
            .withLayer(CircleLayer("st-dot", "stations").withProperties(
                circleColor(toColor(get("c"))),
                circleRadius(dotRadius()),
                circleStrokeColor(stroke),
                circleStrokeWidth(interpolate(linear(), zoom(), stop(10, 0.5f), stop(15, 2f))),
            ).apply {
                minZoom = 9.5f
                // zoomed in, a station with platforms is drawn by its platforms (filter zoom is the whole tile zoom, so PLAT_ZOOM is whole too)
                setFilter(all(not(has("plat")), any(eq(get("pl"), 0), lt(zoom(), PLAT_ZOOM))))
            })
            .withLayer(CircleLayer("pl-dot", "stations").withProperties(
                circleColor(toColor(get("c"))),
                circleRadius(dotRadius()),
                circleStrokeColor(stroke),
                circleStrokeWidth(interpolate(linear(), zoom(), stop(10, 0.5f), stop(15, 2f))),
            ).apply { minZoom = PLAT_ZOOM; setFilter(has("plat")) })
            // labels from PlatformLines: next line (or the platform number, see settings) on each platform dot ...
            .withLayer(SymbolLayer("pl-code", "pl-live").withProperties(
                textField(get("line")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(interpolate(linear(), zoom(), stop(16, 8.5f), stop(18, 11f))),
                textColor("#FFFFFF"),
                textAllowOverlap(true), textIgnorePlacement(true),
            ).apply { minZoom = PLAT_ZOOM; setFilter(eq(get("kind"), "pl")) })
            // ... and the next line on each station dot, as long as the station is drawn as one dot
            .withLayer(SymbolLayer("st-code", "pl-live").withProperties(
                textField(get("line")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(interpolate(linear(), zoom(), stop(14.5, 7.5f), stop(17, 10f))),
                textColor("#FFFFFF"),
                textAllowOverlap(true), textIgnorePlacement(true),
            ).apply { minZoom = PlatformLines.LABEL_ZOOM.toFloat(); setFilter(all(eq(get("kind"), "st"), any(eq(get("pl"), 0), lt(zoom(), PLAT_ZOOM)))) })
            .withLayer(CircleLayer("sel-ring", "sel").withProperties(
                circleRadius(15f), circleColor(accent), circleOpacity(0.25f),
                circleStrokeColor(accent), circleStrokeWidth(3f),
            ))
            .withLayer(SymbolLayer("st-name", "stations").withProperties(
                textField(get("name")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(interpolate(linear(), zoom(), stop(14, 11f), stop(17, 13.5f))),
                textOffset(arrayOf(0f, 1.0f)),
                textAnchor("top"),
                textColor(if (dark) "#E5E7EB" else "#1F2937"),
                textHaloColor(stroke),
                textHaloWidth(1.6f),
                textOptional(true),
                symbolSortKey(get("r")),
            ).apply {
                minZoom = 13.5f
                setFilter(all(not(has("plat")), any(eq(get("big"), 1), gte(zoom(), 15.5))))
            })
        TaktApp.mark("applyStyle geojson=${geojson != null} file=$fileVersion")
        m.setStyle(b) { s ->
            if (sat) addAerial(s)
            style = s; TaktApp.mark("style loaded"); setRoute(MapRoute.itinerary)
        }
        view.addOnDidFinishRenderingMapListener { full -> if (full) TaktApp.mark("map fully rendered") }
    }

    /**
     * Aerial images from the open orthophotos of the three states of the MDV area, as WMS tiles.
     * Each service is transparent outside its state, so they stack; outside all three the normal map shows.
     * They go below the first label layer: street names and the stops stay readable on top.
     */
    private fun addAerial(s: Style) {
        fun wms(base: String, layer: String) =
            "$base?v=$AERIAL_VERSION&SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=$layer&STYLES=&CRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=512&HEIGHT=512&FORMAT=image/png&TRANSPARENT=TRUE"
        val sources = listOf(
            Triple("aerial-th", wms("https://www.geoproxy.geoportal-th.de/geoproxy/services/DOP", "th_dop200rgb"), 17),
            Triple("aerial-st", wms("https://www.geodatenportal.sachsen-anhalt.de/wss/service/ST_LVermGeo_DOP_WMS_OpenData/guest", "lsa_lvermgeo_dop20_2"), 20),
            Triple("aerial-sn", wms("https://geodienste.sachsen.de/wms_geosn_dop-rgb/guest", "sn_dop_020"), 20),
        )
        // above every area and line of the base map (buildings, roads, water), below its labels:
        // the base style interleaves labels early, so "below the first label" would leave buildings on top
        // the base map is everything below our stop dots; later layers (stops, route, the location marker,
        // which may already be in place when the style is swapped) must stay above the images
        val all = s.layers
        val base = all.take(all.indexOfFirst { it.id == "st-dot" }.takeIf { it >= 0 } ?: all.size)
        val lastShape = base.lastOrNull { it !is SymbolLayer }?.id
        var anchor = lastShape
        for ((id, url, maxZoom) in sources) {
            val ts = org.maplibre.android.style.sources.TileSet("2.2.0", url).apply { this.maxZoom = maxZoom.toFloat(); minZoom = 8f }
            s.addSource(org.maplibre.android.style.sources.RasterSource(id, ts, 256))
            // 512 px images in 256 px tiles: sharp on high density screens. Colours are corrected on download (TaktApp).
            val layer = org.maplibre.android.style.layers.RasterLayer(id, id).withProperties(rasterFadeDuration(150f))
            if (anchor != null) s.addLayerAbove(layer, anchor) else s.addLayerBelow(layer, "st-dot")
            anchor = id
        }
        // labels of the base map that sat between its shapes are now under the images: move them on top
        // (same order, below the stops), so street and place names stay readable
        for (l in base.filterIsInstance<SymbolLayer>()) {
            if (base.indexOf(l) > base.indexOfFirst { it.id == lastShape }) continue
            runCatching { s.removeLayer(l); s.addLayerBelow(l, "st-dot") }
        }
        // light text with a dark rim reads on any photo
        for (l in base.filterIsInstance<SymbolLayer>()) runCatching {
            l.setProperties(textColor("#FFFFFF"), textHaloColor("#000000"), textHaloWidth(1.4f))
        }
        (s.getLayer("st-name") as? SymbolLayer)?.setProperties(textColor("#FFFFFF"), textHaloColor("#000000"))
    }

    /** Draws a journey: transit legs in line colour, walking legs dashed, stops at the leg ends. */
    fun setRoute(it: app.takt.data.Itinerary?) {
        val st = style ?: return
        val lines = StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[")
        val pts = StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true; var firstPt = true
        val named = HashSet<String>()   // each name once (a transfer is the end of one leg and the start of the next)
        // a stop with its name in full strength; empty name = dot only
        fun point(lat: Double, lon: Double, props: String, name: String) {
            if (!firstPt) pts.append(','); firstPt = false
            val n = if (name.isNotBlank() && named.add(name)) name else ""
            pts.append("{\"type\":\"Feature\",\"properties\":{").append(props).append(",\"n\":")
                .append(kotlinx.serialization.json.JsonPrimitive(n).toString())
                .append("},\"geometry\":{\"type\":\"Point\",\"coordinates\":[").append(lon).append(',').append(lat).append("]}}")
        }
        it?.legs?.forEach { l ->
            val walk = l.mode == "walk"
            val coords = l.geometry?.decode()?.takeIf { c -> c.size >= 2 }
                ?: listOf(l.from.lat to l.from.lon, l.to.lat to l.to.lon)
            if (!first) lines.append(','); first = false
            val color = parseColorHex(l.color) ?: modeHex(l.mode)
            lines.append("{\"type\":\"Feature\",\"properties\":{\"c\":\"").append(color).append("\",\"walk\":").append(if (walk) 1 else 0)
                .append("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[")
            coords.forEachIndexed { k, (la, lo) -> if (k > 0) lines.append(','); lines.append('[').append(lo).append(',').append(la).append(']') }
            lines.append("]}}")
            if (!walk) {
                // stops in between: small dots in the line colour, their names stay dimmed with the other stops
                for (v in l.via) point(v.lat, v.lon, "\"c\":\"$color\",\"via\":1", "")
                for (pl in listOf(l.from, l.to)) point(pl.lat, pl.lon, "\"c\":\"$color\"", shortName(pl.name))
            }
        }
        // start and end of the whole journey (addresses included)
        it?.legs?.firstOrNull()?.from?.let { p -> point(p.lat, p.lon, "\"c\":\"$accent\",\"end\":1", shortName(p.name)) }
        it?.legs?.lastOrNull()?.to?.let { p -> point(p.lat, p.lon, "\"c\":\"#FFFFFF\",\"end\":2", shortName(p.name)) }
        // stations whose name is shown by the route itself: left out of the dimmed station names
        val routeIds = it?.legs?.flatMap { l -> listOfNotNull(l.from.station, l.to.station) }?.distinct().orEmpty()
        lines.append("]}"); pts.append("]}")

        val dark = styleDark == true
        if (st.getSource("route") == null) {
            // below the stops and below the live vehicles (those may already be on the map)
            val under = if (st.getLayer("veh-dot") != null) "veh-dot" else "st-dot"
            st.addSource(GeoJsonSource("route"))
            st.addSource(GeoJsonSource("route-pts"))
            st.addLayerBelow(org.maplibre.android.style.layers.LineLayer("route-casing", "route").withProperties(
                lineColor(if (dark) "#0D0F12" else "#FFFFFF"), lineWidth(9f), lineCap("round"), lineJoin("round"),
            ).apply { setFilter(eq(get("walk"), 0)) }, under)
            st.addLayerBelow(org.maplibre.android.style.layers.LineLayer("route-line", "route").withProperties(
                lineColor(toColor(get("c"))), lineWidth(5.5f), lineCap("round"), lineJoin("round"),
            ).apply { setFilter(eq(get("walk"), 0)) }, under)
            st.addLayerBelow(org.maplibre.android.style.layers.LineLayer("route-walk", "route").withProperties(
                lineColor(if (dark) "#E5E7EB" else "#334155"), lineWidth(3.5f), lineDasharray(arrayOf(0.1f, 1.8f)), lineCap("round"),
            ).apply { setFilter(eq(get("walk"), 1)) }, under)
            st.addLayer(CircleLayer("route-stop", "route-pts").withProperties(
                circleRadius(switchCase(has("end"), literal(8f), has("via"), literal(3.5f), literal(5.5f))),
                circleColor(switchCase(has("end"), toColor(get("c")), literal(if (dark) "#0D0F12" else "#FFFFFF"))),
                circleStrokeColor(switchCase(has("end"), literal(if (dark) "#0D0F12" else "#1F2937"), toColor(get("c")))),
                circleStrokeWidth(switchCase(has("via"), literal(2f), literal(3f))),
            ))
            // names of start, destination and transfers: not dimmed
            st.addLayer(SymbolLayer("route-name", "route-pts").withProperties(
                textField(get("n")),
                textFont(arrayOf("Noto Sans Regular")),
                textSize(interpolate(linear(), zoom(), stop(12, 11f), stop(17, 13.5f))),
                textOffset(arrayOf(0f, 1.1f)), textAnchor("top"),
                textColor(if (styleSat == true) "#FFFFFF" else if (dark) "#E5E7EB" else "#1F2937"),
                textHaloColor(if (styleSat == true) "#000000" else if (dark) "#0D0F12" else "#FFFFFF"), textHaloWidth(1.6f),
                textAllowOverlap(true),
            ).apply { setFilter(neq(get("n"), "")) })
        }
        // dim the other stops while a journey is shown
        (st.getLayer("st-dot") as? CircleLayer)?.setProperties(circleOpacity(if (it != null) 0.3f else 1f), circleStrokeOpacity(if (it != null) 0.3f else 1f))
        (st.getLayer("pl-dot") as? CircleLayer)?.setProperties(circleOpacity(if (it != null) 0.3f else 1f), circleStrokeOpacity(if (it != null) 0.3f else 1f))
        (st.getLayer("pl-code") as? SymbolLayer)?.setProperties(textOpacity(if (it != null) 0.3f else 1f))
        (st.getLayer("st-code") as? SymbolLayer)?.setProperties(textOpacity(if (it != null) 0.3f else 1f))
        (st.getLayer("st-name") as? SymbolLayer)?.apply {
            setProperties(textOpacity(if (it != null) 0.45f else 1f))
            val base = all(not(has("plat")), any(eq(get("big"), 1), gte(zoom(), 15.5)))
            setFilter(if (routeIds.isEmpty()) base else all(base, not(Expression.`in`(get("id"), literal(routeIds.toTypedArray())))))
        }
        (st.getSource("route") as GeoJsonSource).setGeoJson(lines.toString())
        (st.getSource("route-pts") as GeoJsonSource).setGeoJson(pts.toString())
    }

    fun fitRoute(it: app.takt.data.Itinerary, bottomPx: Int, topPx: Int) {
        val m = map ?: return
        val b = org.maplibre.android.geometry.LatLngBounds.Builder()
        var n = 0
        for (l in it.legs) {
            (l.geometry?.decode() ?: emptyList()).forEach { (la, lo) -> b.include(LatLng(la, lo)); n++ }
            b.include(LatLng(l.from.lat, l.from.lon)); b.include(LatLng(l.to.lat, l.to.lon)); n += 2
        }
        if (n < 2) return
        cameraSettled = true
        val u = CameraUpdateFactory.newLatLngBounds(b.build(), 80, topPx, 80, bottomPx)
        runCatching { if (Anim.ms(600) > 0) m.animateCamera(u, Anim.ms(600)) else m.moveCamera(u) }
    }

    fun moveTo(ll: LatLng, zoom: Double) = moveTo(ll, zoom, 0)

    /**
     * Centres [ll] in the part of the map above [bottomPx] (e.g. the station panel): that part's middle is the
     * new centre. The padding is set on every move, so a later move without a panel is centred normally again.
     */
    fun moveTo(ll: LatLng, zoom: Double, bottomPx: Int) {
        val pos = CameraPosition.Builder().target(ll).zoom(zoom).padding(0.0, 0.0, 0.0, bottomPx.toDouble()).build()
        val u = CameraUpdateFactory.newCameraPosition(pos)
        val d = Anim.ms(500)
        if (d > 0) map?.animateCamera(u, d) else map?.moveCamera(u)
    }

    /**
     * Shows both points in the map area between [topPx] and [bottomPx] (e.g. above the station panel), at most at
     * [maxZoom] so two close points are not zoomed in too far.
     */
    fun fitBoth(a: LatLng, b: LatLng, maxZoom: Double, sidePx: Int, topPx: Int, bottomPx: Int) {
        val m = map ?: return
        val bounds = org.maplibre.android.geometry.LatLngBounds.Builder().include(a).include(b).build()
        val fit = runCatching { m.getCameraForLatLngBounds(bounds, intArrayOf(sidePx, topPx, sidePx, bottomPx)) }.getOrNull()
        val zoom = minOf(fit?.zoom ?: maxZoom, maxZoom)
        val pos = CameraPosition.Builder().target(bounds.center).zoom(zoom).padding(0.0, topPx.toDouble(), 0.0, bottomPx.toDouble()).build()
        val u = CameraUpdateFactory.newCameraPosition(pos)
        val d = Anim.ms(500)
        if (d > 0) m.animateCamera(u, d) else m.moveCamera(u)
    }

    /** Live vehicles: dots in line colour with the line number, above the route lines but below all stops, so they never hide a stop. */
    fun setVehicles(geojson: String) {
        val st = style ?: return
        if (st.getSource("veh") == null) {
            if (geojson == LiveVehicles.EMPTY) return
            st.addSource(GeoJsonSource("veh"))
            st.addLayerBelow(CircleLayer("veh-dot", "veh").withProperties(
                circleColor(toColor(get("c"))),
                circleRadius(interpolate(linear(), zoom(), stop(12, 4.5f), stop(15, 10f), stop(18, 13f))),
                circleStrokeColor("#FFFFFF"), circleStrokeWidth(1.8f),
                circleOpacity(switchCase(eq(get("rt"), 1), literal(1f), literal(0.8f))),
            ), "st-dot")
            st.addLayerBelow(SymbolLayer("veh-label", "veh").withProperties(
                textField(get("line")), textFont(arrayOf("Noto Sans Regular")),
                textSize(interpolate(linear(), zoom(), stop(14, 9f), stop(18, 12f))),
                textColor("#FFFFFF"), textAllowOverlap(true), textIgnorePlacement(true),
            ).apply { minZoom = 14f }, "st-dot")
        }
        (st.getSource("veh") as? GeoJsonSource)?.setGeoJson(geojson)
    }

    fun setStations(geojson: String, version: String) {
        if (version == shownVersion) return
        (style?.getSource("stations") as? GeoJsonSource)?.setGeoJson(geojson)
        TaktApp.mark("setStations")
        shownVersion = version
    }

    /** Ring around the selected station, or around the selected platform of it. */
    fun setSelected(s: Station?, plat: app.takt.data.Platform? = null) {
        val src = style?.getSource("sel") as? GeoJsonSource ?: return
        val (lat, lon) = plat?.let { it.lat to it.lon } ?: s?.let { it.lat to it.lon } ?: (null to null)
        if (lat == null) src.setGeoJson("""{"type":"FeatureCollection","features":[]}""")
        else src.setGeoJson("""{"type":"Feature","geometry":{"type":"Point","coordinates":[$lon,$lat]},"properties":{}}""")
    }

    fun setPlatformLines(geojson: String) { (style?.getSource("pl-live") as? GeoJsonSource)?.setGeoJson(geojson) }

    @Suppress("MissingPermission")
    fun enableLocation(ctx: Context) {
        val s = style ?: return
        val m = map ?: return
        if (!TaktApp.instance.loc.hasPermission()) return
        runCatching {
            val lc = m.locationComponent
            if (!lc.isLocationComponentActivated) lc.activateLocationComponent(LocationComponentActivationOptions.builder(ctx, s).useDefaultLocationEngine(true).build())
            lc.isLocationComponentEnabled = true
            lc.renderMode = RenderMode.COMPASS
        }
    }
}

val LocalMapHolder = staticCompositionLocalOf<MapHolder> { error("no map") }

/** Raise when the states publish new flights: every phone then loads the aerial tiles again once. */
const val AERIAL_VERSION = 6

/** Journey shown on the map ("Auf Karte zeigen"). Saved like the journey fields. */
object MapRoute {
    private var _it by mutableStateOf(TaktApp.instance.prefs.loadRoute())
    var itinerary: app.takt.data.Itinerary?
        get() = _it
        set(v) { _it = v; TaktApp.instance.prefs.saveRoute(v) }
}

private fun modeHex(m: String) = when (m) {
    "tram" -> "#E5243B"; "bus" -> "#8E4FD1"; "sbahn" -> "#17A35B"; "train" -> "#64748B"; "walk" -> "#94A3B8"; else -> "#475569"
}
private fun parseColorHex(c: String?) = c?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) && it.uppercase() != "#FFFFFF" }

/** What is selected on the map: station, platform, trip in the panel. */
private object MapSel {
    var selected by mutableStateOf<String?>(null)
    /** Key of the tapped platform of [selected] (its stop ids), or null for the whole station. */
    var platform by mutableStateOf<String?>(null)
    /** Trip opened from the panel's departures (trip id to line): its stops show in the panel instead. */
    var trip by mutableStateOf<Pair<String, String>?>(null)
    /** Taps to zoom to; [focusDone] is the last one handled, so coming back to the map tab does not zoom again. */
    var focusReq by mutableStateOf(0)
    var focusDone = 0
}

@Composable
fun MapScreen(nav: Nav) {
    val app = TaktApp.instance
    val ctx = LocalContext.current
    val holder = LocalMapHolder.current
    val geojson by app.stations.geojson.collectAsState()
    val mapDark by app.prefs.mapDark.collectAsState()
    val mapSat by app.prefs.mapSat.collectAsState()
    val mapLive by app.prefs.mapLive.collectAsState()
    var permTick by remember { mutableIntStateOf(0) }
    val askPerm = rememberLocationPermission { permTick++ }
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf<Int?>(null) }
    // station whose panel opened "Ziel wählen": becomes the start once a destination is picked
    var panelStart by remember { mutableStateOf<SavedPlace?>(null) }
    DefaultStartIsMyLocation()

    // back on the map: hide the shown route, then empty the fields, then the app closes.
    // After a jump (e.g. "Auf Karte zeigen") back returns to where it came from instead.
    androidx.activity.compose.BackHandler(
        enabled = !nav.canReturn && (MapRoute.itinerary != null || JourneyState.from?.isMyLocation() == false || JourneyState.to != null),
    ) {
        if (MapRoute.itinerary != null) MapRoute.itinerary = null
        else clearJourney()
    }
    // back closes the station panel first (registered last, so it wins)
    androidx.activity.compose.BackHandler(enabled = MapSel.selected != null) { MapSel.selected = null }
    // back from the stops of a trip returns to the departures (registered last, so it wins)
    androidx.activity.compose.BackHandler(enabled = MapSel.selected != null && MapSel.trip != null) { MapSel.trip = null }
    // live vehicles: running while switched on and the map is shown (style changes keep the loop)
    LaunchedEffect(holder.map, mapLive) {
        if (!mapLive) { LiveVehicles.clear(); holder.setVehicles(LiveVehicles.EMPTY); return@LaunchedEffect }
        LiveVehicles.run(holder)
    }
    SideEffect {
        holder.onVehicleClick = { trip, line -> nav.trip(trip, line) }
        // a tap only opens the station; start and destination are set with the panel's buttons
        holder.onStationClick = { id ->
            val st = app.stations.get(id)
            MapSel.platform = null
            MapSel.trip = null
            MapSel.selected = st?.id
            if (st != null) MapSel.focusReq++
        }
        holder.onPlatformClick = { id, pk ->
            holder.onStationClick(id)
            MapSel.platform = pk.takeIf { MapSel.selected != null }
        }
    }
    LaunchedEffect(holder.map, mapDark, mapSat) {
        // wait briefly for the station data (normally ready within ~50 ms) so it is part of the first frame
        val g = geojson ?: kotlinx.coroutines.withTimeoutOrNull(400) { app.stations.geojson.filterNotNull().first() }
        holder.applyStyle(mapDark, g, mapSat)
    }
    // stations of hidden modes are left out of the map (a filtered copy; the full one stays cached as a file)
    val hiddenModes by app.prefs.hiddenModes.collectAsState()
    val accentKey by app.prefs.accent.collectAsState()
    LaunchedEffect(holder.style, accentKey, mapDark) {
        holder.applyAccent(accentHex(accentKey, mapDark, ctx))
        holder.setRoute(MapRoute.itinerary)
    }
    LaunchedEffect(holder.style, geojson, hiddenModes) {
        val g = geojson ?: return@LaunchedEffect
        if (hiddenModes.isEmpty()) holder.setStations(g, app.stations.version)
        else {
            val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                app.stations.buildGeoJson(ModeFilter.stations(app.stations.list.value, hiddenModes))
            }
            holder.setStations(f, app.stations.version + "|" + hiddenModes.sorted().joinToString(","))
        }
    }
    // a tapped station (or platform) is zoomed to and centred in the map above the panel
    var panelH by remember { mutableIntStateOf(0) }
    val bottomInsetPx = with(androidx.compose.ui.platform.LocalDensity.current) { LocalBottomInset.current.roundToPx() }
    val topInsetPx = WindowInsets.statusBars.getTop(androidx.compose.ui.platform.LocalDensity.current)
    // (a platform tap sets the platform in the same click, so it is known here)
    LaunchedEffect(MapSel.focusReq) {
        if (MapSel.focusReq == MapSel.focusDone) return@LaunchedEffect
        MapSel.focusDone = MapSel.focusReq
        val st = app.stations.get(MapSel.selected) ?: return@LaunchedEffect
        val p = st.plats.firstOrNull { it.key == MapSel.platform }
        // the panel is measured once it is shown; it keeps the same height after that
        kotlinx.coroutines.withTimeoutOrNull(800) { snapshotFlow { panelH }.first { it > 0 } }
        // stay clear of PLAT_ZOOM (16), where the station dot and its platform dots swap: a station is shown a bit
        // farther out (unless already well zoomed in), a platform well inside the platform zoom
        val cur = holder.map?.cameraPosition?.zoom ?: 15.0
        val zoom = if (p != null) maxOf(cur, 17.0) else if (cur >= 16.5) cur else 15.5
        holder.moveTo(LatLng(p?.lat ?: st.lat, p?.lon ?: st.lon), zoom, panelH + bottomInsetPx)
    }
    LaunchedEffect(holder.style, MapSel.selected, MapSel.platform) {
        val st = app.stations.get(MapSel.selected)
        holder.setSelected(st, st?.plats?.firstOrNull { it.key == MapSel.platform })
    }
    // next line on each platform dot while zoomed in
    LaunchedEffect(holder.style) { if (holder.style != null) PlatformLines.run(holder) }
    LaunchedEffect(holder.style, permTick) { holder.enableLocation(ctx) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bottomInset = LocalBottomInset.current
    LaunchedEffect(holder.style, MapRoute.itinerary) {
        holder.setRoute(MapRoute.itinerary)
    }
    LaunchedEffect(holder.map, MapRoute.itinerary) {
        val it = MapRoute.itinerary ?: return@LaunchedEffect
        MapSel.selected = null
        with(density) { holder.fitRoute(it, (bottomInset + 230.dp).roundToPx(), 160.dp.roundToPx()) }
    }
    // centre on the user once the first position arrives (unless they already moved the map)
    LaunchedEffect(holder.map, permTick) {
        val m = holder.map ?: return@LaunchedEffect
        launch { refreshPosition() }
        val l = snapshotFlow { Position.loc }.filterNotNull().first()
        if (!holder.cameraSettled) {
            holder.cameraSettled = true
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 15.5))
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ (holder.view.parent as? ViewGroup)?.removeView(holder.view); holder.view }, Modifier.fillMaxSize())
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(1200); holder.revealed = true }
        val cover by androidx.compose.animation.core.animateFloatAsState(if (holder.revealed) 0f else 1f, Anim.spec(180), label = "cover")
        if (cover > 0f) Box(Modifier.fillMaxSize().alpha(cover).background(if (mapDark) androidx.compose.ui.graphics.Color(0xFF0E0E0E) else androidx.compose.ui.graphics.Color(0xFFF2F2F0)))


        GuideBanner(nav, Modifier.statusBarsPadding().padding(12.dp))
        val sel = app.stations.get(MapSel.selected)
        // keep showing the last station while the panel slides out
        var lastSel by remember { mutableStateOf<Station?>(null) }
        if (sel != null) lastSel = sel
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBottomInset.current)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalAlignment = Alignment.Bottom) {
                RoundButton(androidx.compose.material.icons.Icons.Rounded.DirectionsBus,
                    if (mapLive) "Live-Fahrzeuge aus" else "Live-Fahrzeuge an", { app.prefs.toggleMapLive() }, active = mapLive)
                RoundButton(if (mapSat) androidx.compose.material.icons.Icons.Rounded.Map else androidx.compose.material.icons.Icons.Rounded.SatelliteAlt,
                    if (mapSat) "Luftbild aus" else "Luftbild an", { app.prefs.toggleMapSat() })
                RoundButton(if (mapDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, "Kartenstil wechseln", { app.prefs.toggleMapDark() })
                RoundButton(Icons.Rounded.MyLocation, "Mein Standort", {
                    if (!app.loc.hasPermission()) askPerm()
                    else scope.launch {
                        // with a station open: fit it and the user above the panel, else centre on the user
                        fun show(l: android.location.Location) {
                            val me = LatLng(l.latitude, l.longitude)
                            val st = app.stations.get(MapSel.selected)
                            if (st == null || panelH == 0) { holder.moveTo(me, 16.0); return }
                            val p = st.plats.firstOrNull { it.key == MapSel.platform }
                            with(density) {
                                holder.fitBoth(LatLng(p?.lat ?: st.lat, p?.lon ?: st.lon), me, 16.5, 56.dp.roundToPx(),
                                    topInsetPx + 80.dp.roundToPx(), panelH + bottomInsetPx + 130.dp.roundToPx())
                            }
                        }
                        Position.loc?.let(::show)
                        refreshPosition()
                        Position.loc?.let(::show)
                    }
                })
                RoundButton(androidx.compose.material.icons.Icons.Rounded.Settings, "Einstellungen", { nav.settings() })
            }
            // panel and journey input share one slot: the panel slides in over the input instead of stacking,
            // so nothing jumps when one of them leaves
            Box(contentAlignment = Alignment.BottomCenter) {
                val shownRoute = MapRoute.itinerary
                if (sel == null && shownRoute != null) RouteSummary(shownRoute, nav)
                else if (sel == null) RouteCard(
                    from = JourneyState.from?.let { shortName(it.name) }, to = JourneyState.to?.let { shortName(it.name) },
                    fromHint = "Start", toHint = "Wohin?",
                    onFrom = { picking = 0 }, onTo = { picking = 1 },
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp),
                    onClear = { clearJourney() },
                )
                androidx.compose.animation.AnimatedVisibility(visible = sel != null, enter = slideInVertically(Anim.offset(260)) { it }, exit = slideOutVertically(Anim.offset(220)) { it }) {
                    val shown = sel ?: lastSel
                    if (shown != null) Box(Modifier.onSizeChanged { panelH = it.height }) { StationPanel(shown, shown.plats.firstOrNull { it.key == MapSel.platform }, nav,
                        onClose = { MapSel.selected = null },
                        // ring and pin fill the fields and close the panel (staying on the map); "Ziel wählen" goes on to the route
                        onPickDest = { panelStart = SavedPlace(shown.name, shown.id); picking = 1 },
                        onStart = { JourneyState.from = SavedPlace(shown.name, shown.id); MapSel.selected = null },
                        // a stop in the trip list: that station in the panel, like a tap on the map
                        onStop = { id -> holder.onStationClick(id) },
                        onHere = { JourneyState.to = SavedPlace(shown.name, shown.id); MapSel.selected = null }) }
                }
            }
        }
    }

    picking?.let { which ->
        PlacePicker(
            title = if (which == 0) "Start" else "Ziel",
            onDismiss = { picking = null; panelStart = null },
            // the fields below show their place as search text again; "Ziel wählen" from the panel starts empty
            current = if (panelStart != null) null else if (which == 0) JourneyState.from else JourneyState.to,
            onPick = { p ->
                // from the panel: that station becomes the start together with the picked destination (a cancel changes nothing)
                panelStart?.let { JourneyState.from = it }
                panelStart = null
                if (which == 0) JourneyState.from = p else JourneyState.to = p
                picking = null
                if (JourneyState.from != null && JourneyState.to != null) { MapSel.selected = null; nav.journey() }
            },
        )
    }
}

@Composable
private fun StationPanel(
    s: Station, plat: app.takt.data.Platform?, nav: Nav, onClose: () -> Unit, onPickDest: () -> Unit, onHere: () -> Unit,
    onStart: () -> Unit, onStop: (String) -> Unit,
) {
    val app = TaktApp.instance
    // a tapped platform shows only what leaves from there
    val (live, _) = rememberDepartures(s.id, stops = plat?.key)
    val favs by app.prefs.favStations.collectAsState()
    val now = nowMs() / 1000
    val trip = MapSel.trip
    // height of four departure rows: the list and the stops of a trip both use it, so the panel keeps its size
    val listHeight = 284.dp
    // height of the station header: the trip header keeps it, so the panel does not change size
    var headerH by remember(s.id) { mutableIntStateOf(0) }
    // bottom row, the same under the departures and under the stops of a trip
    val buttons: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton("Ziel wählen", Icons.Rounded.Search, primary = true, onClick = onPickDest, modifier = Modifier.weight(1f))
            // same marks as in the nearby list: ring = as start, pin = as destination
            IconButton(onClick = onStart) { Icon(Icons.Rounded.TripOrigin, "Als Start", tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = onHere) { Icon(Icons.Rounded.Place, "Hierhin", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            // the station as a full screen
            IconButton(onClick = { nav.station(s.id) }) { Icon(Icons.Rounded.OpenInFull, "Vollbild", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(top = 14.dp, bottom = 12.dp)) {
            if (trip != null) {
                val tl = rememberTrip(trip.first)
                val t = tl.data?.value
                // laid out like the station header: direction as the title with the line next to it, the button
                // exactly where the close button was (the star's place stays empty)
                Row(Modifier.padding(start = 18.dp, end = 6.dp).heightIn(min = with(density) { headerH.toDp() }), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(shortName(t?.dir ?: ""), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            LineBadge(t?.line ?: trip.second, t?.mode ?: "other", t?.color)
                        }
                        Spacer(Modifier.height(6.dp))
                        AgeChip(tl.data, tl.loading, tl.error)
                    }
                    Spacer(Modifier.size(48.dp))
                    IconButton(onClick = { MapSel.trip = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Zurück zu den Abfahrten") }
                }
                TripStops(trip.first, tl, trip.second, s.id, onStop = onStop, modifier = Modifier.fillMaxWidth().height(listHeight), tail = 8.dp, big = false)
                // the buttons stay, so the panel keeps its size
                buttons()
                return@Column
            }
            Row(Modifier.padding(start = 18.dp, end = 6.dp).onSizeChanged { headerH = it.height }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.shortName, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (plat != null) Text(if (plat.code.isNotBlank()) "Steig ${plat.code}" else "Dieser Steig",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ModeDots(s.modes, 20.dp)
                        Spacer(Modifier.width(8.dp))
                        AgeChip(live.data, live.loading, live.error)
                    }
                }
                IconButton(onClick = { app.prefs.toggleFavStation(s.id) }) {
                    Icon(if (s.id in favs) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favorit", tint = if (s.id in favs) Palette.warn else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Schließen") }
            }
            ErrorLine(live.error)
            val deps = upcoming(live.data?.value?.departures.orEmpty(), now)
            if (deps.isEmpty()) Box(Modifier.fillMaxWidth().height(listHeight)) {
                if (live.data != null) Text(if (plat != null) "Keine Abfahrten an diesem Steig in den nächsten 90 Minuten." else "Keine Abfahrten in den nächsten 90 Minuten.", Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                // all departures in the room of four rows; scrolls both ways and settles on a row
                val ls = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyColumn(Modifier.fillMaxWidth().height(listHeight), state = ls,
                    flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(lazyListState = ls),
                    overscrollEffect = rememberListOverscroll(ls)) {
                    itemsIndexed(deps, key = { _, d -> d.trip + "|" + d.t }) { i, d ->
                        if (i > 0) RowDivider(70.dp)
                        DepartureRow(d, now, onClick = {
                            // the stops open here in the panel; INSA trips have no MOTIS id, they go to the station
                            if (d.trip.isNotBlank() && live.data?.value?.source != "insa") MapSel.trip = d.trip to d.line else nav.station(s.id)
                        })
                    }
                }
            }
            buttons()
        }
    }
}


@Composable
private fun RouteSummary(it: app.takt.data.Itinerary, nav: Nav) {
    val legs = it.legs
    val start = legs.firstOrNull()?.let { l -> l.from.rt ?: l.from.t } ?: 0
    val end = legs.lastOrNull()?.let { l -> l.to.rt ?: l.to.t } ?: 0
    val startGuide = rememberGuideStarter()
    val guide = TaktApp.instance.guide
    val active by guide.active.collectAsState()
    Surface(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${app.takt.data.hhmm(start)} – ${app.takt.data.hhmm(end)} · ${app.takt.data.durationText(end - start)}", style = MaterialTheme.typography.titleMedium.merge(Tnum))
                    Text("${placeName(legs.first().from.name, true)} → ${placeName(legs.last().to.name, false)}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { MapRoute.itinerary = null }) { Icon(Icons.Rounded.Close, "Route ausblenden") }
            }
            Row(Modifier.padding(top = 8.dp, end = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (active == null || !guide.isActive(it)) PillButton("Begleiten", androidx.compose.material.icons.Icons.Rounded.NotificationsActive, primary = true, onClick = { startGuide(it) }, modifier = Modifier.weight(1f))
                else PillButton("Begleitung beenden", androidx.compose.material.icons.Icons.Rounded.NotificationsOff, primary = false, onClick = { guide.stop() }, modifier = Modifier.weight(1f))
                PillButton("Details", null, primary = false, onClick = { showDetails(it, nav) })
            }
        }
    }
}
