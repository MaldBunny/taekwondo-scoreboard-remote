package com.scoreboard.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Move(val points: Int, val label: String, val action: String)

object Moves {
    val ALL = listOf(
        Move(1, "Punch", "Punch"),
        Move(2, "Body", "Body kick"),
        Move(3, "Head", "Head kick"),
        Move(4, "Turn body", "Turning body kick"),
        Move(5, "Turn head", "Turning head kick")
    )
}

/** One scoring action. corner = "R" or "B" (for a gam-jeom: the penalised side). */
data class ScoreEvent(val corner: String, val action: String, val points: Int, val redAfter: Int, val blueAfter: Int) {
    val isPenalty: Boolean get() = action == GAM_JEOM
    val sideName: String get() = if (corner == "R") "Red" else "Blue"
    val otherName: String get() = if (corner == "R") "Blue" else "Red"

    fun describe(): String =
        if (isPenalty) "$sideName gam-jeom → $otherName +$points"
        else "$sideName +$points ${action.lowercase(Locale.ROOT)}"

    fun toJson(): JSONObject = JSONObject().put("c", corner).put("a", action).put("p", points).put("r", redAfter).put("b", blueAfter)

    companion object {
        const val GAM_JEOM = "Gam-jeom"
        fun fromJson(o: JSONObject) = ScoreEvent(o.getString("c"), o.getString("a"), o.getInt("p"), o.getInt("r"), o.getInt("b"))
    }
}

data class SavedMatch(
    val id: Long, val name: String, val savedAt: Long,
    val redName: String, val blueName: String,
    val red: Int, val blue: Int, val redGj: Int, val blueGj: Int,
    val events: List<ScoreEvent>
) {
    fun toJson(): JSONObject {
        val ev = JSONArray(); events.forEach { ev.put(it.toJson()) }
        return JSONObject().put("id", id).put("name", name).put("savedAt", savedAt)
            .put("redName", redName).put("blueName", blueName)
            .put("red", red).put("blue", blue).put("redGj", redGj).put("blueGj", blueGj).put("events", ev)
    }

    companion object {
        fun fromJson(o: JSONObject): SavedMatch {
            val ev = o.optJSONArray("events") ?: JSONArray()
            return SavedMatch(
                o.getLong("id"), o.getString("name"), o.getLong("savedAt"),
                o.optString("redName", Game.DEFAULT_RED), o.optString("blueName", Game.DEFAULT_BLUE),
                o.getInt("red"), o.getInt("blue"), o.optInt("redGj"), o.optInt("blueGj"),
                (0 until ev.length()).map { ScoreEvent.fromJson(ev.getJSONObject(it)) }
            )
        }
    }
}

/** The match currently on the remote. Saved after every change so nothing is lost if the app closes. */
object Game {
    const val DEFAULT_RED = "Red player"
    const val DEFAULT_BLUE = "Blue player"
    const val MAX_NAME = 30

    var redName = DEFAULT_RED
    var blueName = DEFAULT_BLUE
    var red = 0; private set
    var blue = 0; private set
    var redGj = 0; private set
    var blueGj = 0; private set
    val events = ArrayList<ScoreEvent>()

    private class Snap(val red: Int, val blue: Int, val redGj: Int, val blueGj: Int, val events: List<ScoreEvent>)
    private val undoStack = ArrayList<Snap>()
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("game", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val s = prefs(ctx).getString("current", null) ?: return
        try {
            val o = JSONObject(s)
            redName = o.optString("redName", DEFAULT_RED)
            blueName = o.optString("blueName", DEFAULT_BLUE)
            red = o.optInt("red"); blue = o.optInt("blue")
            redGj = o.optInt("redGj"); blueGj = o.optInt("blueGj")
            events.clear()
            val ev = o.optJSONArray("events") ?: JSONArray()
            for (i in 0 until ev.length()) events.add(ScoreEvent.fromJson(ev.getJSONObject(i)))
        } catch (_: Exception) {
        }
    }

    fun persist(ctx: Context) {
        val ev = JSONArray(); events.forEach { ev.put(it.toJson()) }
        val o = JSONObject().put("redName", redName).put("blueName", blueName)
            .put("red", red).put("blue", blue).put("redGj", redGj).put("blueGj", blueGj).put("events", ev)
        prefs(ctx).edit().putString("current", o.toString()).apply()
    }

    private fun snap() {
        undoStack.add(Snap(red, blue, redGj, blueGj, ArrayList(events)))
        if (undoStack.size > 300) undoStack.removeAt(0)
    }

    fun score(isRed: Boolean, move: Move) {
        snap()
        if (isRed) red += move.points else blue += move.points
        events.add(ScoreEvent(if (isRed) "R" else "B", move.action, move.points, red, blue))
    }

    /** Gam-jeom against [isRed]'s side: +1 gam-jeom to them, +1 point to the opponent. */
    fun penalty(isRed: Boolean) {
        snap()
        if (isRed) { redGj++; blue++ } else { blueGj++; red++ }
        events.add(ScoreEvent(if (isRed) "R" else "B", ScoreEvent.GAM_JEOM, 1, red, blue))
    }

    fun canUndo() = undoStack.isNotEmpty()

    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        val s = undoStack.removeAt(undoStack.size - 1)
        red = s.red; blue = s.blue; redGj = s.redGj; blueGj = s.blueGj
        events.clear(); events.addAll(s.events)
        return true
    }

    fun reset() {
        snap()
        red = 0; blue = 0; redGj = 0; blueGj = 0
        events.clear()
    }

    fun loadFrom(m: SavedMatch) {
        undoStack.clear()
        redName = m.redName; blueName = m.blueName
        red = m.red; blue = m.blue; redGj = m.redGj; blueGj = m.blueGj
        events.clear(); events.addAll(m.events)
    }

    /** What the Windows scoreboard reads over Bluetooth. Must stay "red,blue". */
    fun payload(): ByteArray = "$red,$blue".toByteArray(Charsets.UTF_8)

    fun defaultSaveName(now: Date = Date()): String {
        fun short(n: String) = n.trim().take(20).trim()
        val stamp = SimpleDateFormat("ddMMyyyy_HHmm", Locale.ENGLISH).format(now)
        return "${short(redName)} vs ${short(blueName)} - $stamp"
    }

    fun toSaved(name: String): SavedMatch {
        val now = System.currentTimeMillis()
        return SavedMatch(now, name, now, redName, blueName, red, blue, redGj, blueGj, ArrayList(events))
    }
}

/** Saved match records, kept in a private file on the phone. */
object SavedStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "saved_matches.json")

    @Synchronized
    fun all(ctx: Context): MutableList<SavedMatch> {
        val f = file(ctx)
        if (!f.exists()) return ArrayList()
        return try {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            val out = ArrayList<SavedMatch>()
            for (i in 0 until arr.length()) {
                try { out.add(SavedMatch.fromJson(arr.getJSONObject(i))) } catch (_: Exception) { }
            }
            out.sortByDescending { it.savedAt }
            out
        } catch (_: Exception) {
            ArrayList()
        }
    }

    @Synchronized
    private fun write(ctx: Context, list: List<SavedMatch>) {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        val tmp = File(ctx.filesDir, "saved_matches.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file(ctx))) {
            file(ctx).writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    @Synchronized
    fun add(ctx: Context, m: SavedMatch) {
        val l = all(ctx); l.add(0, m); write(ctx, l)
    }

    @Synchronized
    fun delete(ctx: Context, id: Long) {
        write(ctx, all(ctx).filter { it.id != id })
    }

    fun count(ctx: Context) = all(ctx).size
}
