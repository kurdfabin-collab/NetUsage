package com.example.netusage

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity() {

    data class Row(val name: String, val icon: Drawable?, val wifi: Long, val mobile: Long) {
        val total get() = wifi + mobile
    }

    private lateinit var list: ListView
    private lateinit var summary: TextView
    private lateinit var range: Spinner
    private lateinit var permBtn: Button
    private val rows = ArrayList<Row>()
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, v: View?, parent: ViewGroup): View {
            val view = v ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.item_app, parent, false)
            val r = rows[p]
            view.findViewById<ImageView>(R.id.icon).setImageDrawable(r.icon)
            view.findViewById<TextView>(R.id.name).text = r.name
            view.findViewById<TextView>(R.id.detail).text =
                "وای‌فای: ${fmt(r.wifi)}   |   سیم‌کارت: ${fmt(r.mobile)}"
            view.findViewById<TextView>(R.id.total).text = fmt(r.total)
            return view
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list)
        summary = findViewById(R.id.summary)
        range = findViewById(R.id.range)
        permBtn = findViewById(R.id.perm)
        list.adapter = adapter
        range.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("امروز", "۷ روز اخیر", "۳۰ روز اخیر", "این ماه")
        )
        range.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, p: Int, id: Long) = load()
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
        permBtn.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 1)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) {
        load()
    }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        else
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun load() {
        if (!hasUsageAccess()) {
            permBtn.visibility = View.VISIBLE
            summary.text = "برای نمایش مصرف، دسترسی «Usage access» را برای این برنامه فعال کنید."
            rows.clear(); adapter.notifyDataSetChanged()
            return
        }
        permBtn.visibility = View.GONE
        summary.text = "در حال محاسبه..."
        val (start, end) = timeRange(range.selectedItemPosition)
        Thread {
            val wifi = query(ConnectivityManager.TYPE_WIFI, start, end)
            val mobile = query(ConnectivityManager.TYPE_MOBILE, start, end)
            val result = (wifi.keys + mobile.keys).map { uid ->
                val (name, icon) = describe(uid)
                Row(name, icon, wifi[uid] ?: 0L, mobile[uid] ?: 0L)
            }.filter { it.total > 0 }.sortedByDescending { it.total }
            val tw = wifi.values.sum()
            val tm = mobile.values.sum()
            runOnUiThread {
                rows.clear(); rows.addAll(result); adapter.notifyDataSetChanged()
                summary.text = "کل وای‌فای: ${fmt(tw)}\nکل سیم‌کارت: ${fmt(tm)}"
            }
        }.start()
    }

    private fun timeRange(pos: Int): Pair<Long, Long> {
        val end = System.currentTimeMillis()
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        when (pos) {
            1 -> c.add(Calendar.DAY_OF_YEAR, -6)
            2 -> c.add(Calendar.DAY_OF_YEAR, -29)
            3 -> c.set(Calendar.DAY_OF_MONTH, 1)
        }
        return Pair(c.timeInMillis, end)
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun subscriberId(): String? {
        if (Build.VERSION.SDK_INT >= 29) return null
        return try {
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) null
            else (getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).subscriberId
        } catch (e: Exception) { null }
    }

    private fun query(type: Int, start: Long, end: Long): Map<Int, Long> {
        val map = HashMap<Int, Long>()
        try {
            val nsm = getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
            val sub = if (type == ConnectivityManager.TYPE_MOBILE) subscriberId() else null
            val stats = nsm.querySummary(type, sub, start, end)
            val b = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(b)
                map[b.uid] = (map[b.uid] ?: 0L) + b.rxBytes + b.txBytes
            }
            stats.close()
        } catch (e: Exception) { }
        return map
    }

    private fun describe(uid: Int): Pair<String, Drawable?> {
        when (uid) {
            NetworkStats.Bucket.UID_REMOVED -> return Pair("برنامه‌های حذف‌شده", null)
            NetworkStats.Bucket.UID_TETHERING -> return Pair("هات‌اسپات / اشتراک اینترنت", null)
            0 -> return Pair("سیستم (root)", null)
            1000 -> return Pair("سیستم اندروید", null)
        }
        val pm = packageManager
        val pkgs = pm.getPackagesForUid(uid)
        if (pkgs.isNullOrEmpty()) return Pair("UID $uid", null)
        return try {
            val info = pm.getApplicationInfo(pkgs[0], 0)
            Pair(pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info))
        } catch (e: Exception) { Pair(pkgs[0], null) }
    }

    private fun fmt(bytes: Long): String {
        val kb = 1024.0; val mb = kb * 1024; val gb = mb * 1024
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
