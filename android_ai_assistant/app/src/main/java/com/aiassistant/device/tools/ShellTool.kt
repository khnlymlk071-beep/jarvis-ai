package com.aiassistant.device.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ShellTool {
    suspend fun runCommand(command: String, useRoot: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        val cmdArray = if (useRoot) arrayOf("su", "-c", command) else arrayOf("sh", "-c", command)
        val process = ProcessBuilder(*cmdArray)
            .redirectErrorStream(true)
            .start()

        val finished = process.waitFor(15, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return@withContext JSONObject().put("error", "Command timed out after 15 seconds.")
        }

        val output = process.inputStream.bufferedReader().readText().take(8000)
        JSONObject().apply {
            put("exitCode", process.exitValue())
            put("output", output)
        }
    }
}
