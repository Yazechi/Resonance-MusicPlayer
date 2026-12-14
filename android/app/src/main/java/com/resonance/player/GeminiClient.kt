package com.resonance.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

object GeminiClient {
    const val MODEL = "gemini-2.5-flash"

    private const val SYSTEM_PROMPT = """You are Resonance AI, an expert music curator. Suggest real SONGS tailored to the user's request, mood, current track, and listening history.
Respond with ONLY valid JSON (NO markdown, NO backticks, NO extra text):
{"message":"short friendly curator reply","suggestions":[{"query":"Artist - Song Title","reason":"brief reason"}]}
Include 3 to 8 real music tracks. Be specific with Artist - Song Title so they resolve cleanly on YouTube."""

    suspend fun chat(
        apiKey: String,
        userMessage: String,
        history: List<HistoryEntry>,
        conversation: List<AiChatMessage>,
        currentTrack: Track?
    ): AiChatMessage = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) {
            throw IllegalStateException("Gemini API key not set. Tap the Key icon to add your API key.")
        }

        val sb = StringBuilder(SYSTEM_PROMPT)
        if (currentTrack != null) {
            sb.append("\n\nCurrently Playing: \"${currentTrack.title}\" by ${currentTrack.uploader}")
        }
        if (history.isNotEmpty()) {
            sb.append("\n\nRecent Listening History:\n")
            history.take(8).forEachIndexed { idx, h ->
                sb.append("${idx + 1}. \"${h.title}\" by ${h.uploader}\n")
            }
        }
        if (conversation.isNotEmpty()) {
            sb.append("\nConversation:\n")
            conversation.takeLast(6).forEach { m ->
                sb.append("${if (m.role == "user") "User" else "Assistant"}: ${m.text}\n")
            }
        }
        sb.append("\nUser: $userMessage")

        val reqBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", sb.toString()))
                    })
                })
            })
        }

        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$key"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqBody.toString()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()

        if (code !in 200..299) {
            throw IllegalStateException("Gemini API error ($code). Check your API key or quota.")
        }

        val root = JSONObject(respText)
        val rawText = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text", "")
            ?.trim() ?: ""

        val cleaned = rawText
            .replace(Regex("```(?:json)?\\s*"), "")
            .replace("```", "")
            .let { s ->
                val a = s.indexOf('{')
                val b = s.lastIndexOf('}')
                if (a >= 0 && b > a) s.substring(a, b + 1) else s
            }

        val parsed = JSONObject(cleaned)
        val msg = parsed.optString("message", "Here are your recommendations:").trim()
        val sugsArr = parsed.optJSONArray("suggestions") ?: JSONArray()
        val sugs = mutableListOf<AiSuggestion>()
        for (i in 0 until sugsArr.length()) {
            val o = sugsArr.optJSONObject(i) ?: continue
            val q = o.optString("query", "").trim()
            if (q.isNotEmpty()) sugs.add(AiSuggestion(q, o.optString("reason", "").trim()))
        }
        AiChatMessage(role = "assistant", text = msg, suggestions = sugs)
    }
}
