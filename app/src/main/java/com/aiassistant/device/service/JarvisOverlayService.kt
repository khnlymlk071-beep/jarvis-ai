package com.aiassistant.device.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Full-screen floating HUD overlay (SYSTEM_ALERT_WINDOW) featuring a real
 * 3D Holographic MapLibre GL JS engine (pitch 60, bearing -18, 3D glass buildings,
 * glowing plasma routes, radar sweep, kosher food beacons) with NO top compass bar,
 * 100% Hebrew RTL, rendered right over any app without launching Waze or Google Maps.
 */
class JarvisOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var rootView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_HIDE) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!canDraw(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = intent.getStringExtra(EXTRA_MODE) ?: "bus"
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "ג׳רוויס"
        removeOverlay()
        val view = when (mode) {
            "route" -> buildRouteView(intent, title)
            "food" -> buildFoodView(intent, title)
            else -> buildBusView(intent, title)
        }
        attachOverlay(view)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        super.onDestroy()
    }

    private fun attachOverlay(view: View) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.CENTER
        try {
            windowManager?.addView(view, params)
            rootView = view
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    private fun removeOverlay() {
        val v = rootView ?: return
        rootView = null
        try {
            windowManager?.removeView(v)
        } catch (_: Throwable) {}
    }

    private fun buildFullScreenMapContainer(mapView: WebView): FrameLayout {
        val root = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#02060B"))
        }
        root.addView(
            mapView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Minimal sleek close button floating in the top corner (NO top compass bar!)
        val closeBtn = TextView(this).apply {
            text = "✕ סגור"
            setTextColor(Color.parseColor("#041018"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg("#22D3EE", "#FFB74D", 18)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener {
                removeOverlay()
                stopSelf()
            }
        }
        val closeParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = dp(38)
            marginEnd = dp(14)
        }
        root.addView(closeBtn, closeParams)
        return root
    }

    private fun buildBaseContainer(title: String, subtitle: String?): Pair<LinearLayout, FrameLayout> {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#EE02060B"))
            setPadding(dp(12), dp(36), dp(12), dp(18))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#CC0B1C2E", "#804DD0E1", 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        titleCol.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        })

        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(this).apply {
                text = subtitle
                setTextColor(Color.parseColor("#FFB74D"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })
        }

        val closeBtn = TextView(this).apply {
            text = "✕ סגור"
            setTextColor(Color.parseColor("#041018"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg("#22D3EE", "#22D3EE", 14)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                removeOverlay()
                stopSelf()
            }
        }

        header.addView(titleCol)
        header.addView(closeBtn)
        outer.addView(header)

        val content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(10) }
            background = roundedBg("#CC071320", "#664DD0E1", 18)
            clipToOutline = true
        }
        outer.addView(content)
        return outer to content
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createMapWebView(html: String): WebView {
        return WebView(this).apply {
            setBackgroundColor(Color.parseColor("#02060B"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (url != null && (url.startsWith("waze://") || url.startsWith("https://www.google.com/maps") || url.startsWith("https://waze.com"))) {
                        try {
                            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(i)
                        } catch (_: Throwable) {}
                        return true
                    }
                    return false
                }
            }
            loadDataWithBaseURL("https://tiles.openfreemap.org/", html, "text/html", "UTF-8", null)
        }
    }

    private fun sharedHoloCss(): String = """
        html,body,#map{height:100%;width:100%;margin:0;background:#02060b;font-family:sans-serif;overflow:hidden;direction:rtl;}
        .radar{position:relative;width:28px;height:28px;display:flex;align-items:center;justify-content:center;}
        .radar-core{width:12px;height:12px;border-radius:50%;background:#22d3ee;border:2px solid #fff;box-shadow:0 0 18px #22d3ee,0 0 36px #00e5ff;}
        .radar-ring{position:absolute;width:28px;height:28px;border-radius:50%;border:2px solid rgba(34,211,238,0.85);animation:pulse 2s infinite ease-out;}
        @keyframes pulse{0%{transform:scale(0.5);opacity:1;}100%{transform:scale(2.8);opacity:0;}}
        .beacon{display:flex;flex-direction:column;align-items:center;cursor:pointer;}
        .beacon-pin{padding:3px 7px;border-radius:10px;font-size:11px;font-weight:bold;color:#fff;white-space:nowrap;backdrop-filter:blur(6px);}
        .beacon-kosher{background:rgba(16,185,129,0.28);border:1px solid #34d399;box-shadow:0 0 14px rgba(52,211,153,0.65);}
        .beacon-food{background:rgba(255,183,77,0.25);border:1px solid #ffb74d;box-shadow:0 0 14px rgba(255,183,77,0.65);}
        .beacon-stem{width:2px;height:26px;}
        .stem-kosher{background:linear-gradient(to bottom,#34d399,transparent);}
        .stem-food{background:linear-gradient(to bottom,#ffb74d,transparent);}
        .beacon-dot{width:8px;height:8px;border-radius:50%;}
        .hud-bottom{position:fixed;bottom:16px;left:12px;right:12px;background:linear-gradient(180deg,rgba(14,34,54,0.82),rgba(4,11,20,0.94));border:1px solid rgba(34,211,238,0.55);border-radius:20px;padding:12px 14px;color:#fff;backdrop-filter:blur(10px);box-shadow:0 0 28px rgba(34,211,238,0.22);z-index:20;}
        .hud-title{font-size:14px;font-weight:bold;color:#f8fbff;margin-bottom:3px;}
        .hud-sub{font-size:12px;color:#ffb74d;font-weight:bold;margin-bottom:8px;}
        .hud-row{display:flex;gap:8px;}
        .pill{flex:1;text-align:center;padding:8px 6px;border-radius:14px;text-decoration:none;font-weight:bold;font-size:12px;border:1px solid transparent;}
        .pill-gold{background:rgba(255,183,77,0.2);border-color:#ffb74d;color:#ffe082;}
        .pill-cyan{background:rgba(34,211,238,0.2);border-color:#22d3ee;color:#a5f3fc;}
        .pill-green{background:rgba(52,211,153,0.2);border-color:#34d399;color:#a7f3d0;}
        .maplibregl-popup-content{background:rgba(7,19,32,0.94);color:#fff;border:1px solid #22d3ee;border-radius:14px;padding:10px 12px;direction:rtl;text-align:right;box-shadow:0 0 20px rgba(34,211,238,0.35);}
        .maplibregl-popup-tip{border-top-color:#22d3ee!important;}
        .maplibregl-ctrl-attrib,.maplibregl-ctrl-logo{display:none!important;}
    """.trimIndent()

    private fun sharedHolo3dBuildingsJs(): String = """
        function addHoloBuildings() {
            var style = map.getStyle();
            if (!style || !style.layers) return;
            var labelLayer = style.layers.find(function(l){ return l.type === 'symbol' && l.layout && l.layout['text-field']; });
            var beforeId = labelLayer ? labelLayer.id : undefined;
            var srcId = Object.keys(style.sources).find(function(k){ return style.sources[k].type === 'vector'; });
            if (!srcId) return;
            try {
                map.setPaintProperty('background', 'background-color', '#02060b');
            } catch(e){}
            if (!map.getLayer('holo-3d-buildings')) {
                map.addLayer({
                    'id': 'holo-3d-buildings',
                    'source': srcId,
                    'source-layer': 'building',
                    'type': 'fill-extrusion',
                    'minzoom': 12.5,
                    'paint': {
                        'fill-extrusion-color': [
                            'interpolate', ['linear'], ['coalesce', ['get', 'render_height'], 12],
                            0, '#071b2d',
                            20, '#0c2f4d',
                            60, '#134e6f'
                        ],
                        'fill-extrusion-height': ['coalesce', ['get', 'render_height'], 12],
                        'fill-extrusion-base': ['coalesce', ['get', 'render_min_height'], 0],
                        'fill-extrusion-opacity': 0.82
                    }
                }, beforeId);
            }
            if (!map.getLayer('holo-building-glow')) {
                map.addLayer({
                    'id': 'holo-building-glow',
                    'source': srcId,
                    'source-layer': 'building',
                    'type': 'line',
                    'minzoom': 13.5,
                    'paint': {
                        'line-color': '#22d3ee',
                        'line-width': 0.7,
                        'line-opacity': 0.35
                    }
                }, beforeId);
            }
        }
    """.trimIndent()

    private fun buildRouteView(intent: Intent, title: String): View {
        val summary = intent.getStringExtra(EXTRA_SUMMARY).orEmpty()
        val profile = intent.getStringExtra(EXTRA_PROFILE) ?: "driving"
        val oLat = intent.getDoubleExtra(EXTRA_O_LAT, 31.7)
        val oLon = intent.getDoubleExtra(EXTRA_O_LON, 35.1)
        val dLat = intent.getDoubleExtra(EXTRA_D_LAT, 31.7)
        val dLon = intent.getDoubleExtra(EXTRA_D_LON, 35.1)
        val polyJson = intent.getStringExtra(EXTRA_POLYLINE) ?: "[]"
        val coreColor = if (profile == "foot") "#22d3ee" else "#ffb74d"
        val glowColor = if (profile == "foot") "#00e5ff" else "#ff8f00"

        val html = """
            <!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no"/>
            <link rel="stylesheet" href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css"/>
            <script src="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js"></script>
            <style>${sharedHoloCss()}</style></head><body>
            <div id="map"></div>
            <div class="hud-bottom">
              <div class="hud-title">$title</div>
              <div class="hud-sub">$summary</div>
              <div class="hud-row">
                <a class="pill pill-gold" href="waze://?ll=$dLat,$dLon&navigate=yes">ווייז</a>
                <a class="pill pill-cyan" href="https://www.google.com/maps/dir/?api=1&destination=$dLat,$dLon&travelmode=walking">הליכה</a>
                <a class="pill pill-green" href="https://www.google.com/maps/dir/?api=1&destination=$dLat,$dLon&travelmode=transit">אוטובוס</a>
              </div>
            </div>
            <script>
            var rawPts = $polyJson;
            var coords = rawPts.map(function(p){ return [p[1], p[0]]; });
            var map = new maplibregl.Map({
                container: 'map',
                style: 'https://tiles.openfreemap.org/styles/dark',
                center: [$oLon, $oLat],
                zoom: 15.2,
                pitch: 60,
                bearing: -18,
                antialias: true
            });
            ${sharedHolo3dBuildingsJs()}
            map.on('load', function() {
                addHoloBuildings();
                if (coords.length > 1) {
                    map.addSource('route', {
                        'type': 'geojson',
                        'data': { 'type': 'Feature', 'geometry': { 'type': 'LineString', 'coordinates': coords } }
                    });
                    map.addLayer({
                        'id': 'route-glow', 'type': 'line', 'source': 'route',
                        'layout': { 'line-join': 'round', 'line-cap': 'round' },
                        'paint': { 'line-color': '$glowColor', 'line-width': 16, 'line-opacity': 0.28, 'line-blur': 6 }
                    });
                    map.addLayer({
                        'id': 'route-mid', 'type': 'line', 'source': 'route',
                        'layout': { 'line-join': 'round', 'line-cap': 'round' },
                        'paint': { 'line-color': '$coreColor', 'line-width': 7, 'line-opacity': 0.92 }
                    });
                    map.addLayer({
                        'id': 'route-core', 'type': 'line', 'source': 'route',
                        'layout': { 'line-join': 'round', 'line-cap': 'round' },
                        'paint': { 'line-color': '#ffffff', 'line-width': 2.2, 'line-opacity': 0.95, 'line-dasharray': [2, 3] }
                    });
                    var bounds = coords.reduce(function(b, c){ return b.extend(c); }, new maplibregl.LngLatBounds(coords[0], coords[0]));
                    map.fitBounds(bounds, { padding: { top: 80, bottom: 150, left: 45, right: 45 }, pitch: 60, bearing: -18, duration: 900 });
                }
                var originEl = document.createElement('div');
                originEl.className = 'radar';
                originEl.innerHTML = '<div class="radar-ring"></div><div class="radar-core"></div>';
                new maplibregl.Marker({ element: originEl }).setLngLat([$oLon, $oLat]).addTo(map);

                var destEl = document.createElement('div');
                destEl.className = 'beacon';
                destEl.innerHTML = '<div class="beacon-pin beacon-food">יעד</div><div class="beacon-stem stem-food"></div><div class="beacon-dot" style="background:#ffb74d;box-shadow:0 0 12px #ffb74d;"></div>';
                new maplibregl.Marker({ element: destEl, anchor: 'bottom' }).setLngLat([$dLon, $dLat]).addTo(map);
            });
            </script></body></html>
        """.trimIndent()
        return buildFullScreenMapContainer(createMapWebView(html))
    }

    private fun buildFoodView(intent: Intent, title: String): View {
        val cLat = intent.getDoubleExtra(EXTRA_O_LAT, 31.7)
        val cLon = intent.getDoubleExtra(EXTRA_O_LON, 35.1)
        val placesJson = intent.getStringExtra(EXTRA_PLACES_JSON) ?: "[]"

        val html = """
            <!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no"/>
            <link rel="stylesheet" href="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.css"/>
            <script src="https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js"></script>
            <style>${sharedHoloCss()}</style></head><body>
            <div id="map"></div>
            <div class="hud-bottom" id="card">
              <div class="hud-title">$title</div>
              <div class="hud-sub">לחץ על מגדלור במפה לכשרות, מיקום וניווט</div>
            </div>
            <script>
            var map = new maplibregl.Map({
                container: 'map',
                style: 'https://tiles.openfreemap.org/styles/dark',
                center: [$cLon, $cLat],
                zoom: 15.6,
                pitch: 60,
                bearing: -18,
                antialias: true
            });
            ${sharedHolo3dBuildingsJs()}
            var places = $placesJson;
            map.on('load', function() {
                addHoloBuildings();
                var meEl = document.createElement('div');
                meEl.className = 'radar';
                meEl.innerHTML = '<div class="radar-ring"></div><div class="radar-core"></div>';
                new maplibregl.Marker({ element: meEl }).setLngLat([$cLon, $cLat]).addTo(map);

                places.forEach(function(p) {
                    var isKosher = p.kosher && p.kosher.indexOf('לא צוין') === -1 && p.kosher.indexOf('לא כשר') === -1;
                    var el = document.createElement('div');
                    el.className = 'beacon';
                    el.innerHTML =
                        '<div class="beacon-pin ' + (isKosher ? 'beacon-kosher' : 'beacon-food') + '">' + p.emoji + ' ' + p.walk + ' דק׳</div>' +
                        '<div class="beacon-stem ' + (isKosher ? 'stem-kosher' : 'stem-food') + '"></div>' +
                        '<div class="beacon-dot" style="background:' + (isKosher ? '#34d399' : '#ffb74d') + ';box-shadow:0 0 12px ' + (isKosher ? '#34d399' : '#ffb74d') + ';"></div>';
                    el.addEventListener('click', function() {
                        map.flyTo({ center: [p.lon, p.lat], zoom: 16.4, pitch: 60, bearing: -18, duration: 750 });
                        var card = document.getElementById('card');
                        card.innerHTML =
                          '<div class="hud-title">' + p.emoji + ' ' + p.name + '</div>' +
                          '<div class="hud-sub">' + p.cat + ' • ' + p.walk + ' דק׳ (' + p.dist + ' מ׳) • כשרות: ' + p.kosher + '</div>' +
                          '<div style="font-size:11px;color:#cbd5e1;margin-bottom:8px;">' + p.addr + '</div>' +
                          '<div class="hud-row">' +
                            '<a class="pill pill-gold" href="waze://?ll=' + p.lat + ',' + p.lon + '&navigate=yes">ווייז</a>' +
                            '<a class="pill pill-cyan" href="https://www.google.com/maps/dir/?api=1&destination=' + p.lat + ',' + p.lon + '&travelmode=walking">הליכה</a>' +
                            '<a class="pill pill-green" href="https://www.google.com/maps/dir/?api=1&destination=' + p.lat + ',' + p.lon + '&travelmode=transit">אוטובוס</a>' +
                          '</div>';
                    });
                    new maplibregl.Marker({ element: el, anchor: 'bottom' }).setLngLat([p.lon, p.lat]).addTo(map);
                });
            });
            </script></body></html>
        """.trimIndent()
        return buildFullScreenMapContainer(createMapWebView(html))
    }

    private fun buildBusView(intent: Intent, title: String): View {
        val text = intent.getStringExtra(EXTRA_BUS_TEXT).orEmpty()
        val (outer, content) = buildBaseContainer(title, "זמני הגעה בזמן אמת")
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(dp(6).toFloat(), 1.15f)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            textDirection = View.TEXT_DIRECTION_RTL
        }
        scroll.addView(tv)
        content.addView(scroll)
        return outer
    }

    private fun roundedBg(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val ACTION_HIDE = "com.aiassistant.device.OVERLAY_HIDE"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUMMARY = "summary"
        private const val EXTRA_PROFILE = "profile"
        private const val EXTRA_O_LAT = "o_lat"
        private const val EXTRA_O_LON = "o_lon"
        private const val EXTRA_D_LAT = "d_lat"
        private const val EXTRA_D_LON = "d_lon"
        private const val EXTRA_POLYLINE = "polyline"
        private const val EXTRA_PLACES_JSON = "places_json"
        private const val EXTRA_BUS_TEXT = "bus_text"

        fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun openOverlayPermissionSettings(context: Context) {
            try {
                val i = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
            } catch (_: Throwable) {}
        }

        fun showRoute(
            context: Context,
            title: String,
            summary: String,
            profile: String,
            originLat: Double,
            originLon: Double,
            destLat: Double,
            destLon: Double,
            polylineJson: String
        ) {
            val i = Intent(context, JarvisOverlayService::class.java).apply {
                putExtra(EXTRA_MODE, "route")
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUMMARY, summary)
                putExtra(EXTRA_PROFILE, profile)
                putExtra(EXTRA_O_LAT, originLat)
                putExtra(EXTRA_O_LON, originLon)
                putExtra(EXTRA_D_LAT, destLat)
                putExtra(EXTRA_D_LON, destLon)
                putExtra(EXTRA_POLYLINE, polylineJson)
            }
            context.startService(i)
        }

        fun showFood(
            context: Context,
            title: String,
            centerLat: Double,
            centerLon: Double,
            placesJson: String
        ) {
            val i = Intent(context, JarvisOverlayService::class.java).apply {
                putExtra(EXTRA_MODE, "food")
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_O_LAT, centerLat)
                putExtra(EXTRA_O_LON, centerLon)
                putExtra(EXTRA_PLACES_JSON, placesJson)
            }
            context.startService(i)
        }

        fun showBus(context: Context, title: String, linesText: String) {
            val i = Intent(context, JarvisOverlayService::class.java).apply {
                putExtra(EXTRA_MODE, "bus")
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_BUS_TEXT, linesText)
            }
            context.startService(i)
        }

        fun hide(context: Context) {
            val i = Intent(context, JarvisOverlayService::class.java).apply {
                action = ACTION_HIDE
            }
            context.startService(i)
        }
    }
}
