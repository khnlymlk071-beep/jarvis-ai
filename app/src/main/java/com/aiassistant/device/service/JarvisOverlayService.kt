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
 * Full-screen floating HUD overlay (SYSTEM_ALERT_WINDOW) that renders interactive maps,
 * nearby food pins (with kosher details), and live bus boards RIGHT OVER the current screen
 * WITHOUT opening Waze, Google Maps, or leaving the user's current app!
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

        val titleTv = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        titleCol.addView(titleTv)

        if (!subtitle.isNullOrBlank()) {
            val subTv = TextView(this).apply {
                text = subtitle
                setTextColor(Color.parseColor("#FFB74D"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            }
            titleCol.addView(subTv)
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
            setBackgroundColor(Color.parseColor("#040A12"))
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
            loadDataWithBaseURL("https://leafletjs.com/", html, "text/html", "UTF-8", null)
        }
    }

    private fun buildRouteView(intent: Intent, title: String): View {
        val summary = intent.getStringExtra(EXTRA_SUMMARY).orEmpty()
        val profile = intent.getStringExtra(EXTRA_PROFILE) ?: "driving"
        val oLat = intent.getDoubleExtra(EXTRA_O_LAT, 31.7)
        val oLon = intent.getDoubleExtra(EXTRA_O_LON, 35.1)
        val dLat = intent.getDoubleExtra(EXTRA_D_LAT, 31.7)
        val dLon = intent.getDoubleExtra(EXTRA_D_LON, 35.1)
        val polyJson = intent.getStringExtra(EXTRA_POLYLINE) ?: "[]"
        val lineColor = if (profile == "foot") "#22D3EE" else "#FFB74D"

        val (outer, content) = buildBaseContainer(title, summary)
        val html = """
            <!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0"/>
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <style>html,body,#map{height:100%;width:100%;margin:0;background:#040a12;}</style>
            </head><body><div id="map"></div><script>
            var map = L.map('map',{zoomControl:true});
            L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19}).addTo(map);
            var pts = $polyJson;
            if (pts.length > 1) {
                var line = L.polyline(pts, {color:'$lineColor', weight:6, opacity:0.92}).addTo(map);
                map.fitBounds(line.getBounds(), {padding:[40,40]});
            } else {
                map.setView([$dLat,$dLon], 14);
            }
            L.circleMarker([$oLat,$oLon],{radius:8,color:'#22D3EE',fillColor:'#22D3EE',fillOpacity:0.95}).addTo(map).bindPopup('מוצא');
            L.circleMarker([$dLat,$dLon],{radius:9,color:'#FFB74D',fillColor:'#FFB74D',fillOpacity:0.95}).addTo(map).bindPopup('יעד');
            </script></body></html>
        """.trimIndent()
        content.addView(createMapWebView(html))
        return outer
    }

    private fun buildFoodView(intent: Intent, title: String): View {
        val cLat = intent.getDoubleExtra(EXTRA_O_LAT, 31.7)
        val cLon = intent.getDoubleExtra(EXTRA_O_LON, 35.1)
        val placesJson = intent.getStringExtra(EXTRA_PLACES_JSON) ?: "[]"

        val (outer, content) = buildBaseContainer(title, "לחץ על נקודה במפה לכשרות וניווט")
        val html = """
            <!DOCTYPE html><html dir="rtl"><head><meta charset="utf-8"/>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0"/>
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <style>
            html,body,#map{height:100%;width:100%;margin:0;background:#040a12;font-family:sans-serif;}
            .leaflet-popup-content-wrapper{background:#0b1c2e;color:#fff;border:1px solid #22d3ee;border-radius:14px;}
            .leaflet-popup-tip{background:#0b1c2e;}
            .btn{display:inline-block;margin:4px 3px 0 3px;padding:6px 10px;border-radius:10px;text-decoration:none;font-weight:bold;font-size:12px;}
            .waze{background:#ffb74d;color:#051018;}
            .walk{background:#22d3ee;color:#051018;}
            .bus{background:#34d399;color:#051018;}
            </style>
            </head><body><div id="map"></div><script>
            var map = L.map('map').setView([$cLat,$cLon], 15);
            L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19}).addTo(map);
            L.circleMarker([$cLat,$cLon],{radius:8,color:'#22D3EE',fillColor:'#fff',fillOpacity:1}).addTo(map).bindPopup('אתה כאן');
            var places = $placesJson;
            var group = [];
            places.forEach(function(p){
                var m = L.circleMarker([p.lat,p.lon],{radius:9,color:'#FFB74D',fillColor:'#FF8F00',fillOpacity:0.92}).addTo(map);
                var html = '<div dir="rtl" style="min-width:190px;text-align:right;">'
                  + '<div style="font-size:14px;font-weight:bold;">' + p.emoji + ' ' + p.name + '</div>'
                  + '<div style="color:#22d3ee;font-size:12px;">' + p.cat + ' • ' + p.walk + ' דק׳ (' + p.dist + 'מ׳)</div>'
                  + '<div style="color:#34d399;font-size:12px;margin-top:4px;">כשרות: ' + p.kosher + '</div>'
                  + '<div style="color:#cbd5e1;font-size:11px;margin-top:2px;">' + p.addr + '</div>'
                  + '<div style="margin-top:6px;">'
                  + '<a class="btn waze" href="waze://?ll=' + p.lat + ',' + p.lon + '&navigate=yes">ווייז</a>'
                  + '<a class="btn walk" href="https://www.google.com/maps/dir/?api=1&destination=' + p.lat + ',' + p.lon + '&travelmode=walking">הליכה</a>'
                  + '<a class="btn bus" href="https://www.google.com/maps/dir/?api=1&destination=' + p.lat + ',' + p.lon + '&travelmode=transit">אוטובוס</a>'
                  + '</div></div>';
                m.bindPopup(html);
                group.push([p.lat,p.lon]);
            });
            if (group.length > 0) {
                group.push([$cLat,$cLon]);
                map.fitBounds(group, {padding:[36,36]});
            }
            </script></body></html>
        """.trimIndent()
        content.addView(createMapWebView(html))
        return outer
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
