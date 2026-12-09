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
            // Top Interactive Native Compose Tile Map (CartoDB Dark + OSM fallback, zero WebView bugs!)
            var mapZoom by remember { mutableIntStateOf(15) }
            var destPin by remember { mutableStateOf<Pair<Double, Double>?>(null) }
            NativeComposeMap(
                centerLat = myLat,
                centerLon = myLon,
                zoom = mapZoom,
                destPin = destPin,
                onPan = { dLat, dLon ->
                    myLat = (myLat + dLat).coerceIn(-85.0, 85.0)
                    myLon = (myLon + dLon).coerceIn(-180.0, 180.0)
                },
                onZoomChange = { dz -> mapZoom = (mapZoom + dz).coerceIn(4, 18) },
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
                                            destPin = res.third
                                            myLat = (res.second!!.first + res.third!!.first) / 2.0
                                            myLon = (res.second!!.second + res.third!!.second) / 2.0
                                            mapZoom = 12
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

private val tileBitmapCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(64)

@Composable
private fun NativeComposeMap(
    centerLat: Double,
    centerLon: Double,
    zoom: Int,
    destPin: Pair<Double, Double>?,
    onPan: (Double, Double) -> Unit,
    onZoomChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var tilesMap by remember { mutableStateOf<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap()) }
    var mapStatus by remember { mutableStateOf("טוען...") }

    fun lon2x(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)
    fun lat2y(lat: Double, z: Int): Double {
        val rad = Math.toRadians(lat)
        return (1.0 - kotlin.math.ln(kotlin.math.tan(rad) + 1.0 / kotlin.math.cos(rad)) / Math.PI) / 2.0 * (1 shl z)
    }

    LaunchedEffect(centerLat, centerLon, zoom) {
        val cx = lon2x(centerLon, zoom).toInt()
        val cy = lat2y(centerLat, zoom).toInt()
        val maxN = 1 shl zoom
        withContext(Dispatchers.IO) {
            val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, androidx.compose.ui.graphics.ImageBitmap>?>>()
            for (dx in -1..1) {
                for (dy in -1..1) {
                    val tx = ((cx + dx) % maxN + maxN) % maxN
                    val ty = cy + dy
                    if (ty < 0 || ty >= maxN) continue
                    val key = "$zoom/$tx/$ty"
                    val cached = tileBitmapCache.get(key)
                    if (cached != null) {
                        if (!tilesMap.containsKey(key)) {
                            withContext(Dispatchers.Main) { tilesMap = tilesMap + (key to cached) }
                        }
                        continue
                    }
                    jobs.add(kotlinx.coroutines.async {
                        val urls = listOf(
                            "https://mt1.google.com/vt/lyrs=m&hl=iw&x=$tx&y=$ty&z=$zoom",
                            "https://a.basemaps.cartocdn.com/dark_all/$zoom/$tx/$ty.png",
                            "https://tile.openstreetmap.org/$zoom/$tx/$ty.png"
                        )
                        var pair: Pair<String, androidx.compose.ui.graphics.ImageBitmap>? = null
                        for (u in urls) {
                            try {
                                val req = Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36").build()
                                val bytes = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
                                if (bytes != null && bytes.isNotEmpty()) {
                                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    if (bmp != null) {
                                        val img = bmp.asImageBitmap()
                                        tileBitmapCache.put(key, img)
                                        pair = key to img
                                        break
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                        pair
                    })
                }
            }
            if (jobs.isNotEmpty()) {
                val loaded = jobs.mapNotNull { it.await() }
                withContext(Dispatchers.Main) {
                    if (loaded.isNotEmpty()) {
                        tilesMap = tilesMap + loaded.toMap()
                        mapStatus = ""
                    } else if (tilesMap.isEmpty()) {
                        mapStatus = "אין רשת"
                    }
                }
            } else {
                withContext(Dispatchers.Main) { mapStatus = "" }
            }
        }
    }

    androidx.compose.foundation.layout.Box(
        modifier = modifier
            .clipToBounds()
            .background(androidx.compose.ui.graphics.Color(0xFF0B1221))
            .pointerInput(zoom) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val scale = 360.0 / (256.0 * (1 shl zoom))
                    onPan(dragAmount.y * scale * 0.85, -dragAmount.x * scale)
                }
            }
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            val currentTiles = tilesMap
            val w = size.width
            val h = size.height
            val cx = lon2x(centerLon, zoom)
            val cy = lat2y(centerLat, zoom)
            val tileSize = 256f * density
            val ox = w / 2f - (cx * tileSize).toFloat()
            val oy = h / 2f - (cy * tileSize).toFloat()
            val maxN = 1 shl zoom

            // Subtle dark cyber grid even before tiles load
            val gridColor = androidx.compose.ui.graphics.Color(0xFF15243D)
            var gx = 0f
            while (gx < w) {
                drawLine(gridColor, androidx.compose.ui.geometry.Offset(gx, 0f), androidx.compose.ui.geometry.Offset(gx, h), 1f)
                gx += 60f
            }
            var gy = 0f
            while (gy < h) {
                drawLine(gridColor, androidx.compose.ui.geometry.Offset(0f, gy), androidx.compose.ui.geometry.Offset(w, gy), 1f)
                gy += 60f
            }

            val minTx = kotlin.math.floor((-ox) / tileSize).toInt()
            val maxTx = kotlin.math.floor((w - ox) / tileSize).toInt()
            val minTy = kotlin.math.floor((-oy) / tileSize).toInt()
            val maxTy = kotlin.math.floor((h - oy) / tileSize).toInt()

            for (tx in minTx..maxTx) {
                for (ty in minTy..maxTy) {
                    if (ty < 0 || ty >= maxN) continue
                    val wx = ((tx % maxN) + maxN) % maxN
                    val img = currentTiles["$zoom/$wx/$ty"] ?: tileBitmapCache.get("$zoom/$wx/$ty") ?: continue
                    val px = (tx * tileSize + ox).toInt()
                    val py = (ty * tileSize + oy).toInt()
                    drawImage(
                        image = img,
                        dstOffset = androidx.compose.ui.unit.IntOffset(px, py),
                        dstSize = androidx.compose.ui.unit.IntSize(tileSize.toInt() + 1, tileSize.toInt() + 1)
                    )
                }
            }

            val meOffset = androidx.compose.ui.geometry.Offset(w / 2f, h / 2f)
            if (destPin != null) {
                val dx = (lon2x(destPin.second, zoom) * tileSize + ox).toFloat()
                val dy = (lat2y(destPin.first, zoom) * tileSize + oy).toFloat()
                drawLine(androidx.compose.ui.graphics.Color(0xFF00E5FF), meOffset, androidx.compose.ui.geometry.Offset(dx, dy), strokeWidth = 6f)
                drawCircle(androidx.compose.ui.graphics.Color(0xFFFFB300), radius = 14f, center = androidx.compose.ui.geometry.Offset(dx, dy))
            }
            drawCircle(androidx.compose.ui.graphics.Color(0x4400E5FF), radius = 26f, center = meOffset)
            drawCircle(androidx.compose.ui.graphics.Color(0xFF00E5FF), radius = 12f, center = meOffset)
        }

        androidx.compose.material3.Surface(
            color = androidx.compose.ui.graphics.Color(0xCC070B14),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.TopEnd)
                .padding(8.dp)
        ) {
            Text(
                text = if (mapStatus.isNotBlank()) "%.4f, %.4f | %s".format(centerLat, centerLon, mapStatus) else "%.4f, %.4f | Z%d".format(centerLat, centerLon, zoom),
                color = androidx.compose.ui.graphics.Color(0xFF00E5FF),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        Column(
            modifier = Modifier
                .align(androidx.compose.ui.Alignment.BottomStart)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            androidx.compose.material3.FilledTonalButton(
                onClick = { onZoomChange(1) },
                modifier = Modifier.height(34.dp).width(44.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
            ) { Text("+") }
            androidx.compose.material3.FilledTonalButton(
                onClick = { onZoomChange(-1) },
                modifier = Modifier.height(34.dp).width(44.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
            ) { Text("-") }
        }
    }
}

private fun build3DMapHtml(lat: Double, lon: Double): String {
    return "<!DOCTYPE html><html><head>" +
        "<meta name='viewport' content='width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no'/>" +
        "<style>" +
        "html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden;background:#0B1221;font-family:sans-serif;}" +
        "#wrap{position:relative;width:100%;height:100%;background:radial-gradient(circle,#111D35 0%,#070B14 100%);overflow:hidden;touch-action:none;}" +
        "#tiles{position:absolute;left:0;top:0;width:100%;height:100%;filter:invert(92%) hue-rotate(180deg) brightness(95%) contrast(92%);}" +
        ".tile{position:absolute;width:256px;height:256px;pointer-events:none;user-select:none;}" +
        "#overlay{position:absolute;left:0;top:0;width:100%;height:100%;pointer-events:none;}" +
        "#ctrls{position:absolute;bottom:10px;left:10px;display:flex;flex-direction:column;gap:6px;z-index:10;}" +
        ".btn{width:32px;height:32px;border-radius:8px;border:1px solid #00E5FF;background:rgba(7,11,20,0.85);color:#00E5FF;font-size:18px;font-weight:bold;}" +
        "#coords{position:absolute;top:8px;right:8px;background:rgba(7,11,20,0.82);color:#00E5FF;padding:3px 8px;border-radius:8px;font-size:11px;border:1px solid rgba(0,229,255,0.3);z-index:10;}" +
        "</style></head><body><div id='wrap'>" +
        "<div id='tiles'></div>" +
        "<svg id='overlay'></svg>" +
        "<div id='coords'></div>" +
        "<div id='ctrls'><button class='btn' onclick='zoomBy(1)'>+</button><button class='btn' onclick='zoomBy(-1)'>-</button></div>" +
        "</div><script>" +
        "var cLat=$lat,cLon=$lon,zoom=15,dest=null;" +
        "function lon2x(lon,z){return (lon+180)/360*Math.pow(2,z);}" +
        "function lat2y(lat,z){var r=lat*Math.PI/180;return (1-Math.log(Math.tan(r)+1/Math.cos(r))/Math.PI)/2*Math.pow(2,z);}" +
        "function render(){" +
        "var w=wrap.clientWidth||360,h=wrap.clientHeight||230;" +
        "var cx=lon2x(cLon,zoom),cy=lat2y(cLat,zoom);" +
        "var ox=w/2-cx*256,oy=h/2-cy*256;" +
        "var minTx=Math.floor((-ox)/256),maxTx=Math.floor((w-ox)/256);" +
        "var minTy=Math.floor((-oy)/256),maxTy=Math.floor((h-oy)/256);" +
        "var n=Math.pow(2,zoom),html='';" +
        "for(var tx=minTx;tx<=maxTx;tx++){for(var ty=minTy;ty<=maxTy;ty++){" +
        "if(ty<0||ty>=n)continue;var wx=((tx%n)+n)%n;" +
        "var px=Math.round(tx*256+ox),py=Math.round(ty*256+oy);" +
        "html+="<img class='tile' style='left:"+px+"px;top:"+py+"px' src='https://tile.openstreetmap.org/"+zoom+"/"+wx+"/"+ty+".png'/>";" +
        "}}" +
        "tiles.innerHTML=html;" +
        "var mx=w/2,my=h/2,svg='';" +
        "if(dest){var dx=lon2x(dest[1],zoom)*256+ox,dy=lat2y(dest[0],zoom)*256+oy;" +
        "svg+="<line x1='"+mx+"' y1='"+my+"' x2='"+dx+"' y2='"+dy+"' stroke='#00E5FF' stroke-width='3' stroke-dasharray='6,4'/>";" +
        "svg+="<circle cx='"+dx+"' cy='"+dy+"' r='7' fill='#FFB300' stroke='#fff' stroke-width='2'/>";}" +
        "svg+="<circle cx='"+mx+"' cy='"+my+"' r='8' fill='#00E5FF' stroke='#fff' stroke-width='2'/>";" +
        "overlay.innerHTML=svg;" +
        "coords.innerText=cLat.toFixed(4)+', '+cLon.toFixed(4)+' | Z'+zoom;" +
        "}" +
        "function zoomBy(d){zoom=Math.max(4,Math.min(18,zoom+d));render();}" +
        "window.setCenter=function(la,lo){cLat=la;cLon=lo;render();};" +
        "window.showRoute=function(la1,lo1,la2,lo2){cLat=(la1+la2)/2;cLon=(lo1+lo2)/2;dest=[la2,lo2];zoom=13;render();};" +
        "var drag=false,lx=0,ly=0;" +
        "wrap.addEventListener('touchstart',function(e){if(e.touches.length===1){drag=true;lx=e.touches[0].clientX;ly=e.touches[0].clientY;}});" +
        "wrap.addEventListener('touchmove',function(e){if(!drag||e.touches.length!==1)return;var dx=e.touches[0].clientX-lx,dy=e.touches[0].clientY-ly;lx=e.touches[0].clientX;ly=e.touches[0].clientY;var scale=360/(256*Math.pow(2,zoom));cLon-=dx*scale;cLat+=dy*scale*0.85;render();});" +
        "wrap.addEventListener('touchend',function(){drag=false;});" +
        "setTimeout(render,60);" +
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
        if (arr.length() == 0) return "לא נמצאו תחנות אוטובוס ברדיוס קילומטר."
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
