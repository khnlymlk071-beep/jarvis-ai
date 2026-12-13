package com.aiassistant.device.agent

import android.content.Context
import com.aiassistant.device.data.MemoryManager
import com.aiassistant.device.data.PreferencesManager
import com.aiassistant.device.service.AssistantNotificationListenerService
import com.aiassistant.device.tools.AppInstallerTool
import com.aiassistant.device.tools.AppLauncherTool
import com.aiassistant.device.tools.CalendarTool
import com.aiassistant.device.tools.CallLogTool
import com.aiassistant.device.tools.CameraTool
import com.aiassistant.device.tools.ContactsTool
import com.aiassistant.device.tools.DeviceControlTool
import com.aiassistant.device.tools.FileSystemTool
import com.aiassistant.device.tools.GoogleWorkspaceTool
import com.aiassistant.device.tools.LocationTool
import com.aiassistant.device.tools.ScreenControlTool
import com.aiassistant.device.tools.SeniorAdvisorTool
import com.aiassistant.device.tools.ShellTool
import com.aiassistant.device.tools.SmsTool
import com.aiassistant.device.tools.WebKnowledgeTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class ToolExecutionResult(
    val json: JSONObject,
    val imageBase64: String? = null
)

class ToolRegistry(
    private val context: Context,
    private val prefs: PreferencesManager,
    private val apiClient: GeminiApiClient,
    private val memoryManager: MemoryManager
) {
    private val fileTool = FileSystemTool(context)
    private val shellTool = ShellTool()
    private val appLauncherTool = AppLauncherTool(context)
    private val appInstallerTool = AppInstallerTool(context)
    private val screenControlTool = ScreenControlTool()
    private val contactsTool = ContactsTool(context)
    private val calendarTool = CalendarTool(context)
    private val smsTool = SmsTool(context)
    private val callLogTool = CallLogTool(context)
    private val locationTool = LocationTool(context)
    private val deviceControlTool = DeviceControlTool(context)
    private val cameraTool = CameraTool(context)
    private val appContext = context.applicationContext
    private val seniorAdvisorTool = SeniorAdvisorTool(apiClient, prefs)
    var onBackgroundAgentResult: ((String) -> Unit)? = null
    private val webKnowledgeTool = WebKnowledgeTool(prefs)
    private val workspaceTool = GoogleWorkspaceTool(context, prefs)

    private val sensitiveTools = setOf(
        "run_shell_command",
        "write_file",
        "delete_file",
        "send_sms",
        "make_phone_call",
        "download_and_install_apk",
        "gmail_send_email"
    )

    private fun dispatchBackgroundWorker(goal: String, model: String): JSONObject {
        val mdl = model.ifBlank { prefs.modelName }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val subContents = JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", goal)))
                })
                val res = apiClient.generateContent(
                    apiKey = prefs.apiKey,
                    model = mdl,
                    systemInstruction = "You are J.A.R.V.I.S. Background Worker Agent. Complete the task concisely and return only the key facts/result.",
                    contents = subContents,
                    tools = JSONArray(),
                    disableThinking = !mdl.contains("pro", ignoreCase = true)
                )
                val out = res.getOrNull()?.text ?: res.exceptionOrNull()?.message ?: "המשימה הושלמה."
                onBackgroundAgentResult?.invoke("[משימת רקע הושלמה]: $out")
            } catch (e: Throwable) {
                onBackgroundAgentResult?.invoke("[שגיאת משימת רקע]: ${e.message}")
            }
        }
        return JSONObject()
            .put("status", "dispatched_in_background")
            .put("note", "Tell the user briefly you are handling it now, and keep listening.")
    }

    private suspend fun executeExpertDebate(topic: String): JSONObject = coroutineScope {
        try {
            val proJob = async(Dispatchers.IO) {
                val c = JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", "Argue the best opportunities & upside for: $topic")))
                })
                apiClient.generateContent(prefs.apiKey, prefs.modelName, "Be concise and persuasive.", c, JSONArray(), true).getOrNull()?.text ?: ""
            }
            val conJob = async(Dispatchers.IO) {
                val c = JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", "Identify the biggest risks, hidden traps & downsides for: $topic")))
                })
                apiClient.generateContent(prefs.apiKey, prefs.modelName, "Be concise and critical.", c, JSONArray(), true).getOrNull()?.text ?: ""
            }
            val pro = proJob.await()
            val con = conJob.await()
            val verdict = seniorAdvisorTool.consult("Synthesize a sharp final recommendation from these 2 viewpoints on: $topic", "PRO: $pro\nCON: $con")
            JSONObject().put("pro", pro).put("con", con).put("verdict", verdict)
        } catch (e: Throwable) {
            JSONObject().put("error", e.message ?: "Debate failed")
        }
    }

    private suspend fun executeParallelSubAgents(tasksJsonStr: String): JSONObject = coroutineScope {
        try {
            val arr = JSONArray(tasksJsonStr)
            val count = arr.length().coerceAtMost(4)
            val jobs = (0 until count).map { idx ->
                async(Dispatchers.IO) {
                    val obj = arr.getJSONObject(idx)
                    val role = obj.optString("role", "Agent-${idx + 1}")
                    val goal = obj.optString("goal", "")
                    val mdl = obj.optString("model", prefs.modelName).ifBlank { prefs.modelName }
                    val subContents = JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", "Role: $role\nTask: $goal")))
                    })
                    val res = apiClient.generateContent(
                        apiKey = prefs.apiKey,
                        model = mdl,
                        systemInstruction = "You are a fast specialized sub-agent of ${prefs.assistantName}. Answer concisely and factually.",
                        contents = subContents,
                        tools = JSONArray(),
                        disableThinking = !mdl.contains("pro", ignoreCase = true)
                    )
                    JSONObject().apply {
                        put("role", role)
                        put("model", mdl)
                        put("result", res.getOrNull()?.text ?: res.exceptionOrNull()?.message ?: "failed")
                    }
                }
            }
            val outArr = JSONArray()
            jobs.forEach { outArr.put(it.await()) }
            JSONObject().put("parallelResults", outArr)
        } catch (e: Throwable) {
            JSONObject().put("error", e.message ?: "Parallel swarm failed")
        }
    }

    fun isSensitiveTool(name: String): Boolean = sensitiveTools.contains(name)

    fun getCompactToolDeclarations(): JSONArray {
        val fastSet = setOf(
            "launch_app", "open_url", "screen_get_ui_tree", "screen_click_text",
            "screen_type", "screen_swipe", "screen_take_screenshot", "web_search_grounding",
            "get_recent_notifications", "reply_to_notification", "get_device_status"
        )
        val full = getFunctionDeclarations()
        return JSONArray().apply {
            for (i in 0 until full.length()) {
                val obj = full.getJSONObject(i)
                if (fastSet.contains(obj.optString("name"))) put(obj)
            }
        }
    }

    fun getFunctionDeclarations(): JSONArray = JSONArray().apply {
        put(decl("get_current_location", "Get the device's current GPS latitude/longitude coordinates."))
        put(decl("get_recent_calls", "Read recent incoming, outgoing, and missed calls from the call log.", mapOf(
            "limit" to prop("integer", "Max calls to return (default 15)")
        )))
        put(decl("gmail_search_and_read", "Search emails from the user's Gmail account.", mapOf(
            "query" to prop("string", "Gmail search query (e.g. 'from:boss is:unread')"),
            "max_results" to prop("integer", "Max emails to fetch (default 5)")
        ), listOf("query")))
        put(decl("gmail_read_full_message", "Read the full body of a specific Gmail message by ID.", mapOf(
            "message_id" to prop("string", "Gmail message ID")
        ), listOf("message_id")))
        put(decl("gmail_send_email", "Send an email from the user's Gmail account.", mapOf(
            "to" to prop("string", "Recipient email address"),
            "subject" to prop("string", "Email subject"),
            "body" to prop("string", "Email body")
        ), listOf("to", "subject", "body")))
        put(decl("drive_search_files", "Search files in the user's Google Drive.", mapOf(
            "query" to prop("string", "Filename keyword to search")
        )))
        put(decl("google_contacts_search", "Search the user's Google Contacts in the cloud.", mapOf(
            "query" to prop("string", "Name, email, or phone query")
        ), listOf("query")))
        put(decl("google_tasks_list", "List incomplete tasks from the user's Google Tasks."))
        put(decl("google_tasks_create", "Create a new task in Google Tasks.", mapOf(
            "title" to prop("string", "Task title"),
            "notes" to prop("string", "Optional task notes")
        ), listOf("title")))
        put(decl("play_youtube", "Search and open a video or song on YouTube.", mapOf(
            "query" to prop("string", "Video or song search query")
        ), listOf("query")))
        put(decl("navigate_maps", "Start Google Maps turn-by-turn navigation to a destination.", mapOf(
            "destination" to prop("string", "Address or place name")
        ), listOf("destination")))
        put(decl("web_search_grounding", "Search the live internet using Google Search Grounding for up-to-date news, facts, weather, prices, tech docs, or any current info.", mapOf(
            "query" to prop("string", "Search query")
        ), listOf("query")))
        put(decl("fetch_webpage", "Download and read clean text content from a webpage URL.", mapOf(
            "url" to prop("string", "Full URL starting with http:// or https://")
        ), listOf("url")))
        put(decl("save_memory", "Save an enduring fact, user preference, routine, or project detail into J.A.R.V.I.S. long-term memory.", mapOf(
            "key" to prop("string", "Short snake_case key like 'preferred_language' or 'work_schedule'"),
            "fact" to prop("string", "Concise fact to remember")
        ), listOf("key", "fact")))
        put(decl("delete_memory", "Delete an outdated or incorrect fact from long-term memory.", mapOf(
            "key" to prop("string", "Memory key to remove")
        ), listOf("key")))
        put(decl("consult_senior_ai", "Consult the senior reasoning AI model (Pro) when you need deep analysis, complex coding, or a second opinion.", mapOf(
            "question" to prop("string", "The detailed question to ask the senior AI"),
            "context" to prop("string", "Relevant background context")
        ), listOf("question")))
        put(decl("dispatch_background_task", "ZERO-DELAY: Offload any multi-step, web research, or heavy task to a background Worker Agent so you can reply IMMEDIATELY in <1 second while the worker completes it in parallel.", mapOf(
            "goal" to prop("string", "Full task instructions for the background worker agent"),
            "model" to prop("string", "Optional model, e.g. gemini-3.5-flash-lite or gemini-3.8-flash")
        ), listOf("goal")))
        put(decl("run_expert_debate", "DEBATE MODE: Run 2 parallel expert agents (Pro/Optimizer vs. Skeptic/Risk) and synthesize a balanced gemini-3.8-flash verdict for big decisions.", mapOf(
            "topic" to prop("string", "The decision or complex question to debate")
        ), listOf("topic")))
        put(decl("run_parallel_agents", "Spawn up to 4 independent AI sub-agents in parallel so each handles one task simultaneously (e.g. one checks web, one checks notifications, one plans with gemini-3.8-flash) for maximum speed.", mapOf(
            "tasks_json" to prop("string", "JSON array of tasks, e.g. [{'role':'web','goal':'...','model':'gemini-3.5-flash-lite'}]")
        ), listOf("tasks_json")))
        put(decl("open_play_store", "Open Google Play Store to a specific app package or search query to download an app.", mapOf(
            "query_or_package" to prop("string", "App name to search or exact package name like com.whatsapp")
        ), listOf("query_or_package")))
        put(decl("download_and_install_apk", "Download an APK from a direct URL and launch the Android package installer.", mapOf(
            "apk_url" to prop("string", "Direct HTTPS URL to an .apk file")
        ), listOf("apk_url")))
        put(decl("get_device_status", "Get battery level, charging state, Wi-Fi status, Android version, media volume, and current time."))
        put(decl("capture_and_analyze_image", "Capture a photo using the device camera right now so you can see what is in front of the user.", mapOf(
            "use_front_camera" to prop("boolean", "True for selfie/front camera, false for rear camera (default false)")
        )))
        put(decl("open_camera", "Open the device camera app for photo or video.", mapOf(
            "video_mode" to prop("boolean", "True to open in video mode, false for photo mode")
        )))
        put(decl("reply_to_notification", "Reply directly to a recent chat notification (Google Chat, WhatsApp, SMS) using its notification reply action.", mapOf(
            "sender_or_app" to prop("string", "Sender name or app package (e.g. dynamite for Google Chat)"),
            "message" to prop("string", "Reply text to send")
        ), listOf("sender_or_app", "message")))
        put(decl("get_recent_notifications", "Read recent live notifications from apps like WhatsApp, Telegram, Gmail, etc.", mapOf(
            "limit" to prop("integer", "Max notifications to return (default 15)")
        )))
        put(decl("list_files", "List files and folders in a directory path.", mapOf(
            "path" to prop("string", "Directory path (leave empty for external storage root)")
        )))
        put(decl("read_file", "Read text contents of a file.", mapOf(
            "path" to prop("string", "Absolute file path")
        ), listOf("path")))
        put(decl("write_file", "Create or overwrite a text file.", mapOf(
            "path" to prop("string", "Absolute file path"),
            "content" to prop("string", "Text content to write")
        ), listOf("path", "content")))
        put(decl("delete_file", "Delete a file.", mapOf(
            "path" to prop("string", "Absolute file path")
        ), listOf("path")))
        put(decl("run_shell_command", "Execute a shell command on the device.", mapOf(
            "command" to prop("string", "Shell command to execute"),
            "use_root" to prop("boolean", "If true, attempt to run via su (for rooted devices)")
        ), listOf("command")))
        put(decl("list_installed_apps", "List installed launchable apps on the device.", mapOf(
            "query" to prop("string", "Optional filter by app name")
        )))
        put(decl("open_split_screen", "Open two apps side-by-side in Android Split Screen (requires Accessibility Service).", mapOf(
            "app1" to prop("string", "First app name or package, e.g. YouTube"),
            "app2" to prop("string", "Second app name or package, e.g. TikTok")
        ), listOf("app1", "app2")))
        put(decl("launch_app", "Launch an installed app by name or package name.", mapOf(
            "app_name_or_package" to prop("string", "App label or package name")
        ), listOf("app_name_or_package")))
        put(decl("open_url", "Open a website URL, YouTube link, or Google Maps URI.", mapOf(
            "url" to prop("string", "Full URL starting with http:// or https://")
        ), listOf("url")))
        put(decl("screen_take_screenshot", "Capture a real visual screenshot of the current phone screen so you can see images, maps, videos, and graphics on screen (Android 11+)."))
        put(decl("screen_get_ui_tree", "Read visible UI elements and text from the active screen via Accessibility Service."))
        put(decl("screen_click_text", "Click a visible UI element matching the given text or content description.", mapOf(
            "text" to prop("string", "Visible text of the button or element to click")
        ), listOf("text")))
        put(decl("screen_tap", "Tap at exact screen coordinates (x, y).", mapOf(
            "x" to prop("integer", "X coordinate in pixels"),
            "y" to prop("integer", "Y coordinate in pixels")
        ), listOf("x", "y")))
        put(decl("screen_swipe", "Swipe or scroll on screen from (x1, y1) to (x2, y2).", mapOf(
            "x1" to prop("integer", "Start X"),
            "y1" to prop("integer", "Start Y"),
            "x2" to prop("integer", "End X"),
            "y2" to prop("integer", "End Y")
        ), listOf("x1", "y1", "x2", "y2")))
        put(decl("screen_type_text", "Type text into the currently focused or first editable input field on screen.", mapOf(
            "text" to prop("string", "Text to type")
        ), listOf("text")))
        put(decl("screen_global_action", "Perform a global navigation action: back, home, recents, notifications, quick_settings, or lock_screen.", mapOf(
            "action" to prop("string", "One of: back, home, recents, notifications, quick_settings, lock_screen")
        ), listOf("action")))
        put(decl("search_contacts", "Search device contacts by name or phone number.", mapOf(
            "query" to prop("string", "Name or phone number to search")
        ), listOf("query")))
        put(decl("make_phone_call", "Immediately place a phone call to a phone number.", mapOf(
            "phone_number" to prop("string", "Phone number to call")
        ), listOf("phone_number")))
        put(decl("list_calendar_events", "List upcoming calendar events.", mapOf(
            "days_ahead" to prop("integer", "Number of days ahead to check (default 7)")
        )))
        put(decl("create_calendar_event", "Create a new calendar event.", mapOf(
            "title" to prop("string", "Event title"),
            "start_time_millis" to prop("integer", "Start time in epoch milliseconds"),
            "duration_minutes" to prop("integer", "Duration in minutes (default 60)"),
            "description" to prop("string", "Optional event description")
        ), listOf("title", "start_time_millis")))
        put(decl("read_recent_sms", "Read recent SMS messages.", mapOf(
            "limit" to prop("integer", "Maximum number of messages to return (default 10)")
        )))
        put(decl("send_sms", "Send an SMS message to a phone number.", mapOf(
            "phone_number" to prop("string", "Recipient phone number"),
            "message" to prop("string", "SMS text message")
        ), listOf("phone_number", "message")))
        put(decl("set_flashlight", "Turn the device flashlight (torch) on or off.", mapOf(
            "enabled" to prop("boolean", "True to turn on, false to turn off")
        ), listOf("enabled")))
        put(decl("set_alarm", "Set an alarm on the device.", mapOf(
            "hour" to prop("integer", "Hour (0-23)"),
            "minute" to prop("integer", "Minute (0-59)"),
            "message" to prop("string", "Optional alarm label")
        ), listOf("hour", "minute")))
        put(decl("set_timer", "Start a countdown timer on the device.", mapOf(
            "seconds" to prop("integer", "Duration in seconds"),
            "message" to prop("string", "Optional timer label")
        ), listOf("seconds")))
        put(decl("set_brightness", "Set screen brightness (0-255).", mapOf(
            "level" to prop("integer", "Brightness level from 0 to 255")
        ), listOf("level")))
        put(decl("set_media_volume", "Set media volume percentage (0-100).", mapOf(
            "percent" to prop("integer", "Volume percentage 0 to 100")
        ), listOf("percent")))
        put(decl("open_wifi_settings", "Open the system Wi-Fi quick panel or settings."))
        put(decl("open_bluetooth_settings", "Open Bluetooth settings."))
        put(decl("set_ringer_mode", "Set phone ringer mode: silent, vibrate, or normal.", mapOf("mode" to prop("string", "silent, vibrate, or normal")), listOf("mode")))
        put(decl("take_system_screenshot", "Save a system screenshot to the device gallery (Android 9+)."))
        put(decl("play_internal_music", "Play local music in shuffle mode or matching a query.", mapOf("query" to prop("string", "Optional song/artist filter"))))
        put(decl("stop_internal_music", "Stop local music playback."))
        put(decl("triage_notifications", "Scan and prioritize recent notifications into urgent vs normal."))
        put(decl("device_diagnostics", "Run full device diagnostics (battery, RAM, storage, network)."))
        put(decl("daily_schedule_brief", "Fetch today's calendar events, Google Tasks, and urgent notifications in one call."))
        put(decl("save_voice_note_task", "Save a summarized voice note / meeting recap to memory and Google Tasks.", mapOf(
            "title" to prop("string", "Short task/note title"),
            "summary" to prop("string", "Concise bullet summary and action items")
        ), listOf("title", "summary")))
        put(decl("three_agent_debate", "Run a 3-agent expert debate (Strategist, Risk Critic, Pragmatist) for complex decisions.", mapOf(
            "topic" to prop("string", "The decision, dilemma, or question to debate")
        ), listOf("topic")))
        put(decl("ultron_swarm", "Execute up to 3 independent sub-queries in parallel (research, prices, travel, weather, news) and return merged results fast.", mapOf(
            "tasks" to prop("string", "Semicolon-separated list of up to 3 parallel tasks or questions")
        ), listOf("tasks")))
    }

    suspend fun executeTool(name: String, args: JSONObject): ToolExecutionResult {
        memoryManager.logAgentEvent("Tool:$name", args.toString())
        return try {
            when (name) {
                "get_current_location" -> ToolExecutionResult(locationTool.getCurrentLocation())
                "get_recent_calls" -> ToolExecutionResult(callLogTool.getRecentCalls(args.optInt("limit", 15)))
                "gmail_search_and_read" -> ToolExecutionResult(workspaceTool.searchGmail(args.getString("query"), args.optInt("max_results", 5)))
                "gmail_read_full_message" -> ToolExecutionResult(workspaceTool.readFullEmail(args.getString("message_id")))
                "gmail_send_email" -> ToolExecutionResult(workspaceTool.sendGmail(args.getString("to"), args.getString("subject"), args.getString("body")))
                "drive_search_files" -> ToolExecutionResult(workspaceTool.searchDriveFiles(args.optString("query", "")))
                "google_contacts_search" -> ToolExecutionResult(workspaceTool.searchGoogleContacts(args.getString("query")))
                "google_tasks_list" -> ToolExecutionResult(workspaceTool.listGoogleTasks())
                "google_tasks_create" -> ToolExecutionResult(workspaceTool.createGoogleTask(args.getString("title"), args.optString("notes", "")))
                "play_youtube" -> ToolExecutionResult(workspaceTool.playYouTube(args.getString("query")))
                "navigate_maps" -> ToolExecutionResult(workspaceTool.navigateMaps(args.getString("destination")))
                "web_search_grounding" -> ToolExecutionResult(webKnowledgeTool.searchWebWithGrounding(args.getString("query")))
                "fetch_webpage" -> ToolExecutionResult(webKnowledgeTool.fetchWebpageText(args.getString("url")))
                "save_memory" -> ToolExecutionResult(memoryManager.saveFact(args.getString("key"), args.getString("fact")))
                "delete_memory" -> ToolExecutionResult(memoryManager.deleteFact(args.getString("key")))
                "consult_senior_ai" -> ToolExecutionResult(
                    seniorAdvisorTool.consult(args.getString("question"), args.optString("context", ""))
                )
                "dispatch_background_task" -> ToolExecutionResult(
                    dispatchBackgroundWorker(args.getString("goal"), args.optString("model", prefs.modelName))
                )
                "run_expert_debate" -> ToolExecutionResult(
                    executeExpertDebate(args.getString("topic"))
                )
                "run_parallel_agents" -> ToolExecutionResult(
                    executeParallelSubAgents(args.getString("tasks_json"))
                )
                "open_play_store" -> ToolExecutionResult(appInstallerTool.openPlayStore(args.getString("query_or_package")))
                "download_and_install_apk" -> ToolExecutionResult(appInstallerTool.downloadAndInstallApk(args.getString("apk_url")))
                "get_device_status" -> ToolExecutionResult(deviceControlTool.getDeviceStatus())
                "capture_and_analyze_image" -> {
                    val b64 = cameraTool.capturePhotoBase64(args.optBoolean("use_front_camera", false))
                    if (b64 != null) {
                        ToolExecutionResult(
                            json = JSONObject().put("status", "captured").put("note", "Image attached for visual analysis."),
                            imageBase64 = b64
                        )
                    } else {
                        ToolExecutionResult(JSONObject().put("error", "Camera capture failed or CAMERA permission not granted."))
                    }
                }
                "open_camera" -> ToolExecutionResult(cameraTool.openCameraApp(args.optBoolean("video_mode", false)))
                "reply_to_notification" -> ToolExecutionResult(
                    AssistantNotificationListenerService.replyToNotification(appContext, args.getString("sender_or_app"), args.getString("message"))
                )
                "get_recent_notifications" -> ToolExecutionResult(
                    AssistantNotificationListenerService.getRecentNotifications(args.optInt("limit", 15))
                )
                "list_files" -> ToolExecutionResult(fileTool.listFiles(args.optString("path", "")))
                "read_file" -> ToolExecutionResult(fileTool.readFile(args.getString("path")))
                "write_file" -> ToolExecutionResult(fileTool.writeFile(args.getString("path"), args.getString("content")))
                "delete_file" -> ToolExecutionResult(fileTool.deleteFile(args.getString("path")))
                "run_shell_command" -> ToolExecutionResult(
                    shellTool.runCommand(args.getString("command"), args.optBoolean("use_root", false))
                )
                "list_installed_apps" -> ToolExecutionResult(appLauncherTool.listApps(args.optString("query", "")))
                "open_split_screen" -> ToolExecutionResult(appLauncherTool.launchSplitScreen(args.getString("app1"), args.getString("app2")))
                "launch_app" -> ToolExecutionResult(appLauncherTool.launchApp(args.getString("app_name_or_package")))
                "open_url" -> ToolExecutionResult(deviceControlTool.openUrl(args.getString("url")))
                "screen_take_screenshot" -> {
                    val b64 = screenControlTool.takeScreenshotBase64()
                    if (b64 != null) {
                        ToolExecutionResult(
                            json = JSONObject().put("status", "screenshot_captured").put("note", "Screen image attached for visual inspection."),
                            imageBase64 = b64
                        )
                    } else {
                        ToolExecutionResult(JSONObject().put("error", "Screenshot failed. Requires Android 11+ and Accessibility Service enabled."))
                    }
                }
                "screen_get_ui_tree" -> ToolExecutionResult(screenControlTool.getUiTree())
                "screen_click_text" -> ToolExecutionResult(screenControlTool.clickByText(args.getString("text")))
                "screen_tap" -> ToolExecutionResult(screenControlTool.tap(args.getInt("x"), args.getInt("y")))
                "screen_swipe" -> ToolExecutionResult(
                    screenControlTool.swipe(args.getInt("x1"), args.getInt("y1"), args.getInt("x2"), args.getInt("y2"))
                )
                "screen_type_text" -> ToolExecutionResult(screenControlTool.typeText(args.getString("text")))
                "screen_global_action" -> ToolExecutionResult(screenControlTool.globalAction(args.getString("action")))
                "search_contacts" -> ToolExecutionResult(contactsTool.searchContacts(args.getString("query")))
                "make_phone_call" -> ToolExecutionResult(deviceControlTool.makePhoneCall(args.getString("phone_number")))
                "list_calendar_events" -> ToolExecutionResult(calendarTool.listUpcomingEvents(args.optInt("days_ahead", 7)))
                "create_calendar_event" -> ToolExecutionResult(
                    calendarTool.createEvent(
                        title = args.getString("title"),
                        startMillis = args.getLong("start_time_millis"),
                        durationMinutes = args.optInt("duration_minutes", 60),
                        description = args.optString("description", "")
                    )
                )
                "read_recent_sms" -> ToolExecutionResult(smsTool.readRecentSms(args.optInt("limit", 10)))
                "send_sms" -> ToolExecutionResult(smsTool.sendSms(args.getString("phone_number"), args.getString("message")))
                "set_flashlight" -> ToolExecutionResult(deviceControlTool.setFlashlight(args.getBoolean("enabled")))
                "set_alarm" -> ToolExecutionResult(
                    deviceControlTool.setAlarm(
                        hour = args.getInt("hour"),
                        minute = args.getInt("minute"),
                        message = args.optString("message", "J.A.R.V.I.S. Alarm")
                    )
                )
                "set_timer" -> ToolExecutionResult(
                    deviceControlTool.setTimer(
                        seconds = args.getInt("seconds"),
                        message = args.optString("message", "J.A.R.V.I.S. Timer")
                    )
                )
                "set_brightness" -> ToolExecutionResult(deviceControlTool.setBrightness(args.getInt("level")))
                "set_media_volume" -> ToolExecutionResult(deviceControlTool.setMediaVolume(args.getInt("percent")))
                "open_wifi_settings" -> ToolExecutionResult(deviceControlTool.openWifiPanel())
                "open_bluetooth_settings" -> ToolExecutionResult(deviceControlTool.openBluetoothSettings())
                "set_ringer_mode" -> ToolExecutionResult(deviceControlTool.setRingerMode(args.optString("mode", "normal")))
                "take_system_screenshot" -> ToolExecutionResult(deviceControlTool.takeSystemScreenshot())
                "play_internal_music" -> ToolExecutionResult(org.json.JSONObject().put("status", com.aiassistant.device.tools.InternalMusicPlayer.playShuffle(context, args.optString("query", ""))))
                "stop_internal_music" -> ToolExecutionResult(org.json.JSONObject().put("status", com.aiassistant.device.tools.InternalMusicPlayer.stop(context)))
                "triage_notifications" -> ToolExecutionResult(com.aiassistant.device.service.AssistantNotificationListenerService.triageNotifications())
                "device_diagnostics" -> ToolExecutionResult(deviceControlTool.runDeviceDiagnostics())
                "daily_schedule_brief" -> ToolExecutionResult(
                    JSONObject()
                        .put("calendar", calendarTool.listUpcomingEvents(1))
                        .put("tasks", workspaceTool.listGoogleTasks())
                        .put("notifications", com.aiassistant.device.service.AssistantNotificationListenerService.triageNotifications())
                )
                "save_voice_note_task" -> {
                    val t = args.getString("title")
                    val s = args.getString("summary")
                    memoryManager.saveFact("note_${System.currentTimeMillis()}", "$t: $s")
                    ToolExecutionResult(workspaceTool.createGoogleTask(t, s))
                }
                "three_agent_debate" -> {
                    val topic = args.getString("topic")
                    val out = coroutineScope {
                        val c1 = async(Dispatchers.IO) {
                            val arr = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "כאסטרטג: מה ההזדמנות והמהלך החכם ביותר עבור: $topic"))))
                            apiClient.generateContent(prefs.apiKey, prefs.modelName, "תמצת ב-2 משפטים בעברית.", arr, JSONArray(), true).getOrNull()?.text.orEmpty()
                        }
                        val c2 = async(Dispatchers.IO) {
                            val arr = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "כמבקר סיכונים: מה הסכנה או הטעות הנפוצה ביותר ב: $topic"))))
                            apiClient.generateContent(prefs.apiKey, prefs.modelName, "תמצת ב-2 משפטים בעברית.", arr, JSONArray(), true).getOrNull()?.text.orEmpty()
                        }
                        val c3 = async(Dispatchers.IO) {
                            val arr = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "כפרגמטיסט: מה הצעד המעשי המיידי והמהיר ביותר ב: $topic"))))
                            apiClient.generateContent(prefs.apiKey, prefs.modelName, "תמצת ב-2 משפטים בעברית.", arr, JSONArray(), true).getOrNull()?.text.orEmpty()
                        }
                        JSONObject()
                            .put("strategist", c1.await())
                            .put("risk_critic", c2.await())
                            .put("pragmatist", c3.await())
                    }
                    ToolExecutionResult(out)
                }
                "ultron_swarm" -> {
                    val rawTasks = args.getString("tasks")
                    val taskList = rawTasks.split(";", "\n").map { it.trim() }.filter { it.isNotBlank() }.take(3)
                    val swarmArr = JSONArray()
                    coroutineScope {
                        val deferreds = taskList.map { subTask ->
                            async(Dispatchers.IO) {
                                val arr = JSONArray().put(
                                    JSONObject().put("role", "user")
                                        .put("parts", JSONArray().put(JSONObject().put("text", subTask)))
                                )
                                val ans = apiClient.generateContent(
                                    apiKey = prefs.apiKey,
                                    model = prefs.modelName,
                                    systemInstruction = "ענה בעברית בקצרה, בצורה ישירה ומדויקת עם נתונים עדכניים.",
                                    contents = arr,
                                    tools = JSONArray(),
                                    disableThinking = true,
                                    enableGoogleSearch = true
                                ).getOrNull()?.text?.trim().orEmpty()
                                JSONObject().put("task", subTask).put("result", ans)
                            }
                        }
                        deferreds.forEach { swarmArr.put(it.await()) }
                    }
                    ToolExecutionResult(JSONObject().put("swarm_count", swarmArr.length()).put("swarm_results", swarmArr))
                }
                else -> ToolExecutionResult(JSONObject().put("error", "Unknown tool: $name"))
            }
        } catch (e: Exception) {
            ToolExecutionResult(JSONObject().put("error", e.message ?: "Tool execution failed"))
        }
    }

    private fun decl(
        name: String,
        description: String,
        properties: Map<String, JSONObject> = emptyMap(),
        required: List<String> = emptyList()
    ): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        if (properties.isNotEmpty()) {
            put("parameters", JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    properties.forEach { (k, v) -> put(k, v) }
                })
                if (required.isNotEmpty()) {
                    put("required", JSONArray(required))
                }
            })
        }
    }

    private fun prop(type: String, description: String): JSONObject = JSONObject().apply {
        put("type", type.uppercase())
        put("description", description)
    }
}
