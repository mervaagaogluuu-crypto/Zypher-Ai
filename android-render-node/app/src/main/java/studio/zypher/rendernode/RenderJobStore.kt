package studio.zypher.rendernode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Local, durable hand-off between the native Studio UI and the on-device Render Node.
 *
 * Jobs are intentionally recorded as awaiting_generator. This store does not start
 * inference or claim that a video is being rendered.
 */
internal object RenderJobStore {
    private const val PREFS = "zypher_render_jobs"
    private const val KEY_JOBS = "jobs"
    private const val MAX_JOBS = 50

    @Synchronized
    fun createDraft(context: Context, rawPrompt: String): JSONObject {
        val prompt = rawPrompt.trim()
        require(prompt.isNotEmpty()) { "Bitte zuerst eine Szenenbeschreibung eingeben." }
        require(prompt.length <= 4000) { "Die Szenenbeschreibung darf höchstens 4.000 Zeichen enthalten." }

        val now = System.currentTimeMillis()
        val job = JSONObject()
            .put("id", UUID.randomUUID().toString())
            .put("prompt", prompt)
            .put("status", "awaiting_generator")
            .put("stage", "saved_locally")
            .put("createdAt", now)
            .put("updatedAt", now)
            .put("progress", 0)
            .put("message", "Lokal gespeichert. Wartet auf die sichere Generator-Pipeline.")

        val jobs = read(context)
        jobs.put(0, job)
        while (jobs.length() > MAX_JOBS) jobs.remove(jobs.length() - 1)
        persist(context, jobs)
        return JSONObject(job.toString())
    }

    @Synchronized
    fun list(context: Context): JSONArray = read(context)

    @Synchronized
    fun count(context: Context): Int = read(context).length()

    private fun read(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_JOBS, "[]") ?: "[]"
        return runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    }

    private fun persist(context: Context, jobs: JSONArray) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JOBS, jobs.toString())
            .apply()
    }
}
