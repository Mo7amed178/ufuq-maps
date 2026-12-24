package com.mj.osmdrive

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.roundToInt

/** First start: no map on the phone yet. Shows what will be downloaded and how far it is. */
class MapWelcome(private val activity: Activity) {
    private fun dp(v: Float) = (v * activity.resources.displayMetrics.density).roundToInt()
    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        textSize = size; setTextColor(color); gravity = Gravity.CENTER; if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun rounded(color: Int) = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(color) }

    private val heading = text(24f, Color.WHITE, bold = true)
    private val line = text(15f, GREY)
    private val what = text(15f, Color.WHITE).apply { background = rounded(0xFF1C1F25.toInt()); setPadding(dp(16f), dp(14f), dp(16f), dp(14f)); setLineSpacing(0f, 1.3f) }
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
    private val button = text(17f, Color.WHITE, bold = true).apply { setPadding(dp(16f), dp(16f), dp(16f), dp(16f)) }
    private val foot = text(14f, GREY)

    val view: View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setBackgroundColor(0xFF101216.toInt()); isClickable = true
        elevation = dp(28f).toFloat()              // over the map and its buttons
        setPadding(dp(28f), dp(40f), dp(28f), dp(40f))
        fun wide(top: Float) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
        addView(ImageView(activity).apply { setImageDrawable(activity.applicationInfo.loadIcon(activity.packageManager)) }, LinearLayout.LayoutParams(dp(104f), dp(104f)))
        addView(heading, wide(20f)); addView(line, wide(8f)); addView(what, wide(24f))
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(12f)).apply { topMargin = dp(20f) })
        addView(button, wide(20f)); addView(foot, wide(12f))
    }

    init { MapDownload.check(activity); refresh() }

    /** Shows how things are now. */
    fun refresh() {
        val info = MapDownload.latest; val phase = MapDownload.phase
        val size = info?.let { MapDownload.mb(it.size) }
        val going = phase == MapDownload.Phase.DOWNLOADING; val paused = phase == MapDownload.Phase.PAUSED
        heading.text = if (going) "Downloading the map" else if (paused) "Download paused" else "Welcome to Ufuq"
        line.text = if (going || paused) "If the internet drops, it goes on from here." else "Download the map once, then it works without internet."
        what.text = when {
            (going || paused) && info != null -> "${MapDownload.mb(MapDownload.done)} of $size MB"
            info != null -> "Saudi Arabia and the Gulf\n$size MB · map of ${MapDownload.day(info.date)}"
            else -> "Saudi Arabia and the Gulf"
        }
        bar.visibility = if (going || paused) View.VISIBLE else View.INVISIBLE
        if (info != null) bar.progress = (MapDownload.done * 1000 / info.size).toInt()
        val wait = phase == MapDownload.Phase.CHECKING || phase == MapDownload.Phase.READY
        button.text = when { going -> "Pause"; paused -> "Continue"; phase == MapDownload.Phase.READY -> "Opening the map…"
            phase == MapDownload.Phase.CHECKING -> "One moment…"; phase == MapDownload.Phase.ERROR -> "Try again"; else -> "Download map" }
        button.background = rounded(if (going) 0xFF2A2F38.toInt() else 0xFF1E6FD9.toInt())
        button.isEnabled = !wait; button.alpha = if (wait) 0.6f else 1f
        button.setOnClickListener { if (going) MapDownload.pause() else startMapDownload(activity) }
        val bad = phase == MapDownload.Phase.ERROR
        foot.setTextColor(if (bad) 0xFFFF7B7B.toInt() else GREY)
        foot.text = if (bad || paused) MapDownload.message else if (MapDownload.onMobileData(activity)) "You're on mobile data" else ""
    }

    private companion object { const val GREY = 0xFF9AA4AD.toInt() }
}

/** Starts the map download; on mobile data it asks first. */
fun startMapDownload(context: android.content.Context) {
    if (!MapDownload.onMobileData(context)) return MapDownload.start(context, allowMobileData = false)
    val size = MapDownload.latest?.let { "The map is ${MapDownload.mb(it.size)} MB. " } ?: ""
    android.app.AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle("Use mobile data?").setMessage(size + "You're not on Wi-Fi.")
        .setPositiveButton("Download") { _, _ -> MapDownload.start(context, allowMobileData = true) }
        .setNegativeButton("Cancel", null).show()
}
