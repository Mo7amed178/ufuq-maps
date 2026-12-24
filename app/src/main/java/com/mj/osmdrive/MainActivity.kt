package com.mj.osmdrive

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.car.app.connection.CarConnection
import androidx.core.content.ContextCompat
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import kotlin.math.roundToInt

/**
 * Phone screen: the driving screen (DriveView) plus phone-only parts -
 * Settings panel, re-center button, location permission and the test drive.
 *
 * Map file location (push it with map/build-map.sh --push):
 *   /sdcard/Android/data/com.mj.osmdrive/files/map.pmtiles (or downloaded: MapDownload)
 *
 * Test drive without a car: long-press the speed gauge, or
 *   adb shell am start -n com.mj.osmdrive/.MainActivity --ez simulate true
 * Optional: --es sim_road King_Fahd_Road --ei sim_kmh 100
 * The car screen follows the same test drive.
 */
class MainActivity : ComponentActivity() {

    private lateinit var mapView: MapView
    private lateinit var drive: DriveView
    private lateinit var settingsPanel: SettingsPanel
    private lateinit var carPage: View

    /** Android Auto is on (phone screen shows the black page instead of the map). */
    private var carConnected = false
    /** "Open map" pressed since the app was opened. */
    private var carPageDismissed = false

    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.any { it }) drive.map?.getStyle { drive.startDriving(it) }
    }

    // ---------------- settings file (Settings > Export and import) ----------------

    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult           // closed without saving
        val app = applicationContext
        Thread {
            val ok = try {
                app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(SettingsBackup.write(app).toByteArray()) }; true
            } catch (e: Exception) { android.util.Log.w("SettingsBackup", "export failed: ${e.javaClass.simpleName}"); false }
            runOnUiThread { Toast.makeText(app, if (ok) "Settings exported" else "Couldn't save the file. Try another folder.", Toast.LENGTH_LONG).show() }
        }.start()
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val backup = try {
                contentResolver.openInputStream(uri)!!.use { input ->
                    // The picker shows every file: read no more than a settings file can be.
                    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
                    while (out.size() <= 5_000_000) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                    if (out.size() > 5_000_000) null else SettingsBackup.read(out.toString("UTF-8"))
                }
            } catch (e: Exception) { android.util.Log.w("SettingsBackup", "import failed: ${e.javaClass.simpleName}"); null }
            runOnUiThread { if (!isFinishing && !isDestroyed) askImport(backup) }
        }.start()
    }

    private fun askImport(b: SettingsBackup.Backup?) {
        val box = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        if (b == null) {
            box.setTitle("Not a settings file").setMessage("Pick a file you exported from Ufuq (ufuq-settings-….json).")
                .setPositiveButton("OK", null).show()
            return
        }
        val day = java.text.SimpleDateFormat("d MMM yyyy, HH:mm", java.util.Locale.US).format(java.util.Date(b.time))
        box.setTitle("Import these settings?")
            .setMessage("Exported $day\n" + (if (b.hasKey) "With a TomTom key" else "Without a TomTom key") +
                "\n${b.cameras.length()} saved cameras\n\nYour settings now are replaced.")
            .setPositiveButton("Import") { _, _ ->
                val app = applicationContext
                SettingsBackup.use(app, b)
                MapWorker.schedule(app)
                Thread { MapUpdates.setCountries(app, MapUpdates.countries(app)) }.start()     // draw the imported countries' changes
                Toast.makeText(app, "Settings imported", Toast.LENGTH_SHORT).show()
                recreate()                      // everything starts again with them
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickFile(open: () -> Unit) = try { open() } catch (e: android.content.ActivityNotFoundException) {
        Toast.makeText(this, "No file app found on this phone.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        org.maplibre.android.module.http.HttpRequestUtil.setPrintRequestUrlOnFailure(false)   // traffic addresses hold the user's key
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dp = resources.displayMetrics.density

        mapView = MapView(this)
        val statusText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC000000.toInt())
            setPadding(32, 24, 32, 24)
            textSize = 14f
        }
        val recenterButton = TextView(this).apply {
            text = "➤  Re-center"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(48, 30, 48, 30)
            background = GradientDrawable().apply { cornerRadius = 100f; setColor(0xEE1E88E5.toInt()) }
            elevation = 12f
            visibility = View.GONE
        }
        val root = FrameLayout(this).apply {
            addView(mapView)
            addView(recenterButton, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END
            ).apply { bottomMargin = (40 * dp).roundToInt(); rightMargin = (12 * dp).roundToInt() })
        }

        mapView.onCreate(savedInstanceState)
        drive = DriveView(this, root, mapView, isCar = false,
            onFollowingChanged = { dismissed -> recenterButton.visibility = if (dismissed) View.VISIBLE else View.GONE },
            onMapStatus = { msg, missing ->
                statusText.text = msg
                if (missing) statusText.visibility = View.GONE else statusText.postDelayed({ statusText.visibility = View.GONE }, 4000)
            })
        if (MapDownload.mapFile(this) == null) welcome = MapWelcome(this)
        drive.styleReady = { style ->
            val ok = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (welcome != null) Unit              // location is asked for once there is a map
            else if (ok) startDriving(style)
            else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        recenterButton.setOnClickListener { drive.recenter() }
        drive.hud.speedPanel.setOnLongClickListener { toggleSimulation(); true }

        settingsPanel = SettingsPanel(this, root, drive.settings, onChange = { drive.applySettings() },
            onUpdatesChanged = { drive.loadEdits() },
            onExport = {
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                pickFile { exportFile.launch("ufuq-settings-$day.json") }
            },
            onImport = { pickFile { importFile.launch(arrayOf("*/*")) } }) { progress, done ->
            Thread {
                val err = MapUpdates.refresh(this) { line -> runOnUiThread { progress(line) } }
                runOnUiThread { drive.loadEdits(); done(err) }
            }.start()
        }
        EditsWorker.schedule(this)
        MapWorker.schedule(this)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (cameraPicker.visibility == View.VISIBLE) pickCamera(null)
                else if (settingsPanel.isOpen) settingsPanel.back()
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        root.addView(statusText, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))
        carPage = buildCarPage(dp)
        root.addView(carPage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        settingsPanel.onHidden = { updateCarPage() }
        settingsPanel.onShown = { updateCarPage() }
        drive.onThemeChanged = { updateCarPage() }
        CarConnection(this).type.observe(this) { type ->
            carConnected = type == CarConnection.CONNECTION_TYPE_PROJECTION
            if (!carConnected) carPageDismissed = false
            updateCarPage()
        }
        welcome?.let { root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) }
        setContentView(root)
    }

    /**
     * Black page shown on the phone while Android Auto is on, so the map doesn't pull your eyes:
     * a short safety line and two big buttons, Settings and Open map.
     */
    private fun buildCarPage(dp: Float): View {
        fun px(v: Float) = (v * dp).roundToInt()
        fun button(label: String, primary: Boolean, onTap: () -> Unit) = TextView(this).apply {
            text = label; textSize = 19f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(px(16f), px(20f), px(16f), px(20f))
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat()
                if (primary) setColor(0xFF1F6FEB.toInt()) else { setColor(0xFF1C1F24.toInt()); setStroke(px(1f), 0xFF3A4250.toInt()) }
            }
            setOnClickListener { onTap() }
        }
        val text = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(TextView(context).apply {
                text = "🚗"; textSize = 40f; gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF10303A.toInt()) }
            }, android.widget.LinearLayout.LayoutParams(px(84f), px(84f)).apply { bottomMargin = px(24f) })
            addView(TextView(context).apply {
                text = "Eyes on the road"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            addView(TextView(context).apply {
                text = "Ufuq is on your car screen.\nChange settings only when the car is stopped."
                textSize = 16f; setTextColor(0xFF9AA4B2.toInt()); gravity = Gravity.CENTER
                setLineSpacing(0f, 1.3f); setPadding(0, px(12f), 0, 0)
            })
        }
        val buttons = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // Add camera: the spot is saved at once (where you are now), then you pick the type.
            addView(button("📷  Add camera", false) { addCamera() }.apply {
                textSize = 21f; setPadding(px(16f), px(26f), px(16f), px(26f))
                background = GradientDrawable().apply { cornerRadius = px(18f).toFloat(); setColor(0xFFE53935.toInt()) }
            }, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = px(14f) })
            addView(button("⚙  Settings", true) { settingsPanel.show(); updateCarPage() },
                android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(button("🗺  Open map", false) { carPageDismissed = true; updateCarPage() },
                android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = px(14f) })
        }
        cameraPicker = buildCameraPicker(dp)
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true                         // nothing under it can be touched
            elevation = px(30f).toFloat()              // above the map buttons; Settings hides it while open
            visibility = View.GONE
            addView(text, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                .apply { leftMargin = px(28f); rightMargin = px(28f); bottomMargin = px(120f) })
            addView(buttons, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
                .apply { leftMargin = px(24f); rightMargin = px(24f); bottomMargin = px(40f) })
            addView(cameraPicker, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
    }

    // ---------------- Add camera (black page) ----------------

    private lateinit var cameraPicker: FrameLayout
    private lateinit var pickerTitle: TextView
    private lateinit var pickerWhere: TextView
    private lateinit var pickerChoices: View
    private lateinit var pickerDone: TextView
    /** The spot saved by the last "Add camera" tap, waiting for its type. */
    private var pendingCamera: CameraSpot? = null

    /** First tap: save where you are right now (type not set yet), then ask which camera it is. */
    private fun addCamera() {
        val loc = LocationHub.last
        if (loc == null) { Toast.makeText(this, "No position yet", Toast.LENGTH_SHORT).show(); return }
        val now = System.currentTimeMillis()
        val spot = CameraSpot(now, loc.latitude, loc.longitude, LocationHub.heading, now, LocationHub.roadName, CameraType.UNSET)
        CameraSpots.add(this, spot)
        pendingCamera = spot
        pickerTitle.text = "📍  Spot saved"
        pickerWhere.text = "${spot.street ?: "Unnamed road"} · ${spot.timeText().removePrefix("Today ")}"
        pickerChoices.visibility = View.VISIBLE
        pickerDone.visibility = View.GONE
        cameraPicker.removeCallbacks(closePicker)
        cameraPicker.visibility = View.VISIBLE
    }

    private val closePicker = Runnable { cameraPicker.visibility = View.GONE; pendingCamera = null }

    private fun pickCamera(type: CameraType?) {
        val spot = pendingCamera ?: return closePicker.run()
        if (type == null) {             // Cancel: the spot stays saved, type not set
            Toast.makeText(this, "Saved. Set the type later in Settings.", Toast.LENGTH_SHORT).show()
            return closePicker.run()
        }
        CameraSpots.setType(this, spot.id, type)
        pickerChoices.visibility = View.GONE
        pickerTitle.text = ""
        pickerWhere.text = ""
        pickerDone.text = "✓\nCamera saved\n${type.label}"
        pickerDone.visibility = View.VISIBLE
        cameraPicker.postDelayed(closePicker, 2000)
    }

    private fun buildCameraPicker(dp: Float): FrameLayout {
        fun px(v: Float) = (v * dp).roundToInt()
        fun choice(type: CameraType) = TextView(this).apply {
            text = "${type.emoji}  ${type.label}"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(px(16f), px(30f), px(16f), px(30f))
            background = GradientDrawable().apply {
                cornerRadius = px(18f).toFloat(); setColor(0xFF1C1F24.toInt()); setStroke(px(2f), type.color)
            }
            setOnClickListener { pickCamera(type) }
        }
        val lp = { top: Float -> android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(top) } }
        pickerTitle = TextView(this).apply { textSize = 16f; setTextColor(0xFF2ECC71.toInt()); gravity = Gravity.CENTER }
        pickerWhere = TextView(this).apply { textSize = 14f; setTextColor(0xFF9AA4B2.toInt()); gravity = Gravity.CENTER; setPadding(0, px(6f), 0, 0) }
        val top = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(pickerTitle)
            addView(TextView(context).apply {
                text = "What camera?"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(0, px(10f), 0, 0)
            })
            addView(pickerWhere)
        }
        val choices = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(top, lp(0f))
            addView(android.widget.Space(context), android.widget.LinearLayout.LayoutParams(1, 0, 1f))
            addView(choice(CameraType.SPEED), lp(0f))
            addView(choice(CameraType.PHONE_BELT), lp(14f))
            addView(choice(CameraType.RED_LIGHT), lp(14f))
            addView(TextView(context).apply {
                text = "Cancel"; textSize = 17f; setTextColor(0xFF9AA4B2.toInt()); gravity = Gravity.CENTER
                setPadding(0, px(18f), 0, px(18f)); setOnClickListener { pickCamera(null) }
            }, lp(6f))
        }
        pickerChoices = choices
        pickerDone = TextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setLineSpacing(0f, 1.3f); visibility = View.GONE
        }
        return FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK); isClickable = true; visibility = View.GONE
            addView(choices, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                .apply { leftMargin = px(24f); rightMargin = px(24f); topMargin = px(110f); bottomMargin = px(30f) })
            addView(pickerDone, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
    }

    private fun updateCarPage() {
        if (!::carPage.isInitialized) return
        val testDrive = intent.getBooleanExtra("simulate", false)
        val show = carConnected && !carPageDismissed && !settingsPanel.isOpen && !testDrive
        carPage.visibility = if (show) View.VISIBLE else View.GONE
        setMapAsleep(show)
        updateStatusBar()
    }

    /** Dark status bar icons only over a light map look; Settings and the car page are dark. */
    private fun updateStatusBar() {
        val light = drive.mapIsLight && !settingsPanel.isOpen && carPage.visibility != View.VISIBLE
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = light
    }

    private fun startDriving(style: org.maplibre.android.maps.Style) {
        drive.startDriving(style)
        if (intent.getBooleanExtra("simulate", false)) {
            mapView.postDelayed({ if (!LocationHub.simulating) toggleSimulation() }, 4000)
        }
    }

    /** A test-drive command while the app is already open (e.g. the car screen is running). */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("simulate", false) && !LocationHub.simulating)
            mapView.postDelayed({ if (!LocationHub.simulating) toggleSimulation() }, 1000)
    }

    private fun toggleSimulation() {
        val m = drive.map ?: return
        // Test only: --es sim_at "lat,lon" starts the drive somewhere else. The map moves there first,
        // because the test drive reads roads from what's on screen.
        val at = intent.getStringExtra("sim_at")?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() }
            ?.takeIf { it.size == 2 }?.let { org.maplibre.android.geometry.LatLng(it[0], it[1]) }
        if (at != null && !LocationHub.simulating && intent.getBooleanExtra("sim_moved", false).not()) {
            intent.putExtra("sim_moved", true)
            drive.recenterOff()
            m.moveCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngZoom(at, 16.0))
            mapView.postDelayed({ toggleSimulation() }, 3000)
            return
        }
        val msg = LocationHub.toggleSimulation(m,
            intent.getIntExtra("sim_kmh", 50).toDouble(),
            intent.getStringExtra("sim_road")?.replace('_', ' '), at)
        if (LocationHub.simulating) drive.recenter()
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** Only while there is no map on the phone. */
    private var welcome: MapWelcome? = null

    private val mapListener = { onMapDownload() }

    /** The map download moved on. Asked for by hand and finished: show the new map right away. */
    private fun onMapDownload() {
        welcome?.refresh()
        settingsPanel.mapChanged()
        if (MapDownload.phase != MapDownload.Phase.READY || !MapDownload.byHand) return
        if (DriveView.carOpen && welcome == null) return     // the car is using the old one: next app start
        if (!MapDownload.useNew(this)) return
        Toast.makeText(this, "Your new map is ready", Toast.LENGTH_SHORT).show()
        recreate()
    }

    override fun onStart() {
        super.onStart(); mapView.onStart()
        MapDownload.listeners += mapListener; onMapDownload()
        carPageDismissed = false        // every time the app is opened: the black page first (when Android Auto is on)
        updateCarPage()
    }
    private var resumed = false
    private var mapAsleep = false

    /** Behind the black car page the phone map sleeps: no drawing, no road work, so the car screen runs smooth. */
    private fun setMapAsleep(asleep: Boolean) {
        if (asleep == mapAsleep) return
        mapAsleep = asleep
        drive.asleep = asleep
        if (resumed) { if (asleep) mapView.onPause() else mapView.onResume() }
    }

    override fun onResume() { super.onResume(); resumed = true; if (!mapAsleep) mapView.onResume(); drive.onResume() }
    override fun onPause() { drive.onPause(); if (!mapAsleep) mapView.onPause(); resumed = false; super.onPause() }
    override fun onStop() { MapDownload.listeners -= mapListener; mapView.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onDestroy() { drive.destroy(); mapView.onDestroy(); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }
}
