package com.scoreboard.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    companion object {
        private const val REQ_BT = 1001
        private const val HOLD_MS = 1500L
    }

    private lateinit var redScore: TextView
    private lateinit var blueScore: TextView
    private lateinit var redName: TextView
    private lateinit var blueName: TextView
    private lateinit var redGj: TextView
    private lateinit var blueGj: TextView
    private lateinit var undoBtn: TextView
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var holdFill: View
    private lateinit var holdLabel: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var holding = false
    private var permissionAsks = 0
    private val holdDone = Runnable { onHoldComplete() }
    private val statusListener: (BleServer.Status) -> Unit = { renderStatus(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).background = GlowBackground()

        Game.load(this)
        BleServer.init(this)
        BleServer.payload = { Game.payload() }

        redScore = findViewById(R.id.redScore)
        blueScore = findViewById(R.id.blueScore)
        redName = findViewById(R.id.redName)
        blueName = findViewById(R.id.blueName)
        redGj = findViewById(R.id.redGj)
        blueGj = findViewById(R.id.blueGj)
        undoBtn = findViewById(R.id.btnUndo)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        holdFill = findViewById(R.id.holdFill)
        holdLabel = findViewById(R.id.holdLabel)

        buildButtons(findViewById(R.id.redRow1), findViewById(R.id.redRow2), true)
        buildButtons(findViewById(R.id.blueRow1), findViewById(R.id.blueRow2), false)

        undoBtn.setOnClickListener { if (Game.undo()) changed() }
        redName.setOnClickListener { showNames() }
        blueName.setOnClickListener { showNames() }
        findViewById<View>(R.id.btnSave).setOnClickListener { showSave() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.statusPill).setOnClickListener { onStatusTap() }
        setupHold()

        startBluetooth()
        render()
    }

    override fun onResume() {
        super.onResume()
        goImmersive()
        BleServer.addListener(statusListener)
        if (BleServer.status == BleServer.Status.NO_PERMISSION && BleServer.hasPermissions(this)) BleServer.start()
        renderStatus(BleServer.status)
        render()
        BleServer.notifyScore()
    }

    override fun onPause() {
        super.onPause()
        BleServer.removeListener(statusListener)
        cancelHold()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        if (isFinishing) BleServer.stop()
    }

    // ---------- scoring ----------

    private fun buildButtons(row1: LinearLayout, row2: LinearLayout, isRed: Boolean) {
        val inf = LayoutInflater.from(this)
        val side = if (isRed) "Red" else "Blue"
        Moves.ALL.forEachIndexed { i, m ->
            val row = if (i < 3) row1 else row2
            val v = inf.inflate(R.layout.item_score_button, row, false)
            v.findViewById<TextView>(R.id.points).text = "+${m.points}"
            v.findViewById<TextView>(R.id.label).text = m.label
            v.contentDescription = "$side ${m.label}, plus ${m.points}"
            v.setOnClickListener { Game.score(isRed, m); changed() }
            row.addView(v)
        }
        val pen = inf.inflate(R.layout.item_penalty_button, row2, false)
        pen.findViewById<TextView>(R.id.label).text = if (isRed) "+1 to blue" else "+1 to red"
        pen.contentDescription = "Give $side a gam-jeom penalty"
        pen.setOnClickListener { Game.penalty(isRed); changed() }
        row2.addView(pen)
    }

    private fun changed() {
        tapBuzz()
        Game.persist(this)
        render()
        BleServer.notifyScore()
    }

    private fun render() {
        redScore.text = Game.red.toString()
        blueScore.text = Game.blue.toString()
        redName.text = Game.redName
        blueName.text = Game.blueName
        redGj.text = "Gam-jeom ${Game.redGj}"
        blueGj.text = "Gam-jeom ${Game.blueGj}"
        undoBtn.alpha = if (Game.canUndo()) 1f else 0.45f
    }

    // ---------- connection ----------

    private fun startBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && !BleServer.hasPermissions(this)) {
            permissionAsks++
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
            return
        }
        BleServer.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT) BleServer.start()
    }

    private fun renderStatus(s: BleServer.Status) {
        val (text, color) = statusLook(s)
        statusText.text = text
        statusDot.background = dot(color)
    }

    private fun onStatusTap() {
        when (BleServer.status) {
            BleServer.Status.NO_PERMISSION -> {
                if (permissionAsks >= 2) {
                    Toast.makeText(this, "Allow \"Nearby devices\" for Score Remote, then come back.", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                } else startBluetooth()
            }
            BleServer.Status.OFF -> {
                try {
                    @Suppress("DEPRECATION")
                    startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
            }
            BleServer.Status.FAILED -> { BleServer.stop(); BleServer.start() }
            else -> {}
        }
    }

    // ---------- hold to reset ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHold() {
        val btn = findViewById<View>(R.id.btnReset)
        holdFill.pivotX = 0f
        holdFill.scaleX = 0f
        btn.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startHold(); true }
                MotionEvent.ACTION_MOVE -> {
                    if (e.x < 0 || e.y < 0 || e.x > v.width || e.y > v.height) cancelHold()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { cancelHold(); true }
                else -> true
            }
        }
    }

    private fun startHold() {
        if (holding) return
        holding = true
        holdLabel.text = "Keep holding…"
        holdFill.animate().cancel()
        holdFill.scaleX = 0f
        holdFill.animate().scaleX(1f).setDuration(HOLD_MS).setInterpolator(null).start()
        // The timer, not the animation, decides: animations can be switched off in phone settings.
        handler.postDelayed(holdDone, HOLD_MS)
    }

    private fun cancelHold() {
        handler.removeCallbacks(holdDone)
        if (!holding) return
        holding = false
        holdLabel.text = "Hold to reset"
        holdFill.animate().cancel()
        holdFill.animate().scaleX(0f).setDuration(150).start()
    }

    private fun onHoldComplete() {
        holding = false
        holdFill.animate().cancel()
        holdFill.scaleX = 0f
        holdLabel.text = "Hold to reset"
        tapBuzz()
        confirm(
            "Reset this match?",
            "Both scores and gam-jeoms go back to 0. The current score ${scoreText(Game.red, Game.blue)} will be cleared.",
            "Reset", true
        ) {
            Game.reset()
            changed()
        }
    }

    // ---------- dialogs ----------

    private fun showNames() {
        val d = glassDialog(R.layout.dialog_names, 440)
        val r = d.findViewById<EditText>(R.id.redInput)
        val b = d.findViewById<EditText>(R.id.blueInput)
        r.setText(Game.redName)
        b.setText(Game.blueName)
        d.findViewById<View>(R.id.swap).setOnClickListener {
            val t = r.text.toString()
            r.setText(b.text.toString())
            b.setText(t)
        }
        d.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
        d.findViewById<View>(R.id.ok).setOnClickListener {
            Game.redName = r.text.toString().trim().take(Game.MAX_NAME).ifEmpty { Game.DEFAULT_RED }
            Game.blueName = b.text.toString().trim().take(Game.MAX_NAME).ifEmpty { Game.DEFAULT_BLUE }
            Game.persist(this)
            render()
            d.dismiss()
        }
        d.setOnDismissListener { goImmersive() }
        d.show()
    }

    private fun showSave() {
        val d = glassDialog(R.layout.dialog_save, 480)
        d.findViewById<TextView>(R.id.sumRed).text = Game.redName
        d.findViewById<TextView>(R.id.sumBlue).text = Game.blueName
        d.findViewById<TextView>(R.id.sumScore).text = scoreText(Game.red, Game.blue)
        val n = Game.events.size
        d.findViewById<TextView>(R.id.sumInfo).text =
            "Gam-jeom ${Game.redGj} – ${Game.blueGj} · $n scoring action${if (n == 1) "" else "s"} recorded"
        val input = d.findViewById<EditText>(R.id.nameInput)
        val def = Game.defaultSaveName()
        input.setText(def)
        input.setSelection(input.text.length)
        d.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
        d.findViewById<View>(R.id.ok).setOnClickListener {
            val name = input.text.toString().trim().ifEmpty { def }
            try {
                SavedStore.add(this, Game.toSaved(name))
                Toast.makeText(this, "Match saved", Toast.LENGTH_SHORT).show()
                d.dismiss()
            } catch (e: Exception) {
                Toast.makeText(this, "Couldn't save the match. Try again.", Toast.LENGTH_LONG).show()
            }
        }
        d.setOnDismissListener { goImmersive() }
        d.show()
    }
}
