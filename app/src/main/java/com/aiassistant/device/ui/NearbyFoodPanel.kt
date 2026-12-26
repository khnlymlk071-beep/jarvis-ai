package com.aiassistant.device.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiassistant.device.core.DiagnosticsHelper
import com.aiassistant.device.core.NearbyFoodClient
import com.aiassistant.device.core.NearbyFoodPlace
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun NearbyFoodPanel(
    cyan: Color,
    gold: Color,
    glassBg: Color,
    glassBorder: Color,
    onNavigateInApp: (subTab: Int, query: String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val emerald = Color(0xFF34D399)

    var loading by remember { mutableStateOf(true) }
    var statusText by remember { mutableStateOf("מאתר מיקום וחנויות אוכל עד רבע שעה הליכה...") }
    var allPlaces by remember { mutableStateOf<List<NearbyFoodPlace>>(emptyList()) }
    var filterQuery by remember { mutableStateOf("") }
    var selectedPlace by remember { mutableStateOf<NearbyFoodPlace?>(null) }

    fun loadFood() {
        loading = true
        selectedPlace = null
        statusText = "בודק מיקום ומחפש את כל מקומות האוכל ברדיוס 15 דק׳ הליכה..."
        scope.launch {
            val loc = DiagnosticsHelper.getBestLastLocation(ctx)
            if (loc == null) {
                statusText = "אין נעילת GPS כרגע. הפעל מיקום במכשיר ולחץ רענון."
                loading = false
                return@launch
            }
            val acc = loc.accuracy.toInt()
            val result = NearbyFoodClient.fetchNearbyFood(loc.latitude, loc.longitude)
            result.onSuccess { list ->
                allPlaces = list
                statusText = if (list.isEmpty()) {
                    "לא נמצאו חנויות אוכל ממופות ברדיוס 15 דק׳ הליכה (דיוק ±${acc}מ׳)."
                } else {
                    "נמצאו ${list.size} מקומות אוכל עד 15 דק׳ הליכה (דיוק ±${acc}מ׳)"
                }
            }.onFailure { err ->
                allPlaces = emptyList()
                statusText = err.message ?: "שגיאה בחיפוש חנויות אוכל"
            }
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        loadFood()
    }

    val filtered = remember(allPlaces, filterQuery) {
        val q = filterQuery.trim().lowercase(Locale.getDefault())
        if (q.isBlank()) allPlaces
        else allPlaces.filter {
            it.name.lowercase(Locale.getDefault()).contains(q) ||
                it.categoryHe.lowercase(Locale.getDefault()).contains(q) ||
                it.cuisine.lowercase(Locale.getDefault()).contains(q) ||
                it.kosherStatus.lowercase(Locale.getDefault()).contains(q)
        }
    }

    val current = selectedPlace
    if (current != null) {
        // Detail view for tapped food shop
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${current.emoji} ${current.name}",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "לרשימה",
                    color = cyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(glassBg)
                        .border(1.dp, cyan.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .clickable { selectedPlace = null }
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(glassBg)
                    .border(1.2.dp, glassBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val catLine = if (current.cuisine.isNotBlank()) "${current.categoryHe} • ${current.cuisine}" else current.categoryHe
                Text(text = catLine, color = gold, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

                // Kosher status
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (current.kosherKnown) Color(0x3310B981) else Color(0x33FFB74D))
                        .border(
                            1.dp,
                            if (current.kosherKnown) emerald.copy(alpha = 0.7f) else gold.copy(alpha = 0.6f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(10.dp)
                ) {
                    Text(
                        text = "כשרות",
                        color = if (current.kosherKnown) emerald else gold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = current.kosherStatus,
                        color = Color.White,
                        fontSize = 14.sp
                    )
                }

                // Location & distance
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text = "מיקום", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(text = current.address, color = Color.White, fontSize = 14.sp)
                    Text(
                        text = "מרחק: ${current.distanceMeters} מ׳ • כ־${current.walkMinutes} דקות הליכה",
                        color = Color(0xFFB8D4F0),
                        fontSize = 13.sp
                    )
                }

                if (current.openingHours.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(text = "שעות פתיחה", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(text = current.openingHours, color = Color(0xFFEAF3FF), fontSize = 13.sp)
                    }
                }

                if (current.phone.isNotBlank()) {
                    Text(
                        text = "\uD83D\uDCDE חיוג: ${current.phone}",
                        color = emerald,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { NearbyFoodClient.openDialer(ctx, current.phone) }
                            .padding(vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "איך תרצה להגיע לשם?",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )

            val destCoord = "${current.lat},${current.lon}"

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onNavigateInApp(0, destCoord) },
                    colors = ButtonDefaults.buttonColors(containerColor = gold.copy(alpha = 0.88f), contentColor = Color(0xFF0A1018)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("\uD83D\uDE97 ווייז", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { onNavigateInApp(1, destCoord) },
                    colors = ButtonDefaults.buttonColors(containerColor = cyan.copy(alpha = 0.9f), contentColor = Color(0xFF041018)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("\uD83D\uDEB6 הליכה", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { NearbyFoodClient.openExternalTransit(ctx, current.lat, current.lon) },
                    colors = ButtonDefaults.buttonColors(containerColor = emerald.copy(alpha = 0.9f), contentColor = Color(0xFF041018)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("\uD83D\uDE8C אוטובוס", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(glassBg)
                        .border(1.dp, gold.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .clickable { NearbyFoodClient.openExternalWaze(ctx, current.lat, current.lon) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("פתח באפליקציית ווייז", color = gold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(glassBg)
                        .border(1.dp, cyan.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .clickable { onNavigateInApp(2, "") }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("קווי אוטובוס באפליקציה", color = cyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        return
    }

    // List view of all food shops within 15 minutes walking
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "\uD83C\uDF54 אוכל קרוב (עד 15 דק׳ הליכה)",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "רענון",
                color = gold,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(glassBg)
                    .border(1.dp, gold.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .clickable { loadFood() }
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            placeholder = { Text("סנן לפי שם, סוג אוכל או כשרות...", color = Color(0xFF94A3B8), fontSize = 13.sp) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = cyan,
                unfocusedBorderColor = glassBorder,
                cursorColor = gold
            ),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = statusText,
            color = Color(0xFFB8D4F0),
            fontSize = 12.sp,
            textAlign = TextAlign.Start,
            modifier = Modifier.fillMaxWidth()
        )

        if (loading) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = cyan)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filtered.forEach { place ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                            .clickable { selectedPlace = place }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${place.emoji} ${place.name}",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${place.walkMinutes} דק׳ • ${place.distanceMeters}מ׳",
                                color = gold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = place.categoryHe,
                                color = cyan,
                                fontSize = 12.sp
                            )
                            Text(
                                text = if (place.kosherKnown) place.kosherStatus else "כשרות לא צוינה",
                                color = if (place.kosherKnown) emerald else Color(0xFFFFB74D),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}
