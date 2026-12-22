package studio.zypher.rendernode

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import fi.iki.elonen.NanoHTTPD
import java.util.Locale

class MainActivity : Activity() {
    private var server: RenderNodeServer? = null
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        statusText = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            text = "Zypher Render Node\nStarte lokalen Diagnose-Server …"
            setPadding(32, 32, 32, 32)
        }
        setContentView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(statusText)
        })
        startLocalServer()
    }

    private fun startLocalServer() {
        try {
            server = RenderNodeServer(this).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            statusText.text = "Zypher Render Node aktiv\n\nNur lokal auf diesem Gerät erreichbar.\nhttp://127.0.0.1:8765/health\n\nAktuell: Hardware-Diagnose, noch kein Videorendering."
        } catch (error: Exception) {
            statusText.text = "Lokaler Dienst konnte nicht starten: ${error.message}"
        }
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }
}

private class RenderNodeServer(private val context: Context) : NanoHTTPD("127.0.0.1", 8765) {
    override fun serve(session: IHTTPSession): Response {
        val origin = session.headers["origin"]
        val allowedOrigin = "https://mervaagaogluuu-crypto.github.io"
        if (origin != null && origin != allowedOrigin) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, "application/json", """{"error":"Origin not allowed"}""")
        }
        val headers = mapOf(
            "Access-Control-Allow-Origin" to (origin ?: allowedOrigin),
            "Access-Control-Allow-Methods" to "GET, OPTIONS",
            "Access-Control-Allow-Headers" to "content-type",
            "Cache-Control" to "no-store",
            "Vary" to "Origin"
        )
        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.OK, "text/plain", "").apply {
                headers.forEach { (key, value) -> addHeader(key, value) }
            }
        }
        if (session.method != Method.GET || session.uri !in listOf("/health", "/status")) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", """{"error":"Not found"}""")
        }
        val payload = if (session.uri == "/health") {
            JSONObject().put("service", "zypher-render-node").put("status", "online").put("version", "0.1.0")
        } else {
            deviceStatus(context)
        }
        return newFixedLengthResponse(Response.Status.OK, "application/json", payload.toString()).apply {
            headers.forEach { (key, value) -> addHeader(key, value) }
        }
    }

    private fun deviceStatus(context: Context): JSONObject {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryIntent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val batteryTemp = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val batteryState = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryState == BatteryManager.BATTERY_STATUS_CHARGING || batteryState == BatteryManager.BATTERY_STATUS_FULL
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        return JSONObject()
            .put("device", Build.MODEL)
            .put("manufacturer", Build.MANUFACTURER)
            .put("androidSdk", Build.VERSION.SDK_INT)
            .put("totalRamBytes", memory.totalMem)
            .put("availableRamBytes", memory.availMem)
            .put("lowMemory", memory.lowMemory)
            .put("batteryPercent", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("batteryTemperatureC", if (batteryTemp >= 0) String.format(Locale.US, "%.1f", batteryTemp / 10.0).toDouble() else JSONObject.NULL)
            .put("thermalStatus", thermalStatus)
            .put("charging", charging)
            .put("renderingAvailable", false)
            .put("note", "Diagnostic bridge only. No model is loaded and no video is rendered yet.")
    }
}
