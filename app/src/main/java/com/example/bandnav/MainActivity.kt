package com.example.bandnav

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MainActivity : Activity() {

    private lateinit var input: EditText
    private lateinit var status: TextView
    private var pendingStart: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        input = EditText(this).apply { hint = "Nhập địa chỉ điểm đến" }
        val start = Button(this).apply { text = "Bắt đầu dẫn đường" }
        val stop = Button(this).apply { text = "Dừng" }
        status = TextView(this).apply {
            text = "Nhớ bật quyền truy cập thông báo cho Mi Fitness / Zepp Life với app này."
        }
        root.addView(input)
        root.addView(start)
        root.addView(stop)
        root.addView(status)
        setContentView(root)

        start.setOnClickListener {
            val q = input.text.toString().trim()
            if (q.isEmpty()) return@setOnClickListener
            ensurePermissions { geocodeAndStart(q) }
        }
        stop.setOnClickListener {
            stopService(Intent(this, NavService::class.java))
            status.text = "Đã dừng."
        }
    }

    private fun ensurePermissions(then: () -> Unit) {
        val needed = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            then()
        } else {
            pendingStart = then
            requestPermissions(missing.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingStart?.invoke()
        } else {
            status.text = "Cần quyền vị trí để dẫn đường."
        }
        pendingStart = null
    }

    private fun geocodeAndStart(query: String) {
        status.text = "Đang tìm địa điểm..."
        Thread {
            try {
                val url = URL(
                    "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" +
                        URLEncoder.encode(query, "UTF-8")
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "BandNav/1.0 (personal project)")
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                if (arr.length() == 0) {
                    runOnUiThread { status.text = "Không tìm thấy địa điểm." }
                    return@Thread
                }
                val o = arr.getJSONObject(0)
                val lat = o.getString("lat").toDouble()
                val lon = o.getString("lon").toDouble()
                val name = o.optString("display_name", query)
                runOnUiThread {
                    val i = Intent(this, NavService::class.java)
                        .putExtra("lat", lat)
                        .putExtra("lon", lon)
                        .putExtra("name", name)
                    startForegroundService(i)
                    status.text = "Đang dẫn đường tới: $name"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Lỗi tìm địa điểm: ${e.message}" }
            }
        }.start()
    }
}
