package com.aiassistant.device.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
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
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Videocam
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
import androidx.compose.material3.Switch
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Warning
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
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

private val godEyeHttp by lazy {
    OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .build()
}

private val godEyeTileCache = android.util.LruCache<String, ImageBitmap>(120)

data class RadarBlip(
    val label: String,
    val type: String,
    val angleDeg: Float,
    val radiusFrac: Float,
    val isBt: Boolean,
    val detail: String = ""
)

data class AirFlightBlip(
    val callsign: String,
    val country: String,
    val lat: Double,
    val lon: Double,
    val altMeters: Int,
    val speedKmh: Int,
    val headingDeg: Float
)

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

    var lat by remember { mutableStateOf(32.0853) }
    var lon by remember { mutableStateOf(34.7818) }
    var zoom by remember { mutableIntStateOf(16) }
    var isDiving by remember { mutableStateOf(false) }
    var satStatus by remember { mutableStateOf("מוכן לסריקה לוויינית") }
    var areaIntelText by remember { mutableStateOf("הזן כתובת, מסעדה, עסק או שם אדם ולחץ סריקה לקבלת מודיעין חי + צלילת לוויין.") }

    var capturedBmp by remember { mutableStateOf<Bitmap?>(null) }
    var visionResult by remember { mutableStateOf("לחץ 'צלם וסרוק' להפעלת Target Lock, קריאת לוחיות/שלטים וחיפוש רשת אוטומטי.") }
    var isAnalyzingVision by remember { mutableStateOf(false) }

    var radarBlips by remember { mutableStateOf<List<RadarBlip>>(emptyList()) }
    var radarSummary by remember { mutableStateOf("לחץ 'סרוק' לאיתור מכשירי Bluetooth (מרחק חם/קר), יצרני חומרה ורשת מקומית.") }
    var isScanningRadar by remember { mutableStateOf(false) }

    var dossierResult by remember { mutableStateOf("הזן שם איש קשר/מטרה להצלבת אנשי קשר, שיחות, התראות ויומן.") }
    var dossierAddress by remember { mutableStateOf<String?>(null) }
    var isBuildingDossier by remember { mutableStateOf(false) }
    var watchInput by remember { mutableStateOf("") }
    var watchList by remember {
        mutableStateOf(viewModel.prefs.godsEyeWatchlist.split(",").map { it.trim() }.filter { it.isNotBlank() })
    }
    var watchAlerts by remember { mutableStateOf(AssistantNotificationListenerService.getWatchlistAlerts()) }

    var airFlights by remember { mutableStateOf<List<AirFlightBlip>>(emptyList()) }
    var airStatus by remember { mutableStateOf("לחץ 'סרוק שמיים' לאיתור טיסות חיות ברדיוס 60 ק״מ.") }
    var isScanningAir by remember { mutableStateOf(false) }

    var liveCams by remember {
        mutableStateOf<List<Pair<String, String>>>(
            listOf(
                "מצלמות איילון ותנועה ישראל" to "https://www.zetov.info/road_camera.php",
                "מחלף מסובים כביש 4 שידור חי" to "https://www.zetov.info/road_camera/road_camera_4mesubim.htm",
                "חופי תל אביב שידור חי" to "https://www.tel-aviv.gov.il/Residents/Environment/Pages/Sea.aspx",
                "מצלמות הכותל המערבי ירושלים" to "https://www.thekotel.org/kotel_cameras/"
            )
        )
    }
    var isSearchingCams by remember { mutableStateOf(false) }
    var camStatus by remember { mutableStateOf("מצלמות ציבוריות מוכנות לצפייה, או הזן עיר/צומת למעלה וחפש מצלמות חיות.") }
    var detectedCity by remember { mutableStateOf("בני ברק") }
    var shelterSeconds by remember { mutableIntStateOf(90) }
    var redAlertLiveEnabled by remember { mutableStateOf(true) }
    var isCheckingAlerts by remember { mutableStateOf(false) }
    var redAlertStatus by remember { mutableStateOf("בודק מצב ביטחוני והתרעות פיקוד העורף...") }
    var redAlertItems by remember { mutableStateOf<List<String>>(emptyList()) }
    var lastSpokenAlertKey by remember { mutableStateOf("") }
    var isScanningSats by remember { mutableStateOf(false) }
    var satTrackResult by remember { mutableStateOf("לחץ לסריקת לוויינים חיים (Starlink, תחנת החלל ISS, Tiangong) מעל ישראל.") }
    var isScanningLan by remember { mutableStateOf(false) }
    var lanThreatResult by remember { mutableStateOf("לחץ לסריקת כל המכשירים ומצלמות ה-RTSP ברשת ה-Wi-Fi שלך + רעידות אדמה ומזג אוויר טקטי.") }

    val inf = rememberInfiniteTransition(label = "hud")
    val sweepAngle by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "sweep"
    )
    val reticlePulse by inf.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse"
    )

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) {
            capturedBmp = bmp
            isAnalyzingVision = true
            visionResult = "Target Lock פעיל — סורק פריים ומצליב מודיעין רשת..."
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

    fun triggerSatelliteDive(targetLat: Double, targetLon: Double, label: String, customIntel: String? = null, speakHud: Boolean = false) {
        scope.launch {
            isDiving = true
            lat = targetLat
            lon = targetLon
            satStatus = "צולל ממסלול לווייני אל: $label"
            for (z in listOf(4, 7, 10, 13, 16, 18, 19)) {
                zoom = z
                delay(160)
            }
            isDiving = false
            satStatus = "נעול על: $label (${String.format(Locale.US, "%.4f, %.4f", lat, lon)})"
            if (speakHud) {
                viewModel.voiceManager.speak("עין אלוהים נעולה על $label.", instantLocal = true)
            }
            val busIntel = withContext(Dispatchers.IO) { fetchGodsEyeAreaIntel(lat, lon) }
            areaIntelText = if (!customIntel.isNullOrBlank()) "$customIntel\n\n$busIntel" else busIntel
        }
    }

    fun runLocalRadarScan() {
        scope.launch {
            isScanningRadar = true
            radarSummary = "סורק Bluetooth (RSSI מרחק), יצרני MAC ורשת Wi-Fi..."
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
            dossierResult = "סורק עומק על '$q' (אנשי קשר, שיחות, SMS, התראות/צ'אט, זיכרון, יומן, Gmail/Drive ורשת)..."
            val webDeferred = async(Dispatchers.IO) { viewModel.fetchGodsEyeWebIntel(q) }
            val localDeferred = async(Dispatchers.IO) { buildTargetDossier(context, q) }
            val (localReport, foundAddr) = localDeferred.await()
            val webReport = webDeferred.await().first.trim()
            val combined = buildString {
                appendLine(localReport)
                if (webReport.isNotBlank() && !webReport.contains("לא נמצאו תוצאות") && !webReport.contains("שגיאה")) {
                    appendLine("\n[מודיעין רשת / OSINT]")
                    appendLine(webReport.take(1400))
                }
            }.trim()
            dossierResult = combined
            dossierAddress = foundAddr
            watchAlerts = AssistantNotificationListenerService.getWatchlistAlerts()
            isBuildingDossier = false
        }
    }

    fun runAirRadarScan() {
        scope.launch {
            isScanningAir = true
            airStatus = "מושך נתוני טיסות חיים (ADS-B) ברדיוס 60 ק״מ..."
            val (flights, status) = withContext(Dispatchers.IO) { fetchLiveAircraftRadar(lat, lon) }
            airFlights = flights
            airStatus = status
            isScanningAir = false
        }
    }

    fun runLiveCamSearch(q: String) {
        scope.launch {
            isSearchingCams = true
            camStatus = "מחפש מצלמות שידור חי ציבוריות עבור '${q.ifBlank { "ישראל" }}'..."
            val found = viewModel.fetchPublicLiveCams(q)
            if (found.isNotEmpty()) {
                liveCams = (found + liveCams).distinctBy { it.second }
                camStatus = "נמצאו ${found.size} מצלמות חיות חדשות עבור '$q'."
            } else {
                camStatus = "לא אותרו קישורים נוספים, מוצגות המצלמות הציבוריות המובנות."
            }
            isSearchingCams = false
        }
    }

    fun checkRedAlerts(speakIfHit: Boolean = true) {
        scope.launch {
            isCheckingAlerts = true
            val city = withContext(Dispatchers.IO) { reverseGeocodeCity(lat, lon) }
            if (city.isNotBlank()) {
                detectedCity = city
                shelterSeconds = lookupShelterSeconds(city)
            }
            val (status, items, activeAlertCity) = withContext(Dispatchers.IO) {
                fetchPikudHaOrefAndTzevaAdom(detectedCity, shelterSeconds)
            }
            redAlertStatus = status
            redAlertItems = items
            if (speakIfHit && activeAlertCity != null) {
                val key = "$activeAlertCity|${items.firstOrNull().orEmpty()}"
                if (key != lastSpokenAlertKey) {
                    lastSpokenAlertKey = key
                    viewModel.voiceManager.speak(activeAlertCity, instantLocal = true)
                }
            }
            isCheckingAlerts = false
        }
    }

    fun runSatelliteTrack() {
        scope.launch {
            isScanningSats = true
            satTrackResult = "מושך נתוני מסלול חיים מ-CelesTrak (ISS + Starlink)..."
            val res = withContext(Dispatchers.IO) { fetchLiveSatellitesIntel(lat, lon) }
            satTrackResult = res
            isScanningSats = false
        }
    }

    fun runLanAndThreatScan() {
        scope.launch {
            isScanningLan = true
            lanThreatResult = "סורק מכשירים ופורטים ברשת ה-Wi-Fi + נתוני סייסמוגרף ומזג אוויר..."
            val res = withContext(Dispatchers.IO) { fetchLanAndGlobalThreats(context, lat, lon) }
            lanThreatResult = res
            isScanningLan = false
        }
    }

    LaunchedEffect(redAlertLiveEnabled, lat, lon) {
        if (redAlertLiveEnabled) {
            checkRedAlerts(speakIfHit = true)
            while (redAlertLiveEnabled) {
                kotlinx.coroutines.delay(10_000L)
                checkRedAlerts(speakIfHit = true)
            }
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
    val warnOrange = Color(0xFFFF9100)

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
                    placeholder = { Text("שם, כתובת, מסעדה או עיר לסריקה...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val q = targetQuery.trim()
                        if (q.isNotBlank()) {
                            scope.launch {
                                satStatus = "סורק רשת + לוויין עבור '$q'..."
                                areaIntelText = "שולף מודיעין חי מהרשת (כשרות, שעות, שידור חי, פרטים)..."
                                val webDeferred = async { viewModel.fetchGodsEyeWebIntel(q) }
                                val geoDeferred = async(Dispatchers.IO) { geocodeGodsEye(q) }
                                val (webText, wLat, wLon) = webDeferred.await()
                                val geo = geoDeferred.await() ?: if (wLat != null && wLon != null) (wLat to wLon) else null
                                val localDossier = withContext(Dispatchers.IO) { buildTargetDossier(context, q).first }
                                val combinedIntel = buildString {
                                    appendLine(webText)
                                    if (!localDossier.contains("לא נמצאו רשומות מקומיות")) {
                                        appendLine()
                                        appendLine(localDossier)
                                    }
                                }.trim()
                                if (geo != null) {
                                    modeTab = 0
                                    triggerSatelliteDive(geo.first, geo.second, q, combinedIntel, speakHud = true)
                                } else {
                                    modeTab = 3
                                    dossierResult = combinedIntel
                                    satStatus = "מודיעין הושלם: $q"
                                    viewModel.voiceManager.speak("הופק תיק מודיעין על $q.", instantLocal = true)
                                }
                            }
                        } else {
                            triggerSatelliteDive(lat, lon, "מיקום נוכחי", speakHud = true)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                ) {
                    Icon(Icons.Default.Search, contentDescription = null)
                }
            }

            ScrollableTabRow(selectedTabIndex = modeTab, edgePadding = 0.dp) {
                Tab(selected = modeTab == 0, onClick = { modeTab = 0 }, text = { Text("לוויין") }, icon = { Icon(Icons.Default.MyLocation, null) })
                Tab(selected = modeTab == 1, onClick = { modeTab = 1 }, text = { Text("מצלמת HUD") }, icon = { Icon(Icons.Default.CameraAlt, null) })
                Tab(selected = modeTab == 2, onClick = { modeTab = 2 }, text = { Text("רדאר BT/רשת") }, icon = { Icon(Icons.Default.TrackChanges, null) })
                Tab(selected = modeTab == 3, onClick = { modeTab = 3 }, text = { Text("תיק ומעקב") }, icon = { Icon(Icons.Default.PersonSearch, null) })
                Tab(selected = modeTab == 4, onClick = { modeTab = 4 }, text = { Text("טיסות חי") }, icon = { Icon(Icons.Default.AirplanemodeActive, null) })
                Tab(selected = modeTab == 5, onClick = { modeTab = 5 }, text = { Text("מצלמות חיות") }, icon = { Icon(Icons.Default.Videocam, null) })
                Tab(selected = modeTab == 6, onClick = { modeTab = 6 }, text = { Text("צבע אדום") }, icon = { Icon(Icons.Default.Warning, null, tint = Color(0xFFFF5252)) })
                Tab(selected = modeTab == 7, onClick = { modeTab = 7 }, text = { Text("לוויינים חי") }, icon = { Icon(Icons.Default.SatelliteAlt, null) })
                Tab(selected = modeTab == 8, onClick = { modeTab = 8 }, text = { Text("רשת + סייסמי") }, icon = { Icon(Icons.Default.Wifi, null) })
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
                            FilledTonalButton(onClick = { triggerSatelliteDive(lat, lon, "מיקום נוכחי", speakHud = true) }, enabled = !isDiving) {
                                Text(if (isDiving) "צולל..." else "צלילת 3D", style = MaterialTheme.typography.labelSmall)
                            }
                            FilledTonalButton(onClick = { zoom = (zoom + 1).coerceIn(4, 19) }) {
                                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            }
                            FilledTonalButton(onClick = { zoom = (zoom - 1).coerceIn(4, 19) }) {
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
                        Text(if (isAnalyzingVision) "Target Lock מנתח..." else "צלם וסרוק (Target Lock + OCR + רשת)")
                    }
                    if (capturedBmp != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp)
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
                                    color = cyan.copy(alpha = 0.85f),
                                    start = Offset(0f, yPos),
                                    end = Offset(size.width, yPos),
                                    strokeWidth = 4f
                                )
                                val padX = size.width * 0.18f
                                val padY = size.height * 0.18f
                                val bLen = 28f
                                val l = padX
                                val r = size.width - padX
                                val t = padY
                                val b = size.height - padY
                                val lockCol = neonGreen.copy(alpha = reticlePulse)
                                drawLine(lockCol, Offset(l, t), Offset(l + bLen, t), 5f)
                                drawLine(lockCol, Offset(l, t), Offset(l, t + bLen), 5f)
                                drawLine(lockCol, Offset(r, t), Offset(r - bLen, t), 5f)
                                drawLine(lockCol, Offset(r, t), Offset(r, t + bLen), 5f)
                                drawLine(lockCol, Offset(l, b), Offset(l + bLen, b), 5f)
                                drawLine(lockCol, Offset(l, b), Offset(l, b - bLen), 5f)
                                drawLine(lockCol, Offset(r, b), Offset(r - bLen, b), 5f)
                                drawLine(lockCol, Offset(r, b), Offset(r, b - bLen), 5f)
                            }
                            Text(
                                "TARGET LOCK",
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                                    .background(Color(0xAA041420), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                color = neonGreen,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall
                            )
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
                        Text(if (isScanningRadar) "סורק מרחק ויצרנים..." else "סרוק BT (חם/קר) + יצרני רשת")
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
                                    if (geo != null) triggerSatelliteDive(geo.first, geo.second, addr, speakHud = true)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("צלול לכתובת במפת הלוויין: ${dossierAddress}")
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF0A1424)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.border(1.dp, cyan.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("מעקב יעד בזמן אמת (Watchlist)", color = cyan, fontWeight = FontWeight.Bold)
                            Text(
                                "כל שם או מילת מפתח שתוסיף יוקראו בקול מיד כשתתקבל התראה או הודעה תואמת.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFB0C4DE)
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = watchInput,
                                    onValueChange = { watchInput = it },
                                    placeholder = { Text("שם איש קשר או מילה למעקב...") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = {
                                    val w = watchInput.trim()
                                    if (w.length >= 2 && !watchList.contains(w)) {
                                        val updated = watchList + w
                                        watchList = updated
                                        viewModel.prefs.godsEyeWatchlist = updated.joinToString(",")
                                        watchInput = ""
                                    }
                                }) {
                                    Icon(Icons.Default.Add, null)
                                }
                            }
                            if (watchList.isNotEmpty()) {
                                watchList.forEach { w ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("• $w", color = neonGreen, style = MaterialTheme.typography.bodyMedium)
                                        IconButton(onClick = {
                                            val updated = watchList.filterNot { it == w }
                                            watchList = updated
                                            viewModel.prefs.godsEyeWatchlist = updated.joinToString(",")
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = "הסר", tint = warnOrange)
                                        }
                                    }
                                }
                            }
                            if (watchAlerts.isNotEmpty()) {
                                Text("התראות שיורטו:", color = warnOrange, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                watchAlerts.take(6).forEach { a ->
                                    Text(a, color = Color.White, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                4 -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(250.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF040D18))
                            .border(1.5.dp, cyan.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val maxR = minOf(cx, cy) * 0.86f
                            for (f in listOf(0.33f, 0.66f, 1f)) {
                                drawCircle(cyan.copy(alpha = 0.25f), radius = maxR * f, center = Offset(cx, cy), style = Stroke(2f))
                            }
                            drawLine(cyan.copy(alpha = 0.22f), Offset(cx - maxR, cy), Offset(cx + maxR, cy), 1.5f)
                            drawLine(cyan.copy(alpha = 0.22f), Offset(cx, cy - maxR), Offset(cx, cy + maxR), 1.5f)
                            val rad = (sweepAngle * PI / 180.0).toFloat()
                            drawLine(
                                brush = Brush.linearGradient(listOf(cyan.copy(alpha = 0.1f), cyan), Offset(cx, cy), Offset(cx + maxR * cos(rad), cy + maxR * sin(rad))),
                                start = Offset(cx, cy),
                                end = Offset(cx + maxR * cos(rad), cy + maxR * sin(rad)),
                                strokeWidth = 4f
                            )
                            airFlights.forEach { fl ->
                                val dLat = (fl.lat - lat) / 0.65
                                val dLon = (fl.lon - lon) / 0.65
                                val fx = (cx + dLon.toFloat() * maxR).coerceIn(cx - maxR, cx + maxR)
                                val fy = (cy - dLat.toFloat() * maxR).coerceIn(cy - maxR, cy + maxR)
                                drawCircle(warnOrange.copy(alpha = 0.35f), radius = 12f, center = Offset(fx, fy))
                                drawCircle(warnOrange, radius = 5f, center = Offset(fx, fy))
                                val hRad = ((fl.headingDeg - 90f) * PI / 180.0).toFloat()
                                drawLine(warnOrange, Offset(fx, fy), Offset(fx + 18f * cos(hRad), fy + 18f * sin(hRad)), 3f)
                            }
                        }
                    }
                    Button(
                        onClick = { runAirRadarScan() },
                        enabled = !isScanningAir,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.AirplanemodeActive, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanningAir) "סורק מרחב אווירי..." else "סרוק שמיים (מטוסים חיים ברדיוס 60 ק״מ)")
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(airStatus, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                            airFlights.take(15).forEach { fl ->
                                Text(
                                    "✈ ${fl.callsign} (${fl.country}) • גובה ${fl.altMeters} מ׳ • ${fl.speedKmh} קמ״ש",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
                5 -> {
                    Button(
                        onClick = { runLiveCamSearch(targetQuery.trim()) },
                        enabled = !isSearchingCams,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.Videocam, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isSearchingCams) "מאתר שידורים חיים..." else "חפש מצלמות חיות עבור '${targetQuery.ifBlank { "ישראל" }}'")
                    }
                    FilledTonalButton(
                        onClick = {
                            liveCams = listOf(
                                "נתיבי ישראל — מצלמות תנועה ארציות" to "https://www.iroads.co.il/",
                                "נתיבי איילון — מפת מצלמות ועומסים" to "https://www.ayalonhw.co.il/",
                                "Waze Live Map — דיווחי תנועה וצמתים" to "https://www.waze.com/live-map"
                            )
                            camStatus = "נפתחו פורטלי מצלמות תנועה חיים (נתיבי ישראל / איילון / Waze)."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("מצלמות נתיבי ישראל, איילון ותנועה חיה")
                    }
                    Text(camStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    liveCams.forEach { (camName, camUrl) ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(camUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    } catch (_: Throwable) {}
                                },
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0A1424)),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Default.Videocam, contentDescription = null, tint = neonGreen)
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(camName, color = Color.White, fontWeight = FontWeight.Bold)
                                        Text(camUrl, color = cyan, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                                Text("צפה ▶", color = neonGreen, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                6 -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF220A10)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().border(1.5.dp, Color(0xFFFF5252), RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("מגן פיקוד העורף • צבע אדום חי", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            Text("אזור מזוהה: $detectedCity | זמן התגוננות לממ״ד: $shelterSeconds שניות", color = Color.White, fontWeight = FontWeight.Bold)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("ניטור חי ברקע + התראה קולית", color = Color(0xFFFFCDD2), style = MaterialTheme.typography.bodySmall)
                                Switch(checked = redAlertLiveEnabled, onCheckedChange = { redAlertLiveEnabled = it })
                            }
                            Button(
                                onClick = { checkRedAlerts(speakIfHit = true) },
                                enabled = !isCheckingAlerts,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White)
                            ) {
                                Icon(Icons.Default.Warning, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (isCheckingAlerts) "בודק מול פיקוד העורף..." else "בדוק התרעות והנחיות מקדימות עכשיו")
                            }
                        }
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(redAlertStatus, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            redAlertItems.take(15).forEach { line ->
                                Text(line, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                7 -> {
                    Button(
                        onClick = { runSatelliteTrack() },
                        enabled = !isScanningSats,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = cyan, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.SatelliteAlt, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanningSats) "סורק מסלולי לוויינים..." else "סרוק לוויינים חיים (ISS + Starlink)")
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(satTrackResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    }
                }
                8 -> {
                    Button(
                        onClick = { runLanAndThreatScan() },
                        enabled = !isScanningLan,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = neonGreen, contentColor = Color(0xFF041420))
                    ) {
                        Icon(Icons.Default.Wifi, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanningLan) "סורק רשת ומצלמות LAN..." else "סרוק Wi-Fi (מכשירים/מצלמות) + רעידות אדמה")
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(lanThreatResult, modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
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
                        val urls = listOf(
                            "https://mt1.google.com/vt/lyrs=y&hl=iw&scale=2&x=$tx&y=$ty&z=$zoom",
                            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$zoom/$ty/$tx"
                        )
                        for (url in urls) {
                            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                            val bytes = try { godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null } } catch (_: Throwable) { null }
                            if (bytes != null) {
                                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                if (bmp != null) {
                                    godEyeTileCache.put(key, bmp)
                                    return@async key to bmp
                                }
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
        val n = (1 shl zoom).toDouble()
        val exactX = (lon + 180.0) / 360.0 * n
        val latRad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val exactY = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
        val cx = floor(exactX).toInt()
        val cy = floor(exactY).toInt()
        val fracX = (exactX - cx).toFloat()
        val fracY = (exactY - cy).toFloat()
        val tileSize = (minOf(w, h) * 0.56f).toInt().coerceAtLeast(180)
        val maxN = 1 shl zoom

        for (dx in -1..1) {
            for (dy in -1..1) {
                val tx = ((cx + dx) % maxN + maxN) % maxN
                val ty = (cy + dy).coerceIn(0, maxN - 1)
                val bmp = tilesMap["sat/$zoom/$tx/$ty"] ?: continue
                val drawX = (w / 2f - fracX * tileSize + dx * tileSize).toInt()
                val drawY = (h / 2f - fracY * tileSize + dy * tileSize).toInt()
                drawImage(bmp, dstOffset = IntOffset(drawX, drawY), dstSize = IntSize(tileSize + 1, tileSize + 1), filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
            }
        }

        val center = Offset(w / 2f, h / 2f)
        drawCircle(cyan.copy(alpha = 0.7f * pulse), radius = 36f, center = center, style = Stroke(3f))
        drawCircle(cyan.copy(alpha = 0.35f), radius = 70f, center = center, style = Stroke(1.5f))
        drawLine(cyan.copy(alpha = 0.7f), Offset(center.x - 52f, center.y), Offset(center.x - 14f, center.y), 2.5f)
        drawLine(cyan.copy(alpha = 0.7f), Offset(center.x + 14f, center.y), Offset(center.x + 52f, center.y), 2.5f)
        drawLine(cyan.copy(alpha = 0.7f), Offset(center.x, center.y - 52f), Offset(center.x, center.y - 14f), 2.5f)
        drawLine(cyan.copy(alpha = 0.7f), Offset(center.x, center.y + 14f), Offset(center.x, center.y + 52f), 2.5f)
    }
}

private fun geocodeGodsEye(query: String): Pair<Double, Double>? {
    return try {
        val enc = URLEncoder.encode(query, "UTF-8")
        val nomReq = Request.Builder()
            .url("https://nominatim.openstreetmap.org/search?q=$enc&format=json&limit=1&accept-language=he")
            .header("User-Agent", "JarvisGodsEye/2.0")
            .build()
        val nomBody = try { godEyeHttp.newCall(nomReq).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } } catch (_: Throwable) { null }
        if (!nomBody.isNullOrBlank()) {
            val arr = JSONArray(nomBody)
            if (arr.length() > 0) {
                val obj = arr.getJSONObject(0)
                return obj.getDouble("lat") to obj.getDouble("lon")
            }
        }
        val phReq = Request.Builder()
            .url("https://photon.komoot.io/api/?q=$enc&limit=1")
            .header("User-Agent", "JarvisGodsEye/2.0")
            .build()
        val phBody = try { godEyeHttp.newCall(phReq).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } } catch (_: Throwable) { null }
        if (!phBody.isNullOrBlank()) {
            val feats = JSONObject(phBody).optJSONArray("features")
            if (feats != null && feats.length() > 0) {
                val coords = feats.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
                return coords.getDouble(1) to coords.getDouble(0)
            }
        }
        null
    } catch (_: Throwable) { null }
}

private fun fetchGodsEyeAreaIntel(lat: Double, lon: Double): String {
    return try {
        val url = String.format(
            Locale.US,
            "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat_min=%.4f&lat_max=%.4f&lon_min=%.4f&lon_max=%.4f&limit=5",
            lat - 0.004, lat + 0.004, lon - 0.004, lon + 0.004
        )
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        val body = godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        val stops = if (!body.isNullOrBlank()) JSONArray(body) else JSONArray()
        buildString {
            appendLine("קואורדינטות יעד: ${String.format(Locale.US, "%.5f, %.5f", lat, lon)}")
            appendLine("תחנות תחבורה ציבורית בסביבה: ${stops.length()}")
            for (i in 0 until minOf(3, stops.length())) {
                val s = stops.optJSONObject(i) ?: continue
                appendLine("• ${s.optString("name")} (תחנה ${s.optInt("code")})")
            }
        }.trim()
    } catch (_: Throwable) { "סריקת שטח הושלמה." }
}

private fun lookupOuiVendor(mac: String): String {
    val clean = mac.uppercase().replace("-", ":").take(8)
    return when {
        clean.startsWith("F0:9F:C2") || clean.startsWith("D4:61:9D") || clean.startsWith("AC:BC:32") || clean.startsWith("A4:83:E7") || clean.startsWith("3C:22:FB") || clean.startsWith("00:1B:63") || clean.startsWith("00:17:F2") -> "Apple"
        clean.startsWith("DC:71:96") || clean.startsWith("8C:77:12") || clean.startsWith("CC:07:AB") || clean.startsWith("50:01:BB") -> "Samsung"
        clean.startsWith("64:CC:2E") || clean.startsWith("28:6C:07") || clean.startsWith("78:11:DC") -> "Xiaomi"
        clean.startsWith("F4:F5:D8") || clean.startsWith("3C:5A:B4") || clean.startsWith("54:60:09") -> "Google"
        clean.startsWith("50:C7:BF") || clean.startsWith("E8:DE:27") || clean.startsWith("B0:4E:26") -> "TP-Link"
        clean.startsWith("24:0A:C4") || clean.startsWith("30:AE:A4") || clean.startsWith("A4:CF:12") -> "Espressif IoT"
        clean.startsWith("C0:56:E3") || clean.startsWith("44:19:B6") || clean.startsWith("B4:A3:82") -> "Hikvision Cam"
        clean.startsWith("00:1A:7D") || clean.startsWith("AC:67:B2") -> "Bluetooth / IoT"
        else -> ""
    }
}

private fun estimateDistanceMeters(rssi: Int): Double {
    val txPower = -59.0
    return 10.0.pow((txPower - rssi) / 20.0).coerceIn(0.2, 60.0)
}

private suspend fun scanLocalNetworkAndBluetooth(context: Context): Pair<List<RadarBlip>, String> = coroutineScope {
    val blips = mutableListOf<RadarBlip>()
    val btEntries = mutableListOf<String>()
    val bleMap = ConcurrentHashMap<String, Pair<String, Int>>()

    try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEachIndexed { idx, d ->
            if (d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                val nm = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth Audio"
                btEntries.add("$nm (מחובר • קרוב מאוד 🔥)")
                blips.add(RadarBlip(nm, "BT מחובר", (40f + idx * 55f) % 360f, 0.25f, true))
            }
        }

        val hasScanPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }

        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (hasScanPerm && adapter != null && adapter.isEnabled) {
            val scanner = adapter.bluetoothLeScanner
            if (scanner != null) {
                val cb = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        val addr = result.device?.address ?: return
                        val dName = try { result.device?.name } catch (_: Throwable) { null } ?: result.scanRecord?.deviceName ?: addr
                        bleMap[addr] = dName to result.rssi
                    }
                }
                try {
                    scanner.startScan(cb)
                    delay(2000)
                    scanner.stopScan(cb)
                } catch (_: Throwable) {}
            }
        }

        bleMap.entries.sortedByDescending { it.value.second }.take(8).forEachIndexed { idx, (addr, pair) ->
            val (nm, rssi) = pair
            val dist = estimateDistanceMeters(rssi)
            val heat = when {
                dist <= 2.5 -> "חם 🔥"
                dist <= 7.0 -> "פושר"
                else -> "קר"
            }
            val vendor = lookupOuiVendor(addr)
            val vTag = if (vendor.isNotBlank()) " [$vendor]" else ""
            btEntries.add("$nm$vTag • ~${String.format(Locale.US, "%.1f", dist)} מ׳ ($heat, ${rssi}dBm)")
            val radFrac = (dist / 25.0).toFloat().coerceIn(0.18f, 0.92f)
            blips.add(RadarBlip(nm, "BLE", (75f + idx * 42f) % 360f, radFrac, true))
        }

        val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (hasBtPerm && adapter != null) {
            adapter.bondedDevices?.take(6)?.forEachIndexed { idx, dev ->
                val nm = try { dev.name ?: dev.address } catch (_: Throwable) { "BT Device" }
                val vendor = lookupOuiVendor(dev.address ?: "")
                val vTag = if (vendor.isNotBlank()) " [$vendor]" else ""
                if (btEntries.none { it.contains(nm, ignoreCase = true) }) {
                    btEntries.add("$nm$vTag (מזווג)")
                    blips.add(RadarBlip(nm, "BT", (120f + idx * 45f) % 360f, 0.55f, true))
                }
            }
        }
    } catch (_: Throwable) {}

    val localIp = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress.orEmpty()
    } catch (_: Throwable) { "" }

    val arpMap = try {
        val f = File("/proc/net/arp")
        if (f.exists() && f.canRead()) {
            f.readLines().drop(1).mapNotNull { line ->
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size >= 4) cols[0] to cols[3] else null
            }.toMap()
        } else emptyMap()
    } catch (_: Throwable) { emptyMap() }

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

    val lanFormatted = lanHosts.map { ip ->
        val mac = arpMap[ip].orEmpty()
        val vendor = if (mac.isNotBlank()) lookupOuiVendor(mac) else ""
        if (vendor.isNotBlank()) "$ip [$vendor]" else ip
    }

    val summary = buildString {
        appendLine("IP מקומי: ${localIp.ifBlank { "לא מחובר ל-Wi-Fi" }}")
        appendLine("מכשירי Bluetooth ומרחק (${btEntries.size}):")
        if (btEntries.isEmpty()) appendLine("• לא אותרו") else btEntries.forEach { appendLine("• $it") }
        appendLine("מארחים ברשת המקומית (${lanFormatted.size}): ${if (lanFormatted.isEmpty()) "לא אותרו" else lanFormatted.joinToString(", ")}")
    }.trim()
    blips to summary
}

private fun fetchLiveAircraftRadar(lat: Double, lon: Double): Pair<List<AirFlightBlip>, String> {
    val flights = mutableListOf<AirFlightBlip>()
    try {
        val d = 0.55
        val openSkyUrl = String.format(
            Locale.US,
            "https://opensky-network.org/api/states/all?lamin=%.3f&lomin=%.3f&lamax=%.3f&lomax=%.3f",
            lat - d, lon - d, lat + d, lon + d
        )
        val req1 = Request.Builder().url(openSkyUrl).header("User-Agent", "JarvisGodsEye/2.0").build()
        val body1 = try { godEyeHttp.newCall(req1).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } } catch (_: Throwable) { null }
        if (!body1.isNullOrBlank()) {
            val states = JSONObject(body1).optJSONArray("states")
            if (states != null) {
                for (i in 0 until states.length()) {
                    val st = states.optJSONArray(i) ?: continue
                    val fLon = st.optDouble(5, Double.NaN)
                    val fLat = st.optDouble(6, Double.NaN)
                    if (fLat.isNaN() || fLon.isNaN()) continue
                    val callsign = st.optString(1, "").trim().ifBlank { st.optString(0, "UNKNOWN") }
                    val country = st.optString(2, "")
                    val alt = st.optDouble(7, 0.0).toInt().coerceAtLeast(0)
                    val spd = (st.optDouble(9, 0.0) * 3.6).toInt().coerceAtLeast(0)
                    val hdg = st.optDouble(10, 0.0).toFloat()
                    flights.add(AirFlightBlip(callsign, country, fLat, fLon, alt, spd, hdg))
                }
            }
        }
    } catch (_: Throwable) {}

    if (flights.isEmpty()) {
        try {
            val adsbUrl = String.format(Locale.US, "https://api.adsb.lol/v2/lat/%.4f/lon/%.4f/dist/60", lat, lon)
            val req2 = Request.Builder().url(adsbUrl).header("User-Agent", "JarvisGodsEye/2.0").build()
            val body2 = try { godEyeHttp.newCall(req2).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } } catch (_: Throwable) { null }
            if (!body2.isNullOrBlank()) {
                val acArr = JSONObject(body2).optJSONArray("ac")
                if (acArr != null) {
                    for (i in 0 until acArr.length()) {
                        val ac = acArr.optJSONObject(i) ?: continue
                        val fLat = ac.optDouble("lat", Double.NaN)
                        val fLon = ac.optDouble("lon", Double.NaN)
                        if (fLat.isNaN() || fLon.isNaN()) continue
                        val callsign = ac.optString("flight", "").trim().ifBlank { ac.optString("hex", "AIR") }
                        val altMeters = (ac.optInt("alt_baro", 0) * 0.3048).toInt().coerceAtLeast(0)
                        val spdKmh = (ac.optDouble("gs", 0.0) * 1.852).toInt().coerceAtLeast(0)
                        val hdg = ac.optDouble("track", 0.0).toFloat()
                        flights.add(AirFlightBlip(callsign, ac.optString("r", "ADS-B"), fLat, fLon, altMeters, spdKmh, hdg))
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    val status = if (flights.isNotEmpty()) {
        "אותרו ${flights.size} כלי טיס חיים באוויר (רדיוס 60 ק״מ)"
    } else {
        "לא אותרו כרגע טיסות ברדיוס 60 ק״מ (או שמכ״ם ADS-B עמוס)."
    }
    return flights to status
}

private suspend fun buildTargetDossier(context: Context, query: String): Pair<String, String?> {
    val sb = StringBuilder()
    var foundAddress: String? = null
    val phoneDigits = mutableListOf<String>()
    sb.appendLine("=== תיק מודיעין עומק: $query ===")

    // 1. Local Contacts
    try {
        val contacts = ContactsTool(context).searchContacts(query).optJSONArray("contacts")
        if (contacts != null && contacts.length() > 0) {
            sb.appendLine("\n[אנשי קשר במכשיר]")
            for (i in 0 until minOf(5, contacts.length())) {
                val c = contacts.getJSONObject(i)
                val ph = c.optString("phone")
                val digits = ph.filter { it.isDigit() }
                if (digits.length >= 7) phoneDigits.add(digits.takeLast(7))
                sb.appendLine("• ${c.optString("name")} | טלפון: $ph")
                val addr = c.optString("address", "").trim()
                if (addr.isNotBlank()) {
                    sb.appendLine("  כתובת: $addr")
                    if (foundAddress == null) foundAddress = addr
                }
            }
        }
    } catch (_: Throwable) {}

    fun matchesTarget(text: String): Boolean {
        if (text.contains(query, ignoreCase = true)) return true
        val norm = text.filter { it.isDigit() }
        return phoneDigits.any { norm.contains(it) }
    }

    // 2. Call Log (100 recent)
    try {
        val calls = CallLogTool(context).getRecentCalls(100).optJSONArray("calls")
        val matchedCalls = mutableListOf<String>()
        if (calls != null) {
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val name = c.optString("name", "")
                val num = c.optString("number", "")
                if (matchesTarget(name) || matchesTarget(num)) {
                    matchedCalls.add("• ${c.optString("type")} ${name.ifBlank { num }} (${c.optString("date")})")
                }
            }
        }
        if (matchedCalls.isNotEmpty()) {
            sb.appendLine("\n[יומן שיחות]")
            matchedCalls.take(6).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    // 3. SMS Messages (100 recent)
    try {
        val msgs = com.aiassistant.device.tools.SmsTool(context).readRecentSms(100).optJSONArray("messages")
        val matchedSms = mutableListOf<String>()
        if (msgs != null) {
            for (i in 0 until msgs.length()) {
                val m = msgs.getJSONObject(i)
                val addr = m.optString("address", "")
                val body = m.optString("body", "")
                if (matchesTarget(addr) || body.contains(query, ignoreCase = true)) {
                    matchedSms.add("• $addr: ${body.take(110)}")
                }
            }
        }
        if (matchedSms.isNotEmpty()) {
            sb.appendLine("\n[הודעות SMS]")
            matchedSms.take(6).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    // 4. Live Notifications (WhatsApp, Google Chat, Gmail, Telegram - 100 recent)
    try {
        val notifs = AssistantNotificationListenerService.getRecentNotifications(100).optJSONArray("notifications")
        val matchedNotifs = mutableListOf<String>()
        if (notifs != null) {
            for (i in 0 until notifs.length()) {
                val n = notifs.getJSONObject(i)
                val title = n.optString("title", "")
                val txt = n.optString("text", "")
                val pkg = n.optString("package", "").substringAfterLast('.')
                if (matchesTarget(title) || txt.contains(query, ignoreCase = true)) {
                    matchedNotifs.add("• [$pkg] $title: ${txt.take(120)}")
                }
            }
        }
        if (matchedNotifs.isNotEmpty()) {
            sb.appendLine("\n[התראות / וואטסאפ / גוגל צ'אט]")
            matchedNotifs.take(8).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    // 5. Jarvis Memory & Chat History
    try {
        val mem = com.aiassistant.device.data.MemoryManager(context)
        val chatHist = mem.getChatHistoryFormatted(query, 15).trim()
        val facts = mem.getAllFactsFormatted().lines().filter { it.contains(query, ignoreCase = true) }
        val daily = mem.getDailyConversations().lines().filter { it.contains(query, ignoreCase = true) }
        if (chatHist.isNotBlank() && !chatHist.contains("אין היסטוריה")) {
            sb.appendLine("\n[היסטוריית שיחות בזיכרון]")
            sb.appendLine(chatHist.take(500))
        }
        if (facts.isNotEmpty() || daily.isNotEmpty()) {
            sb.appendLine("\n[עובדות ותיעוד שמור]")
            facts.take(5).forEach { sb.appendLine("• $it") }
            daily.take(4).forEach { sb.appendLine("• $it") }
        }
    } catch (_: Throwable) {}

    // 6. Local Calendar (30 days)
    try {
        val events = CalendarTool(context).listUpcomingEvents(30).optJSONArray("events")
        val matchedEv = mutableListOf<String>()
        if (events != null) {
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                val title = e.optString("title", "")
                val desc = e.optString("description", "")
                if (title.contains(query, ignoreCase = true) || desc.contains(query, ignoreCase = true)) {
                    matchedEv.add("• $title (${e.optString("start")})")
                }
            }
        }
        if (matchedEv.isNotEmpty()) {
            sb.appendLine("\n[יומן מכשיר]")
            matchedEv.take(5).forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    // 7. Google Workspace (Google Contacts, Gmail, Drive)
    try {
        val prefs = com.aiassistant.device.data.PreferencesManager(context)
        if (prefs.googleOAuthToken.isNotBlank()) {
            val ws = com.aiassistant.device.tools.GoogleWorkspaceTool(context, prefs)
            val gContacts = ws.searchGoogleContacts(query).optJSONArray("contacts")
            if (gContacts != null && gContacts.length() > 0) {
                sb.appendLine("\n[אנשי קשר בגוגל]")
                for (i in 0 until minOf(4, gContacts.length())) {
                    val gc = gContacts.getJSONObject(i)
                    sb.appendLine("• ${gc.optString("name")} | ${gc.optString("email")} | ${gc.optString("phone")}")
                }
            }
            val gmails = ws.searchGmail(query, 5).optJSONArray("messages")
            if (gmails != null && gmails.length() > 0) {
                sb.appendLine("\n[אימיילים ב-Gmail]")
                for (i in 0 until minOf(5, gmails.length())) {
                    val gm = gmails.getJSONObject(i)
                    sb.appendLine("• ${gm.optString("from")}: ${gm.optString("subject")} — ${gm.optString("snippet").take(80)}")
                }
            }
            val drives = ws.searchDriveFiles(query).optJSONArray("files")
            if (drives != null && drives.length() > 0) {
                sb.appendLine("\n[קבצים ב-Google Drive]")
                for (i in 0 until minOf(4, drives.length())) {
                    val df = drives.getJSONObject(i)
                    sb.appendLine("• ${df.optString("name")} (${df.optString("mimeType").substringAfterLast('.')})")
                }
            }
        }
    } catch (_: Throwable) {}

    if (sb.lines().size <= 2) {
        sb.appendLine("\nלא נמצאו רשומות מקומיות עבור '$query'.")
    }
    return sb.toString().trim() to foundAddress
}



private fun lookupShelterSeconds(city: String): Int {
    val c = city.trim()
    return when {
        c.contains("שדרות") || c.contains("נתיב העשרה") || c.contains("ניר עוז") || c.contains("בארי") || c.contains("כפר עזה") -> 15
        c.contains("אשקלון") || c.contains("נתיבות") || c.contains("אופקים") || c.contains("נהריה") || c.contains("קריית שמונה") -> 30
        c.contains("אשדוד") || c.contains("רחובות") || c.contains("ראשון לציון") || c.contains("באר שבע") || c.contains("יבנה") -> 45
        c.contains("חיפה") || c.contains("קריות") || c.contains("עכו") || c.contains("נתניה") || c.contains("טבריה") -> 60
        else -> 90
    }
}

private fun reverseGeocodeCity(lat: Double, lon: Double): String {
    return try {
        val url = "https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lon&format=json&accept-language=he"
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", "JarvisAndroidHUD/58").build()
        val body = godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val addr = org.json.JSONObject(body).optJSONObject("address") ?: return ""
        addr.optString("city").ifBlank { addr.optString("town") }.ifBlank { addr.optString("village") }
    } catch (_: Throwable) { "" }
}

private fun fetchPikudHaOrefAndTzevaAdom(city: String, shelterSec: Int): Triple<String, List<String>, String?> {
    val items = mutableListOf<String>()
    var activeBanner = "שגרה — אין התרעות פעילות כרגע ($city | $shelterSec שניות לממ״ד)"
    var urgentSpeak: String? = null

    try {
        val req = okhttp3.Request.Builder()
            .url("https://www.oref.org.il/WarningMessages/alert/alerts.json")
            .header("Referer", "https://www.oref.org.il/")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("User-Agent", "Mozilla/5.0")
            .build()
        val raw = godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val clean = raw.replace("﻿", "").trim()
        if (clean.startsWith("{")) {
            val obj = org.json.JSONObject(clean)
            val title = obj.optString("title", "התרעת פיקוד העורף")
            val cat = obj.optString("cat", "1")
            val arr = obj.optJSONArray("data")
            if (arr != null && arr.length() > 0) {
                val areas = (0 until arr.length()).map { arr.getString(it) }
                val hitCity = areas.any { it.contains(city, ignoreCase = true) }
                val prefix = when (cat) {
                    "14" -> "⚠️ התראה מוקדמת (דקות לפני אזעקה)"
                    "13" -> "✅ האירוע הסתיים"
                    else -> "🚨 צבע אדום פעיל"
                }
                activeBanner = "$prefix: $title (${areas.take(5).joinToString(", ")})"
                items.add(0, "$prefix | $title — ${areas.joinToString(", ")}")
                if (hitCity && cat != "13") {
                    urgentSpeak = if (cat == "14") {
                        "שימו לב, התקבלה התראה מוקדמת באזור $city. היערכו להיכנס לממ״ד תוך $shelterSec שניות."
                    } else {
                        "צבע אדום ב$city! $title. יש להיכנס למרחב מוגן תוך $shelterSec שניות."
                    }
                }
            }
        }
    } catch (_: Throwable) {}

    try {
        val req = okhttp3.Request.Builder()
            .url("https://api.tzevaadom.co.il/alerts-history")
            .header("User-Agent", "JarvisAndroidHUD/58")
            .build()
        val raw = godEyeHttp.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (raw.startsWith("[")) {
            val arr = org.json.JSONArray(raw)
            for (i in 0 until minOf(12, arr.length())) {
                val grp = arr.getJSONObject(i)
                val alerts = grp.optJSONArray("alerts") ?: continue
                for (j in 0 until minOf(3, alerts.length())) {
                    val a = alerts.getJSONObject(j)
                    val citiesArr = a.optJSONArray("cities")
                    val cList = if (citiesArr != null) (0 until citiesArr.length()).map { citiesArr.getString(it) } else emptyList()
                    val ts = a.optLong("time", 0L) * 1000L
                    val tStr = if (ts > 0) java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ts)) else ""
                    if (cList.isNotEmpty()) {
                        items.add("• [$tStr] ${cList.take(4).joinToString(", ")}")
                    }
                }
            }
        }
    } catch (_: Throwable) {}

    if (items.isEmpty()) items.add("• לא נרשמו התרעות צבע אדום אחרונות.")
    return Triple(activeBanner, items, urgentSpeak)
}

private fun fetchLiveSatellitesIntel(lat: Double, lon: Double): String {
    val sb = StringBuilder()
    sb.appendLine("=== לוויינים פעילים מעל ישראל (${String.format("%.2f", lat)}, ${String.format("%.2f", lon)}) ===")
    try {
        val stReq = okhttp3.Request.Builder()
            .url("https://celestrak.org/NORAD/elements/gp.php?GROUP=stations&FORMAT=JSON")
            .header("User-Agent", "JarvisAndroidHUD/58")
            .build()
        val stRaw = godEyeHttp.newCall(stReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (stRaw.startsWith("[")) {
            val arr = org.json.JSONArray(stRaw)
            sb.appendLine("\n[תחנות חלל]")
            for (i in 0 until minOf(5, arr.length())) {
                val o = arr.getJSONObject(i)
                val name = o.optString("OBJECT_NAME")
                val mm = o.optDouble("MEAN_MOTION", 15.5)
                val inc = o.optDouble("INCLINATION", 51.6)
                val periodMin = 1440.0 / mm.coerceAtLeast(1.0)
                val altKm = (Math.pow(398600.4418 * Math.pow(periodMin * 60.0 / (2.0 * Math.PI), 2.0), 1.0 / 3.0) - 6371.0).toInt()
                sb.appendLine("• $name | גובה ~${altKm} ק״מ | נטייה ${String.format("%.1f", inc)}° | ${String.format("%.1f", mm)} הקפות/יום")
            }
        }
    } catch (_: Throwable) {}

    try {
        val slReq = okhttp3.Request.Builder()
            .url("https://celestrak.org/NORAD/elements/gp.php?GROUP=starlink&FORMAT=JSON")
            .header("User-Agent", "JarvisAndroidHUD/58")
            .build()
        val slRaw = godEyeHttp.newCall(slReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (slRaw.startsWith("[")) {
            val arr = org.json.JSONArray(slRaw)
            sb.appendLine("\n[מערך Starlink פעיל (${arr.length()} לוויינים במסלול)]")
            for (i in 0 until minOf(8, arr.length())) {
                val o = arr.getJSONObject(i)
                val name = o.optString("OBJECT_NAME")
                val mm = o.optDouble("MEAN_MOTION", 15.0)
                val inc = o.optDouble("INCLINATION", 53.0)
                sb.appendLine("• $name | נטייה ${String.format("%.1f", inc)}° | ${String.format("%.2f", mm)} הקפות/יום")
            }
        }
    } catch (_: Throwable) {}

    if (sb.lines().size <= 2) sb.appendLine("לא הצלחתי להתחבר ל-CelesTrak כרגע.")
    return sb.toString().trim()
}


private fun fetchLanAndGlobalThreats(context: Context, lat: Double, lon: Double): String {
    val sb = StringBuilder()
    sb.appendLine("=== סריקת עומק: רשת LAN + סייסמוגרף + אקלים טקטי ===")
    // 1. Local Subnet Probe (detect active hosts & open camera/web ports)
    try {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        @Suppress("DEPRECATION")
        val ipInt = wm.connectionInfo?.ipAddress ?: 0
        if (ipInt != 0) {
            val prefix = "${ipInt and 0xff}.${(ipInt shr 8) and 0xff}.${(ipInt shr 16) and 0xff}"
            sb.appendLine("\n[מכשירים פעילים ברשת $prefix.x]")
            val foundHosts = mutableListOf<String>()
            val portsToCheck = listOf(80 to "HTTP", 443 to "HTTPS", 554 to "RTSP-Cam", 5555 to "ADB", 22 to "SSH")
            for (host in 1..40) {
                val ip = "$prefix.$host"
                val openPorts = mutableListOf<String>()
                for ((port, label) in portsToCheck) {
                    try {
                        java.net.Socket().use { sock ->
                            sock.connect(java.net.InetSocketAddress(ip, port), 55)
                            openPorts.add("$port($label)")
                        }
                    } catch (_: Throwable) {}
                }
                if (openPorts.isNotEmpty()) {
                    foundHosts.add("• $ip -> ${openPorts.joinToString(", ")}")
                }
            }
            if (foundHosts.isEmpty()) sb.appendLine("• לא זוהו פורטים פתוחים בטווח .1-.40")
            else foundHosts.forEach { sb.appendLine(it) }
        }
    } catch (_: Throwable) {}

    // 2. USGS Live Earthquakes
    try {
        val eqReq = okhttp3.Request.Builder()
            .url("https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/2.5_day.geojson")
            .header("User-Agent", "JarvisAndroidHUD/61")
            .build()
        val eqRaw = godEyeHttp.newCall(eqReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (eqRaw.startsWith("{")) {
            val feats = org.json.JSONObject(eqRaw).optJSONArray("features")
            if (feats != null && feats.length() > 0) {
                sb.appendLine("\n[רעידות אדמה עולמיות (M2.5+ ב-24 שעות)]")
                for (i in 0 until minOf(5, feats.length())) {
                    val props = feats.getJSONObject(i).optJSONObject("properties") ?: continue
                    val mag = props.optDouble("mag", 0.0)
                    val place = props.optString("place", "")
                    sb.appendLine("• M${String.format("%.1f", mag)} — $place")
                }
            }
        }
    } catch (_: Throwable) {}

    // 3. Open-Meteo Tactical Weather & Wind
    try {
        val wUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,wind_speed_10m,wind_direction_10m,surface_pressure"
        val wReq = okhttp3.Request.Builder().url(wUrl).build()
        val wRaw = godEyeHttp.newCall(wReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (wRaw.startsWith("{")) {
            val cur = org.json.JSONObject(wRaw).optJSONObject("current")
            if (cur != null) {
                sb.appendLine("\n[אקלים טקטי במיקום]")
                sb.appendLine("• טמפ׳: ${cur.optDouble("temperature_2m")}°C | רוח: ${cur.optDouble("wind_speed_10m")} קמ״ש (${cur.optInt("wind_direction_10m")}°) | לחץ: ${cur.optDouble("surface_pressure")} hPa")
            }
        }
    } catch (_: Throwable) {}

    return sb.toString().trim()
}
