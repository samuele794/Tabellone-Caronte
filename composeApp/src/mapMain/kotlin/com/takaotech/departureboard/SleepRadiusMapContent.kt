package com.takaotech.departureboard

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.takaotech.departureboard.rfi.LatLng
import com.takaotech.departureboard.sleep.GeoMath
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.MapOverlay
import org.maplibre.compose.overlay.include
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Polygon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log2

/** Circonferenza della Terra all'equatore. */
private const val EQUATOR_KM = 40_075.017

/** Lato delle tile di MapLibre, in dp: allo zoom 0 il mondo intero ci sta dentro. */
private const val WORLD_DP_AT_ZOOM_0 = 512.0

/** Margine attorno al cerchio, perché non tocchi i bordi. */
private const val CIRCLE_MARGIN = 1.2

private val AREA_COLOR = Color(0xFF1565C0)

/**
 * Lo zoom a cui un cerchio di [radiusKm] attorno a [latitude] entra in un riquadro con il lato corto
 * di [shortSide]. Fatto così e non chiedendolo alla mappa: la camera è una sola e non si muove mai
 * se non qui.
 */
internal fun zoomForRadius(latitude: Double, radiusKm: Double, shortSide: Dp): Double {
    val kmPerDpAtZoom0 = EQUATOR_KM * cos(latitude * PI / 180) / WORLD_DP_AT_ZOOM_0
    val wantedKmPerDp = 2 * radiusKm * CIRCLE_MARGIN / shortSide.value
    return log2(kmPerDpAtZoom0 / wantedKmPerDp)
}

@Composable
internal fun SleepRadiusMapContent(center: LatLng, radiusKm: Int, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val shortSide = minOf(maxWidth, maxHeight).coerceAtLeast(1.dp)
        val icon = rememberVectorPainter(stationIcon(STATION_COLOR))
        val camera = CameraPosition(
            center = center.toPosition(),
            zoom = zoomForRadius(center.lat, radiusKm.toDouble(), shortSide),
        )
        val state = rememberMapState(
            baseStyle = BaseStyle.Uri(STYLE_URL),
            initialCameraPosition = remember(center) { camera },
        ) {
            // La sorgente tiene i dati con cui nasce: a ogni raggio se ne fa una nuova.
            key(radiusKm) {
                val ring = remember(center, radiusKm) {
                    GeoMath.circle(center, radiusKm.toDouble()).map { it.toPosition() }
                }
                val area = rememberGeoJsonSource(
                    GeoJsonData.Features(
                        FeatureCollection<Polygon, JsonObject?>(Feature(Polygon(ring), null)),
                    ),
                )
                FillLayer(
                    id = "sveglia-area",
                    source = area,
                    color = const(AREA_COLOR),
                    opacity = const(0.18f),
                )
                LineLayer(
                    id = "sveglia-bordo",
                    source = area,
                    color = const(AREA_COLOR),
                    width = const(2.dp),
                )
            }
            val station = rememberGeoJsonSource(
                GeoJsonData.Features(Feature<Point, JsonObject?>(Point(center.toPosition()), null)),
            )
            SymbolLayer(
                id = "sveglia-stazione",
                source = station,
                iconImage = image(icon, ICON_SIZE),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
            )
        }
        LaunchedEffect(state, center, radiusKm, shortSide) { state.setCameraPosition(camera) }
        MaplibreMap(
            state = state,
            // La stazione deve restare al centro: nessun gesto muove la mappa.
            interactions = MapInteractions.None,
            overlay = { include(MapOverlay.AttributionOnly) },
        )
    }
}
