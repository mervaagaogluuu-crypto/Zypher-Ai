package studio.zypher.rendernode

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TrainingJob(
    val id: String,
    val status: String,
    val progress: Int,
    val phase: String,
    val message: String,
    val completedClips: Int,
    val duplicates: Int,
    val logTail: String
)

class TrainingApiClient(private val baseUrl: String, private val token: String) {
    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        require(baseUrl.startsWith("https://", ignoreCase = true)) {
            "Die Trainings-URL muss HTTPS verwenden."
        }
        val url = URL(baseUrl.trimEnd('/') + path)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            doInput = true
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = if (response.isBlank()) JSONObject() else JSONObject(response)
            if (code !in 200..299) throw IllegalStateException(json.optString("error", "HTTP $code"))
            return json
        } finally {
            connection.disconnect()
        }
    }

    fun health(): String = request("GET", "/v1/health").optString("status", "unknown")

    fun start(): TrainingJob {
        val body = JSONObject().put("source_id", "animation2code")
            .put("split", "train").put("fps", 8).put("max_frames", 64)
        return parse(request("POST", "/v1/jobs", body).getJSONObject("job"))
    }

    fun current(): TrainingJob? {
        val job = request("GET", "/v1/jobs/current").optJSONObject("job") ?: return null
        return parse(job)
    }

    fun cancel(id: String): TrainingJob =
        parse(request("DELETE", "/v1/jobs/$id").getJSONObject("job"))

    private fun parse(json: JSONObject) = TrainingJob(
        id = json.optString("id"),
        status = json.optString("status", "unknown"),
        progress = json.optInt("progress", 0).coerceIn(0, 100),
        phase = json.optString("phase", ""),
        message = json.optString("message", ""),
        completedClips = json.optInt("completed_clips", 0),
        duplicates = json.optInt("duplicate_clips", 0),
        logTail = json.optString("log_tail", "")
    )
}
