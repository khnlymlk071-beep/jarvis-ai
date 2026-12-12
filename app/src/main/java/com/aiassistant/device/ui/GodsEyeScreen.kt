package com.aiassistant.device.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.aiassistant.device.service.AssistantNotificationListenerService
import com.aiassistant.device.tools.CalendarTool
import com.aiassistant.device.tools.CallLogTool
import com.aiassistant.device.tools.ContactsTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.tan

private val godEyeHttp = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(8, TimeUnit.SECONDS)
    .build()

private val godEyeTileCache = android.util.LruCache<String, ImageBitmap>(48)

data class RadarBlip(val label: String, val sub: String, val angleDeg: Float, val radiusFrac: Float, val isBt: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GodsEyeScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefillTarget by viewModel.godsEyeTarget.collectAsState()

    var modeTab by remember { mutableIntStateOf(0) }
    var targetQuery by remember { mutableStateOf("") }
    var lat by remember { mutableStateOf(31.7683) }
    var lon by remember { mutableStateOf(35.2137) }
    var zoom by remember { mutableIntStateOf(19) }
    var isDiving by remember { mutableStateOf(false) }
    var satStatus by remember { mutableStateOf("מאתר קואורדינטות חיות...") }
    var areaIntelText by remember { mutableStateOf("לחץ 'צלילת עין אלוהים' או הזן כתובת לסריקת שטח ותחנות.") }

    var capturedBmp by remember { mutableStateOf<Bitmap?>(null) }
    var visionResult by remember { mutableStateOf("צלם פריים חי כדי שג'רוויס ינתח אובייקטים, שלטים, רכבים וטקסט על גבי HUD.") }
    var isAnalyzingVision by remember { mutableStateOf(false) }

    var radarBlips by remember { mutableStateOf<List<RadarBlip>>(emptyList()) }
    var radarSummary by remember { mutableStateOf("מוכן לסריקת מכשירי Bluetooth ורשת מקומית...") }
    var isScanningRadar by remember { mutableStateOf(false) }

    var dossierResult by remember { mutableStateOf("הזן שם איש קשר או מילת מפתח והפק תיק מודיעין מלא (שיחות, הודעות, יומן, כתובת).") }
    var isBuildingDossier by remember { mutableStateOf(false) }
    var dossierAddress by remember { mutableStateOf<String?>(null) }

    val inf = rememberInfiniteTransition(label = "god_eye_hud")
    val sweepAngle by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep"
    )
    val reticlePulse by inf.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) {
            capturedBmp = bmp
            isAnalyzingVision = true
            visionResult = "סורק פריים עם Gemini Vision..."
            scope.launch {
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                val analysis = viewModel.analyzeImageWithGodsEye(b64)
                visionResult = analysis
                isAnalyzingVision = false
                if (!analysis.startsWith("שגיאה") && !analysis.startsWith("נדרש")) {
                    viewModel.voiceManager.speak(analysis.take(220), instantLocal = true)
                }
            }
        }
    }

    fun triggerSatelliteDive(targetLat: Double, targetLon: Double, label: String) {
        scope.launch {
            isDiving = true
            lat = targetLat
            lon = targetLon
            satStatus = "צולל ליעד: $label"
            for (z in listOf(11, 13, 15, 17, 18, 19)) {
                zoom = z
                delay(240)
            }
            isDiving = false
            satStatus = "נעול על: $label (${String.format(Locale.US, "%.4f, %.4f", lat, lon)})"
            val intel = withContext(Dispatchers.IO) { fetchGodsEyeAreaIntel(lat, lon) }
            areaIntelText = intel
        }
    }

    fun runLocalRadarScan() {
        scope.launch {
            isScanningRadar = true
            radarSummary = "סורק Bluetooth + רשת Wi-Fi מקומית..."
            val (blips, summary) = withContext(Dispatchers.IO) { scanLocalNetworkAndBluetooth(context) }
            radarBlips = blips
            radarSummary = summary
            isScanningRadar = false
        }
    }

    fun runTargetDossier(nameQuery: String) {
        val q = nameQuery.trim()
        if (q.isBlank()) return
        scope.launch {
            isBuildingDossier = true
            dossierAddress = null
            dossierResult = "מצליב מידע על '$q' (אנשי קשר, שיחות, התראות, יומן)..."
            val (report, foundAddr) = withContext(Dispatchers.IO) { buildTargetDossier(context, q) }
            dossierResult = report
            dossierAddress = foundAddr
            isBuildingDossier = false
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val best = if (hasLoc) {
                    lm.getProviders(true).mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Throwable) { null } }
                        .maxByOrNull { it.time }
                } else null
                if (best != null) {
                    withContext(Dispatchers.Main) {
                        lat = best.latitude
                        lon = best.longitude
                        satStatus = "GPS נעול (${String.format(Locale.US, "%.4f, %.4f", lat, lon)})"
                    }
                } else {
                    val savedLat = viewModel.prefs.savedHomeLat
                    val savedLon = viewModel.prefs.savedHomeLon
                    if (savedLat != 0.0 && savedLon != 0.0) {
                        withContext(Dispatchers.Main) {
                            lat = savedLat
                            lon = savedLon
                            satStatus = "מיקום שמור (${viewModel.prefs.savedHomeAddress})"
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        runLocalRadarScan()
    }

    LaunchedEffect(prefillTarget) {
        if (prefillTarget.isNotBlank()) {
            targetQuery = prefillTarget
            viewModel.godsEyeTarget.value = ""
            modeTab = 3
            runTargetDossier(prefillTarget)
        }
    }

    val cyan = Color(0xFF00E5FF)
    val neonGreen = Color(0xFF00E676)

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Visibility, contentDescription = null, tint = cyan)
                        Spacer(Modifier.width(8.dp))
                        Text("עין אלוהים • GOD'S EYE", fontWeight = FontWeight.Bold)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "חזור")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0A1424))
                    .border(1.dp, cyan.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(neonGreen.copy(alpha = reticlePulse))
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "LIVE HUD",
                        style = MaterialTheme.typography.labelMedium,
                        color = neonGreen,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    satStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = cyan,
                    fontFamily = FontFamily.Monospace
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = targetQuery,
                    onValueChange = { targetQuery = it },
                    placeholder = { Text("שם איש קשר או כתובת לסריקה...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val q = targetQuery.trim()
                        if (q.isNotBlank()) {
                            if (modeTab == 0) {
                                scope.launch {
                                    val geo = withContext(Dispatchers.IO) { geocodeGodsEye(q) }
                                    if (geo != null) {
                                        triggerSatelliteDive(geo.first, geo.second, q)
                                    } else {
                                        satStatus = "לא נמצאה כתובת — מנסה תיק מודיעין..."
                                        modeTab = 3
                                        runTargetDossier(q)
                                    }
                                }
                            } else {
                                modeTab = 3
                                runTargetDossier(q)
                            }
                        } else {
                            triggerSatelliteDive(lat, lon, "מיקום נוכחי")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                ) {
                    Icon(Icons.Default.Search, contentDescription = null)
                }
            }

            ScrollableTabRow(selectedTabIndex = modeTab, edgePadding = 0.dp) {
                Tab(selected = modeTab == 0, onClick = { modeTab = 0 }, text = { Text("צלילת לוויין") }, icon = { Icon(Icons.Default.MyLocation, null) })
                Tab(selected = modeTab == 1, onClick = { modeTab = 1 }, text = { Text("מצלמת HUD") }, icon = { Icon(Icons.Default.CameraAlt, null) })
                Tab(selected = modeTab == 2, onClick = { modeTab = 2 }, text = { Text("רדאר רשת/BT") }, icon = { Icon(Icons.Default.TrackChanges, null) })
                Tab(selected = modeTab == 3, onClick = { modeTab = 3 }, text = { Text("תיק מודיעין") }, icon = { Icon(Icons.Default.PersonSearch, null) })
            }

            when (modeTab) {
                0 -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(290.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.5.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                            .background(Color(0xFF070E1A))
                    ) {
                        GodsEyeSatelliteCanvas(lat = lat, lon = lon, zoom = zoom, pulse = reticlePulse)
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilledTonalButton(onClick = { triggerSatelliteDive(lat, lon, "מיקום נוכחי") }, enabled = !isDiving) {
                                Text(if (isDiving) "צולל..." else "צלילת 3D", style = MaterialTheme.typography.labelSmall)
                            }
                            FilledTonalButton(onClick = { zoom = (zoom + 1).coerceIn(5, 19) }) {
                                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            }
                            FilledTonalButton(onClick = { zoom = (zoom - 1).coerceIn(5, 19) }) {
                                Icon(Icons.Default.Remove, null, modifier = Modifier.size(16.dp))
                            }
                        }
                        Text(
                            "Z$zoom",
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .background(Color(0xAA06101C), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            color = cyan,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(areaIntelText, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                1 -> {
                    Button(
                        onClick = { cameraLauncher.launch(null) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isAnalyzingVision) "מנתח פריים..." else "צלם וסרוק עם עין אלוהים")
                    }
                    if (capturedBmp != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(230.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.5.dp, cyan, RoundedCornerShape(14.dp))
                        ) {
                            Image(
                                bitmap = capturedBmp!!.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val yPos = ((sweepAngle / 360f) * size.height)
                                drawLine(
                                    color = cyan.copy(alpha = 0.8f),
                                    start = Offset(0f, yPos),
                                    end = Offset(size.width, yPos),
                                    strokeWidth = 4f
                                )
                            }
                        }
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(visionResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                2 -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(250.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF041016))
                            .border(1.5.dp, neonGreen.copy(alpha = 0.5f), RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val maxR = minOf(cx, cy) * 0.86f
                            for (f in listOf(0.33f, 0.66f, 1f)) {
                                drawCircle(neonGreen.copy(alpha = 0.28f), radius = maxR * f, center = Offset(cx, cy), style = Stroke(2f))
                            }
                            drawLine(neonGreen.copy(alpha = 0.25f), Offset(cx - maxR, cy), Offset(cx + maxR, cy), 1.5f)
                            drawLine(neonGreen.copy(alpha = 0.25f), Offset(cx, cy - maxR), Offset(cx, cy + maxR), 1.5f)
                            val rad = (sweepAngle * PI / 180.0).toFloat()
                            drawLine(
                                brush = Brush.linearGradient(listOf(neonGreen.copy(alpha = 0.1f), neonGreen), Offset(cx, cy), Offset(cx + maxR * cos(rad), cy + maxR * sin(rad))),
                                start = Offset(cx, cy),
                                end = Offset(cx + maxR * cos(rad), cy + maxR * sin(rad)),
                                strokeWidth = 5f,
                                cap = StrokeCap.Round
                            )
                            radarBlips.forEach { b ->
                                val a = (b.angleDeg * PI / 180.0).toFloat()
                                val r = maxR * b.radiusFrac.coerceIn(0.18f, 0.92f)
                                val bx = cx + r * cos(a)
                                val by = cy + r * sin(a)
                                val col = if (b.isBt) cyan else neonGreen
                                drawCircle(col.copy(alpha = 0.35f), radius = 14f, center = Offset(bx, by))
                                drawCircle(col, radius = 6f, center = Offset(bx, by))
                            }
                        }
                    }
                    Button(
                        onClick = { runLocalRadarScan() },
                        enabled = !isScanningRadar,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Wifi, null)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.Bluetooth, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanningRadar) "סורק סביבה..." else "סרוק מחדש רשת ו־Bluetooth")
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(radarSummary, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                3 -> {
                    Button(
                        onClick = { runTargetDossier(targetQuery) },
                        enabled = !isBuildingDossier && targetQuery.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.PersonSearch, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isBuildingDossier) "מצליב נתונים..." else "הפק תיק מודיעין על היעד")
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(dossierResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (!dossierAddress.isNullOrBlank()) {
                        FilledTonalButton(
                            onClick = {
                                val addr = dossierAddress!!
                                modeTab = 0
                                scope.launch {
                                    val geo = withContext(Dispatchers.IO) { geocodeGodsEye(addr) }
                                    if (geo != null) triggerSatelliteDive(geo.first, geo.second, addr)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("צלול לכתובת במפת הלוויין: ${dossierAddress}")
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GodsEyeSatelliteCanvas(lat: Double, lon: Double, zoom: Int, pulse: Float) {
    var tilesMap by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    LaunchedEffect(lat, lon, zoom) {
        val cx = ((lon + 180.0) / 360.0 * (1 shl zoom)).toInt()
        val latRad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val cy = ((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * (1 shl zoom)).toInt()
        val maxN = 1 shl zoom
        withContext(Dispatchers.IO) {
            val jobs = (-1..1).flatMap { dx ->
                (-1..1).map { dy ->
                    async {
                        val tx = ((cx + dx) % maxN + maxN) % maxN
                        val ty = (cy + dy).coerceIn(0, maxN - 1)
                        val key = "sat/$zoom/$tx/$ty"
                        val cached = godEyeTileCache.get(key)
                        if (cached != null) return@async key to cached
                        val url = "https://mt1.google.com/vt/lyrs=y&hl=iw&x=$tx&y=$ty&z=$zoom"
                        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                        val bytes = try { godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null } } catch (_: Throwable) { null }
                        if (bytes != null) {
                            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            if (bmp != null) {
                                godEyeTileCache.put(key, bmp)
                                return@async key to bmp
                            }
                        }
                        null
                    }
                }
            }
            val loaded = jobs.awaitAll().filterNotNull().toMap()
            if (loaded.isNotEmpty()) {
                withContext(Dispatchers.Main) { tilesMap = tilesMap + loaded }
            }
        }
    }

    val cyan = Color(0xFF00E5FF)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val cx = (lon + 180.0) / 360.0 * (1 shl zoom)
        val latRad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val cy = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * (1 shl zoom)
        val tileSize = 256f * density
        val ox = w / 2f - (cx * tileSize).toFloat()
        val oy = h / 2f - (cy * tileSize).toFloat()
        val maxN = 1 shl zoom
        for (tx in floor((-ox) / tileSize).toInt()..floor((w - ox) / tileSize).toInt()) {
            for (ty in floor((-oy) / tileSize).toInt()..floor((h - oy) / tileSize).toInt()) {
                if (ty < 0 || ty >= maxN) continue
                val wx = ((tx % maxN) + maxN) % maxN
                val img = tilesMap["sat/$zoom/$wx/$ty"] ?: godEyeTileCache.get("sat/$zoom/$wx/$ty") ?: continue
                drawImage(
                    image = img,
                    dstOffset = IntOffset((tx * tileSize + ox).toInt(), (ty * tileSize + oy).toInt()),
                    dstSize = IntSize(tileSize.toInt() + 1, tileSize.toInt() + 1)
                )
            }
        }
        val mx = w / 2f
        val my = h / 2f
        drawCircle(cyan.copy(alpha = 0.7f * pulse), radius = 34f, center = Offset(mx, my), style = Stroke(3f))
        drawCircle(cyan.copy(alpha = 0.35f), radius = 64f, center = Offset(mx, my), style = Stroke(2f))
        drawLine(cyan.copy(alpha = 0.75f), Offset(mx - 80f, my), Offset(mx - 20f, my), 2.5f)
        drawLine(cyan.copy(alpha = 0.75f), Offset(mx + 20f, my), Offset(mx + 80f, my), 2.5f)
        drawLine(cyan.copy(alpha = 0.75f), Offset(mx, my - 80f), Offset(mx, my - 20f), 2.5f)
        drawLine(cyan.copy(alpha = 0.75f), Offset(mx, my + 20f), Offset(mx, my + 80f), 2.5f)
    }
}

private fun geocodeGodsEye(query: String): Pair<Double, Double>? {
    return try {
        val q = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://nominatim.openstreetmap.org/search?q=$q&countrycodes=il&format=json&limit=1")
            .header("User-Agent", "JarvisGodsEye/1.0")
            .build()
        val body = godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val arr = JSONArray(body)
        if (arr.length() > 0) {
            val o = arr.getJSONObject(0)
            o.getDouble("lat") to o.getDouble("lon")
        } else null
    } catch (_: Throwable) { null }
}

private fun fetchGodsEyeAreaIntel(lat: Double, lon: Double): String {
    return try {
        val u = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${lat - 0.005}&lat__less=${lat + 0.005}&lon__greater=${lon - 0.005}&lon__less=${lon + 0.005}&limit=10"
        val body = godEyeHttp.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val arr = if (body.trim().startsWith("[")) JSONArray(body) else JSONArray()
        val revUrl = "https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lon&accept-language=he&format=json"
        val revBody = godEyeHttp.newCall(Request.Builder().url(revUrl).header("User-Agent", "JarvisGodsEye/1.0").build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val addrName = if (revBody.trim().startsWith("{")) JSONObject(revBody).optString("display_name", "") else ""
        buildString {
            if (addrName.isNotBlank()) appendLine("מיקום: $addrName")
            appendLine("תחנות אוטובוס קרובות ברדיוס מיידי (${arr.length()}):")
            for (i in 0 until minOf(3, arr.length())) {
                val st = arr.getJSONObject(i)
                appendLine("• ${st.optString("name")} (מס' ${st.optString("code")})")
            }
        }.trim()
    } catch (_: Throwable) { "סריקת שטח הושלמה." }
}

private suspend fun scanLocalNetworkAndBluetooth(context: Context): Pair<List<RadarBlip>, String> = coroutineScope {
    val blips = mutableListOf<RadarBlip>()
    val btNames = mutableListOf<String>()
    try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEachIndexed { idx, d ->
            if (d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                val nm = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth Audio"
                btNames.add(nm)
                blips.add(RadarBlip(nm, "BT מחובר", (40f + idx * 55f) % 360f, 0.35f, true))
            }
        }
        val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (hasBtPerm) {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.bondedDevices?.take(6)?.forEachIndexed { idx, dev ->
                val nm = try { dev.name ?: dev.address } catch (_: Throwable) { "BT Device" }
                if (btNames.none { it.equals(nm, ignoreCase = true) }) {
                    btNames.add("$nm (מזווג)")
                    blips.add(RadarBlip(nm, "BT", (120f + idx * 45f) % 360f, 0.55f, true))
                }
            }
        }
    } catch (_: Throwable) {}

    val localIp = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress.orEmpty()
    } catch (_: Throwable) { "" }

    val lanHosts = mutableListOf<String>()
    if (localIp.count { it == '.' } == 3) {
        val prefix = localIp.substringBeforeLast('.')
        val probeTargets = (listOf(1, 2, 100, 101, 102, 150, 200, 254) + (1..24)).distinct()
        val jobs = probeTargets.map { host ->
            async(Dispatchers.IO) {
                val ip = "$prefix.$host"
                try {
                    if (InetAddress.getByName(ip).isReachable(180)) ip else null
                } catch (_: Throwable) { null }
            }
        }
        lanHosts.addAll(jobs.awaitAll().filterNotNull())
        lanHosts.forEachIndexed { idx, ip ->
            blips.add(RadarBlip(ip, "LAN", (20f + idx * 38f) % 360f, 0.72f, false))
        }
    }

    val summary = buildString {
        appendLine("IP מקומי: ${localIp.ifBlank { "לא מחובר ל-Wi-Fi" }}")
        appendLine("מכשירי Bluetooth (${btNames.size}): ${if (btNames.isEmpty()) "אין" else btNames.joinToString(", ")}")
        appendLine("מארחים פעילים ברשת (${lanHosts.size}): ${if (lanHosts.isEmpty()) "לא אותרו" else lanHosts.joinToString(", ")}")
    }.trim()
    blips to summary
}

private fun buildTargetDossier(context: Context, query: String): Pair<String, String?> {
    val sb = StringBuilder()
    var foundAddress: String? = null
    sb.appendLine("=== תיק מודיעין: $query ===")
    try {
        val contacts = ContactsTool(context).searchContacts(query).optJSONArray("contacts")
        if (contacts != null && contacts.length() > 0) {
            sb.appendLine("\n[אנשי קשר]")
            for (i in 0 until minOf(3, contacts.length())) {
                val c = contacts.getJSONObject(i)
                sb.appendLine("• ${c.optString("name")} | טלפון: ${c.optString("phone")}")
                val addr = c.optString("address", "").trim()
                if (addr.isNotBlank()) {
                    sb.appendLine("  כתובת: $addr")
                    if (foundAddress == null) foundAddress = addr
                }
            }
        }
    } catch (_: Throwable) {}

    try {
        val calls = CallLogTool(context).getRecentCalls(25).optJSONArray("calls")
        val matchedCalls = mutableListOf<String>()
        if (calls != null) {
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val name = c.optString("name", "")
                val num = c.optString("number", "")
                if (name.contains(query, ignoreCase = true) || num.contains(query, ignoreCase = true)) {
                    matchedCalls.add("• ${c.optString("type")} ${name.ifBlank { num }} (${c.optString("date")})")
                }
            }
        }
        if (matchedCalls.isNotEmpty()) {
            sb.appendLine("\n[שיחות אחרונות]")
            matchedCalls.take(4).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    try {
        val notifs = AssistantNotificationListenerService.getRecentNotifications(25).optJSONArray("notifications")
        val matchedNotifs = mutableListOf<String>()
        if (notifs != null) {
            for (i in 0 until notifs.length()) {
                val n = notifs.getJSONObject(i)
                val title = n.optString("title", "")
                val txt = n.optString("text", "")
                if (title.contains(query, ignoreCase = true) || txt.contains(query, ignoreCase = true)) {
                    matchedNotifs.add("• $title: $txt")
                }
            }
        }
        if (matchedNotifs.isNotEmpty()) {
            sb.appendLine("\n[התראות והודעות אחרונות]")
            matchedNotifs.take(4).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    try {
        val events = CalendarTool(context).listUpcomingEvents(7).optJSONArray("events")
        val matchedEv = mutableListOf<String>()
        if (events != null) {
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                val title = e.optString("title", "")
                if (title.contains(query, ignoreCase = true)) {
                    matchedEv.add("• $title (${e.optString("start")})")
                }
            }
        }
        if (matchedEv.isNotEmpty()) {
            sb.appendLine("\n[יומן קרוב]")
            matchedEv.take(3).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    if (sb.lines().size <= 2) {
        sb.appendLine("\nלא נמצאו רשומות מקומיות עבור '$query' (נסה שם מדויק יותר או אשר הרשאות אנשי קשר/יומן/שיחות).")
    }
    return sb.toString().trim() to foundAddress
}
