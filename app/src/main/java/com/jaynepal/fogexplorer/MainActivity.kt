package com.jaynepal.fogexplorer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import java.text.NumberFormat
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        private const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}"
        private val SINGAPORE = LatLng(1.3521, 103.8198)
    }

    private lateinit var mapView: MapView
    private lateinit var streetsText: TextView
    private lateinit var areaText: TextView
    private lateinit var statusText: TextView
    private lateinit var downloadButton: MaterialButton
    private lateinit var exploreButton: MaterialButton

    private var map: MapLibreMap? = null
    private var style: Style? = null
    private val fog = FogRenderer()
    private var fogSource: ImageSource? = null
    private var fogDirty = false
    private var followNextFix = false
    private var following = false
    private var tappedStreet: String? = null
    private var streetsLoadedVersion = -1

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPreciseLocation()) startExploring()
            else Toast.makeText(this, R.string.need_location, Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Tracker.init(this)
        setContentView(R.layout.activity_main)

        mapView = findViewById(R.id.mapView)
        streetsText = findViewById(R.id.streetsText)
        areaText = findViewById(R.id.areaText)
        statusText = findViewById(R.id.statusText)
        downloadButton = findViewById(R.id.downloadButton)
        exploreButton = findViewById(R.id.exploreButton)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.overlay)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            map?.uiSettings?.let { ui ->
                val dp = resources.displayMetrics.density
                ui.setLogoMargins((8 * dp).toInt(), 0, 0, bars.bottom + (8 * dp).toInt())
                ui.setAttributionMargins((96 * dp).toInt(), 0, 0, bars.bottom + (8 * dp).toInt())
            }
            insets
        }

        exploreButton.setOnClickListener { onExploreClicked() }
        downloadButton.setOnClickListener { Tracker.startImport() }
        findViewById<MaterialButton>(R.id.locateButton).setOnClickListener { centerOnMe() }

        fog.reveal(Tracker.exploredSnapshot())

        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { m ->
            map = m
            m.cameraPosition = CameraPosition.Builder().target(SINGAPORE).zoom(11.0).build()
            m.setMinZoomPreference(9.5)
            m.setLatLngBoundsForCameraTarget(LatLngBounds.from(1.50, 104.12, 1.13, 103.57))
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            m.uiSettings.isCompassEnabled = false
            ViewCompat.requestApplyInsets(findViewById(R.id.overlay))
            m.addOnMapClickListener { onMapTap(it) }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) following = false
            }
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                style = s
                addOurLayers(s)
                streetsLoadedVersion = -1
                loadStreetsIfReady()
                refreshVisited()
                Tracker.fix.value?.let { showMe(it) }
            }
        }

        collectState()

        // Street data ships inside the app, so load it straight away on first launch.
        if (!Tracker.stats.value.streetsReady && !Tracker.importing.value && StreetImporter.hasBundled(this)) {
            Tracker.startImport()
        }
    }

    // ---- Map layers -------------------------------------------------------

    private fun addOurLayers(s: Style) {
        val quad = LatLngQuad(
            LatLng(Grid.LAT_N, Grid.LON_W),
            LatLng(Grid.LAT_N, Grid.lonEast),
            LatLng(Grid.latSouth, Grid.lonEast),
            LatLng(Grid.latSouth, Grid.LON_W)
        )
        val source = ImageSource("fog", quad, fog.bitmap)
        fogSource = source
        s.addSource(source)
        s.addLayer(
            RasterLayer("fog-layer", "fog").withProperties(
                PropertyFactory.rasterOpacity(0.62f),
                PropertyFactory.rasterFadeDuration(0f),
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR)
            )
        )

        s.addSource(GeoJsonSource("streets"))
        s.addLayer(
            LineLayer("streets-all", "streets").withProperties(
                PropertyFactory.lineColor("#E8ECF5"),
                PropertyFactory.lineOpacity(0.45f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineWidth(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(12, 0.5f), Expression.stop(15, 1.5f), Expression.stop(18, 4f)
                    )
                )
            ).apply { minZoom = 12f }
        )

        s.addSource(GeoJsonSource("visited"))
        s.addLayer(
            LineLayer("streets-visited", "visited").withProperties(
                PropertyFactory.lineColor("#2BD67B"),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineWidth(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(10, 1f), Expression.stop(15, 3.5f), Expression.stop(18, 8f)
                    )
                )
            )
        )

        s.addSource(GeoJsonSource("me"))
        s.addLayer(
            CircleLayer("me-layer", "me").withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor("#2D7FF9"),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }

    private fun loadStreetsIfReady() {
        val s = style ?: return
        val version = Tracker.streetsVersion.value
        if (version == streetsLoadedVersion) return
        val file = StreetImporter.geoJsonFile(this)
        if (!file.exists()) return
        streetsLoadedVersion = version
        lifecycleScope.launch {
            val json = withContext(Dispatchers.IO) { file.readText() }
            s.getSourceAs<GeoJsonSource>("streets")?.setGeoJson(json)
        }
    }

    private fun refreshVisited() {
        val s = style ?: return
        lifecycleScope.launch {
            val json = withContext(Dispatchers.IO) { Tracker.visitedGeoJson() }
            s.getSourceAs<GeoJsonSource>("visited")?.setGeoJson(json)
        }
    }

    private fun showMe(f: Tracker.Fix) {
        val json = "{\"type\":\"Point\",\"coordinates\":[${f.lon},${f.lat}]}"
        style?.getSourceAs<GeoJsonSource>("me")?.setGeoJson(json)
        if (followNextFix) {
            followNextFix = false
            following = true
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(f.lat, f.lon), 16.5))
        } else if (following && Tracker.tracking.value) {
            // Keep you in view while exploring, until you pan the map yourself.
            map?.easeCamera(CameraUpdateFactory.newLatLng(LatLng(f.lat, f.lon)), 800)
        }
    }

    private fun centerOnMe() {
        val f = Tracker.fix.value
        if (f == null) {
            Toast.makeText(this, R.string.no_fix_yet, Toast.LENGTH_SHORT).show()
            followNextFix = true
            return
        }
        following = true
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(f.lat, f.lon), 16.5))
    }

    private fun onMapTap(point: LatLng): Boolean {
        val m = map ?: return false
        val p = m.projection.toScreenLocation(point)
        val r = 14 * resources.displayMetrics.density
        val features = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), "streets-all")
        val name = features.firstNotNullOfOrNull { it.getStringProperty("n") }
        if (name == null) {
            if (tappedStreet != null) {
                tappedStreet = null
                renderStatus()
            }
            return false
        }
        tappedStreet = "$name …"
        renderStatus()
        lifecycleScope.launch {
            val (walked, total) = withContext(Dispatchers.IO) { Tracker.streetProgress(name) }
            val pct = if (total > 0) 100.0 * walked / total else 0.0
            val km = walked * StreetImporter.STEP_M / 1000
            val totalKm = total * StreetImporter.STEP_M / 1000
            tappedStreet = "$name: ${"%.0f".format(pct)}% walked (${"%.2f".format(km)} of ${"%.2f".format(totalKm)} km)"
            renderStatus()
        }
        return true
    }

    // ---- State from the tracker -------------------------------------------

    private fun collectState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Catch up on fog cleared while the screen was away.
                fog.reveal(Tracker.exploredSnapshot())
                fogDirty = true

                launch { Tracker.stats.collect { renderStats(it) } }
                launch {
                    combine(Tracker.tracking, Tracker.importing) { t, i -> t to i }.collect { (tracking, importing) ->
                        exploreButton.setText(if (tracking) R.string.stop_exploring else R.string.start_exploring)
                        exploreButton.setIconResource(if (tracking) R.drawable.ic_stop else R.drawable.ic_walk)
                        downloadButton.isEnabled = !importing
                        renderStats(Tracker.stats.value)
                        renderStatus()
                    }
                }
                launch { Tracker.fix.collect { f -> if (f != null) showMe(f); renderStatus() } }
                launch { Tracker.gpsOff.collect { renderStatus() } }
                launch { Tracker.importStatus.collect { renderStatus(); renderStats(Tracker.stats.value) } }
                launch { Tracker.streetsVersion.collect { loadStreetsIfReady() } }
                launch {
                    Tracker.visitedVersion.collectLatest {
                        delay(1500)
                        refreshVisited()
                    }
                }
                launch {
                    Tracker.newCells.collect { cells ->
                        fog.reveal(cells)
                        fogDirty = true
                    }
                }
                launch {
                    while (isActive) {
                        if (fogDirty && fogSource != null) {
                            fogDirty = false
                            fogSource?.setImage(fog.bitmap)
                        }
                        delay(1500)
                    }
                }
            }
        }
    }

    private fun renderStats(s: Tracker.Stats) {
        val nf = NumberFormat.getIntegerInstance()
        if (s.streetsReady) {
            val pct = 100.0 * s.pointsVisited / maxOf(1L, s.pointsTotal)
            val km = s.pointsVisited * StreetImporter.STEP_M / 1000
            val totalKm = s.pointsTotal * StreetImporter.STEP_M / 1000
            streetsText.text = getString(R.string.streets_line, pct, km, nf.format(totalKm.roundToInt()))
            val areaPct = 100.0 * s.roadCellsExplored / maxOf(1, s.roadCells)
            areaText.text = getString(R.string.area_line, areaPct, nf.format(s.cellsExplored))
            downloadButton.visibility = View.GONE
        } else {
            streetsText.text = getString(R.string.streets_missing)
            areaText.text = getString(R.string.area_line_no_streets, nf.format(s.cellsExplored))
            downloadButton.visibility = if (Tracker.importing.value) View.GONE else View.VISIBLE
        }
    }

    private fun renderStatus() {
        val f = Tracker.fix.value
        val text = Tracker.importStatus.value
            ?: tappedStreet
            ?: when {
                !Tracker.tracking.value -> null
                Tracker.gpsOff.value -> getString(R.string.gps_off)
                f == null -> getString(R.string.waiting_for_gps)
                !Grid.inBounds(f.lat, f.lon) -> getString(R.string.outside_singapore)
                !f.counted -> getString(R.string.gps_weak, f.accuracy.roundToInt())
                else -> getString(R.string.gps_good, f.accuracy.roundToInt())
            }
        statusText.text = text ?: ""
        statusText.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    // ---- Start / stop -----------------------------------------------------

    private fun hasPreciseLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun onExploreClicked() {
        if (Tracker.tracking.value) {
            stopService(Intent(this, ExploreService::class.java))
            return
        }
        val needed = ArrayList<String>()
        if (!hasPreciseLocation()) {
            needed += Manifest.permission.ACCESS_FINE_LOCATION
            needed += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) startExploring() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun startExploring() {
        followNextFix = true
        ContextCompat.startForegroundService(this, Intent(this, ExploreService::class.java))
    }

    // ---- MapView lifecycle ------------------------------------------------

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        mapView.onDestroy()
        super.onDestroy()
    }
}
