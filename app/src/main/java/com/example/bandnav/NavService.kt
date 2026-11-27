package com.example.bandnav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class NavService : Service(), LocationListener {

    private class Step(val lat: Double, val lon: Double, val text: String)

    private lateinit var nm: NotificationManager
    private lateinit var lm: LocationManager

    private var destLat = 0.0
    private var destLon = 0.0
    private var destName = ""

    @Volatile private var steps: List<Step> = emptyList()
    @Volatile private var fetching = false
    private var idx = 1
    private var minDist = Double.MAX_VALUE
    private var alerted300 = false
    private var alerted100 = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        nm.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "Đang dẫn đường", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Chỉ dẫn rẽ", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        destLat = intent.getDoubleExtra("lat", 0.0)
        destLon = intent.getDoubleExtra("lon", 0.0)
        destName = intent.getStringExtra("name") ?: ""
        steps = emptyList()

        val n = ongoing("Đang tìm đường...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID_ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(ID_ONGOING, n)
        }

        try {
            lm.removeUpdates(this)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 5f, this)
        } catch (e: SecurityException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        lm.removeUpdates(this)
        nm.cancel(ID_ALERT)
        super.onDestroy()
    }

    override fun onLocationChanged(loc: Location) {
        val current = steps
        if (current.isEmpty()) {
            if (!fetching) fetchRoute(loc)
            return
        }
        if (idx >= current.size) return

        val s = current[idx]
        val d = dist(loc.latitude, loc.longitude, s.lat, s.lon)

        // Đi lệch đường: tính lại tuyến
        if (d < minDist) minDist = d
        if (d > minDist + 80 && !fetching) {
            fetchRoute(loc)
            return
        }

        val isLast = idx == current.size - 1
        if (d < 25) {
            if (isLast) {
                alert("Bạn đã đến nơi")
                stopSelf()
                return
            }
            idx++
            minDist = Double.MAX_VALUE
            alerted300 = false
            alerted100 = false
            return
        }

        nm.notify(ID_ONGOING, ongoing("${d.toInt()} m: ${s.text}"))
        if (d < 300 && !alerted300) {
            alerted300 = true
            alert("Sau ${d.toInt()} m: ${s.text}")
        } else if (d < 100 && !alerted100) {
            alerted100 = true
            alert("Sau ${d.toInt()} m: ${s.text}")
        }
    }

    private fun fetchRoute(loc: Location) {
        fetching = true
        Thread {
            try {
                val u = "https://router.project-osrm.org/route/v1/driving/" +
                    "${loc.longitude},${loc.latitude};$destLon,$destLat" +
                    "?steps=true&overview=false"
                val conn = URL(u).openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "BandNav/1.0")
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val arr = json.getJSONArray("routes").getJSONObject(0)
                    .getJSONArray("legs").getJSONObject(0).getJSONArray("steps")
                val list = ArrayList<Step>()
                for (i in 0 until arr.length()) {
                    val st = arr.getJSONObject(i)
                    val m = st.getJSONObject("maneuver")
                    val ll = m.getJSONArray("location")
                    list.add(
                        Step(
                            ll.getDouble(1), ll.getDouble(0),
                            describe(
                                m.optString("type"), m.optString("modifier"),
                                st.optString("name")
                            )
                        )
                    )
                }
                idx = if (list.size > 1) 1 else 0
                minDist = Double.MAX_VALUE
                alerted300 = false
                alerted100 = false
                steps = list
                if (list.size > 1) nm.notify(ID_ONGOING, ongoing("Đã có lộ trình"))
            } catch (e: Exception) {
                nm.notify(ID_ONGOING, ongoing("Lỗi lấy lộ trình: ${e.message}"))
            } finally {
                fetching = false
            }
        }.start()
    }

    private fun describe(type: String, modifier: String, road: String): String {
        if (type == "arrive") return "Bạn đã đến nơi"
        val action = when {
            type == "roundabout" || type == "rotary" -> "Vào vòng xuyến"
            modifier == "left" -> "Rẽ trái"
            modifier == "right" -> "Rẽ phải"
            modifier == "slight left" -> "Chếch sang trái"
            modifier == "slight right" -> "Chếch sang phải"
            modifier == "sharp left" -> "Rẽ gắt sang trái"
            modifier == "sharp right" -> "Rẽ gắt sang phải"
            modifier == "uturn" -> "Quay đầu"
            else -> "Đi thẳng"
        }
        return if (road.isNotBlank()) "$action vào $road" else action
    }

    private fun ongoing(text: String): Notification =
        Notification.Builder(this, CH_ONGOING)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("BandNav")
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun alert(text: String) {
        val n = Notification.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("BandNav")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_ALERT, n)
    }

    private fun dist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, r)
        return r[0].toDouble()
    }

    companion object {
        private const val CH_ONGOING = "nav_ongoing"
        private const val CH_ALERT = "nav_alert"
        private const val ID_ONGOING = 1
        private const val ID_ALERT = 2
    }
}
