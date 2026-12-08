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
            if (loc != null) {
                myLat = loc.latitude
                myLon = loc.longitude
                webViewRef?.evaluateJavascript("setCenter($myLat, $myLon);", null)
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
            // Top 3D Interactive Map (MapLibre GL JS with 3D buildings & pitch)
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = WebViewClient()
                        loadDataWithBaseURL("https://unpkg.com", build3DMapHtml(myLat, myLon), "text/html", "UTF-8", null)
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

private fun build3DMapHtml(lat: Double, lon: Double): String {
    return "<!DOCTYPE html><html><head>" +
        "<meta name='viewport' content='width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no'/>" +
        "<link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/>" +
        "<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>" +
        "<style>body,html{margin:0;padding:0;height:100%;background:#070B14;}#map{width:100%;height:100%;}</style>" +
        "</head><body><div id='map'></div><script>" +
        "const map=L.map('map',{zoomControl:false}).setView([$lat,$lon],15);" +
        "L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19}).addTo(map);" +
        "let meMarker=L.circleMarker([$lat,$lon],{radius:8,color:'#00E5FF',fillColor:'#00E5FF',fillOpacity:0.9}).addTo(map);" +
        "function setCenter(newLat,newLon){map.setView([newLat,newLon],15);meMarker.setLatLng([newLat,newLon]);}" +
        "function showRoute(lat1,lon1,lat2,lon2){L.circleMarker([lat2,lon2],{radius:8,color:'#FFB300',fillColor:'#FFB300',fillOpacity:0.9}).addTo(map);L.polyline([[lat1,lon1],[lat2,lon2]],{color:'#00E5FF',weight:4}).addTo(map);map.fitBounds([[lat1,lon1],[lat2,lon2]],{padding:[30,30]});}" +
        "</script></body></html>"
}

private fun geocodePlace(query: String): Pair<Double, Double>? {
    return try {
        val client = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
        val enc = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://nominatim.openstreetmap.org/search?q=$enc&format=json&limit=1")
            .header("User-Agent", "JarvisAndroidAssistant/1.0")
            .build()
        val body = client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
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
): Triple<String, Pair<Double, Double>?, Pair<Double, Double>?> {
    val start = if (originQuery.isBlank() || originQuery.contains("המיקום שלי")) (myLat to myLon) else (geocodePlace(originQuery) ?: (myLat to myLon))
    val end = geocodePlace(destQuery)
    var routeText = ""
    if (end != null) {
        try {
            val client = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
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
    return Triple(routeText.ifBlank { "לא הצלחתי לאתר את היעד '$destQuery'." }, start, end)
}

private fun fetchNearbyBusStops(lat: Double, lon: Double): String {
    return try {
        val client = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        val query = "[out:json];node(around:800,$lat,$lon)[highway=bus_stop];out 6;"
        val url = "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8")
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val elements = JSONObject(body).optJSONArray("elements") ?: return "לא נמצאו תחנות אוטובוס ברדיוס 800 מטר."
        if (elements.length() == 0) return "לא נמצאו תחנות אוטובוס ברדיוס 800 מטר."
        buildString {
            for (i in 0 until kotlin.math.min(6, elements.length())) {
                val el = elements.getJSONObject(i)
                val tags = el.optJSONObject("tags") ?: continue
                val name = tags.optString("name", "תחנת אוטובוס")
                val ref = tags.optString("ref", "").ifBlank { tags.optString("gtfs:stop_code", "") }
                val refLabel = if (ref.isNotBlank()) " (תחנה $ref)" else ""
                appendLine("• $name$refLabel")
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
