package com.aiassistant.device.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BusStopCandidate(
    val stopId: Long,
    val stopCode: String,
    val stopName: String,
    val lat: Double,
    val lon: Double,
    val distMeters: Int,
    val offsetMins: Int
)

data class BusDirectionOption(
    val routeId: Long,
    val directionLabel: String,
    val agency: String,
    val lineRef: String = "",
    val routeDate: String = ""
)

data class RouteOutput(
    val summary: String,
    val start: Pair<Double, Double>?,
    val end: Pair<Double, Double>?,
    val polyline: List<Pair<Double, Double>>,
    val steps: List<String> = emptyList()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapsTransitScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var innerTab by remember { mutableIntStateOf(0) } // 0 = וויז, 1 = הליכה, 2 = אוטובוסים, 3 = אוכל קרוב
    var isMapExpanded by remember { mutableStateOf(false) }
    var foodSpots by remember { mutableStateOf<List<FoodSpotItem>>(emptyList()) }
    var foodLoading by remember { mutableStateOf(false) }
    var foodStatus by remember { mutableStateOf("לחץ כדי לאתר מסעדות, חלבי/בשרי וכשרות סביבך.") }
    var foodFilter by remember { mutableStateOf("הכל") }
    var foodBusResult by remember { mutableStateOf("") }


    val prefs = remember { com.aiassistant.device.data.AppConfig(context) }
    val initLat = if (prefs.savedHomeLat != 0.0) prefs.savedHomeLat else 32.0853
    val initLon = if (prefs.savedHomeLon != 0.0) prefs.savedHomeLon else 34.8280
    var myLat by remember { mutableStateOf(initLat) }
    var myLon by remember { mutableStateOf(initLon) }
    var userLat by remember { mutableStateOf(initLat) }
    var userLon by remember { mutableStateOf(initLon) }
    var userBearing by remember { mutableStateOf(0f) }
    var followUser by remember { mutableStateOf(true) }
    var destPin by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var routePolyline by remember { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }
    var mapZoom by remember { mutableIntStateOf(18) }
    var is3dMode by remember { mutableStateOf(true) }
    var isSatellite by remember { mutableStateOf(false) }

    var originText by remember { mutableStateOf("המיקום שלי") }
    var destText by remember { mutableStateOf("") }
    var arrivalTimeText by remember { mutableStateOf("") }
    var routeResult by remember { mutableStateOf("הזן יעד (ואופציונלית שעת הגעה) כדי לראות מסלול על המפה.") }
    var navSteps by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLiveNav by remember { mutableStateOf(false) }

    var walkOriginText by remember { mutableStateOf("המיקום שלי") }
    var walkDestText by remember { mutableStateOf("") }
    var walkResult by remember { mutableStateOf("הזן יעד להליכה כדי לקבל מפה מלמעלה והוראות צעד-אחר-צעד.") }

    var busLineText by remember { mutableStateOf("") }
    var busDirections by remember { mutableStateOf<List<BusDirectionOption>>(emptyList()) }
    var selectedBusDir by remember { mutableStateOf<BusDirectionOption?>(null) }
    var busNearbyStops by remember { mutableStateOf<List<BusStopCandidate>>(emptyList()) }
    var busResult by remember { mutableStateOf("") }
    val reqSubTab by viewModel.requestedMapSubTab.collectAsState()
    val reqMapQuery by viewModel.requestedMapQuery.collectAsState()
    LaunchedEffect(reqSubTab, reqMapQuery) {
        if (reqSubTab != null) {
            innerTab = reqSubTab!!
            viewModel.requestedMapSubTab.value = null
        }
        val q = reqMapQuery
        if (!q.isNullOrBlank()) {
            if (innerTab == 2) {
                busLineText = q
            } else {
                destText = q
            }
            viewModel.requestedMapQuery.value = null
        }
    }

    var gpsAccuracyMeters by remember { mutableStateOf<Int?>(null) }
    var lastGpsFixMs by remember { mutableStateOf(0L) }
    var lastAnyFixMs by remember { mutableStateOf(0L) }
    var speedKmh by remember { mutableIntStateOf(0) }
    var hasGpsLock by remember { mutableStateOf(false) }
    var activeLocationListener by remember { mutableStateOf<android.location.LocationListener?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                activeLocationListener?.let { lm.removeUpdates(it) }
            } catch (_: Throwable) {}
        }
    }
    var locationSourceLabel by remember { mutableStateOf("מאמת מיקום...") }
    var manualLocText by remember { mutableStateOf(prefs.savedHomeAddress) }
    var showManualLocBar by remember { mutableStateOf(false) }

    @SuppressLint("MissingPermission")
    fun applyBestLocation(loc: android.location.Location) {
        val nowMs = System.currentTimeMillis()
        val isRealGps = loc.provider == LocationManager.GPS_PROVIDER
        val isFused = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && loc.provider == LocationManager.FUSED_PROVIDER
        // Portable MiFi routers poison NETWORK_PROVIDER and FUSED_PROVIDER with old Wi-Fi MAC locations.
        if (!isRealGps && lastGpsFixMs > 0L && nowMs - lastGpsFixMs < 300_000L) return
        if (!isRealGps && (gpsAccuracyMeters ?: 999) <= 45) return
        if (!isRealGps && prefs.savedHomeLat != 0.0 && loc.accuracy > 120f) return
        if (isRealGps) lastGpsFixMs = nowMs

        speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).toInt().coerceAtLeast(0) else 0
        val curAcc = gpsAccuracyMeters
        val isFresher = (nowMs - lastAnyFixMs) >= 1200L && loc.accuracy <= 120f
        if (curAcc == null || isRealGps || (!isFused && isFresher && lastGpsFixMs == 0L) || (isFused && lastGpsFixMs == 0L && loc.accuracy <= 80f) || loc.accuracy <= curAcc + 25f) {
            lastAnyFixMs = nowMs
            if (loc.hasBearing() && loc.speed > 0.6f) {
                userBearing = loc.bearing
            } else {
                val distRes = FloatArray(2)
                android.location.Location.distanceBetween(userLat, userLon, loc.latitude, loc.longitude, distRes)
                if (distRes[0] >= 2.5f) userBearing = (distRes[1] + 360f) % 360f
            }
            userLat = loc.latitude
            userLon = loc.longitude
            if (followUser) {
                myLat = loc.latitude
                myLon = loc.longitude
            }
            gpsAccuracyMeters = loc.accuracy.toInt()
            val provLabel = if (isRealGps) "GPS" else if (isFused) "Fused" else "רשת"
            locationSourceLabel = "📡 $provLabel (${loc.accuracy.toInt()}מ')"
        }
    }

    @SuppressLint("MissingPermission")
    androidx.compose.runtime.DisposableEffect(Unit) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val continuousListener = object : android.location.LocationListener {
            override fun onLocationChanged(loc: android.location.Location) {
                hasGpsLock = true
                applyBestLocation(loc)
            }
        }
        try {
            val fineOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarseOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (fineOk || coarseOk) {
                val providers = buildList {
                    add(LocationManager.GPS_PROVIDER)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                        add(LocationManager.FUSED_PROVIDER)
                    }
                    add(LocationManager.NETWORK_PROVIDER)
                }
                for (p in providers) {
                    if (try { lm.isProviderEnabled(p) } catch (_: Throwable) { false }) {
                        try {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                val req = android.location.LocationRequest.Builder(500L)
                                    .setMinUpdateIntervalMillis(400L)
                                    .setMinUpdateDistanceMeters(0f)
                                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                                    .build()
                                lm.requestLocationUpdates(p, req, context.mainExecutor, continuousListener)
                            } else {
                                lm.requestLocationUpdates(p, 500L, 0f, continuousListener, android.os.Looper.getMainLooper())
                            }
                        } catch (_: Throwable) {}
                    }
                }
            }
        } catch (_: Throwable) {}
        onDispose {
            try { lm.removeUpdates(continuousListener) } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshLocation() {
        try {
            val fineOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val coarseOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!fineOk && !coarseOk) return

            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val allProviders = buildList {
                add(LocationManager.GPS_PROVIDER)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    add(LocationManager.FUSED_PROVIDER)
                }
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.PASSIVE_PROVIDER)
            }
            val gpsFix = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Throwable) { null }
            val fixes = allProviders.mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Throwable) { null } }
            val bestFix = if (gpsFix != null && System.currentTimeMillis() - gpsFix.time < 2 * 60 * 60 * 1000L) {
                gpsFix
            } else {
                fixes
                    .filter { System.currentTimeMillis() - it.time < 30 * 60 * 1000L && it.accuracy <= 150f }
                    .minByOrNull { it.accuracy }
                    ?: gpsFix
                    ?: fixes.maxByOrNull { it.time }
            }
            if (bestFix != null) {
                hasGpsLock = true
                applyBestLocation(bestFix)
            }

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                for (p in allProviders.take(3)) {
                    if (try { lm.isProviderEnabled(p) } catch (_: Throwable) { false }) {
                        try {
                            lm.getCurrentLocation(p, null, context.mainExecutor) { loc ->
                                if (loc != null) {
                                    hasGpsLock = true
                                    applyBestLocation(loc)
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                }
            }
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(loc: android.location.Location) {
                    hasGpsLock = true
                    applyBestLocation(loc)
                    if (loc.accuracy <= 35f) {
                        try { lm.removeUpdates(this) } catch (_: Throwable) {}
                    }
                }
            }
            activeLocationListener = listener
            for (p in allProviders.take(3)) {
                if (try { lm.isProviderEnabled(p) } catch (_: Throwable) { false }) {
                    try {
                        lm.requestLocationUpdates(p, 1500L, 5f, listener, android.os.Looper.getMainLooper())
                    } catch (_: Throwable) {}
                }
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try { lm.removeUpdates(listener) } catch (_: Throwable) {}
            }, 6000L)
        } catch (_: Throwable) {}
    }

    val locPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshLocation()
    }

    val pendingNavDest by viewModel.navDestRequest.collectAsState()
    LaunchedEffect(pendingNavDest) {
        if (pendingNavDest.isNotBlank()) {
            val target = pendingNavDest
            viewModel.navDestRequest.value = ""
            innerTab = 0
            destText = target
            routeResult = "מחשב מסלול וויז מובנה אל $target..."
            val res = withContext(Dispatchers.IO) {
                calculateSmartRoute(userLat, userLon, originText, target, arrivalTimeText, isWalking = false)
            }
            routeResult = res.summary
            navSteps = res.steps
            if (res.polyline.isNotEmpty()) {
                routePolyline = res.polyline
                destPin = res.end
                if (res.start != null && res.end != null) {
                    myLat = res.start.first
                    myLon = res.start.second
                }
                isLiveNav = true
                if (res.steps.isNotEmpty()) {
                    viewModel.voiceManager.speak(res.steps.first(), instantLocal = true)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val fineOk = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!fineOk) {
            locPermLauncher.launch(arrayOf(
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION
            ))
        }
        refreshLocation()
        kotlinx.coroutines.delay(1200L)
        if (!hasGpsLock || (gpsAccuracyMeters ?: 9999) > 350) {
            if (prefs.savedHomeLat != 0.0 && prefs.savedHomeLon != 0.0) {
                myLat = prefs.savedHomeLat
                myLon = prefs.savedHomeLon
                userLat = prefs.savedHomeLat
                userLon = prefs.savedHomeLon
                gpsAccuracyMeters = 35
                locationSourceLabel = "📍 מיקום שמור: ${prefs.savedHomeAddress}"
            } else if (!hasGpsLock) {
                scope.launch(Dispatchers.IO) {
                    try {
                        val body = mapHttpClient.newCall(Request.Builder().url("https://ipwho.is/").build()).execute().use { r ->
                            if (r.isSuccessful) r.body?.string().orEmpty() else ""
                        }
                        val obj = JSONObject(body)
                        if (obj.optBoolean("success", false)) {
                            val ipLat = obj.optDouble("latitude", Double.NaN)
                            val ipLon = obj.optDouble("longitude", Double.NaN)
                            val city = obj.optString("city", "")
                            if (!ipLat.isNaN() && !ipLon.isNaN() && !hasGpsLock) {
                                withContext(Dispatchers.Main) {
                                    myLat = ipLat
                                    myLon = ipLon
                                    userLat = ipLat
                                    userLon = ipLon
                                    gpsAccuracyMeters = 1500
                                    locationSourceLabel = "🌐 מיקום IP ($city) — לחץ לקביעת כתובת"
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        }
    }
    LaunchedEffect(isLiveNav, destPin, innerTab) {
        var lastRecalcMs = 0L
        var lastRecalcLat = 0.0
        var lastRecalcLon = 0.0
        while (isLiveNav || (destPin != null && (innerTab == 0 || innerTab == 1) && routePolyline.isNotEmpty())) {
            if (isLiveNav && followUser) {
                myLat = userLat
                myLon = userLon
            }
            val dp = destPin
            val isWalk = (innerTab == 1)
            val now = System.currentTimeMillis()
            val movedMeters = if (lastRecalcLat != 0.0) {
                val r = FloatArray(1)
                android.location.Location.distanceBetween(lastRecalcLat, lastRecalcLon, userLat, userLon, r)
                r[0]
            } else 999f
            val timeThreshold = if (isWalk) 15_000L else 25_000L
            val distThreshold = if (isWalk) 35f else 120f
            if (dp != null && (innerTab == 0 || innerTab == 1) && (now - lastRecalcMs >= timeThreshold || movedMeters >= distThreshold)) {
                lastRecalcMs = now
                lastRecalcLat = userLat
                lastRecalcLon = userLon
                val updated = withContext(Dispatchers.IO) {
                    calculateSmartRoute(
                        myLat = userLat,
                        myLon = userLon,
                        originQuery = "המיקום שלי",
                        destQuery = "${dp.first},${dp.second}",
                        desiredArrival = arrivalTimeText,
                        isWalking = isWalk
                    )
                }
                if (updated.polyline.size >= 2) {
                    if (isWalk) walkResult = updated.summary else routeResult = updated.summary
                    routePolyline = updated.polyline
                    if (updated.steps.isNotEmpty()) navSteps = updated.steps
                }
            }
            kotlinx.coroutines.delay(1500L)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("ניווט 3D, הליכה ואוטובוסים") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "חזרה")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        followUser = true
                        refreshLocation()
                        myLat = userLat
                        myLon = userLon
                        mapZoom = 18
                    }) {
                        Icon(Icons.Default.MyLocation, contentDescription = "מרכז למיקום שלי")
                    }
                }
            )
        }
    ) { innerPadding ->
        var isMapSheetOpen by remember { mutableStateOf(false) }
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding).background(Color(0xFF040914))) {
            NativeComposeMap(
                centerLat = myLat,
                centerLon = myLon,
                userLat = userLat,
                userLon = userLon,
                userBearing = userBearing,
                zoom = mapZoom,
                destPin = destPin,
                routePoints = routePolyline,
                liveNavBanner = navSteps.firstOrNull() ?: if (isLiveNav) "ניווט חי פעיל — עקוב אחר המסלול" else null,
                navEtaSummary = when {
                    innerTab == 0 && routePolyline.isNotEmpty() -> routeResult.lines().firstOrNull().orEmpty()
                    innerTab == 1 && routePolyline.isNotEmpty() -> walkResult.lines().firstOrNull().orEmpty()
                    else -> ""
                },
                is3dMode = is3dMode,
                isCarWazeTab = (innerTab == 0),
                isWalkingMode = (innerTab == 1 || innerTab == 2),
                isSatellite = isSatellite,
                speedKmh = speedKmh,
                followUser = followUser,
                hasRoute = routePolyline.size >= 2,
                onToggle3d = { is3dMode = !is3dMode },
                onToggleSatellite = { isSatellite = !isSatellite },
                onRecenter = {
                    followUser = true
                    myLat = userLat
                    myLon = userLon
                    mapZoom = 18
                },
                onFitRoute = {
                    if (routePolyline.size >= 2) {
                        followUser = false
                        val minLat = routePolyline.minOf { it.first }
                        val maxLat = routePolyline.maxOf { it.first }
                        val minLon = routePolyline.minOf { it.second }
                        val maxLon = routePolyline.maxOf { it.second }
                        myLat = (minLat + maxLat) / 2.0
                        myLon = (minLon + maxLon) / 2.0
                        val span = kotlin.math.max(maxLat - minLat, maxLon - minLon)
                        mapZoom = when {
                            span > 1.2 -> 9
                            span > 0.6 -> 10
                            span > 0.28 -> 11
                            span > 0.14 -> 12
                            span > 0.07 -> 13
                            span > 0.035 -> 14
                            span > 0.015 -> 15
                            span > 0.007 -> 16
                            else -> 17
                        }
                    }
                },
                onPan = { dLat, dLon ->
                    followUser = false
                    myLat = (myLat + dLat).coerceIn(-85.0, 85.0)
                    myLon = ((myLon + dLon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
                },
                onZoomChange = { dz -> mapZoom = (mapZoom + dz).coerceIn(4, 19) },
                modifier = Modifier.fillMaxSize()
            )

            // Bottom floating HUD: optional expandable search/controls sheet + floating Search Pill + floating 4-tab bar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isMapSheetOpen) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xEB0B1220)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(18.dp))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(340.dp)
                                .padding(12.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(locationSourceLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF00E5FF), modifier = Modifier.weight(1f))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilledTonalButton(
                                        onClick = {
                                            userLat = myLat
                                            userLon = myLon
                                            prefs.savedHomeLat = myLat
                                            prefs.savedHomeLon = myLon
                                            prefs.savedHomeAddress = "מרכז המפה"
                                            gpsAccuracyMeters = 5
                                            locationSourceLabel = "📍 מיקום מדויק נשמר במרכז המפה"
                                        },
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Text("שמור מרכז", style = MaterialTheme.typography.labelSmall)
                                    }
                                    FilledTonalButton(
                                        onClick = { showManualLocBar = !showManualLocBar },
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) {
                                        Text(if (showManualLocBar) "סגור מיקום" else "קבע מיקום", style = MaterialTheme.typography.labelSmall)
                                    }
                                    FilledTonalButton(
                                        onClick = { isMapSheetOpen = false },
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                                    ) {
                                        Text("מפה מלאה ▼", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }

                            if (showManualLocBar) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = manualLocText,
                                        onValueChange = { manualLocText = it },
                                        label = { Text("הכתובת שלי (עיר/רחוב)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(onClick = {
                                        val addr = manualLocText.trim()
                                        if (addr.isNotBlank()) {
                                            scope.launch(Dispatchers.IO) {
                                                val pt = geocodePlace(addr, userLat, userLon)
                                                withContext(Dispatchers.Main) {
                                                    if (pt != null) {
                                                        prefs.savedHomeAddress = addr
                                                        prefs.savedHomeLat = pt.first
                                                        prefs.savedHomeLon = pt.second
                                                        myLat = pt.first
                                                        myLon = pt.second
                                                        userLat = pt.first
                                                        userLon = pt.second
                                                        gpsAccuracyMeters = 25
                                                        locationSourceLabel = "📍 מיקום שמור: $addr"
                                                        showManualLocBar = false
                                                    } else {
                                                        locationSourceLabel = "⚠️ הכתובת '$addr' לא נמצאה"
                                                    }
                                                }
                                            }
                                        }
                                    }) { Text("שמור") }
                                }
                            }

                            when (innerTab) {
                                0 -> {
                                    OutlinedTextField(
                                        value = originText,
                                        onValueChange = { originText = it },
                                        label = { Text("מוצא (או 'המיקום שלי')") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = destText,
                                        onValueChange = { destText = it },
                                        label = { Text("יעד (כתובת, עסק או עיר)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = arrivalTimeText,
                                        onValueChange = { arrivalTimeText = it },
                                        label = { Text("שעת הגעה רצויה (אופציונלי, למשל 09:30)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        onClick = {
                                            if (destText.isNotBlank()) {
                                                routeResult = "מחשב מסלול וזמן הגעה חי..."
                                                scope.launch(Dispatchers.IO) {
                                                    val res = calculateSmartRoute(
                                                        myLat = userLat,
                                                        myLon = userLon,
                                                        originQuery = originText,
                                                        destQuery = destText,
                                                        desiredArrival = arrivalTimeText,
                                                        isWalking = false
                                                    )
                                                    withContext(Dispatchers.Main) {
                                                        if (arrivalTimeText.trim().matches(Regex("^\\d{1,2}:\\d{2}$")) && res.summary.contains("צא ב-")) {
                                                            val mDep = Regex("צא ב-(\\d{2}):(\\d{2})").find(res.summary)
                                                            if (mDep != null) {
                                                                val cDep = Calendar.getInstance().apply {
                                                                    set(Calendar.HOUR_OF_DAY, mDep.groupValues[1].toInt())
                                                                    set(Calendar.MINUTE, mDep.groupValues[2].toInt())
                                                                    set(Calendar.SECOND, 0)
                                                                }
                                                                viewModel.scheduleDepartureReminder(destText.trim(), cDep.timeInMillis)
                                                            }
                                                        }
                                                        routeResult = res.summary
                                                        routePolyline = res.polyline
                                                        navSteps = res.steps
                                                        if (res.polyline.isNotEmpty()) is3dMode = true
                                                        if (res.start != null && res.end != null) {
                                                            destPin = res.end
                                                            followUser = true
                                                            isLiveNav = true
                                                            myLat = userLat
                                                            myLon = userLon
                                                        }
                                                        isLiveNav = true
                                                        isMapSheetOpen = false
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("חשב מסלול וזמן יציאה") }

                                    if (destPin != null) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(
                                                onClick = { isLiveNav = !isLiveNav },
                                                modifier = Modifier.weight(1f)
                                            ) { Text(if (isLiveNav) "עצור ניווט חי" else "התחל ניווט חי") }
                                            FilledTonalButton(
                                                onClick = {
                                                    val dp = destPin!!
                                                    val wazeUri = android.net.Uri.parse("waze://?ll=${dp.first},${dp.second}&navigate=yes")
                                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, wazeUri).apply {
                                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    try { context.startActivity(intent) } catch (_: Throwable) {
                                                        val web = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://waze.com/ul?ll=${dp.first},${dp.second}&navigate=yes")).apply {
                                                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        }
                                                        try { context.startActivity(web) } catch (_: Throwable) {}
                                                    }
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("פתח ב-Waze") }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            listOf("משטרה" to "דיווח משטרה בהמשך הדרך", "סכנה" to "דיווח סכנה על הכביש", "פקק" to "דיווח עומס תנועה").forEach { (label, spoken) ->
                                                FilledTonalButton(
                                                    onClick = {
                                                        routeResult = "📡 $spoken נשמר במסלול\n" + routeResult
                                                        viewModel.voiceManager.speak(spoken, instantLocal = true)
                                                    },
                                                    modifier = Modifier.weight(1f).height(30.dp),
                                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                                ) { Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFB300), maxLines = 1) }
                                            }
                                        }
                                    }
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                    ) {
                                        Text(routeResult, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                1 -> {
                                    OutlinedTextField(
                                        value = walkOriginText,
                                        onValueChange = { walkOriginText = it },
                                        label = { Text("מוצא להליכה") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = walkDestText,
                                        onValueChange = { walkDestText = it },
                                        label = { Text("יעד להליכה") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        onClick = {
                                            if (walkDestText.isNotBlank()) {
                                                walkResult = "מחשב מסלול הליכה צעד-אחר-צעד..."
                                                scope.launch(Dispatchers.IO) {
                                                    val res = calculateSmartRoute(
                                                        myLat = userLat,
                                                        myLon = userLon,
                                                        originQuery = walkOriginText,
                                                        destQuery = walkDestText,
                                                        desiredArrival = "",
                                                        isWalking = true
                                                    )
                                                    withContext(Dispatchers.Main) {
                                                        walkResult = res.summary
                                                        routePolyline = res.polyline
                                                        navSteps = res.steps
                                                        if (res.start != null && res.end != null) {
                                                            destPin = res.end
                                                            myLat = res.start.first
                                                            myLon = res.start.second
                                                        }
                                                        isMapSheetOpen = false
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("חשב מסלול הליכה (מפה מלאה)") }

                                    if (destPin != null) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            FilledTonalButton(
                                                onClick = { isLiveNav = !isLiveNav; isMapSheetOpen = false },
                                                modifier = Modifier.weight(1f)
                                            ) { Text(if (isLiveNav) "עצור ניווט הליכה" else "התחל ניווט הליכה חי") }
                                            FilledTonalButton(
                                                onClick = {
                                                    val dp = destPin!!
                                                    val wazeUri = android.net.Uri.parse("waze://?ll=${dp.first},${dp.second}&navigate=yes")
                                                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, wazeUri).apply {
                                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    try { context.startActivity(intent) } catch (_: Throwable) {}
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) { Text("פתח ב-Waze") }
                                        }
                                    }
                                    Card(
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                    ) {
                                        Text(walkResult, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                2 -> {
                                    var nearbyAllStops by remember { mutableStateOf<List<BusStopCandidate>>(emptyList()) }
                                    var nearbyLoading by remember { mutableStateOf(false) }
                                    var selectedNearbyStop by remember { mutableStateOf<BusStopCandidate?>(null) }
                                    Button(
                                        onClick = {
                                            nearbyLoading = true
                                            busResult = "מאתר את התחנות הפיזיות הכי קרובות אליך..."
                                            scope.launch(Dispatchers.IO) {
                                                val list = fetchPhysicalNearbyStops(userLat, userLon)
                                                withContext(Dispatchers.Main) {
                                                    nearbyLoading = false
                                                    nearbyAllStops = list
                                                    val gpsInfo = String.format(Locale.US, "%.5f, %.5f (±%d מ')", userLat, userLon, gpsAccuracyMeters ?: 0)
                                                    busResult = if (list.isEmpty()) "לא נמצאו תחנות ברדיוס קרוב ($gpsInfo). בדוק מיקום או שמור מרכז במפה." else "מיקום שנבדק: $gpsInfo\nבחר תחנה כדי לראות את כל הקווים המגיעים בזמן אמת:"
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (nearbyLoading) "מאתר תחנות..." else "📍 תחנות קרובות אליך (כמו אוטובוס קרוב)") }
                                    if (nearbyAllStops.isNotEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            nearbyAllStops.forEachIndexed { idx, st ->
                                                FilledTonalButton(
                                                    onClick = {
                                                        selectedNearbyStop = st
                                                        busResult = "טוען את כל הקווים בזמן אמת בתחנה ${st.stopName} (מס' ${st.stopCode})..."
                                                        scope.launch(Dispatchers.IO) {
                                                            val liveTxt = fetchAllLiveBusesAtStop(st)
                                                            withContext(Dispatchers.Main) {
                                                                busResult = liveTxt
                                                                destPin = st.lat to st.lon
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("${idx + 1}. ${st.stopName} • תחנה ${st.stopCode} (${st.distMeters} מ')", maxLines = 2) }
                                            }
                                        }
                                    }
                                    OutlinedTextField(
                                        value = busLineText,
                                        onValueChange = { busLineText = it },
                                        label = { Text("קו + מאיפה לאיפה (למשל: 402 בני ברק ירושלים)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        onClick = {
                                            if (busLineText.isNotBlank()) {
                                                busResult = "מחפש כיווני נסיעה ותחנות קרובות לקו ${busLineText.trim()}..."
                                                busDirections = emptyList()
                                                busNearbyStops = emptyList()
                                                selectedBusDir = null
                                                scope.launch(Dispatchers.IO) {
                                                    val dirs = fetchBusLineDirections(busLineText.trim())
                                                    withContext(Dispatchers.Main) {
                                                        busDirections = dirs
                                                        if (dirs.isEmpty()) {
                                                            busResult = "לא נמצא קו תואם. נסה לכתוב: מספר קו + עיר יעד (למשל '402 ירושלים')."
                                                        } else if (dirs.size == 1) {
                                                            selectedBusDir = dirs.first()
                                                            busResult = "מאתר תחנות קרובות למיקומך עבור ${dirs.first().directionLabel}..."
                                                            scope.launch(Dispatchers.IO) {
                                                                val stops = fetchClosestStopsForLineDirection(
                                                                    lat = userLat,
                                                                    lon = userLon,
                                                                    option = dirs.first()
                                                                )
                                                                withContext(Dispatchers.Main) {
                                                                    busNearbyStops = stops
                                                                    busResult = if (stops.isEmpty()) "לא נמצאו תחנות קרובות בקו זה." else "בחר תחנה קרובה כדי לראות 3 אוטובוסים הבאים ומסלול הליכה:"
                                                                }
                                                            }
                                                        } else {
                                                            busResult = "בחר כיוון נסיעה:"
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("חפש תחנות קרובות") }

                                    if (busDirections.size > 1) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            busDirections.forEach { dir ->
                                                FilledTonalButton(
                                                    onClick = {
                                                        selectedBusDir = dir
                                                        busNearbyStops = emptyList()
                                                        busResult = "מאתר תחנות קרובות עבור ${dir.directionLabel}..."
                                                        scope.launch(Dispatchers.IO) {
                                                            val stops = fetchClosestStopsForLineDirection(
                                                                lat = userLat,
                                                                lon = userLon,
                                                                option = dir
                                                            )
                                                            withContext(Dispatchers.Main) {
                                                                busNearbyStops = stops
                                                                busResult = if (stops.isEmpty()) "כיוון זה לא עובר ליד המיקום הנוכחי שלך (נסה כיוון אחר ברשימה)." else "בחר תחנה כדי לראות 3 אוטובוסים הבאים ומסלול הליכה לתחנה:"
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("${dir.directionLabel} (${dir.agency})", maxLines = 2) }
                                            }
                                        }
                                    }

                                    var selectedWalkStop by remember { mutableStateOf<BusStopCandidate?>(null) }
                                    if (busNearbyStops.isNotEmpty() && selectedBusDir != null) {
                                        val dir = selectedBusDir!!
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                "3 תחנות האסיפה הקרובות ביותר בקו ${busLineText.trim()}:",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color(0xFF00E5FF)
                                            )
                                            busNearbyStops.take(3).forEachIndexed { idx, st ->
                                                FilledTonalButton(
                                                    onClick = {
                                                        selectedWalkStop = st
                                                        busResult = "בודק זמני קו ${busLineText.trim()} בתחנה ${st.stopName} (מס' ${st.stopCode})..."
                                                        scope.launch(Dispatchers.IO) {
                                                            val busTxt = fetchNext3BusesAtSpecificStop(
                                                                line = busLineText.trim(),
                                                                option = dir,
                                                                stop = st
                                                            )
                                                            withContext(Dispatchers.Main) {
                                                                busResult = busTxt
                                                                destPin = st.lat to st.lon
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("${idx + 1}. ${st.stopName} • מס' תחנה: ${st.stopCode.ifBlank { st.stopId.toString() }} (${st.distMeters} מ')", maxLines = 2) }
                                            }
                                        }
                                    }
                                    if (busResult.isNotBlank()) {
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(busResult, style = MaterialTheme.typography.bodySmall)
                                                val walkTarget = selectedWalkStop
                                                if (walkTarget != null) {
                                                    Button(
                                                        onClick = {
                                                            scope.launch(Dispatchers.IO) {
                                                                val walkRes = calculateSmartRoute(
                                                                    myLat = userLat,
                                                                    myLon = userLon,
                                                                    originQuery = "המיקום שלי",
                                                                    destQuery = "${walkTarget.lat},${walkTarget.lon}",
                                                                    desiredArrival = "",
                                                                    isWalking = true
                                                                )
                                                                withContext(Dispatchers.Main) {
                                                                    destPin = walkTarget.lat to walkTarget.lon
                                                                    if (walkRes.polyline.isNotEmpty()) {
                                                                        routePolyline = walkRes.polyline
                                                                        navSteps = listOf("הליכה לתחנה ${walkTarget.stopName} (מס' ${walkTarget.stopCode}, ${walkTarget.distMeters} מ')") + walkRes.steps
                                                                        walkResult = walkRes.summary
                                                                    }
                                                                    followUser = true
                                                                    myLat = userLat
                                                                    myLon = userLon
                                                                    mapZoom = 17
                                                                    isMapSheetOpen = false
                                                                }
                                                            }
                                                        },
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) { Text("מפת הליכה לתחנה ${walkTarget.stopName} 🚶") }
                                                }
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    Button(
                                        onClick = {
                                            foodLoading = true
                                            foodStatus = "מחפש מקומות אוכל וכשרות ברדיוס 2 ק״מ..."
                                            scope.launch(Dispatchers.IO) {
                                                val found = fetchNearbyFoodSpots(userLat, userLon)
                                                withContext(Dispatchers.Main) {
                                                    foodSpots = found
                                                    foodLoading = false
                                                    foodStatus = if (found.isEmpty()) "לא נמצאו מקומות אוכל ברדיוס 2 ק״מ." else "נמצאו ${found.size} מקומות — בחר יעד לניווט על המפה:"
                                                }
                                            }
                                        },
                                        enabled = !foodLoading,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (foodLoading) "סורק מקומות..." else "חפש אוכל קרוב וכשרות סביבי") }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        listOf("הכל", "חלבי", "בשרי", "כשר").forEach { cat ->
                                            FilterChip(
                                                selected = foodFilter == cat,
                                                onClick = { foodFilter = cat },
                                                label = { Text(cat, maxLines = 1) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    Text(foodStatus, style = MaterialTheme.typography.bodySmall, color = Color(0xFF00E5FF))
                                    if (foodBusResult.isNotBlank()) {
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = Color(0xFF0D2038))
                                        ) {
                                            Text(foodBusResult, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, color = Color.White)
                                        }
                                    }
                                    val filteredFood = foodSpots.filter {
                                        foodFilter == "הכל" ||
                                            (foodFilter == "חלבי" && it.dairyMeat.contains("חלבי")) ||
                                            (foodFilter == "בשרי" && it.dairyMeat.contains("בשרי")) ||
                                            (foodFilter == "כשר" && it.kashrut.contains("כשר"))
                                    }
                                    filteredFood.forEach { spot ->
                                        Card(
                                            shape = RoundedCornerShape(12.dp),
                                            colors = CardDefaults.cardColors(containerColor = Color(0xFF101D33)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("${spot.name} (${spot.distanceMeters} מ׳)", style = MaterialTheme.typography.titleSmall, color = Color.White)
                                                Text("${spot.dairyMeat} • ${spot.kashrut}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF00E676))
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                    FilledTonalButton(
                                                        onClick = {
                                                            innerTab = 0
                                                            is3dMode = true
                                                            destText = spot.name
                                                            scope.launch(Dispatchers.IO) {
                                                                val res = calculateSmartRoute(userLat, userLon, "המיקום שלי", "${spot.lat},${spot.lon}", "", isWalking = false)
                                                                withContext(Dispatchers.Main) {
                                                                    routeResult = res.summary
                                                                    routePolyline = res.polyline
                                                                    navSteps = res.steps
                                                                    destPin = spot.lat to spot.lon
                                                                    myLat = userLat
                                                                    myLon = userLon
                                                                    isLiveNav = true
                                                                    isMapSheetOpen = false
                                                                }
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                                    ) { Text("וייז", maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                                                    FilledTonalButton(
                                                        onClick = {
                                                            innerTab = 1
                                                            walkDestText = spot.name
                                                            scope.launch(Dispatchers.IO) {
                                                                val res = calculateSmartRoute(userLat, userLon, "המיקום שלי", "${spot.lat},${spot.lon}", "", isWalking = true)
                                                                withContext(Dispatchers.Main) {
                                                                    walkResult = res.summary
                                                                    routePolyline = res.polyline
                                                                    navSteps = res.steps
                                                                    destPin = spot.lat to spot.lon
                                                                    myLat = userLat
                                                                    myLon = userLon
                                                                    isMapSheetOpen = false
                                                                }
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                                    ) { Text("הליכה", maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                                                    FilledTonalButton(
                                                        onClick = {
                                                            destPin = spot.lat to spot.lon
                                                            myLat = spot.lat
                                                            myLon = spot.lon
                                                            foodBusResult = "מאתר 3 אוטובוסים אל ${spot.name}..."
                                                            scope.launch(Dispatchers.IO) {
                                                                val info = fetchBusToFoodSpot(userLat, userLon, spot.lat, spot.lon, spot.name)
                                                                withContext(Dispatchers.Main) { foodBusResult = info }
                                                            }
                                                        },
                                                        modifier = Modifier.weight(1f),
                                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                                    ) { Text("אוטובוס", maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Floating Waze-style Destination / Search Pill on the Full-Screen Map
                val pillPrompt = when (innerTab) {
                    0 -> if (destText.isNotBlank()) "יעד: $destText (לחץ לשינוי)" else "לאן? (הזן יעד או לחץ לחיפוש)"
                    1 -> if (walkDestText.isNotBlank()) "הליכה אל: $walkDestText" else "לאן הולכים? (הזן יעד להליכה)"
                    2 -> if (busLineText.isNotBlank()) "קו $busLineText — לחץ לתחנות וזמנים" else "איזה קו או תחנה? (חפש אוטובוס)"
                    else -> "אוכל קרוב וכשרות ($foodFilter) — לחץ לחיפוש"
                }
                androidx.compose.material3.Surface(
                    color = Color(0xEB111A2B),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color(0x664FC3F7), RoundedCornerShape(20.dp))
                        .clickable { isMapSheetOpen = !isMapSheetOpen }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = pillPrompt,
                            color = Color(0xFFE2E8F0),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Default.Search,
                            contentDescription = "חפש",
                            tint = Color(0xFF00E5FF)
                        )
                    }
                }

                // Floating Compact 4-Tab Switcher Bar
                androidx.compose.material3.Surface(
                    color = Color(0xEB0B1220),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(22.dp))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val tabs = listOf(
                            Triple(0, "וייז", Icons.Default.DirectionsCar),
                            Triple(1, "הליכה", Icons.Default.DirectionsWalk),
                            Triple(2, "אוטובוס", Icons.Default.DirectionsBus),
                            Triple(3, "אוכל קרוב", Icons.Default.Restaurant)
                        )
                        tabs.forEach { (idx, label, icon) ->
                            val selected = (innerTab == idx)
                            val tint = if (selected) (if (idx == 0) Color(0xFFFFB300) else Color(0xFF00E5FF)) else Color(0xFF94A3B8)
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(
                                        if (selected) tint.copy(alpha = 0.14f) else Color.Transparent,
                                        RoundedCornerShape(16.dp)
                                    )
                                    .clickable {
                                        innerTab = idx
                                        is3dMode = true
                                        isMapSheetOpen = (idx == 2 || idx == 3) && (
                                            (idx == 2 && busNearbyStops.isEmpty() && busResult.isBlank()) ||
                                                (idx == 3 && foodSpots.isEmpty())
                                            )
                                    }
                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(label, color = tint, style = MaterialTheme.typography.labelSmall, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

private val mapHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
}

private val busHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
}

private val tileBitmapCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(64)

private fun estimateZoom(a: Pair<Double, Double>, b: Pair<Double, Double>): Int {
    val dLat = kotlin.math.abs(a.first - b.first)
    val dLon = kotlin.math.abs(a.second - b.second)
    val span = kotlin.math.max(dLat, dLon)
    return when {
        span > 1.2 -> 9
        span > 0.4 -> 11
        span > 0.15 -> 12
        span > 0.05 -> 13
        span > 0.015 -> 14
        else -> 15
    }
}

@Composable
private fun NativeComposeMap(
    centerLat: Double,
    centerLon: Double,
    userLat: Double,
    userLon: Double,
    userBearing: Float = 0f,
    zoom: Int,
    destPin: Pair<Double, Double>?,
    routePoints: List<Pair<Double, Double>>,
    liveNavBanner: String? = null,
    navEtaSummary: String = "",
    is3dMode: Boolean,
    isCarWazeTab: Boolean = true,
    isWalkingMode: Boolean = false,
    isSatellite: Boolean,
    speedKmh: Int = 0,
    followUser: Boolean = true,
    hasRoute: Boolean = false,
    onToggle3d: () -> Unit,
    onToggleSatellite: () -> Unit,
    onRecenter: () -> Unit = {},
    onFitRoute: () -> Unit = {},
    onPan: (Double, Double) -> Unit,
    onZoomChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var tilesMap by remember { mutableStateOf<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap()) }
    var mapStatus by remember { mutableStateOf("טוען מפה...") }

    val inf = rememberInfiniteTransition(label = "radar")
    val radarPulse by inf.animateFloat(
        initialValue = 0.2f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "radarPulse"
    )

    fun lon2x(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)
    fun lat2y(lat: Double, z: Int): Double {
        val rad = Math.toRadians(lat)
        return (1.0 - kotlin.math.ln(kotlin.math.tan(rad) + 1.0 / kotlin.math.cos(rad)) / Math.PI) / 2.0 * (1 shl z)
    }

    val isTacticalWaze = isCarWazeTab && routePoints.isNotEmpty() && !isSatellite
    val layerTag = when {
        isSatellite -> "sat"
        isTacticalWaze -> "tactical"
        else -> "wazeday"
    }
    LaunchedEffect(centerLat, centerLon, zoom, isSatellite, isTacticalWaze) {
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
                    val key = "$layerTag/$zoom/$tx/$ty"
                    val cached = tileBitmapCache.get(key)
                    if (cached != null) {
                        if (!tilesMap.containsKey(key)) {
                            withContext(Dispatchers.Main) { tilesMap = tilesMap + (key to cached) }
                        }
                        continue
                    }
                    jobs.add(async {
                        val urls = when {
                            isSatellite -> listOf(
                                "https://mt1.google.com/vt/lyrs=y&hl=iw&scale=2&x=$tx&y=$ty&z=$zoom",
                                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$zoom/$ty/$tx",
                                "https://mt1.google.com/vt/lyrs=s&hl=iw&scale=2&x=$tx&y=$ty&z=$zoom"
                            )
                            isTacticalWaze -> listOf(
                                "https://mt1.google.com/vt/lyrs=m&hl=iw&scale=2&x=$tx&y=$ty&z=$zoom",
                                "https://tile.openstreetmap.org/$zoom/$tx/$ty.png"
                            )
                            else -> listOf(
                                "https://mt1.google.com/vt/lyrs=m&hl=iw&scale=2&x=$tx&y=$ty&z=$zoom",
                                "https://a.basemaps.cartocdn.com/rastertiles/voyager/$zoom/$tx/$ty.png",
                                "https://tile.openstreetmap.org/$zoom/$tx/$ty.png"
                            )
                        }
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

    val cyan = Color(0xFF00E5FF)
    val tacGold = Color(0xFFFFB300)
    val accentColor = if (isTacticalWaze) tacGold else cyan
    Box(
        modifier = modifier
            .clipToBounds()
            .background(if (isTacticalWaze) Color(0xFF14181E) else Color(0xFFEDEBE6))
            .border(1.dp, if (isTacticalWaze) tacGold.copy(alpha = 0.55f) else Color(0xFFB0BEC5))
            .pointerInput(zoom) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val scale = 360.0 / (256.0 * (1 shl zoom))
                    onPan(dragAmount.y * scale * 0.85, -dragAmount.x * scale)
                }
            }
    ) {
        val cyberDarkFilter = remember {
            ColorFilter.colorMatrix(
                ColorMatrix(
                    floatArrayOf(
                        -0.82f, 0f, 0f, 0f, 228f,
                        0f, -0.82f, 0f, 0f, 232f,
                        0f, 0f, -0.80f, 0f, 238f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationX = if (is3dMode) 34f else 0f
                    scaleX = if (is3dMode) 1.18f else 1.0f
                    scaleY = if (is3dMode) 1.18f else 1.0f
                    cameraDistance = 16f * density
                }
        ) {
            val currentTiles = tilesMap
            val w = size.width
            val h = size.height
            val cx = lon2x(centerLon, zoom)
            val cy = lat2y(centerLat, zoom)
            val tileSize = 256f * density
            val ox = w / 2f - (cx * tileSize).toFloat()
            val oy = h / 2f - (cy * tileSize).toFloat()
            val maxN = 1 shl zoom

            val gridColor = if (isTacticalWaze) Color(0xFF232A34) else Color(0xFFDCD9D0)
            var gx = 0f
            while (gx < w) { drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), 1f); gx += 52f }
            var gy = 0f
            while (gy < h) { drawLine(gridColor, Offset(0f, gy), Offset(w, gy), 1f); gy += 52f }

            val minTx = kotlin.math.floor((-ox) / tileSize).toInt()
            val maxTx = kotlin.math.floor((w - ox) / tileSize).toInt()
            val minTy = kotlin.math.floor((-oy) / tileSize).toInt()
            val maxTy = kotlin.math.floor((h - oy) / tileSize).toInt()

            for (tx in minTx..maxTx) {
                for (ty in minTy..maxTy) {
                    if (ty < 0 || ty >= maxN) continue
                    val wx = ((tx % maxN) + maxN) % maxN
                    val k = "$layerTag/$zoom/$wx/$ty"
                    val img = currentTiles[k] ?: tileBitmapCache.get(k) ?: continue
                    val px = (tx * tileSize + ox).toInt()
                    val py = (ty * tileSize + oy).toInt()
                    drawImage(
                        image = img,
                        dstOffset = IntOffset(px, py),
                        dstSize = IntSize(tileSize.toInt() + 1, tileSize.toInt() + 1), filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        colorFilter = if (isTacticalWaze) cyberDarkFilter else null
                    )
                }
            }

            // Draw 3D glowing route polyline with drop shadow
            if (routePoints.size >= 2) {
                val shadowPath = Path()
                val path = Path()
                routePoints.forEachIndexed { idx, (plat, plon) ->
                    val rx = (lon2x(plon, zoom) * tileSize + ox).toFloat()
                    val ry = (lat2y(plat, zoom) * tileSize + oy).toFloat()
                    if (idx == 0) {
                        shadowPath.moveTo(rx, ry + 10f)
                        path.moveTo(rx, ry)
                    } else {
                        shadowPath.lineTo(rx, ry + 10f)
                        path.lineTo(rx, ry)
                    }
                }
                if (isTacticalWaze) {
                    drawPath(shadowPath, Color(0x55FFB300), style = Stroke(width = 24f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, Color(0xFFFFB300), style = Stroke(width = 13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, Color(0xFFFFECB3), style = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                } else {
                    drawPath(shadowPath, Color(0x44000000), style = Stroke(width = 18f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, Color(0xFF0D47A1), style = Stroke(width = 16f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, Color(0xFF2979FF), style = Stroke(width = 10f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }

            // Draw 3D destination beacon pin
            if (destPin != null) {
                val dx = (lon2x(destPin.second, zoom) * tileSize + ox).toFloat()
                val dy = (lat2y(destPin.first, zoom) * tileSize + oy).toFloat()
                drawLine(
                    brush = Brush.verticalGradient(listOf(Color.Transparent, Color(0xFFFFB300)), startY = dy - 75f, endY = dy),
                    start = Offset(dx, dy - 75f),
                    end = Offset(dx, dy),
                    strokeWidth = 5f
                )
                drawCircle(Color(0xFFFFB300).copy(alpha = 0.35f), radius = 26f, center = Offset(dx, dy))
                drawCircle(Color(0xFFFFB300), radius = 12f, center = Offset(dx, dy))
                drawCircle(Color.White, radius = 5f, center = Offset(dx, dy))
            }

            // Draw user 3D pulsing radar beacon (or Waze 3D car arrow when driving with route)
            val ux = (lon2x(userLon, zoom) * tileSize + ox).toFloat()
            val uy = (lat2y(userLat, zoom) * tileSize + oy).toFloat()
            drawCircle(cyan.copy(alpha = (1f - radarPulse) * 0.7f), radius = 14f + 30f * radarPulse, center = Offset(ux, uy), style = Stroke(width = 3.5f))
            if (routePoints.isNotEmpty()) {
                if (isTacticalWaze) {
                    drawCircle(tacGold.copy(alpha = 0.25f), radius = 26f, center = Offset(ux, uy))
                }
                val rad = Math.toRadians(userBearing.toDouble())
                val cosA = kotlin.math.cos(rad).toFloat()
                val sinA = kotlin.math.sin(rad).toFloat()
                fun rotPt(px: Float, py: Float): Offset = Offset(ux + px * cosA - py * sinA, uy + px * sinA + py * cosA)
                val p0 = rotPt(0f, -22f)
                val p1 = rotPt(16f, 14f)
                val p2 = rotPt(0f, 6f)
                val p3 = rotPt(-16f, 14f)
                val arrow = Path().apply {
                    moveTo(p0.x, p0.y)
                    lineTo(p1.x, p1.y)
                    lineTo(p2.x, p2.y)
                    lineTo(p3.x, p3.y)
                    close()
                }
                drawPath(arrow, if (isTacticalWaze) tacGold else Color(0xFF00E5FF))
                drawPath(arrow, if (isTacticalWaze) Color(0xFFFFF8E1) else Color.White, style = Stroke(width = 3f))
            }
            if (isTacticalWaze) {
                val bLen = 22f
                val bCol = tacGold.copy(alpha = 0.75f)
                drawLine(bCol, Offset(8f, 8f), Offset(8f + bLen, 8f), 2.5f)
                drawLine(bCol, Offset(8f, 8f), Offset(8f, 8f + bLen), 2.5f)
                drawLine(bCol, Offset(w - 8f, 8f), Offset(w - 8f - bLen, 8f), 2.5f)
                drawLine(bCol, Offset(w - 8f, 8f), Offset(w - 8f, 8f + bLen), 2.5f)
                drawLine(bCol, Offset(8f, h - 8f), Offset(8f + bLen, h - 8f), 2.5f)
                drawLine(bCol, Offset(8f, h - 8f), Offset(8f, h - 8f - bLen), 2.5f)
                drawLine(bCol, Offset(w - 8f, h - 8f), Offset(w - 8f - bLen, h - 8f), 2.5f)
                drawLine(bCol, Offset(w - 8f, h - 8f), Offset(w - 8f, h - 8f - bLen), 2.5f)
            } else {
                drawCircle(Color(0xFF0066FF).copy(alpha = 0.35f), radius = 16f, center = Offset(ux, uy))
                drawCircle(Color(0xFF00E5FF), radius = 10f, center = Offset(ux, uy))
                drawCircle(Color.White, radius = 4.5f, center = Offset(ux, uy))
            }
        }



        // Live Turn-by-Turn Waze-Style Top Instruction Bar
        if (!liveNavBanner.isNullOrBlank()) {
            androidx.compose.material3.Surface(
                color = if (isTacticalWaze) Color(0xEB10141A) else Color(0xF0182635),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp, start = 10.dp, end = 10.dp)
                    .border(1.5.dp, accentColor, RoundedCornerShape(14.dp))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Navigation, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(20.dp))
                    Text(
                        text = liveNavBanner,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Waze-Style Circular Speedometer (hidden in Walking mode)
        if (!isWalkingMode) {
            androidx.compose.material3.Surface(
                color = if (isTacticalWaze) Color(0xEB10141A) else Color(0xE6101B2D),
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 126.dp)
                    .size(56.dp)
                    .border(2.dp, accentColor, CircleShape)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "$speedKmh",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "קמ״ש",
                        color = Color(0xFF90CAF9),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }

        if (navEtaSummary.isNotBlank()) {
            androidx.compose.material3.Surface(
                color = Color(0xEB10141A),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 126.dp)
                    .border(1.dp, tacGold.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            ) {
                Text(
                    text = navEtaSummary.take(42),
                    color = Color(0xFFFFECB3),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // Top-right HUD badge
        androidx.compose.material3.Surface(
            color = Color(0xCC060E1F),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).border(1.dp, cyan.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
        ) {
            Text(
                text = if (mapStatus.isNotBlank()) mapStatus else "${if (is3dMode) "GOD'S EYE 3D" else "2D GRID"} | Z$zoom",
                color = cyan,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        // Bottom-start 3D / Satellite / Recenter / Route Overview / zoom controls
        Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 126.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (!followUser) {
                FilledTonalButton(
                    onClick = onRecenter,
                    modifier = Modifier.height(30.dp).width(68.dp),
                    contentPadding = PaddingValues(0.dp)
                ) { Text("מרכז עליי", style = MaterialTheme.typography.labelSmall) }
            }
            if (hasRoute) {
                FilledTonalButton(
                    onClick = onFitRoute,
                    modifier = Modifier.height(30.dp).width(68.dp),
                    contentPadding = PaddingValues(0.dp)
                ) { Text("כל המסלול", style = MaterialTheme.typography.labelSmall) }
            }
            FilledTonalButton(
                onClick = onToggleSatellite,
                modifier = Modifier.height(30.dp).width(54.dp),
                contentPadding = PaddingValues(0.dp)
            ) { Text(if (isSatellite) "סייבר" else "לוויין", style = MaterialTheme.typography.labelSmall) }
            FilledTonalButton(
                onClick = onToggle3d,
                modifier = Modifier.height(30.dp).width(54.dp),
                contentPadding = PaddingValues(0.dp)
            ) { Text(if (is3dMode) "2D" else "3D", style = MaterialTheme.typography.labelSmall) }
            FilledTonalButton(
                onClick = { onZoomChange(1) },
                modifier = Modifier.height(32.dp).width(48.dp),
                contentPadding = PaddingValues(0.dp)
            ) { Text("+") }
            FilledTonalButton(
                onClick = { onZoomChange(-1) },
                modifier = Modifier.height(32.dp).width(48.dp),
                contentPadding = PaddingValues(0.dp)
            ) { Text("-") }
        }
    }
}

private fun geocodePlace(query: String, nearLat: Double = 31.7683, nearLon: Double = 35.2137): Pair<Double, Double>? {
    val clean = query.trim().replace(Regex("\\s+"), " ")
    if (clean.isBlank()) return null

    fun tryNominatim(q: String): Pair<Double, Double>? {
        val urls = listOf(
            "https://nominatim.openstreetmap.org/search?q=${URLEncoder.encode(q, "UTF-8")}&countrycodes=il&accept-language=he&format=json&limit=1",
            "https://nominatim.openstreetmap.org/search?q=${URLEncoder.encode(q, "UTF-8")}&format=json&limit=1"
        )
        for (u in urls) {
            try {
                val req = Request.Builder().url(u).header("User-Agent", "JarvisAndroidAssistant/1.0").build()
                val body = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                val arr = JSONArray(body)
                if (arr.length() > 0) {
                    val o = arr.getJSONObject(0)
                    return o.getDouble("lat") to o.getDouble("lon")
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    fun tryPhoton(q: String): Pair<Double, Double>? {
        return try {
            val u = "https://photon.komoot.io/api/?q=${URLEncoder.encode(q, "UTF-8")}&lat=$nearLat&lon=$nearLon&limit=1"
            val req = Request.Builder().url(u).header("User-Agent", "JarvisAndroidAssistant/1.0").build()
            val body = mapHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            val coords = JSONObject(body).optJSONArray("features")?.optJSONObject(0)?.optJSONObject("geometry")?.optJSONArray("coordinates")
            if (coords != null && coords.length() >= 2) coords.getDouble(1) to coords.getDouble(0) else null
        } catch (_: Throwable) { null }
    }

    tryNominatim(clean)?.let { return it }
    tryPhoton(clean)?.let { return it }
    tryPhoton("$clean ישראל")?.let { return it }
    val parts = clean.split(" ")
    if (parts.size >= 3) {
        val lastTwo = "${parts[parts.size - 2]} ${parts.last()}"
        tryPhoton(lastTwo)?.let { return it }
        tryNominatim("$lastTwo ישראל")?.let { return it }
    }
    return null
}

private fun translateStep(type: String, modifier: String, street: String, distM: Int): String {
    val action = when (type) {
        "depart" -> "צא לדרך"
        "arrive" -> "הגעת ליעד"
        "roundabout", "rotary" -> "בכיכר צא"
        else -> when {
            modifier.contains("left") -> "פנה שמאלה"
            modifier.contains("right") -> "פנה ימינה"
            modifier.contains("uturn") -> "בצע פניית פרסה"
            else -> "המשך ישר"
        }
    }
    val st = if (street.isNotBlank()) " ל-$street" else ""
    val d = if (distM > 0 && type != "arrive") " (${distM} מ')" else ""
    return "• $action$st$d"
}

private suspend fun calculateSmartRoute(
    myLat: Double,
    myLon: Double,
    originQuery: String,
    destQuery: String,
    desiredArrival: String,
    isWalking: Boolean
): RouteOutput = coroutineScope {
    val startDef = if (originQuery.isBlank() || originQuery.contains("המיקום שלי")) {
        async(Dispatchers.IO) { myLat to myLon }
    } else {
        async(Dispatchers.IO) { geocodePlace(originQuery, myLat, myLon) ?: (myLat to myLon) }
    }
    val endDef = async(Dispatchers.IO) { geocodePlace(destQuery, myLat, myLon) }
    val start = startDef.await()
    val end = endDef.await()
    if (end == null) {
        return@coroutineScope RouteOutput("לא הצלחתי לאתר את הכתובת '$destQuery'. נסה להוסיף שם עיר.", start, null, emptyList())
    }
    val profile = if (isWalking) "foot" else "driving"
    try {
        val urls = if (isWalking) {
            listOf(
                "https://routing.openstreetmap.de/routed-foot/route/v1/foot/${start.second},${start.first};${end.second},${end.first}?overview=full&geometries=geojson&steps=true",
                "https://router.project-osrm.org/route/v1/foot/${start.second},${start.first};${end.second},${end.first}?overview=full&geometries=geojson&steps=true"
            )
        } else {
            listOf(
                "https://router.project-osrm.org/route/v1/$profile/${start.second},${start.first};${end.second},${end.first}?overview=full&geometries=geojson&steps=true"
            )
        }
        var route: JSONObject? = null
        for (u in urls) {
            val b = try {
                mapHttpClient.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            if (b.isNotBlank()) {
                val r0 = try { JSONObject(b).optJSONArray("routes")?.optJSONObject(0) } catch (_: Throwable) { null }
                if (r0 != null) { route = r0; break }
            }
        }
        if (route != null) {
            val coords = route.optJSONObject("geometry")?.optJSONArray("coordinates")
            val poly = mutableListOf<Pair<Double, Double>>()
            if (coords != null) {
                for (i in 0 until coords.length()) {
                    val pt = coords.optJSONArray(i) ?: continue
                    poly.add(pt.getDouble(1) to pt.getDouble(0))
                }
            }
            var distMeters = route.getDouble("distance")
            var wazeDurSec: Double? = null
            if (!isWalking) {
                try {
                    val wazeUrl = "https://www.waze.com/il-RoutingManager/routingRequest?from=x%3A${start.second}+y%3A${start.first}&to=x%3A${end.second}+y%3A${end.first}&at=0&returnJSON=true&returnGeometries=false&returnInstructions=false&timeout=8000&nPaths=1&options=AVOID_TRAILS%3At"
                    val wazeReq = Request.Builder()
                        .url(wazeUrl)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                        .header("Referer", "https://www.waze.com/live-map")
                        .build()
                    val wBody = mapHttpClient.newCall(wazeReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                    if (wBody.isNotBlank()) {
                        val wJson = JSONObject(wBody)
                        val resArr = wJson.optJSONObject("response")?.optJSONArray("results")
                        if (resArr != null && resArr.length() > 0) {
                            var sumSec = 0.0
                            var sumLen = 0.0
                            for (wi in 0 until resArr.length()) {
                                val seg = resArr.optJSONObject(wi) ?: continue
                                sumSec += seg.optDouble("crossTime", 0.0)
                                sumLen += seg.optDouble("length", 0.0)
                            }
                            if (sumSec > 30.0) {
                                wazeDurSec = sumSec
                                if (sumLen > 100.0) distMeters = sumLen
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
            val distKm = "%.1f".format(distMeters / 1000.0)
            val durMin = if (isWalking) {
                kotlin.math.max(1, kotlin.math.round(distMeters / 75.0).toInt())
            } else if (wazeDurSec != null) {
                kotlin.math.max(1, kotlin.math.round(wazeDurSec / 60.0).toInt())
            } else {
                val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val trafficFactor = if (hr in 7..20) 1.24 else 1.08
                kotlin.math.max(1, kotlin.math.round((route.getDouble("duration") * trafficFactor + 90.0) / 60.0).toInt())
            }
            val durLabel = if (durMin >= 60) "${durMin / 60} שעות ו-${durMin % 60} דקות" else "$durMin דקות"
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            val etaCal = Calendar.getInstance().apply { add(Calendar.MINUTE, durMin) }

            if (isWalking) {
                val stepsText = buildString {
                    appendLine("הליכה • הגעה ${sdf.format(etaCal.time)} • $durMin דק' ($distKm ק״מ)")
                    appendLine("מרחק הליכה: $distKm קילומטר | זמן משוער: $durLabel")
                    appendLine()
                    val legs = route.optJSONArray("legs")
                    val steps = legs?.optJSONObject(0)?.optJSONArray("steps")
                    if (steps != null) {
                        for (i in 0 until kotlin.math.min(18, steps.length())) {
                            val st = steps.getJSONObject(i)
                            val man = st.optJSONObject("maneuver")
                            val t = man?.optString("type").orEmpty()
                            val m = man?.optString("modifier").orEmpty()
                            val name = st.optString("name").orEmpty()
                            val dm = st.optDouble("distance", 0.0).toInt()
                            appendLine(translateStep(t, m, name, dm))
                        }
                    }
                }.trim()
                return@coroutineScope RouteOutput(stepsText, start, end, poly)
            } else {
                var departNote = "שעת הגעה (אם יוצאים עכשיו): ${sdf.format(etaCal.time)}"
                if (desiredArrival.trim().matches(Regex("^\\d{1,2}:\\d{2}$"))) {
                    val parts = desiredArrival.trim().split(":")
                    val depCal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, parts[0].toInt().coerceIn(0, 23))
                        set(Calendar.MINUTE, parts[1].toInt().coerceIn(0, 59))
                        add(Calendar.MINUTE, -durMin)
                    }
                    departNote = "כדי להגיע ב-${desiredArrival.trim()} — צא ב-${sdf.format(depCal.time)} (זמן נסיעה: $durMin דק')"
                }
                val summary = "הגעה ${sdf.format(etaCal.time)} • $durMin דק' ($distKm ק\"מ)\nיעד: $destQuery\n$departNote"
                val parsedSteps = mutableListOf<String>()
                val stepsArr = route.optJSONArray("legs")?.optJSONObject(0)?.optJSONArray("steps")
                if (stepsArr != null) {
                    for (si in 0 until stepsArr.length()) {
                        val stObj = stepsArr.optJSONObject(si) ?: continue
                        val man = stObj.optJSONObject("maneuver") ?: continue
                        val sType = man.optString("type", "")
                        val sMod = man.optString("modifier", "")
                        val sName = stObj.optString("name", "").trim()
                        val sDist = stObj.optDouble("distance", 0.0).toInt()
                        parsedSteps.add(translateStep(sType, sMod, sName, sDist))
                    }
                }
                val stepsPreview = if (parsedSteps.isNotEmpty()) "\n\nהוראות ניווט:\n" + parsedSteps.take(8).joinToString("\n") else ""
                return@coroutineScope RouteOutput(summary + stepsPreview, start, end, poly, parsedSteps)
            }
        }
    } catch (_: Throwable) {}
    return@coroutineScope RouteOutput("לא ניתן לחשב מסלול כרגע (בדוק חיבור אינטרנט).", start, end, listOf(start, end))
}

private fun fetchBusLineDirections(lineInput: String): List<BusDirectionOption> {
    val rawClean = lineInput.trim().replace(Regex("^(?:קו|קווים|bus|line)\\s+", RegexOption.IGNORE_CASE), "").trim()
    val tokens = rawClean.split(Regex("\\s+")).filter { it.isNotBlank() }
    val cleanLine = tokens.firstOrNull().orEmpty()
    if (cleanLine.isBlank()) return emptyList()
    val filterWords = tokens.drop(1)
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -5) }
    val fromDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    val encLine = URLEncoder.encode(cleanLine, "UTF-8")
    val urls = listOf(
        "https://open-bus-stride-api.hasadna.org.il/gtfs_routes/list?route_short_name=$encLine&date_from=$today&date_to=$today&order_by=id%20desc&limit=200",
        "https://open-bus-stride-api.hasadna.org.il/gtfs_routes/list?route_short_name=$encLine&date_from=$fromDate&order_by=date%20desc&limit=200",
        "https://open-bus-stride-api.hasadna.org.il/gtfs_routes/list?route_short_name=$encLine&order_by=id%20desc&limit=200"
    )
    for (url in urls) {
        try {
            val body = busHttpClient.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            if (!body.trim().startsWith("[")) continue
            val arr = JSONArray(body)
            val seen = linkedMapOf<String, BusDirectionOption>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val rid = o.optLong("id", -1L)
                val shortName = o.optString("route_short_name", "").trim()
                if (shortName.isNotBlank() && shortName != cleanLine) continue
                val rawLongName = o.optString("route_long_name", "").trim()
                val longName = rawLongName.replace(Regex("-#?\\d+$"), "").trim()
                val dir = o.optString("route_direction", "").trim()
                val agency = o.optString("agency_name", "").trim()
                val lineRef = o.optString("line_ref", "").trim()
                val routeDate = o.optString("date", "").trim().take(10)
                if (rid > 0 && longName.isNotBlank()) {
                    val key = "$longName|$dir|$agency"
                    if (!seen.containsKey(key)) {
                        seen[key] = BusDirectionOption(rid, "קו $cleanLine: " + longName.replace("<->", " ← "), agency, lineRef, routeDate)
                    }
                }
            }
            if (seen.isNotEmpty()) {
                val all = seen.values.toList()
                val sorted = if (filterWords.isNotEmpty()) {
                    all.sortedByDescending { opt ->
                        filterWords.count { kw ->
                            opt.directionLabel.contains(kw, ignoreCase = true) || opt.agency.contains(kw, ignoreCase = true)
                        }
                    }
                } else all
                return sorted.take(16)
            }
        } catch (_: Throwable) {}
    }
    return emptyList()
}

private fun fetchNearbyStopsList(lat: Double, lon: Double): String {
    return try {
        val url = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${lat - 0.008}&lat__less=${lat + 0.008}&lon__greater=${lon - 0.008}&lon__less=${lon + 0.008}&limit=45"
        val body = busHttpClient.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string().orEmpty() else ""
        }
        if (!body.trim().startsWith("[")) return "לא התקבלו תחנות קרובות משרת התחבורה."
        val arr = JSONArray(body)
        data class StopItem(val id: Long, val code: String, val name: String, val dist: Int)
        val stops = mutableListOf<StopItem>()
        for (i in 0 until arr.length()) {
            val st = arr.getJSONObject(i)
            val sId = st.optLong("id", -1L)
            val sLat = st.optDouble("lat", Double.NaN)
            val sLon = st.optDouble("lon", Double.NaN)
            val sCode = st.optString("code", "").trim()
            val sName = st.optString("name", "").trim()
            if (sId > 0 && !sLat.isNaN() && !sLon.isNaN() && sName.isNotBlank()) {
                val d = haversineMeters(lat, lon, sLat, sLon)
                stops.add(StopItem(sId, sCode, sName, d))
            }
        }
        val closest = stops.sortedBy { it.dist }.distinctBy { it.code.ifBlank { it.name } }.take(3)
        if (closest.isEmpty()) return "לא נמצאו תחנות ברדיוס 800 מטר ממיקומך."

        val sdfIso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        val sdfDate = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val nowIso = sdfIso.format(cal.time)
        val todayStr = sdfDate.format(cal.time)
        val todayEndIso = "${todayStr}T23:59:59"
        val nowMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        cal.add(Calendar.DAY_OF_YEAR, 1)
        val tomorrowStr = sdfDate.format(cal.time)
        val tomorrowStartIso = "${tomorrowStr}T00:00:00"
        val tomorrowEndIso = "${tomorrowStr}T23:59:59"

        val rideRouteCache = HashMap<Long, String>()
        fun resolveLineNumber(rideId: Long): String {
            if (rideId <= 0) return "?"
            rideRouteCache[rideId]?.let { return it }
            return try {
                val rBody = busHttpClient.newCall(Request.Builder().url("https://open-bus-stride-api.hasadna.org.il/gtfs_rides/get?id=$rideId").build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty() else ""
                }
                val routeId = if (rBody.trim().startsWith("{")) org.json.JSONObject(rBody).optLong("gtfs_route_id", -1L) else -1L
                val line = if (routeId > 0) {
                    val rtBody = busHttpClient.newCall(Request.Builder().url("https://open-bus-stride-api.hasadna.org.il/gtfs_routes/get?id=$routeId").build()).execute().use { r ->
                        if (r.isSuccessful) r.body?.string().orEmpty() else ""
                    }
                    if (rtBody.trim().startsWith("{")) org.json.JSONObject(rtBody).optString("route_short_name", "?").trim() else "?"
                } else "?"
                rideRouteCache[rideId] = line
                line
            } catch (_: Throwable) { "?" }
        }

        fun fetchArrivals(stopId: Long, fromIso: String, toIso: String): JSONArray {
            val u = "https://open-bus-stride-api.hasadna.org.il/gtfs_ride_stops/list?gtfs_stop_id=$stopId&arrival_time_from=${URLEncoder.encode(fromIso, "UTF-8")}&arrival_time_to=${URLEncoder.encode(toIso, "UTF-8")}&order_by=arrival_time%20asc&limit=15"
            val b = try {
                busHttpClient.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            return if (b.trim().startsWith("[")) JSONArray(b) else JSONArray()
        }

        buildString {
            appendLine("3 התחנות הקרובות למיקומך והאוטובוסים הבאים:")
            closest.forEachIndexed { idx, s ->
                val walkMins = kotlin.math.max(1, kotlin.math.round(s.dist / 75.0).toInt())
                val codeTxt = if (s.code.isNotBlank()) "מס' ${s.code}" else "ללא קוד"
                appendLine()
                appendLine("${idx + 1}. ${s.name} ($codeTxt • ${s.dist} מ', ~${walkMins} דק' הליכה)")
                var arrivals = fetchArrivals(s.id, nowIso, todayEndIso)
                var isTomorrow = false
                if (arrivals.length() == 0) {
                    arrivals = fetchArrivals(s.id, tomorrowStartIso, tomorrowEndIso)
                    isTomorrow = true
                }
                if (arrivals.length() == 0) {
                    appendLine("   • לא נמצאו נסיעות מתוכננות היום או מחר.")
                } else {
                    if (isTomorrow) appendLine("   (הסתיימו האוטובוסים להיום — הראשונים מחר):")
                    var shown = 0
                    val seenKeys = HashSet<String>()
                    for (j in 0 until arrivals.length()) {
                        if (shown >= 3) break
                        val aObj = arrivals.getJSONObject(j)
                        val arrTime = aObj.optString("arrival_time", "")
                        val mins = parseIsoTimeMinutes(arrTime) ?: continue
                        val rideId = aObj.optLong("gtfs_ride_id", -1L)
                        val line = resolveLineNumber(rideId)
                        val key = "$line@$mins"
                        if (!seenKeys.add(key)) continue
                        val hhmm = formatMinutesAsHhMm(mins)
                        val etaTxt = if (isTomorrow) "מחר" else {
                            val diff = kotlin.math.max(0, mins - nowMins)
                            if (diff == 0) "מגיע עכשיו" else "בעוד $diff דק'"
                        }
                        appendLine("   • קו $line — $hhmm ($etaTxt)")
                        shown++
                    }
                }
            }
        }.trim()
    } catch (_: Throwable) {
        "שגיאה בשליפת תחנות קרובות."
    }
}

private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
    val r = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
        kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
        kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
    return (2 * r * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))).toInt()
}

private fun parseIsoTimeMinutes(iso: String): Int? {
    val m = Regex("T(\\d{2}):(\\d{2})").find(iso) ?: return null
    val hh = m.groupValues[1].toIntOrNull() ?: return null
    val mm = m.groupValues[2].toIntOrNull() ?: return null
    return hh * 60 + mm
}

private fun formatMinutesAsHhMm(totalMins: Int): String {
    val norm = ((totalMins % 1440) + 1440) % 1440
    return String.format(Locale.US, "%02d:%02d", norm / 60, norm % 60)
}

private fun fetchNearestStopAndNext3Buses(
    lat: Double,
    lon: Double,
    line: String,
    option: BusDirectionOption
): Pair<String, Pair<Double, Double>?> {
    return try {
        val cleanLine = line.trim().replace(Regex("^(?:קו|קווים|bus|line)\\s+", RegexOption.IGNORE_CASE), "").split(Regex("\\s+")).firstOrNull().orEmpty().ifBlank { line.trim() }
        // 1. Fetch rides for this routeId (ordered by start_time asc so we get the full day's timetable)
        val ridesUrls = listOf(
            "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_id=${option.routeId}&order_by=start_time%20asc&limit=120",
            "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_id=${option.routeId}&limit=120"
        )
        var ridesArr = JSONArray()
        for (ru in ridesUrls) {
            val rb = try {
                busHttpClient.newCall(Request.Builder().url(ru).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            if (rb.trim().startsWith("[")) {
                val parsed = JSONArray(rb)
                if (parsed.length() > 0) { ridesArr = parsed; break }
            }
        }
        var bestStopName = ""
        var bestStopCode = ""
        var bestStopId = -1L
        var bestStopDist = Int.MAX_VALUE
        var bestStopCoord: Pair<Double, Double>? = null
        var bestStopOffsetMins = 0

        if (ridesArr.length() == 0 && option.lineRef.isNotBlank()) {
            val lrUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_line_ref=${option.lineRef}&order_by=start_time%20desc&limit=50"
            val lrBody = try {
                busHttpClient.newCall(Request.Builder().url(lrUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            if (lrBody.trim().startsWith("[")) ridesArr = JSONArray(lrBody)
        }

        for (rIdx in 0 until minOf(4, ridesArr.length())) {
            val sampleRide = ridesArr.getJSONObject(rIdx)
            val sampleRideId = sampleRide.optLong("id", -1L)
            val sampleStartMins = parseIsoTimeMinutes(sampleRide.optString("start_time", "")) ?: 0
            if (sampleRideId <= 0) continue
            val rsUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_ride_stops/list?gtfs_ride_id=$sampleRideId&limit=150"
            val rsBody = try {
                busHttpClient.newCall(Request.Builder().url(rsUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            val rsArr = if (rsBody.trim().startsWith("[")) JSONArray(rsBody) else JSONArray()
            for (i in 0 until rsArr.length()) {
                val st = rsArr.getJSONObject(i)
                val sLat = st.optDouble("gtfs_stop__lat", Double.NaN)
                val sLon = st.optDouble("gtfs_stop__lon", Double.NaN)
                if (!sLat.isNaN() && !sLon.isNaN()) {
                    val d = haversineMeters(lat, lon, sLat, sLon)
                    if (d < bestStopDist) {
                        bestStopDist = d
                        bestStopId = st.optLong("gtfs_stop_id", -1L)
                        bestStopCode = st.optString("gtfs_stop__code", "")
                        bestStopName = st.optString("gtfs_stop__name", "תחנה")
                        bestStopCoord = sLat to sLon
                        val stArrMins = parseIsoTimeMinutes(st.optString("arrival_time", ""))
                        if (stArrMins != null && sampleStartMins > 0) {
                            var diff = stArrMins - sampleStartMins
                            if (diff < 0) diff += 1440
                            if (diff in 0..240) bestStopOffsetMins = diff
                        }
                    }
                }
            }
            if (bestStopId > 0) break
        }

        // Physical GPS stop fallback if Stride ride_stops had no entries for those sample rides
        if (bestStopId <= 0) {
            val nearUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${lat - 0.015}&lat__less=${lat + 0.015}&lon__greater=${lon - 0.015}&lon__less=${lon + 0.015}&limit=30"
            val nearBody = try {
                busHttpClient.newCall(Request.Builder().url(nearUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            if (nearBody.trim().startsWith("[")) {
                val nearArr = JSONArray(nearBody)
                for (i in 0 until nearArr.length()) {
                    val st = nearArr.getJSONObject(i)
                    val sLat = st.optDouble("lat", Double.NaN)
                    val sLon = st.optDouble("lon", Double.NaN)
                    if (!sLat.isNaN() && !sLon.isNaN()) {
                        val d = haversineMeters(lat, lon, sLat, sLon)
                        if (d < bestStopDist) {
                            bestStopDist = d
                            bestStopId = st.optLong("id", -1L)
                            bestStopCode = st.optString("code", "")
                            bestStopName = st.optString("name", "תחנה קרובה")
                            bestStopCoord = sLat to sLon
                        }
                    }
                }
            }
        }

        if (bestStopId <= 0) {
            return "לא נמצאה תחנה קרובה לקו $cleanLine (${option.agency}) בכיוון ${option.directionLabel}." to null
        }

        // 2. Compute upcoming rides at bestStopId from current local time
        val nowCal = Calendar.getInstance()
        val nowMins = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
        data class CandidateRide(val rideId: Long, val estStopMins: Int)
        val candidates = mutableListOf<CandidateRide>()
        for (i in 0 until ridesArr.length()) {
            val rObj = ridesArr.getJSONObject(i)
            val rId = rObj.optLong("id", -1L)
            val sMins = parseIsoTimeMinutes(rObj.optString("start_time", "")) ?: continue
            val estMins = sMins + bestStopOffsetMins
            if (estMins >= nowMins - 1) {
                candidates.add(CandidateRide(rId, estMins))
            }
        }
        val upcoming = candidates.sortedBy { it.estStopMins }.distinctBy { it.estStopMins }.take(3)
        val nextTimes = mutableListOf<Pair<String, Int>>()
        for (cand in upcoming) {
            var exactMins = cand.estStopMins
            if (cand.rideId > 0) {
                val exactUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_ride_stops/list?gtfs_ride_id=${cand.rideId}&gtfs_stop_id=$bestStopId&limit=1"
                val exactBody = try {
                    busHttpClient.newCall(Request.Builder().url(exactUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                } catch (_: Throwable) { "" }
                if (exactBody.trim().startsWith("[")) {
                    val arr = JSONArray(exactBody)
                    if (arr.length() > 0) {
                        val m = parseIsoTimeMinutes(arr.getJSONObject(0).optString("arrival_time", ""))
                        if (m != null) exactMins = m
                    }
                }
            }
            val waitMins = kotlin.math.max(0, exactMins - nowMins)
            nextTimes.add(formatMinutesAsHhMm(exactMins) to waitMins)
        }

        val agencyLabel = if (option.agency.isNotBlank()) option.agency else "חברה לא מזוהה"
        val text = buildString {
            appendLine("קו $cleanLine • מפעיל: $agencyLabel")
            appendLine(option.directionLabel)
            appendLine("תחנה קרובה אליך: $bestStopName (מס' $bestStopCode, במרחק ${bestStopDist} מ')")
            appendLine()
            if (nextTimes.isNotEmpty()) {
                appendLine("3 האוטובוסים הבאים בתחנה:")
                nextTimes.forEachIndexed { idx, (hhmm, waitM) ->
                    val etaText = if (waitM == 0) "מגיע עכשיו" else "בעוד $waitM דק'"
                    appendLine("${idx + 1}. שעה $hhmm ($etaText)")
                }
            } else {
                appendLine("לא נותרו נסיעות מתוכננות להיום בתחנה זו.")
            }
        }.trim()
        text to bestStopCoord
    } catch (_: Throwable) {
        "שגיאה בשליפת נתוני תחבורה ציבורית (בדוק אינטרנט)." to null
    }
}


private fun fetchPhysicalNearbyStops(lat: Double, lon: Double): List<BusStopCandidate> {
    return try {
        val byCode = LinkedHashMap<String, BusStopCandidate>()
        for (delta in listOf(0.005, 0.012)) {
            val nearUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${lat - delta}&lat__less=${lat + delta}&lon__greater=${lon - delta}&lon__less=${lon + delta}&order_by=id%20desc&limit=1000"
            val body = busHttpClient.newCall(Request.Builder().url(nearUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            if (!body.trim().startsWith("[")) continue
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", -1L)
                val sLat = o.optDouble("lat", Double.NaN)
                val sLon = o.optDouble("lon", Double.NaN)
                val code = o.optString("code", "").trim()
                val name = o.optString("name", "תחנה").trim()
                if (id > 0 && code.length >= 4 && !sLat.isNaN() && !sLon.isNaN()) {
                    if (!byCode.containsKey(code)) {
                        val d = haversineMeters(lat, lon, sLat, sLon)
                        byCode[code] = BusStopCandidate(id, code, name, sLat, sLon, d, 0)
                    }
                }
            }
            if (byCode.size >= 5) break
        }
        byCode.values.sortedBy { it.distMeters }.take(5)
    } catch (_: Throwable) {
        emptyList()
    }
}

private fun fetchAllLiveBusesAtStop(stop: BusStopCandidate): String {
    return try {
        val req = Request.Builder()
            .url("https://curlbus.app/${stop.stopCode}")
            .header("Accept", "application/json")
            .build()
        val body = busHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (!body.trim().startsWith("{")) return "לא התקבלו נתוני זמן אמת לתחנה ${stop.stopCode}."
        val root = JSONObject(body)
        val visits = root.optJSONObject("visits")?.optJSONArray(stop.stopCode) ?: JSONArray()
        val nowCal = Calendar.getInstance()
        val nowMins = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
        data class LiveRow(val line: String, val dest: String, val waitM: Int, val hhmm: String)
        val rows = mutableListOf<LiveRow>()
        for (i in 0 until visits.length()) {
            val v = visits.optJSONObject(i) ?: continue
            val line = v.optString("line_name", "").trim()
                .ifBlank { v.optString("line", "").trim() }
                .ifBlank { v.optString("published_line_name", "").trim() }
            if (line.isBlank()) continue
            val etaIso = v.optString("eta", "").trim()
                .ifBlank { v.optString("expected_arrival_time", "").trim() }
                .ifBlank { v.optString("aimed_arrival_time", "").trim() }
            val etaMins = parseIsoTimeMinutes(etaIso) ?: continue
            var waitM = etaMins - nowMins
            if (waitM < -60) waitM += 1440
            if (waitM < 0) waitM = 0
            val dest = v.optString("static_info", "").trim().ifBlank { v.optString("destination", "").trim() }
            rows.add(LiveRow(line, dest, waitM, formatMinutesAsHhMm(etaMins)))
        }
        buildString {
            appendLine("תחנה: ${stop.stopName} (מס' ${stop.stopCode} • ${stop.distMeters} מ')")
            appendLine()
            if (rows.isEmpty()) {
                appendLine("אין כרגע אוטובוסים משודרים בזמן אמת בתחנה זו.")
            } else {
                appendLine("הקווים הקרובים בזמן אמת (GPS):")
                rows.sortedBy { it.waitM }.take(12).forEach { r ->
                    val etaTxt = if (r.waitM == 0) "עכשיו" else "${r.waitM} דק'"
                    val dSuffix = if (r.dest.isNotBlank()) " • ${r.dest}" else ""
                    appendLine("• קו ${r.line} — $etaTxt (${r.hhmm})$dSuffix")
                }
            }
        }.trim()
    } catch (_: Throwable) {
        "שגיאה בקבלת זמני אמת לתחנה ${stop.stopCode}."
    }
}

private fun fetchClosestStopsForLineDirection(
    lat: Double,
    lon: Double,
    option: BusDirectionOption
): List<BusStopCandidate> {
    return try {
        data class StopGeo(val lat: Double, val lon: Double, val code: String, val name: String)
        val nearbyGeoMap = HashMap<Long, StopGeo>()
        try {
            val nearUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${lat - 0.009}&lat__less=${lat + 0.009}&lon__greater=${lon - 0.009}&lon__less=${lon + 0.009}&limit=1000"
            val nearBody = busHttpClient.newCall(Request.Builder().url(nearUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            if (nearBody.trim().startsWith("[")) {
                val nArr = JSONArray(nearBody)
                for (i in 0 until nArr.length()) {
                    val o = nArr.getJSONObject(i)
                    val id = o.optLong("id", -1L)
                    val stLat = o.optDouble("lat", Double.NaN)
                    val stLon = o.optDouble("lon", Double.NaN)
                    if (id > 0 && !stLat.isNaN() && !stLon.isNaN()) {
                        nearbyGeoMap[id] = StopGeo(stLat, stLon, o.optString("code", "").trim(), o.optString("name", "תחנה").trim())
                    }
                }
            }
        } catch (_: Throwable) {}

        // Primary (same live MOT SIRI GPS source as אוטובוס קרוב): query curlbus.app for closest physical stops
        try {
            val targetLine = option.directionLabel.substringAfter("קו ").substringBefore(":").trim()
            if (targetLine.isNotBlank() && nearbyGeoMap.isNotEmpty()) {
                val sortedNearby = nearbyGeoMap.entries
                    .map { (id, g) -> Triple(id, g, haversineMeters(lat, lon, g.lat, g.lon)) }
                    .filter { it.second.code.isNotBlank() && it.third <= 1200 }
                    .sortedBy { it.third }
                    .take(18)
                val curlHits = mutableListOf<BusStopCandidate>()
                for ((id, g, d) in sortedNearby) {
                    val req = Request.Builder()
                        .url("https://curlbus.app/${g.code}")
                        .header("Accept", "application/json")
                        .build()
                    val body = try {
                        busHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                    } catch (_: Throwable) { "" }
                    if (!body.trim().startsWith("{")) continue
                    val rootObj = try { JSONObject(body) } catch (_: Throwable) { continue }
                    val visits = rootObj.optJSONObject("visits")?.optJSONArray(g.code) ?: JSONArray()
                    for (vi in 0 until visits.length()) {
                        val v = visits.optJSONObject(vi) ?: continue
                        val ln = v.optString("line_name", "").trim()
                            .ifBlank { v.optString("line", "").trim() }
                            .ifBlank { v.optString("published_line_name", "").trim() }
                        if (ln.equals(targetLine, ignoreCase = true)) {
                            curlHits.add(BusStopCandidate(id, g.code, g.name, g.lat, g.lon, d, 0))
                            break
                        }
                    }
                    if (curlHits.size >= 3) break
                }
                if (curlHits.isNotEmpty()) {
                    return curlHits.sortedBy { it.distMeters }.distinctBy { it.stopCode }.take(3)
                }
            }
        } catch (_: Throwable) {}

        val ridesUrls = listOf(
            "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_id=${option.routeId}&limit=15",
            "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_id=${option.routeId}&order_by=start_time%20desc&limit=15"
        )
        var ridesArr = JSONArray()
        for (ru in ridesUrls) {
            val rb = try {
                busHttpClient.newCall(Request.Builder().url(ru).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            if (rb.trim().startsWith("[")) {
                val parsed = JSONArray(rb)
                if (parsed.length() > 0) { ridesArr = parsed; break }
            }
        }
        var bestRouteStops = emptyList<BusStopCandidate>()
        for (rIdx in 0 until minOf(5, ridesArr.length())) {
            val sampleRide = ridesArr.getJSONObject(rIdx)
            val sampleRideId = sampleRide.optLong("id", -1L)
            val sampleStartMins = parseIsoTimeMinutes(sampleRide.optString("start_time", "")) ?: 0
            if (sampleRideId <= 0) continue
            val rsUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_ride_stops/list?gtfs_ride_id=$sampleRideId&limit=200"
            val rsBody = try {
                busHttpClient.newCall(Request.Builder().url(rsUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            } catch (_: Throwable) { "" }
            val rsArr = if (rsBody.trim().startsWith("[")) JSONArray(rsBody) else JSONArray()
            if (rsArr.length() == 0) continue
            val rawObjs = (0 until rsArr.length()).mapNotNull { try { rsArr.getJSONObject(it) } catch (_: Throwable) { null } }
                .sortedBy { it.optInt("stop_sequence", 0) }
            val pickupObjs = if (rawObjs.size > 1) rawObjs.dropLast(1) else rawObjs
            val candidateStops = mutableListOf<BusStopCandidate>()
            val missingIds = mutableListOf<Triple<Long, Int, String>>()
            for (st in pickupObjs) {
                val sId = st.optLong("gtfs_stop_id", -1L)
                if (sId <= 0) continue
                var sLat = st.optDouble("gtfs_stop__lat", Double.NaN)
                var sLon = st.optDouble("gtfs_stop__lon", Double.NaN)
                var sCode = st.optString("gtfs_stop__code", "").trim()
                var sName = st.optString("gtfs_stop__name", "").trim()
                if (sLat.isNaN() || sLon.isNaN()) {
                    nearbyGeoMap[sId]?.let { g ->
                        sLat = g.lat
                        sLon = g.lon
                        if (sCode.isBlank()) sCode = g.code
                        if (sName.isBlank()) sName = g.name
                    }
                }
                var offset = 0
                val stArrMins = parseIsoTimeMinutes(st.optString("arrival_time", ""))
                if (stArrMins != null && sampleStartMins > 0) {
                    var diff = stArrMins - sampleStartMins
                    if (diff < 0) diff += 1440
                    if (diff in 0..240) offset = diff
                }
                if (!sLat.isNaN() && !sLon.isNaN()) {
                    val d = haversineMeters(lat, lon, sLat, sLon)
                    candidateStops.add(BusStopCandidate(sId, sCode, sName.ifBlank { "תחנה" }, sLat, sLon, d, offset))
                } else {
                    missingIds.add(Triple(sId, offset, sName))
                }
            }
            if (candidateStops.isEmpty() && missingIds.isNotEmpty()) {
                for ((sId, offset, _) in missingIds.take(45)) {
                    try {
                        val sBody = busHttpClient.newCall(Request.Builder().url("https://open-bus-stride-api.hasadna.org.il/gtfs_stops/get?id=$sId").build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                        if (sBody.trim().startsWith("{")) {
                            val so = JSONObject(sBody)
                            val sLat = so.optDouble("lat", Double.NaN)
                            val sLon = so.optDouble("lon", Double.NaN)
                            if (!sLat.isNaN() && !sLon.isNaN()) {
                                val d = haversineMeters(lat, lon, sLat, sLon)
                                candidateStops.add(BusStopCandidate(sId, so.optString("code", "").trim(), so.optString("name", "תחנה").trim(), sLat, sLon, d, offset))
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
            if (candidateStops.size > bestRouteStops.size) {
                bestRouteStops = candidateStops
            }
            if (bestRouteStops.size >= 15) break
        }
        if (bestRouteStops.isEmpty() && nearbyGeoMap.isNotEmpty()) {
            bestRouteStops = nearbyGeoMap.entries.mapNotNull { (id, g) ->
                val d = haversineMeters(lat, lon, g.lat, g.lon)
                if (d <= 1500) BusStopCandidate(id, g.code, g.name, g.lat, g.lon, d, 0) else null
            }
        }
        bestRouteStops.sortedBy { it.distMeters }.distinctBy { it.stopId }.take(3)
    } catch (_: Throwable) {
        emptyList()
    }
}

private fun fetchNext3BusesAtSpecificStop(
    line: String,
    option: BusDirectionOption,
    stop: BusStopCandidate
): String {
    return try {
        val cleanLine = line.trim().split(Regex("\\s+")).firstOrNull().orEmpty().ifBlank { line.trim() }
        // Live MOT SIRI GPS ETAs via curlbus.app (same feed as אוטובוס קרוב)
        if (stop.stopCode.isNotBlank()) {
            try {
                val req = Request.Builder()
                    .url("https://curlbus.app/${stop.stopCode}")
                    .header("Accept", "application/json")
                    .build()
                val cbBody = busHttpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                if (cbBody.trim().startsWith("{")) {
                    val cbObj = JSONObject(cbBody)
                    val visits = cbObj.optJSONObject("visits")?.optJSONArray(stop.stopCode) ?: JSONArray()
                    val nowCalLive = Calendar.getInstance()
                    val nowMinsLive = nowCalLive.get(Calendar.HOUR_OF_DAY) * 60 + nowCalLive.get(Calendar.MINUTE)
                    val liveList = mutableListOf<Pair<String, Int>>()
                    for (vi in 0 until visits.length()) {
                        val v = visits.optJSONObject(vi) ?: continue
                        val ln = v.optString("line_name", "").trim()
                            .ifBlank { v.optString("line", "").trim() }
                            .ifBlank { v.optString("published_line_name", "").trim() }
                        if (!ln.equals(cleanLine, ignoreCase = true)) continue
                        val etaIso = v.optString("eta", "").trim()
                            .ifBlank { v.optString("expected_arrival_time", "").trim() }
                            .ifBlank { v.optString("aimed_arrival_time", "").trim() }
                        val etaMins = parseIsoTimeMinutes(etaIso) ?: continue
                        var waitM = etaMins - nowMinsLive
                        if (waitM < -60) waitM += 1440
                        if (waitM < 0) waitM = 0
                        liveList.add(formatMinutesAsHhMm(etaMins) to waitM)
                    }
                    if (liveList.isNotEmpty()) {
                        return buildString {
                            appendLine("קו $cleanLine (${option.agency}) • ${option.directionLabel}")
                            appendLine("תחנה: ${stop.stopName} (מס' ${stop.stopCode} • ${stop.distMeters} מ' ממך)")
                            appendLine()
                            appendLine("זמני אמת (GPS משרד התחבורה):")
                            liveList.sortedBy { it.second }.take(3).forEachIndexed { idx, (hhmm, waitM) ->
                                val etaTxt = if (waitM == 0) "מגיע עכשיו" else "בעוד $waitM דק'"
                                appendLine("${idx + 1}. שעה $hhmm ($etaTxt)")
                            }
                        }.trim()
                    }
                }
            } catch (_: Throwable) {}
        }
        val ridesUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_rides/list?gtfs_route_id=${option.routeId}&order_by=start_time%20asc&limit=120"
        val rb = try {
            busHttpClient.newCall(Request.Builder().url(ridesUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        } catch (_: Throwable) { "" }
        val ridesArr = if (rb.trim().startsWith("[")) JSONArray(rb) else JSONArray()
        val nowCal = Calendar.getInstance()
        val nowMins = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
        data class Cand(val rideId: Long, val estStopMins: Int)
        val cands = mutableListOf<Cand>()
        for (i in 0 until ridesArr.length()) {
            val rObj = ridesArr.getJSONObject(i)
            val rId = rObj.optLong("id", -1L)
            val sMins = parseIsoTimeMinutes(rObj.optString("start_time", "")) ?: continue
            val estMins = sMins + stop.offsetMins
            if (estMins >= nowMins - 1) cands.add(Cand(rId, estMins))
        }
        val upcoming = cands.sortedBy { it.estStopMins }.distinctBy { it.estStopMins }.take(3)
        val nextTimes = mutableListOf<Pair<String, Int>>()
        for (cand in upcoming) {
            var exactMins = cand.estStopMins
            if (cand.rideId > 0) {
                val exactUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_ride_stops/list?gtfs_ride_id=${cand.rideId}&gtfs_stop_id=${stop.stopId}&limit=1"
                val exactBody = try {
                    busHttpClient.newCall(Request.Builder().url(exactUrl).build()).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                } catch (_: Throwable) { "" }
                if (exactBody.trim().startsWith("[")) {
                    val arr = JSONArray(exactBody)
                    if (arr.length() > 0) {
                        val m = parseIsoTimeMinutes(arr.getJSONObject(0).optString("arrival_time", ""))
                        if (m != null) exactMins = m
                    }
                }
            }
            val waitMins = kotlin.math.max(0, exactMins - nowMins)
            nextTimes.add(formatMinutesAsHhMm(exactMins) to waitMins)
        }
        buildString {
            appendLine("קו $cleanLine (${option.agency}) • ${option.directionLabel}")
            appendLine("תחנה נבחרת: ${stop.stopName} (מס' ${stop.stopCode} • ${stop.distMeters} מ' ממך)")
            appendLine()
            if (nextTimes.isNotEmpty()) {
                appendLine("3 האוטובוסים הבאים של קו $cleanLine בתחנה זו:")
                nextTimes.forEachIndexed { idx, (hhmm, waitM) ->
                    val eta = if (waitM == 0) "מגיע עכשיו" else "בעוד $waitM דק'"
                    appendLine("${idx + 1}. שעה $hhmm ($eta)")
                }
            } else {
                appendLine("לא נותרו נסיעות מתוכננות להיום בתחנה זו.")
            }
        }.trim()
    } catch (_: Throwable) {
        "שגיאה בשליפת זמני קו $line בתחנה."
    }
}

private data class FoodSpotItem(
    val name: String,
    val lat: Double,
    val lon: Double,
    val distanceMeters: Int,
    val dairyMeat: String,
    val kashrut: String,
    val address: String
)

private fun fetchNearbyFoodSpots(lat: Double, lon: Double): List<FoodSpotItem> {
    val out = mutableListOf<FoodSpotItem>()
    try {
        val query = "[out:json][timeout:15];(node['amenity'~'restaurant|fast_food|cafe|bakery'](around:2500,$lat,$lon);way['amenity'~'restaurant|fast_food|cafe|bakery'](around:2500,$lat,$lon););out center 40;"
        val enc = URLEncoder.encode(query, "UTF-8")
        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter?data=$enc",
            "https://overpass.kumi.systems/api/interpreter?data=$enc"
        )
        var body = ""
        for (ep in endpoints) {
            body = try {
                mapHttpClient.newCall(Request.Builder().url(ep).header("User-Agent", "JarvisAI/1.0").build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty() else ""
                }
            } catch (_: Throwable) { "" }
            if (body.trim().startsWith("{")) break
        }
        if (body.trim().startsWith("{")) {
            val elements = org.json.JSONObject(body).optJSONArray("elements")
            if (elements != null) {
                for (i in 0 until elements.length()) {
                    val el = elements.getJSONObject(i)
                    val tags = el.optJSONObject("tags") ?: continue
                    val name = tags.optString("name:he", "").ifBlank { tags.optString("name", "") }.trim()
                    if (name.isBlank()) continue
                    val pLat = el.optDouble("lat", Double.NaN).let { if (it.isNaN()) el.optJSONObject("center")?.optDouble("lat", Double.NaN) ?: Double.NaN else it }
                    val pLon = el.optDouble("lon", Double.NaN).let { if (it.isNaN()) el.optJSONObject("center")?.optDouble("lon", Double.NaN) ?: Double.NaN else it }
                    if (pLat.isNaN() || pLon.isNaN()) continue
                    val dist = haversineMeters(lat, lon, pLat, pLon)
                    val combined = (name + " " + tags.optString("cuisine", "") + " " + tags.optString("amenity", "") + " " + tags.optString("description", "")).lowercase()
                    val dairyMeat = when {
                        combined.contains("meat") || combined.contains("burger") || combined.contains("shawarma") || combined.contains("grill") || combined.contains("steak") || combined.contains("בשרי") || combined.contains("שווארמה") || combined.contains("בורגר") || combined.contains("פלאפל") -> "בשרי"
                        combined.contains("dairy") || combined.contains("pizza") || combined.contains("cafe") || combined.contains("coffee") || combined.contains("bakery") || combined.contains("ice_cream") || combined.contains("חלבי") || combined.contains("פיצה") || combined.contains("קפה") || combined.contains("מאפייה") -> "חלבי"
                        else -> "פרווה / לא צוין"
                    }
                    val kosherTag = tags.optString("kosher", "").ifBlank { tags.optString("diet:kosher", "") }.lowercase()
                    val certTag = tags.optString("kosher:certification", "").ifBlank { tags.optString("religion:kosher", "") }.trim()
                    val kashrut = when {
                        certTag.isNotBlank() -> "כשר ($certTag)"
                        kosherTag == "yes" || kosherTag == "only" || combined.contains("מהדרין") || combined.contains("כשר") ->
                            if (combined.contains("מהדרין")) "כשר למהדרין" else "כשר (לפי תג)"
                        kosherTag == "no" -> "לא כשר"
                        else -> "בדוק תעודת כשרות במקום"
                    }
                    val street = tags.optString("addr:street", "")
                    val house = tags.optString("addr:housenumber", "")
                    val city = tags.optString("addr:city", "")
                    val addr = listOf(listOf(street, house).filter { it.isNotBlank() }.joinToString(" "), city).filter { it.isNotBlank() }.joinToString(", ")
                    out.add(FoodSpotItem(name, pLat, pLon, dist, dairyMeat, kashrut, addr))
                }
            }
        }
    } catch (_: Throwable) {}

    // Nominatim fallback if Overpass returned nothing
    if (out.isEmpty()) {
        val d = 0.025
        val vb = "${lon - d},${lat + d},${lon + d},${lat - d}"
        for (qWord in listOf("מסעדה", "פיצה", "מאפייה")) {
            try {
                val nUrl = "https://nominatim.openstreetmap.org/search?q=" + URLEncoder.encode(qWord, "UTF-8") +
                    "&format=json&viewbox=$vb&bounded=1&limit=8&accept-language=he"
                val nBody = mapHttpClient.newCall(Request.Builder().url(nUrl).header("User-Agent", "JarvisAI/1.0").build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.string().orEmpty() else ""
                }
                if (nBody.trim().startsWith("[")) {
                    val arr = JSONArray(nBody)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val disp = o.optString("display_name", "").split(",").firstOrNull()?.trim().orEmpty()
                        val pLat = o.optString("lat", "").toDoubleOrNull() ?: continue
                        val pLon = o.optString("lon", "").toDoubleOrNull() ?: continue
                        if (disp.isBlank()) continue
                        val dist = haversineMeters(lat, lon, pLat, pLon)
                        val dm = if (qWord == "פיצה" || qWord == "מאפייה") "חלבי" else "פרווה / לא צוין"
                        out.add(FoodSpotItem(disp, pLat, pLon, dist, dm, "בדוק תעודת כשרות במקום", ""))
                    }
                }
            } catch (_: Throwable) {}
        }
    }
    return out.sortedBy { it.distanceMeters }.distinctBy { it.name }.take(20)
}

private fun fetchBusToFoodSpot(uLat: Double, uLon: Double, dLat: Double, dLon: Double, placeName: String): String {
    return try {
        val originInfo = fetchNearbyStopsList(uLat, uLon)
        val destUrl = "https://open-bus-stride-api.hasadna.org.il/gtfs_stops/list?lat__greater=${dLat - 0.006}&lat__less=${dLat + 0.006}&lon__greater=${dLon - 0.006}&lon__less=${dLon + 0.006}&limit=20"
        val destBody = busHttpClient.newCall(Request.Builder().url(destUrl).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string().orEmpty() else ""
        }
        val destStopsText = if (destBody.trim().startsWith("[")) {
            val arr = JSONArray(destBody)
            val list = mutableListOf<Triple<String, String, Int>>()
            for (i in 0 until arr.length()) {
                val st = arr.getJSONObject(i)
                val sLat = st.optDouble("lat", Double.NaN)
                val sLon = st.optDouble("lon", Double.NaN)
                val sCode = st.optString("code", "").trim()
                val sName = st.optString("name", "").trim()
                if (!sLat.isNaN() && !sLon.isNaN() && sName.isNotBlank()) {
                    list.add(Triple(sName, sCode, haversineMeters(dLat, dLon, sLat, sLon)))
                }
            }
            val nearestDest = list.sortedBy { it.third }.distinctBy { it.second.ifBlank { it.first } }.take(2)
            if (nearestDest.isEmpty()) "לא נמצאו תחנות צמודות ליעד."
            else nearestDest.joinToString("\n") { "• תחנת ירידה: ${it.first} (מס' ${it.second}, ${it.third} מ' מ$placeName)" }
        } else "לא התקבלו תחנות יעד."
        "$originInfo\n\nתחנות קרובות ל$placeName:\n$destStopsText"
    } catch (_: Throwable) {
        "שגיאה בשליפת תחנות ואוטובוסים ל$placeName."
    }
}
