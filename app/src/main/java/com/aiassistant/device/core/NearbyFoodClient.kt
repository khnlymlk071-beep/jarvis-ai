package com.aiassistant.device.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class NearbyFoodPlace(
    val id: Long,
    val name: String,
    val categoryHe: String,
    val emoji: String,
    val kosherStatus: String,
    val kosherKnown: Boolean,
    val address: String,
    val lat: Double,
    val lon: Double,
    val distanceMeters: Int,
    val walkMinutes: Int,
    val openingHours: String,
    val phone: String,
    val cuisine: String
)

object NearbyFoodClient {
    /** Emits true when the user asks for nearby food by voice so the UI opens the food panel immediately. */
    val openFoodPanelRequest = MutableStateFlow(false)

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val overpassEndpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )

    private const val MAX_WALK_MINUTES = 15
    private const val SEARCH_RADIUS_METERS = 1200

    suspend fun fetchNearbyFood(lat: Double, lon: Double): Result<List<NearbyFoodPlace>> =
        withContext(Dispatchers.IO) {
            val query = buildString {
                append("[out:json][timeout:18];(")
                append("node[\"amenity\"~\"^(restaurant|fast_food|cafe|bakery|ice_cream|food_court|bar|pub|juice_bar|pastry)$\"](around:$SEARCH_RADIUS_METERS,$lat,$lon);")
                append("way[\"amenity\"~\"^(restaurant|fast_food|cafe|bakery|ice_cream|food_court|bar|pub|juice_bar|pastry)$\"](around:$SEARCH_RADIUS_METERS,$lat,$lon);")
                append("node[\"shop\"~\"^(bakery|confectionery|pastry|deli|convenience|supermarket|greengrocer|butcher|spices|chocolate|coffee|tea|dairy|seafood|health_food|frozen_food|food|beverages)$\"](around:$SEARCH_RADIUS_METERS,$lat,$lon);")
                append("way[\"shop\"~\"^(bakery|confectionery|pastry|deli|convenience|supermarket|greengrocer|butcher|spices|chocolate|coffee|tea|dairy|seafood|health_food|frozen_food|food|beverages)$\"](around:$SEARCH_RADIUS_METERS,$lat,$lon);")
                append(");out center 180;")
            }

            var lastError: Throwable? = null
            for (endpoint in overpassEndpoints) {
                try {
                    val body = ("data=" + URLEncoder.encode(query, "UTF-8"))
                        .toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())
                    val req = Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", "JarvisAndroid/2.4 (personal assistant)")
                        .post(body)
                        .build()

                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            lastError = IllegalStateException("שגיאת שרת מפות (${resp.code})")
                            return@use
                        }
                        val raw = resp.body?.string().orEmpty()
                        val parsed = parseOverpassResponse(raw, lat, lon)
                        return@withContext Result.success(parsed)
                    }
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            Result.failure(lastError ?: IllegalStateException("לא ניתן להתחבר לשרת המפות כרגע"))
        }

    private fun parseOverpassResponse(raw: String, originLat: Double, originLon: Double): List<NearbyFoodPlace> {
        val root = JSONObject(raw)
        val elements = root.optJSONArray("elements") ?: return emptyList()
        val seenKeys = HashSet<String>()
        val results = ArrayList<NearbyFoodPlace>()

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tags = el.optJSONObject("tags") ?: continue

            val name = sequenceOf(
                tags.optString("name:he"),
                tags.optString("name"),
                tags.optString("brand:he"),
                tags.optString("brand")
            ).firstOrNull { it.isNotBlank() }?.trim() ?: continue

            val itemLat = if (el.has("lat")) el.optDouble("lat") else el.optJSONObject("center")?.optDouble("lat") ?: continue
            val itemLon = if (el.has("lon")) el.optDouble("lon") else el.optJSONObject("center")?.optDouble("lon") ?: continue
            if (itemLat.isNaN() || itemLon.isNaN()) continue

            val distM = haversineMeters(originLat, originLon, itemLat, itemLon)
            // Estimate real walking time with 1.25x street detour factor at ~80 m/min (4.8 km/h)
            val walkMin = ceil((distM * 1.25) / 80.0).toInt().coerceAtLeast(1)
            if (walkMin > MAX_WALK_MINUTES) continue

            val dedupKey = "${name.lowercase(Locale.getDefault())}_${(itemLat * 1000).toInt()}_${(itemLon * 1000).toInt()}"
            if (!seenKeys.add(dedupKey)) continue

            val amenity = tags.optString("amenity").lowercase(Locale.US)
            val shop = tags.optString("shop").lowercase(Locale.US)
            val cuisine = tags.optString("cuisine")
            val (categoryHe, emoji) = classifyPlace(amenity, shop, cuisine, name)

            val (kosherStatus, kosherKnown) = extractKosher(tags, name)
            val address = buildAddress(tags, distM)
            val hours = tags.optString("opening_hours").trim()
            val phone = sequenceOf(
                tags.optString("phone"),
                tags.optString("contact:phone"),
                tags.optString("mobile")
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()

            results.add(
                NearbyFoodPlace(
                    id = el.optLong("id", i.toLong()),
                    name = name,
                    categoryHe = categoryHe,
                    emoji = emoji,
                    kosherStatus = kosherStatus,
                    kosherKnown = kosherKnown,
                    address = address,
                    lat = itemLat,
                    lon = itemLon,
                    distanceMeters = distM,
                    walkMinutes = walkMin,
                    openingHours = hours,
                    phone = phone,
                    cuisine = translateCuisine(cuisine)
                )
            )
        }

        return results.sortedBy { it.distanceMeters }
    }

    private fun classifyPlace(amenity: String, shop: String, cuisine: String, name: String): Pair<String, String> {
        val low = name.lowercase(Locale.getDefault())
        val cuis = cuisine.lowercase(Locale.US)
        return when {
            cuis.contains("pizza") || low.contains("פיצה") -> "פיצרייה" to "\uD83C\uDF55"
            cuis.contains("burger") || low.contains("בורגר") -> "המבורגר" to "\uD83C\uDF54"
            low.contains("שווארמה") || low.contains("פלאפל") -> "שווארמה / פלאפל" to "\uD83E\uDD59"
            low.contains("סושי") || cuis.contains("sushi") -> "סושי" to "\uD83C\uDF63"
            amenity == "bakery" || shop == "bakery" || shop == "pastry" || low.contains("מאפי") || low.contains("קונדיטור") -> "מאפייה / קונדיטוריה" to "\uD83E\uDD50"
            amenity == "cafe" || shop == "coffee" || shop == "tea" -> "בית קפה" to "\u2615"
            amenity == "ice_cream" || shop == "confectionery" || shop == "chocolate" -> "גלידרייה / מתוקים" to "\uD83C\uDF66"
            amenity == "fast_food" -> "מזון מהיר" to "\uD83C\uDF5F"
            amenity == "restaurant" || amenity == "food_court" -> "מסעדה" to "\uD83C\uDF7D\uFE0F"
            amenity == "bar" || amenity == "pub" -> "בר / פאב" to "\uD83C\uDF7B"
            amenity == "juice_bar" || shop == "beverages" -> "מיצים / שתייה" to "\uD83E\uDDC3"
            shop == "deli" || shop == "butcher" -> "מעדנייה / קצבייה" to "\uD83E\uDD69"
            shop == "supermarket" -> "סופרמרקט" to "\uD83D\uDED2"
            shop == "convenience" || shop == "food" -> "מכולת / מזון" to "\uD83C\uDFEA"
            shop == "greengrocer" -> "ירקות ופירות" to "\uD83E\uDD57"
            shop == "dairy" -> "חנות חלבית / גבינות" to "\uD83E\uDDC0"
            shop == "health_food" -> "חנות טבע" to "\uD83C\uDF31"
            else -> "אוכל" to "\uD83C\uDF74"
        }
    }

    private fun extractKosher(tags: JSONObject, name: String): Pair<String, Boolean> {
        val cert = sequenceOf(
            tags.optString("kosher:certification"),
            tags.optString("hechsher"),
            tags.optString("kosher:authority"),
            tags.optString("certification")
        ).firstOrNull { it.isNotBlank() }?.trim()

        val dietKosher = tags.optString("diet:kosher").trim().lowercase(Locale.US)
        val kosherTag = tags.optString("kosher").trim().lowercase(Locale.US)
        val combinedText = "$name ${tags.optString("description")} ${tags.optString("note")}"

        if (!cert.isNullOrBlank()) {
            return "כשר • $cert" to true
        }

        val knownHechsherim = listOf(
            "העדה החרדית",
            "בד\u0022ץ",
            "בד״ץ",
            "בדץ",
            "הרב לנדא",
            "לנדא",
            "שארית ישראל",
            "הרב רובין",
            "רובין",
            "בית יוסף",
            "מחפוד",
            "חוג חתם סופר",
            "חתם סופר",
            "רבנות מהדרין",
            "מהדרין",
            "רבנות",
            "כשר לפסח",
            "כשר"
        )
        for (h in knownHechsherim) {
            if (combinedText.contains(h)) {
                val extra = when {
                    combinedText.contains("חלב ישראל") -> " (חלב ישראל)"
                    combinedText.contains("חלבי") -> " (חלבי)"
                    combinedText.contains("בשרי") -> " (בשרי)"
                    combinedText.contains("פרווה") -> " (פרווה)"
                    else -> ""
                }
                return "מצוין בשם/תיאור: $h$extra" to true
            }
        }

        return when {
            dietKosher == "only" || kosherTag == "yes" || dietKosher == "yes" ->
                "כשר (ללא פירוט גוף הכשר במפה)" to true
            dietKosher == "no" || kosherTag == "no" ->
                "לא כשר (לפי המפה)" to true
            else ->
                "לא צוין במפה (מומלץ לוודא במקום)" to false
        }
    }

    private fun buildAddress(tags: JSONObject, distMeters: Int): String {
        val street = sequenceOf(
            tags.optString("addr:street:he"),
            tags.optString("addr:street")
        ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val house = tags.optString("addr:housenumber").trim()
        val city = sequenceOf(
            tags.optString("addr:city:he"),
            tags.optString("addr:city")
        ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()

        val parts = mutableListOf<String>()
        if (street.isNotBlank()) {
            parts.add(if (house.isNotBlank()) "$street $house" else street)
        }
        if (city.isNotBlank()) parts.add(city)
        return if (parts.isNotEmpty()) parts.joinToString(", ") else "מרחק $distMeters מ׳ מהמיקום שלך"
    }

    private fun translateCuisine(raw: String): String {
        if (raw.isBlank()) return ""
        val map = mapOf(
            "pizza" to "פיצה",
            "burger" to "המבורגר",
            "falafel" to "פלאפל",
            "shawarma" to "שווארמה",
            "sushi" to "סושי",
            "italian" to "איטלקי",
            "asian" to "אסייתי",
            "israeli" to "ישראלי",
            "middle_eastern" to "מזרח תיכוני",
            "coffee_shop" to "קפה",
            "ice_cream" to "גלידה",
            "bakery" to "מאפים",
            "sandwich" to "כריכים",
            "kebab" to "קבב",
            "mexican" to "מקסיקני",
            "chinese" to "סיני",
            "meat" to "בשרים",
            "dairy" to "חלבי"
        )
        return raw.split(";", ",")
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotBlank() }
            .map { map[it] ?: it }
            .distinct()
            .take(3)
            .joinToString(" • ")
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return (2 * r * asin(sqrt(a))).toInt()
    }

    fun openExternalWaze(context: Context, lat: Double, lon: Double) {
        try {
            val wazeIntent = Intent(Intent.ACTION_VIEW, Uri.parse("waze://?ll=$lat,$lon&navigate=yes"))
            wazeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(wazeIntent)
        } catch (_: Throwable) {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes"))
            web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(web)
        }
    }

    fun openExternalTransit(context: Context, lat: Double, lon: Double) {
        try {
            val url = "https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=transit"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {}
    }

    fun openDialer(context: Context, phone: String) {
        if (phone.isBlank()) return
        try {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {}
    }
}
