package com.scoreboard.remote

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes one Excel-friendly CSV per match into Downloads/Score Remote. */
object CsvExporter {
    const val FOLDER = "Score Remote"

    fun fileName(m: SavedMatch): String {
        var n = m.name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "").trim().trim('.').trim()
        if (n.isEmpty()) n = "Match"
        if (n.length > 80) n = n.take(80).trim()
        return "$n.csv"
    }

    fun build(m: SavedMatch): String {
        val date = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ENGLISH).format(Date(m.savedAt))
        val rows = ArrayList<List<String>>()
        rows.add(listOf("Match", m.name))
        rows.add(listOf("Date", date))
        rows.add(listOf("", "Red", "Blue"))
        rows.add(listOf("Player", m.redName, m.blueName))
        rows.add(listOf("Final score", m.red.toString(), m.blue.toString()))
        rows.add(listOf("Gam-jeom", m.redGj.toString(), m.blueGj.toString()))
        rows.add(emptyList())
        rows.add(listOf("#", "Corner", "Action", "Points", "Red score", "Blue score"))
        m.events.forEachIndexed { i, e ->
            val pts = if (e.isPenalty) "${e.points} to ${e.otherName}" else e.points.toString()
            rows.add(listOf((i + 1).toString(), e.sideName, e.action, pts, e.redAfter.toString(), e.blueAfter.toString()))
        }
        val sb = StringBuilder("\uFEFF") // BOM so Excel reads UTF-8 names correctly
        for (r in rows) sb.append(r.joinToString(",") { cell(it) }).append("\r\n")
        return sb.toString()
    }

    private fun cell(v: String): String {
        var s = v
        if (s.isNotEmpty() && s[0] in "=+-@") s = "'$s" // stop Excel treating it as a formula
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    /** Returns how many files were written. */
    fun export(ctx: Context, list: List<SavedMatch>): Int {
        var n = 0
        for (m in list) {
            write(ctx, fileName(m), build(m).toByteArray(Charsets.UTF_8))
            n++
        }
        return n
    }

    private fun write(ctx: Context, name: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Couldn't create $name")
            val out = ctx.contentResolver.openOutputStream(uri) ?: throw IOException("Couldn't write $name")
            out.use { it.write(bytes) }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
            if (!dir.exists() && !dir.mkdirs()) throw IOException("Couldn't create folder")
            val base = name.removeSuffix(".csv")
            var f = File(dir, name)
            var i = 2
            while (f.exists()) { f = File(dir, "$base ($i).csv"); i++ }
            f.writeBytes(bytes)
            MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("text/csv"), null)
        }
    }
}
