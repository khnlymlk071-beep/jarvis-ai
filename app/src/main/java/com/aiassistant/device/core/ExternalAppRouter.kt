package com.aiassistant.device.core

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.aiassistant.device.service.JarvisAccessibilityService
import com.aiassistant.device.service.PendingUiActionType
import java.util.Locale

/**
 * Ultra-fast (<50ms) Direct Intent, Deep Link, and cached PackageManager app router.
 * Handles YouTube, TikTok, Gemini, Settings sub-screens, Google Play, Google Search,
 * Gangstar 4, Nearby Bus, and any installed launcher app on the device.
 */
object ExternalAppRouter {

    private const val PKG_YOUTUBE = "com.google.android.youtube"
    private const val PKG_TIKTOK_GLOBAL = "com.zhiliaoapp.musically"
    private const val PKG_TIKTOK_ASIA = "com.ss.android.ugc.trill"
    private const val PKG_GEMINI = "com.google.android.apps.bard"
    private const val PKG_PLAY_STORE = "com.android.vending"
    private const val PKG_GOOGLE = "com.google.android.googlequicksearchbox"
    private const val PKG_GANGSTAR_4 = "com.gameloft.android.ANMP.GloftGGHM"

    @Volatile
    private var appCache: Map<String, String> = emptyMap()

    @Volatile
    private var cacheTimeMs: Long = 0L

    fun tryRoute(context: Context, raw: String): String? {
        val text = raw.trim()
        val low = text.lowercase(Locale.getDefault())
        if (low.isBlank()) return null

        // 1. YouTube search / play first video (direct ACTION_SEARCH intent — zero typing!)
        parsePrefixedQuery(
            text,
            listOf(
                "חפש ביוטיוב", "תחפש ביוטיוב", "חיפוש ביוטיוב", "תמצא ביוטיוב",
                "תנגן ביוטיוב", "נגן ביוטיוב", "שים ביוטיוב", "פתח ביוטיוב", "youtube"
            )
        )?.let { query ->
            val autoPlay = low.contains("תנגן") || low.contains("נגן") || low.contains("שים")
            return searchYouTube(context, query, autoPlayFirst = autoPlay)
        }

        // 2. TikTok search
        parsePrefixedQuery(
            text,
            listOf("חפש בטיקטוק", "תחפש בטיקטוק", "חיפוש בטיקטוק", "תמצא בטיקטוק", "tiktok")
        )?.let { query ->
            return searchTikTok(context, query)
        }

        // 3. Gemini ask prompt
        parsePrefixedQuery(
            text,
            listOf("תשאל בג׳מיני", "שאל בג׳מיני", "תשאל בגמיני", "שאל בגמיני", "חפש בג׳מיני", "חפש בגמיני", "תכתוב בג׳מיני")
        )?.let { prompt ->
            return askGeminiApp(context, prompt)
        }

        // 4. Google Play search
        parsePrefixedQuery(
            text,
            listOf(
                "חפש בגוגל פליי", "תחפש בגוגל פליי", "חפש בחנות פליי", "חפש בחנות",
                "תוריד", "הורד אפליקציה", "חפש אפליקציה"
            )
        )?.let { query ->
            return searchPlayStore(context, query)
        }

        // 5. Google web search
        parsePrefixedQuery(
            text,
            listOf("חפש בגוגל", "תחפש בגוגל", "חיפוש בגוגל", "גוגל על")
        )?.let { query ->
            return searchGoogle(context, query)
        }

        // 6. Direct Settings sub-screens (Wi-Fi, Bluetooth, Battery, Display, Sound, etc.)
        routeSettingsSubScreen(context, low)?.let { return it }

        // 7. Explicit app open commands ("פתח ...")
        val isOpen = low.startsWith("פתח ") || low.startsWith("תפתח ") || low.startsWith("הפעל ") ||
            low.startsWith("תפעיל ") || low.startsWith("כנס ל") || low.startsWith("תכנס ל") ||
            low.startsWith("open ") || low.contains("פתח את ") || low.contains("תפתח את ")
        if (isOpen) {
            return openTargetApp(context, low)
        }

        // 8. Standalone shortcuts without "פתח"
        when {
            low == "יוטיוב" || low == "youtube" -> return openPackageOrFallback(context, listOf(PKG_YOUTUBE), "יוטיוב")
            low == "טיקטוק" || low == "tiktok" -> return openPackageOrFallback(context, listOf(PKG_TIKTOK_GLOBAL, PKG_TIKTOK_ASIA), "טיקטוק")
            low == "ג׳מיני" || low == "גמיני" || low == "gemini" -> return openPackageOrFallback(context, listOf(PKG_GEMINI), "ג׳מיני")
            low == "גנגסטר 4" || low == "גנגסטאר 4" || low == "gangstar 4" || low == "גנגסטר" -> {
                return openPackageOrFallback(context, listOf(PKG_GANGSTAR_4), "Gangstar 4", labelHints = listOf("gangstar", "גנגסטר"))
            }
            low == "גוגל פליי" || low == "חנות פליי" || low == "play store" -> return openPackageOrFallback(context, listOf(PKG_PLAY_STORE), "Google Play")
            low == "גוגל" || low == "google" -> return openPackageOrFallback(context, listOf(PKG_GOOGLE), "Google")
            low == "הגדרות" || low == "settings" -> return launchSettingsAction(context, Settings.ACTION_SETTINGS, "הגדרות")
        }

        return null
    }

    fun searchYouTube(context: Context, query: String, autoPlayFirst: Boolean = false): String {
        val clean = query.trim()
        if (clean.isBlank()) {
            return openPackageOrFallback(context, listOf(PKG_YOUTUBE), "יוטיוב")
        }
        if (autoPlayFirst && JarvisAccessibilityService.isEnabled(context)) {
            JarvisAccessibilityService.queueAction(
                PendingUiActionType.CLICK_FIRST_YOUTUBE_RESULT,
                query = clean,
                targetPackage = PKG_YOUTUBE
            )
        }
        val intent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(PKG_YOUTUBE)
            putExtra(SearchManager.QUERY, clean)
            putExtra("query", clean)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            if (autoPlayFirst && JarvisAccessibilityService.isEnabled(context)) {
                "פותח את יוטיוב על ״$clean״ ומנגן את התוצאה הראשונה."
            } else {
                "פותח חיפוש ביוטיוב: ״$clean״."
            }
        } catch (_: Throwable) {
            // Fallback to HTTPS YouTube search URL
            val urlIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(clean)}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            try {
                context.startActivity(urlIntent)
                "פותח חיפוש ביוטיוב: ״$clean״."
            } catch (_: Throwable) {
                "אפליקציית YouTube לא זמינה במכשיר."
            }
        }
    }

    fun searchTikTok(context: Context, query: String): String {
        val pkg = listOf(PKG_TIKTOK_GLOBAL, PKG_TIKTOK_ASIA).firstOrNull { isInstalled(context, it) }
            ?: return "אפליקציית TikTok לא מותקנת במכשיר."
        if (query.isNotBlank() && JarvisAccessibilityService.isEnabled(context)) {
            JarvisAccessibilityService.queueAction(
                PendingUiActionType.SEARCH_TIKTOK,
                query = query.trim(),
                targetPackage = pkg
            )
        }
        return openPackageOrFallback(context, listOf(pkg), "TikTok").let {
            if (query.isNotBlank() && JarvisAccessibilityService.isEnabled(context)) {
                "פותח TikTok ומחפש ״${query.trim()}״."
            } else if (query.isNotBlank()) {
                "פתחתי TikTok. לחיפוש אוטומטי בתוך TikTok הפעל את שירות הנגישות בהגדרות ג׳רוויס."
            } else {
                it
            }
        }
    }

    fun askGeminiApp(context: Context, prompt: String): String {
        if (!isInstalled(context, PKG_GEMINI)) {
            return "אפליקציית Gemini לא מותקנת במכשיר."
        }
        if (prompt.isNotBlank() && JarvisAccessibilityService.isEnabled(context)) {
            JarvisAccessibilityService.queueAction(
                PendingUiActionType.TYPE_AND_SEND_GEMINI,
                query = prompt.trim(),
                targetPackage = PKG_GEMINI
            )
        }
        val opened = openPackageOrFallback(context, listOf(PKG_GEMINI), "Gemini")
        return if (prompt.isNotBlank() && JarvisAccessibilityService.isEnabled(context)) {
            "פותח Gemini ושולח את השאלה שלך."
        } else if (prompt.isNotBlank()) {
            "פתחתי Gemini. להקלדה ושליחה אוטומטית הפעל את שירות הנגישות בהגדרות ג׳רוויס."
        } else {
            opened
        }
    }

    fun searchPlayStore(context: Context, query: String): String {
        val clean = query.trim()
        val uri = if (clean.isBlank()) {
            Uri.parse("market://home")
        } else {
            Uri.parse("market://search?q=${Uri.encode(clean)}&c=apps")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(PKG_PLAY_STORE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            if (clean.isBlank()) "פותח Google Play." else "מחפש ב־Google Play: ״$clean״."
        } catch (_: Throwable) {
            openPackageOrFallback(context, listOf(PKG_PLAY_STORE), "Google Play")
        }
    }

    fun searchGoogle(context: Context, query: String): String {
        val clean = query.trim()
        if (clean.isBlank()) {
            return openPackageOrFallback(context, listOf(PKG_GOOGLE), "Google")
        }
        val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, clean)
            setPackage(PKG_GOOGLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            "מחפש בגוגל: ״$clean״."
        } catch (_: Throwable) {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(clean)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallback)
                "מחפש בגוגל: ״$clean״."
            } catch (_: Throwable) {
                "אפליקציית Google לא זמינה."
            }
        }
    }

    private fun routeSettingsSubScreen(context: Context, low: String): String? {
        val wantsSettings = low.contains("הגדרות") || low.contains("settings") ||
            low.startsWith("פתח ") || low.startsWith("תפתח ") || low.startsWith("כנס ל")
        if (!wantsSettings) return null
        return when {
            low.contains("וייפיי") || low.contains("וויפי") || low.contains("wifi") || low.contains("wi-fi") ->
                launchSettingsAction(context, Settings.ACTION_WIFI_SETTINGS, "הגדרות Wi-Fi")
            low.contains("בלוטוס") || low.contains("בלוטות") || low.contains("bluetooth") ->
                launchSettingsAction(context, Settings.ACTION_BLUETOOTH_SETTINGS, "הגדרות Bluetooth")
            low.contains("סוללה") || low.contains("battery") ->
                launchSettingsAction(context, Intent.ACTION_POWER_USAGE_SUMMARY, "הגדרות סוללה")
            low.contains("תצוגה") || low.contains("בהירות") || low.contains("display") ->
                launchSettingsAction(context, Settings.ACTION_DISPLAY_SETTINGS, "הגדרות תצוגה")
            low.contains("צליל") || low.contains("שמע") || low.contains("ווליום") && low.contains("הגדרות") ->
                launchSettingsAction(context, Settings.ACTION_SOUND_SETTINGS, "הגדרות צליל")
            low.contains("אחסון") || low.contains("storage") ->
                launchSettingsAction(context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "הגדרות אחסון")
            low.contains("נגישות") || low.contains("accessibility") ->
                launchSettingsAction(context, Settings.ACTION_ACCESSIBILITY_SETTINGS, "הגדרות נגישות")
            low.contains("מיקום") || low.contains("location") ->
                launchSettingsAction(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS, "הגדרות מיקום")
            low.contains("אפליקציות") && low.contains("הגדרות") ->
                launchSettingsAction(context, Settings.ACTION_APPLICATION_SETTINGS, "הגדרות אפליקציות")
            else -> null
        }
    }

    private fun openTargetApp(context: Context, low: String): String? {
        val known: List<Triple<List<String>, List<String>, String>> = listOf(
            Triple(listOf("יוטיוב", "youtube"), listOf(PKG_YOUTUBE), "YouTube"),
            Triple(listOf("טיקטוק", "טיק טוק", "tiktok"), listOf(PKG_TIKTOK_GLOBAL, PKG_TIKTOK_ASIA), "TikTok"),
            Triple(listOf("ג׳מיני", "גמיני", "gemini"), listOf(PKG_GEMINI), "Gemini"),
            Triple(listOf("גוגל פליי", "חנות פליי", "play store", "פליי"), listOf(PKG_PLAY_STORE), "Google Play"),
            Triple(listOf("גוגל", "google"), listOf(PKG_GOOGLE), "Google"),
            Triple(listOf("גנגסטר 4", "גנגסטאר 4", "גנגסטר", "גנגסטאר", "gangstar 4", "gangstar", "המשחק"), listOf(PKG_GANGSTAR_4), "Gangstar 4"),
            Triple(listOf("הגדרות", "settings"), listOf("com.android.settings"), "הגדרות"),
            Triple(listOf("כרום", "chrome"), listOf("com.android.chrome"), "Chrome"),
            Triple(listOf("וואטסאפ", "ווטסאפ", "whatsapp"), listOf("com.whatsapp"), "WhatsApp"),
            Triple(listOf("מפות גוגל", "google maps"), listOf("com.google.android.apps.maps"), "Google Maps"),
            Triple(listOf("אוטובוס קרוב"), emptyList(), "אוטובוס קרוב"),
            Triple(listOf("תפילון"), emptyList(), "תפילון"),
            Triple(listOf("רדיו"), emptyList(), "רדיו FM"),
            Triple(listOf("רשמקול"), emptyList(), "רשמקול"),
            Triple(listOf("temu", "טמו"), emptyList(), "Temu")
        )
        for ((aliases, pkgs, display) in known) {
            if (aliases.any { low.contains(it) }) {
                return openPackageOrFallback(context, pkgs, display, labelHints = aliases)
            }
        }

        // Dynamic cached launcher search for any other installed app
        val target = low
            .replace(Regex("""^(פתח את|תפתח את|פתח|תפתח|הפעל|תפעיל|כנס ל|תכנס ל|open)\s+"""), "")
            .trim()
        if (target.length >= 2) {
            val foundPkg = findPackageByLabel(context, listOf(target))
            if (foundPkg != null) {
                return launchPackage(context, foundPkg, target)
            }
        }
        return null
    }

    private fun openPackageOrFallback(
        context: Context,
        packages: List<String>,
        displayName: String,
        labelHints: List<String> = emptyList()
    ): String {
        for (pkg in packages) {
            if (pkg.isNotBlank() && isInstalled(context, pkg)) {
                return launchPackage(context, pkg, displayName)
            }
        }
        val byLabel = findPackageByLabel(context, labelHints + displayName.lowercase(Locale.getDefault()))
        if (byLabel != null) {
            return launchPackage(context, byLabel, displayName)
        }
        return "האפליקציה $displayName לא נמצאה במכשיר."
    }

    private fun launchPackage(context: Context, pkg: String, displayName: String): String {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "לא ניתן לפתוח את $displayName."
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            "פותח $displayName."
        } catch (_: Throwable) {
            "שגיאה בפתיחת $displayName."
        }
    }

    private fun launchSettingsAction(context: Context, action: String, label: String): String {
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return try {
            context.startActivity(intent)
            "פותח $label."
        } catch (_: Throwable) {
            val fallback = Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            try {
                context.startActivity(fallback)
                "פותח הגדרות."
            } catch (_: Throwable) {
                "לא ניתן לפתוח הגדרות."
            }
        }
    }

    private fun isInstalled(context: Context, pkg: String): Boolean {
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (_: Throwable) {
            false
        }
    }

    private fun findPackageByLabel(context: Context, hints: List<String>): String? {
        val cache = getOrBuildAppCache(context)
        val cleanHints = hints.map { it.lowercase(Locale.getDefault()).trim() }.filter { it.length >= 2 }
        for (hint in cleanHints) {
            cache[hint]?.let { return it }
            cache.entries.firstOrNull { (label, _) ->
                label.contains(hint) || hint.contains(label)
            }?.let { return it.value }
        }
        return null
    }

    private fun getOrBuildAppCache(context: Context): Map<String, String> {
        val now = System.currentTimeMillis()
        if (appCache.isNotEmpty() && now - cacheTimeMs < 5 * 60_000L) {
            return appCache
        }
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try {
            pm.queryIntentActivities(mainIntent, 0)
        } catch (_: Throwable) {
            emptyList()
        }
        val map = LinkedHashMap<String, String>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            val label = try {
                info.loadLabel(pm).toString().lowercase(Locale.getDefault()).trim()
            } catch (_: Throwable) {
                ""
            }
            if (label.isNotBlank()) {
                map[label] = pkg
            }
        }
        appCache = map
        cacheTimeMs = now
        return map
    }

    private fun parsePrefixedQuery(raw: String, prefixes: List<String>): String? {
        val low = raw.lowercase(Locale.getDefault())
        for (p in prefixes) {
            val idx = low.indexOf(p)
            if (idx >= 0) {
                val after = raw.substring(idx + p.length)
                    .trimStart(' ', ':', '-', '־', '״', '"')
                    .trimEnd(' ', '.', '?', '!')
                if (after.isNotBlank()) return after
            }
        }
        return null
    }
}
