package com.scoreboard.remote

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

class SettingsActivity : Activity() {
    private lateinit var savedCount: TextView
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var checkBtn: TextView
    private lateinit var resultBox: View
    private lateinit var resultText: TextView
    private lateinit var installBtn: TextView

    private var release: Updater.Release? = null
    private var downloaded: File? = null
    private var busy = false
    private val statusListener: (BleServer.Status) -> Unit = { renderStatus(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<View>(R.id.root).background = GlowBackground()

        savedCount = findViewById(R.id.savedCount)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        checkBtn = findViewById(R.id.checkBtn)
        resultBox = findViewById(R.id.resultBox)
        resultText = findViewById(R.id.resultText)
        installBtn = findViewById(R.id.installBtn)

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.savedRow).setOnClickListener { startActivity(Intent(this, SavedMatchesActivity::class.java)) }
        findViewById<TextView>(R.id.installed).text = "Installed: version ${Updater.currentVersion(this)}"

        val sw = findViewById<Switch>(R.id.vibrateSwitch)
        sw.isChecked = Prefs.vibrate(this)
        sw.setOnCheckedChangeListener { _, on -> Prefs.setVibrate(this, on); if (on) tapBuzz() }

        checkBtn.setOnClickListener { checkForUpdates() }
        installBtn.setOnClickListener { downloadAndInstall() }
    }

    override fun onResume() {
        super.onResume()
        goImmersive()
        savedCount.text = SavedStore.count(this).toString()
        BleServer.addListener(statusListener)
        renderStatus(BleServer.status)
    }

    override fun onPause() {
        super.onPause()
        BleServer.removeListener(statusListener)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    private fun renderStatus(s: BleServer.Status) {
        val (_, color) = statusLook(s)
        statusText.text = shortStatus(s)
        statusDot.background = dot(color)
    }

    private fun showResult(text: String, offerInstall: Boolean) {
        resultBox.visibility = View.VISIBLE
        resultText.text = text
        installBtn.visibility = if (offerInstall) View.VISIBLE else View.GONE
    }

    private fun checkForUpdates() {
        if (busy) return
        busy = true
        checkBtn.text = "Checking…"
        Thread {
            val result = try { Result.success(Updater.fetchLatest()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                busy = false
                checkBtn.text = "Check for updates"
                val r = result.getOrNull()
                if (r == null) {
                    release = null
                    showResult("Couldn't check for updates. Check the internet connection and try again.", false)
                } else if (Updater.isNewer(r.version, Updater.currentVersion(this))) {
                    if (release?.version != r.version) downloaded = null
                    release = r
                    installBtn.text = if (downloaded != null) "Install" else "Download and install"
                    showResult("Version ${r.version} is available", true)
                } else {
                    release = null
                    showResult("You have the latest version.", false)
                }
            }
        }.start()
    }

    private fun downloadAndInstall() {
        if (busy) return
        val r = release ?: return
        downloaded?.let { f ->
            if (f.exists()) { install(f); return }
        }
        busy = true
        installBtn.text = "Downloading…"
        Thread {
            val result = try {
                Result.success(Updater.download(this, r.apkUrl) { p -> runOnUiThread { installBtn.text = "Downloading… $p%" } })
            } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                busy = false
                val f = result.getOrNull()
                if (f == null) {
                    installBtn.text = "Download and install"
                    Toast.makeText(this, "Download failed. Check the internet connection and try again.", Toast.LENGTH_LONG).show()
                } else {
                    downloaded = f
                    installBtn.text = "Install"
                    install(f)
                }
            }
        }.start()
    }

    private fun install(f: File) {
        try {
            if (!Updater.install(this, f)) {
                Toast.makeText(this, "Allow Score Remote to install updates, then come back and tap Install.", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open the installer.", Toast.LENGTH_LONG).show()
        }
    }
}
