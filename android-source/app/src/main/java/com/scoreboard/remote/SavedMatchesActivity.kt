package com.scoreboard.remote

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class SavedMatchesActivity : Activity() {
    companion object { private const val REQ_STORAGE = 2001 }

    private var all: List<SavedMatch> = emptyList()
    private var shown: List<SavedMatch> = emptyList()
    private var selectedId: Long? = null
    private var pendingExport: List<SavedMatch>? = null

    private lateinit var list: ListView
    private lateinit var search: EditText
    private lateinit var detail: View
    private lateinit var content: View
    private lateinit var empty: TextView
    private lateinit var timeline: LinearLayout

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@SavedMatchesActivity).inflate(R.layout.item_match, parent, false)
            val m = shown[position]
            v.findViewById<TextView>(R.id.name).text = m.name
            v.findViewById<TextView>(R.id.date).text = listDate(m.savedAt)
            v.findViewById<TextView>(R.id.score).text = scoreText(m.red, m.blue)
            v.setBackgroundResource(if (m.id == selectedId) R.drawable.list_row_selected else R.drawable.list_row)
            return v
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_saved)
        findViewById<View>(R.id.root).background = GlowBackground()

        list = findViewById(R.id.list)
        search = findViewById(R.id.search)
        detail = findViewById(R.id.detail)
        content = findViewById(R.id.content)
        empty = findViewById(R.id.empty)
        timeline = findViewById(R.id.timeline)

        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            selectedId = shown[position].id
            adapter.notifyDataSetChanged()
            renderDetail()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { filter() }
        })
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.exportBtn).setOnClickListener { showExport() }
        findViewById<View>(R.id.loadBtn).setOnClickListener { selected()?.let { askLoad(it) } }
        findViewById<View>(R.id.deleteBtn).setOnClickListener { selected()?.let { askDelete(it) } }
    }

    override fun onResume() {
        super.onResume()
        goImmersive()
        reload()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    private fun selected(): SavedMatch? = shown.firstOrNull { it.id == selectedId }

    private fun reload() {
        all = SavedStore.all(this)
        filter()
    }

    private fun filter() {
        val q = search.text.toString().trim().lowercase(Locale.ROOT)
        shown = if (q.isEmpty()) all else all.filter {
            it.name.lowercase(Locale.ROOT).contains(q) ||
                it.redName.lowercase(Locale.ROOT).contains(q) ||
                it.blueName.lowercase(Locale.ROOT).contains(q)
        }
        if (shown.none { it.id == selectedId }) selectedId = shown.firstOrNull()?.id
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        content.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
        renderDetail()
    }

    private fun renderDetail() {
        val m = selected()
        if (m == null) { detail.visibility = View.INVISIBLE; return }
        detail.visibility = View.VISIBLE
        findViewById<TextView>(R.id.dName).text = m.name
        findViewById<TextView>(R.id.dDate).text = shortDate(m.savedAt)
        findViewById<TextView>(R.id.dRed).text = m.redName
        findViewById<TextView>(R.id.dBlue).text = m.blueName
        findViewById<TextView>(R.id.dScore).text = scoreText(m.red, m.blue)
        findViewById<TextView>(R.id.dGj).text = "Gam-jeom ${m.redGj} – ${m.blueGj} · Score timeline"
        timeline.removeAllViews()
        if (m.events.isEmpty()) {
            timeline.addView(line("No scoring actions recorded", ""))
        } else {
            m.events.forEachIndexed { i, e -> timeline.addView(line("${i + 1}. ${e.describe()}", "${e.redAfter}–${e.blueAfter}")) }
        }
    }

    private fun line(left: String, right: String): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(2), 0, dp(2))
        val a = TextView(this).apply {
            text = left; textSize = 12f; setTextColor(0xFFFFFFFF.toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val b = TextView(this).apply {
            text = right; textSize = 12f; setTextColor(0xD9FFFFFF.toInt()); gravity = Gravity.END
        }
        row.addView(a); row.addView(b)
        return row
    }

    private fun askLoad(m: SavedMatch) {
        confirm(
            "Load this match?",
            "The scores and names on the remote will be replaced by \"${m.name}\".",
            "Load", false
        ) {
            Game.loadFrom(m)
            Game.persist(this)
            BleServer.notifyScore()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    private fun askDelete(m: SavedMatch) {
        confirm("Delete this saved match?", "\"${m.name}\" will be removed. This can't be undone.", "Delete", true) {
            SavedStore.delete(this, m.id)
            reload()
        }
    }

    // ---------- export ----------

    private fun showExport() {
        if (all.isEmpty()) {
            Toast.makeText(this, "No saved matches to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        val d = glassDialog(R.layout.dialog_export, 480)
        val box = d.findViewById<LinearLayout>(R.id.exportList)
        val selectAll = d.findViewById<CheckBox>(R.id.selectAll)
        val ok = d.findViewById<TextView>(R.id.ok)
        val checks = ArrayList<CheckBox>()
        val inf = LayoutInflater.from(this)

        fun update() {
            val any = checks.any { it.isChecked }
            selectAll.isChecked = checks.all { it.isChecked }
            ok.isEnabled = any
            ok.alpha = if (any) 1f else 0.4f
        }

        for (m in all) {
            val row = inf.inflate(R.layout.item_export_row, box, false)
            val cb = row.findViewById<CheckBox>(R.id.check)
            row.findViewById<TextView>(R.id.name).text = m.name
            row.findViewById<TextView>(R.id.date).text = shortDate(m.savedAt)
            row.findViewById<TextView>(R.id.score).text = scoreText(m.red, m.blue)
            row.setOnClickListener { cb.toggle(); update() }
            checks.add(cb)
            box.addView(row)
        }
        d.findViewById<View>(R.id.selectAllRow).setOnClickListener {
            val target = !checks.all { it.isChecked }
            checks.forEach { it.isChecked = target }
            update()
        }
        val scroll = d.findViewById<ScrollView>(R.id.exportScroll)
        scroll.layoutParams = scroll.layoutParams.apply { height = minOf(all.size * dp(48), dp(176)) }
        update()

        d.findViewById<View>(R.id.cancel).setOnClickListener { d.dismiss() }
        ok.setOnClickListener {
            val chosen = all.filterIndexed { i, _ -> checks[i].isChecked }
            if (chosen.isEmpty()) return@setOnClickListener
            d.dismiss()
            startExport(chosen)
        }
        d.setOnDismissListener { goImmersive() }
        d.show()
    }

    private fun startExport(chosen: List<SavedMatch>) {
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingExport = chosen
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_STORAGE)
            return
        }
        Thread {
            val n = try { CsvExporter.export(this, chosen) } catch (e: Exception) { -1 }
            runOnUiThread {
                val msg = when {
                    n < 0 -> "Export failed. Check there's free space on the phone and try again."
                    n == 1 -> "1 file saved to Downloads › ${CsvExporter.FOLDER}"
                    else -> "$n files saved to Downloads › ${CsvExporter.FOLDER}"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_STORAGE) return
        val list = pendingExport
        pendingExport = null
        if (list != null && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startExport(list)
        } else if (list != null) {
            Toast.makeText(this, "Storage permission is needed to save files to Downloads.", Toast.LENGTH_LONG).show()
        }
    }
}
