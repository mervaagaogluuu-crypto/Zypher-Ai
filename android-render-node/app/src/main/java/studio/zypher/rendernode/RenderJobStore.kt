package studio.zypher.rendernode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Durable local job lifecycle. Processing deliberately stops before inference:
 * the generator pipeline is not connected yet.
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
            .put("status", "saved")
            .put("stage", "saved_locally")
            .put("createdAt", now)
            .put("updatedAt", now)
            .put("progress", 0)
            .put("retryCount", 0)
            .put("message", "Lokal gespeichert. Noch nicht in die Warteschlange eingereiht.")
        val jobs = read(context)
        jobs.put(0, job)
        while (jobs.length() > MAX_JOBS) jobs.remove(jobs.length() - 1)
        persist(context, jobs)
        return JSONObject(job.toString())
    }

    /** Only untouched drafts are bulk-enqueued. Failed/cancelled jobs require explicit retry. */
    @Synchronized
    fun enqueueAllSaved(context: Context): Int {
        val jobs = read(context)
        var changed = 0
        for (i in 0 until jobs.length()) {
            val job = jobs.optJSONObject(i) ?: continue
            if (job.optString("status") == "saved") {
                update(job, "queued", "queued", 0, "In die lokale Render-Warteschlange eingereiht.")
                changed++
            }
        }
        if (changed > 0) persist(context, jobs)
        return changed
    }

    /**
     * Performs deterministic local validation only. It never invokes a model,
     * GPU delegate, network provider, or video renderer.
     */
    @Synchronized
    fun processQueue(context: Context): JSONObject {
        val jobs = read(context)
        var processed = 0
        var failed = 0
        var examined = 0
        for (i in 0 until jobs.length()) {
            val job = jobs.optJSONObject(i) ?: continue
            if (job.optString("status") != "queued") continue
            examined++
            try {
                update(job, "validating", "validating_prompt", 5, "Prüfe Auftrag und Eingabedaten.")
                val prompt = job.optString("prompt").trim()
                require(prompt.isNotEmpty()) { "Prompt fehlt." }
                require(prompt.length <= 4000) { "Prompt überschreitet 4.000 Zeichen." }
                update(
                    job,
                    "awaiting_generator",
                    "validated_waiting_for_generator",
                    10,
                    "Validierung erfolgreich. Wartet auf die noch nicht integrierte Generator-Pipeline."
                )
                processed++
            } catch (error: Exception) {
                update(
                    job,
                    "failed",
                    "validation_failed",
                    0,
                    "Auftrag konnte nicht validiert werden: ${error.message ?: error.javaClass.simpleName}"
                )
                failed++
            }
        }
        persist(context, jobs)
        return JSONObject()
            .put("examined", examined)
            .put("processed", processed)
            .put("failed", failed)
            .put("remaining", jobs.countStatus("queued"))
            .put("generatorConnected", false)
    }

    @Synchronized
    fun cancel(context: Context, jobId: String): Boolean {
        val jobs = read(context)
        val job = find(jobs, jobId) ?: return false
        val status = job.optString("status")
        if (status !in setOf("saved", "queued", "validating", "awaiting_generator")) return false
        update(job, "cancelled", "cancelled_by_user", 0, "Vom Nutzer abgebrochen.")
        persist(context, jobs)
        return true
    }

    /** Explicit single-job retry. Only failed/cancelled jobs may be retried. */
    @Synchronized
    fun retry(context: Context, jobId: String): Boolean {
        val jobs = read(context)
        val job = find(jobs, jobId) ?: return false
        if (job.optString("status") !in setOf("failed", "cancelled")) return false
        val retries = job.optInt("retryCount", 0) + 1
        update(job, "queued", "queued", 0, "Erneut eingereiht (Versuch $retries).")
        job.put("retryCount", retries)
            .put("lastRetryAt", System.currentTimeMillis())
        persist(context, jobs)
        return true
    }

    @Synchronized
    fun list(context: Context): JSONArray = read(context)

    @Synchronized
    fun count(context: Context): Int = read(context).length()

    private fun JSONArray.countStatus(status: String): Int {
        var count = 0
        for (i in 0 until length()) if (optJSONObject(i)?.optString("status") == status) count++
        return count
    }

    private fun find(jobs: JSONArray, id: String): JSONObject? {
        for (i in 0 until jobs.length()) {
            val job = jobs.optJSONObject(i) ?: continue
            if (job.optString("id") == id) return job
        }
        return null
    }

    private fun update(job: JSONObject, status: String, stage: String, progress: Int, message: String) {
        job.put("status", status)
            .put("stage", stage)
            .put("progress", progress.coerceIn(0, 100))
            .put("message", message)
            .put("updatedAt", System.currentTimeMillis())
    }

    private fun read(context: Context): JSONArray {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_JOBS, "[]") ?: "[]"
        return runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    }

    /** Synchronous commit makes a reported successful transition durable before returning. */
    private fun persist(context: Context, jobs: JSONArray) {
        val committed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JOBS, jobs.toString())
            .commit()
        check(committed) { "Auftragsstatus konnte nicht dauerhaft gespeichert werden." }
    }
}
