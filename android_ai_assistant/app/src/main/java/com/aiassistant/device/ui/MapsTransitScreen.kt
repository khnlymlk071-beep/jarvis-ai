package com.aiassistant.device.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.aiassistant.device.agent.GeminiApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

@SuppressLint("MissingPermission", "SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapsTransitScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var innerTab by remember { mutableIntStateOf(0) }

    // Default to user's GPS or Jerusalem fallback if GPS unavailable
    var myLat by remember { mutableStateOf(31.7857) }
    var myLon by remember { mutableStateOf(35.2124) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    // Waze / Route state
    var originText by remember { mutableStateOf("המיקום שלי") }
    var destText by remember { mutableStateOf("") }
    var arrivalTimeText by remember { mutableStateOf("") }
    var routeResult by remember { mutableStateOf("הזן יעד (ואופציונלית שעת הגעה רצויה, למשל 08:30) כדי לחשב מסלול וזמן יציאה.") }

    // Bus / Transit state
    var busLineText by remember { mutableStateOf("") }
    var nearbyStopsText by remember { mutableStateOf("טוען תחנות אוטובוס קרובות...") }
    var busResult by remember { mutableStateOf("") }

    fun refreshMyGps() {
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            if (loc != null) {
                myLat = loc.latitude
                myLon = loc.longitude
                webViewRef?.evaluateJavascript("if(window.setCenter)setCenter($myLat, $myLon);", null)
                scope.launch(Dispatchers.IO) {
                    val updated = fetchNearbyBusStops(myLat, myLon)
                    withContext(Dispatchers.Main) { nearbyStopsText = updated }
                }
            }
        } catch (_: Throwable) {}
    }

    LaunchedEffect(Unit) {
        refreshMyGps()
        withContext(Dispatchers.IO) {
            nearbyStopsText = fetchNearbyBusStops(myLat, myLon)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("מפות ותחבורה 3D") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "חזרה")
                    }
                },
                actions = {
                    IconButton(onClick = { refreshMyGps() }) {
                        Icon(Icons.Default.MyLocation, contentDescription = "מיקום שלי")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Top Interactive Dark Map (Leaflet + CartoDB with OSM fallback)
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.parseColor("#070B14"))
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        webChromeClient = android.webkit.WebChromeClient()
                        webViewClient = WebViewClient()
                        loadDataWithBaseURL("https://localhost/", build3DMapHtml(myLat, myLon), "text/html", "UTF-8", null)
                        webViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(230.dp)
            )

            TabRow(selectedTabIndex = innerTab) {
                Tab(
                    selected = innerTab == 0,
                    onClick = { innerTab = 0 },
                    text = { Text("וייז / מסלול") },
                    icon = { Icon(Icons.Default.DirectionsCar, contentDescription = null) }
                )
                Tab(
                    selected = innerTab == 1,
                    onClick = { innerTab = 1 },
                    text = { Text("אוטובוסים") },
                    icon = { Icon(Icons.Default.DirectionsBus, contentDescription = null) }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (innerTab == 0) {
                    OutlinedTextField(
                        value = originText,
                        onValueChange = { originText = it },
                        label = { Text("מוצא (השאר 'המיקום שלי' או כתובת)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = destText,
                        onValueChange = { destText = it },
                        label = { Text("יעד (למשל: עזריאלי תל אביב)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = arrivalTimeText,
                        onValueChange = { arrivalTimeText = it },
                        label = { Text("שעת הגעה רצויה (אופציונלי, למשל 08:30)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (destText.isNotBlank()) {
                                routeResult = "מחשב מסלול וזמנים..."
                                scope.launch(Dispatchers.IO) {
                                    val res = calculateSmartRoute(
                                        myLat = myLat,
                                        myLon = myLon,
                                        originQuery = originText,
                                        destQuery = destText,
                                        desiredArrival = arrivalTimeText,
                                        apiKey = viewModel.prefs.apiKey,
                                        model = viewModel.prefs.modelName
                                    )
                                    withContext(Dispatchers.Main) {
                                        routeResult = res.first
                                        if (res.second != null && res.third != null) {
                                            webViewRef?.evaluateJavascript("showRoute(${res.second!!.first}, ${res.second!!.second}, ${res.third!!.first}, ${res.third!!.second});", null)
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("חשב מסלול וזמן יציאה")
                    }
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Text(routeResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("תחנות קרובות למיקום שלך:", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(nearbyStopsText, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = busLineText,
                            onValueChange = { busLineText = it },
                            label = { Text("מספר קו (למשל 402)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (busLineText.isNotBlank()) {
                                    busResult = "מחפש תחנה קרובה וזמנים לקו $busLineText..."
                                    scope.launch(Dispatchers.IO) {
                                        busResult = findNearestBusLineInfo(
                                            lat = myLat,
                                            lon = myLon,
                                            line = busLineText,
                                            nearbySummary = nearbyStopsText,
                                            apiKey = viewModel.prefs.apiKey,
                                            model = viewModel.prefs.modelName
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.padding(top = 8.dp)
                        ) {
                            Text("חפש קו")
                        }
                    }
                    if (busResult.isNotBlank()) {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Text(busResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

private val mapHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectionPool(okhttp3.ConnectionPool(4, 30, TimeUnit.SECONDS))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
}

private fun build3DMapHtml(lat: Double, lon: Double): String {
    return "<!DOCTYPE html><html><head>" +
        "<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no'/>" +
        "<link rel='stylesheet' href='https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.css'/>" +
        "<script src='https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.js'></script>" +
        "<style>body,html{margin:0;padding:0;height:100%;background:#070B14;color:#00E5FF;font-family:sans-serif;}#map{width:100%;height:100%;}.dark-tiles{filter:invert(92%) hue-rotate(180deg) brightness(95%) contrast(90%);}#status{position:absolute;top:8px;right:8px;z-index:999;background:rgba(7,11,20,0.8);padding:4px 8px;border-radius:8px;font-size:11px;display:none;}</style>" +
        "</head><body><div id='status'></div><div id='map'></div><script>" +
        "function initMap(){if(typeof L==='undefined'){var s=document.getElementById('status');s.style.display='block';s.innerText='טוען מפה... (" + lat + "," + lon + ")';return;}" +
        "window.map=L.map('map',{zoomControl:false}).setView([$lat,$lon],15);" +
        "var darkLayer=L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19,subdomains:'abcd'});" +
        "var osmFallback=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,className:'dark-tiles'});" +
        "var switched=false;darkLayer.on('tileerror',function(){if(!switched){switched=true;map.removeLayer(darkLayer);osmFallback.addTo(map);}});" +
        "darkLayer.addTo(map);" +
        "window.meMarker=L.circleMarker([$lat,$lon],{radius:8,color:'#00E5FF',fillColor:'#00E5FF',fillOpacity:0.9}).addTo(map);" +
        "}" +
        "window.setCenter=function(newLat,newLon){if(window.map&&window.meMarker){window.map.setView([newLat,newLon],15);window.meMarker.setLatLng([newLat,newLon]);}};" +
        "window.showRoute=function(lat1,lon1,lat2,lon2){if(!window.map)return;L.circleMarker([lat2,lon2],{radius:8,color:'#FFB300',fillColor:'#FFB300',fillOpacity:0.9}).addTo(window.map);L.polyline([[lat1,lon1],[lat2,lon2]],{color:'#00E5FF',weight:4}).addTo(window.map);window.map.fitBounds([[lat1,lon1],[lat2,lon2]],{padding:[30,30]});};" +
        "initMap();" +
        "</script></body></html>"
}

private fun geocodePlace(query: String): Pair<Double, Double>? {
    return try {
        val enc = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://nominatim.openstreetmap.org/search?q=$enc&format=json&limit=1")
            .header("User-Agent", "JarvisAndroidAssistant/1.0")
            .build()
        val body = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val arr = JSONArray(body)
        if (arr.length() > 0) {
            val o = arr.getJSONObject(0)
            o.getDouble("lat") to o.getDouble("lon")
        } else null
    } catch (_: Throwable) { null }
}

private suspend fun calculateSmartRoute(
    myLat: Double,
    myLon: Double,
    originQuery: String,
    destQuery: String,
    desiredArrival: String,
    apiKey: String,
    model: String
): Triple<String, Pair<Double, Double>?, Pair<Double, Double>?> = kotlinx.coroutines.coroutineScope {
    val startDef = if (originQuery.isBlank() || originQuery.contains("המיקום שלי")) {
        kotlinx.coroutines.async(Dispatchers.IO) { myLat to myLon }
    } else {
        kotlinx.coroutines.async(Dispatchers.IO) { geocodePlace(originQuery) ?: (myLat to myLon) }
    }
    val endDef = kotlinx.coroutines.async(Dispatchers.IO) { geocodePlace(destQuery) }
    val start = startDef.await()
    val end = endDef.await()
    var routeText = ""
    if (end != null) {
        try {
            val client = mapHttpClient
            val url = "https://router.project-osrm.org/route/v1/driving/${start.second},${start.first};${end.second},${end.first}?overview=false"
            val body = client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            val json = JSONObject(body)
            val route = json.optJSONArray("routes")?.optJSONObject(0)
            if (route != null) {
                val distKm = "%.1f".format(route.getDouble("distance") / 1000.0)
                val durMin = kotlin.math.max(1, (route.getDouble("duration") / 60.0).toInt())
                val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
                val etaCal = Calendar.getInstance().apply { add(Calendar.MINUTE, durMin) }
                var departNote = "שעת הגעה משוערת (יציאה עכשיו): ${sdf.format(etaCal.time)}"
                if (desiredArrival.matches(Regex("^\\d{1,2}:\\d{2}$"))) {
                    val parts = desiredArrival.split(":")
                    val depCal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, parts[0].toInt())
                        set(Calendar.MINUTE, parts[1].toInt())
                        add(Calendar.MINUTE, -durMin)
                    }
                    departNote = "כדי להגיע ב-$desiredArrival, עליך לצאת ב-${sdf.format(depCal.time)}"
                }
                routeText = "מרחק: $distKm ק\"מ | זמן נסיעה משוער: $durMin דקות\n$departNote"
            }
        } catch (_: Throwable) {}
    }

    if (apiKey.isNotBlank()) {
        val aiPrompt = "אתה מומחה ניווט ותנועה בישראל. מוצא: '$originQuery' (${start.first},${start.second}), יעד: '$destQuery', שעת הגעה רצויה: '$desiredArrival'. נתוני מסלול: $routeText. תן המלצה קצרה ומדויקת בעברית (עומסי תנועה צפויים, מתי לצאת, טיפ מסלול)."
        val aiRes = GeminiApiClient().generateContent(
            apiKey = apiKey,
            model = model,
            systemInstruction = "ענה בעברית קצרה וברורה כמו וייז.",
            contents = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", aiPrompt)))),
            tools = JSONArray(),
            disableThinking = true
        ).getOrNull()?.text.orEmpty()
        if (aiRes.isNotBlank()) {
            routeText = if (routeText.isNotBlank()) "$routeText\n\nתובנת AI:\n$aiRes" else aiRes
        }
    }
    Triple(routeText.ifBlank { "לא הצלחתי לאתר את היעד '$destQuery'." }, start, end)
}

private fun fetchNearbyBusStops(lat: Double, lon: Double): String {
    val query = "[out:json][timeout:8];(node(around:1000,$lat,$lon)[highway=bus_stop];node(around:1000,$lat,$lon)[public_transport=platform];way(around:1000,$lat,$lon)[public_transport=platform];);out center 10;"
    val enc = URLEncoder.encode(query, "UTF-8")
    val endpoints = listOf(
        "https://overpass-api.de/api/interpreter?data=$enc",
        "https://overpass.kumi.systems/api/interpreter?data=$enc"
    )
    for (url in endpoints) {
        try {
            val req = Request.Builder().url(url).header("User-Agent", "JarvisAndroidAssistant/1.0").build()
            val body = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            if (body.isBlank()) continue
            val elements = JSONObject(body).optJSONArray("elements") ?: continue
            if (elements.length() == 0) continue
            val out = buildString {
                val seen = HashSet<String>()
                for (i in 0 until elements.length()) {
                    val el = elements.getJSONObject(i)
                    val tags = el.optJSONObject("tags") ?: continue
                    val name = tags.optString("name", "תחנת אוטובוס")
                    val ref = tags.optString("ref", "").ifBlank { tags.optString("gtfs:stop_code", "") }
                    val key = "$name|$ref"
                    if (!seen.add(key)) continue
                    val refLabel = if (ref.isNotBlank()) " (תחנה $ref)" else ""
                    appendLine("• $name$refLabel")
                    if (seen.size >= 8) break
                }
            }.trim()
            if (out.isNotBlank()) return out
        } catch (_: Throwable) {}
    }
    // Fallback to Nominatim bounded search
    return try {
        val d = 0.01
        val nomUrl = "https://nominatim.openstreetmap.org/search?q=bus+stop&format=json&limit=6&bounded=1&viewbox=${lon - d},${lat + d},${lon + d},${lat - d}"
        val req = Request.Builder().url(nomUrl).header("User-Agent", "JarvisAndroidAssistant/1.0").build()
        val body = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val arr = JSONArray(body)
        if (arr.length() == 0) return "לא נמצאו תחנות אוטובוס ברדיוס ק"מ."
        buildString {
            for (i in 0 until kotlin.math.min(6, arr.length())) {
                val o = arr.getJSONObject(i)
                val disp = o.optString("display_name", "תחנת אוטובוס").substringBefore(",")
                appendLine("• $disp")
            }
        }.trim()
    } catch (_: Throwable) {
        "לא ניתן לשלוף תחנות כרגע (בדוק חיבור אינטרנט)."
    }
}

private suspend fun findNearestBusLineInfo(
    lat: Double,
    lon: Double,
    line: String,
    nearbySummary: String,
    apiKey: String,
    model: String
): String {
    if (apiKey.isBlank()) return "תחנות קרובות:\n$nearbySummary\n(הוסף מפתח API לניתוח קו $line)."
    val prompt = "מיקום GPS נוכחי: ($lat, $lon). תחנות אוטובוס סמוכות:\n$nearbySummary\nהמשתמש מחפש את קו אוטובוס $line. ציין איזו תחנה מהרשימה (או הסמוכה ביותר באזור) מתאימה לקו $line, מרחק הליכה משוער ותדירות/זמני נסיעה אופייניים."
    return GeminiApiClient().generateContent(
        apiKey = apiKey,
        model = model,
        systemInstruction = "ענה בעברית קצרה וברורה על תחבורה ציבורית.",
        contents = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))),
        tools = JSONArray(),
        disableThinking = true
    ).getOrNull()?.text ?: "לא התקבלה תשובה כרגע."
}
