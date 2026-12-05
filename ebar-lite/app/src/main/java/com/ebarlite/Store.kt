package com.ebarlite

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.nio.ByteBuffer

/**
 * A finished shot as saved in the history. [t] is seconds since the shot started; [pump] is the machine's
 * pump-water counter (ml) and is empty for shots saved before it was recorded, [cup] the in-cup counter.
 */
class ShotRecord(
    val id: Long,
    val startedAt: Long,
    val button: String?,
    val profile: String,
    val grind: Int?,
    val durationS: Float,
    val peakBar: Float,
    val brewTemp: Float,
    /** The profile's segments as run ([Profile.encode]), null when the shot was started on the machine. */
    val segments: String?,
    val t: FloatArray,
    val bar: FloatArray,
    val cup: FloatArray,
    val pump: FloatArray,
    /** Weight in the cup (g, scale) at each sample, NaN where the scale had no reading; empty without a scale. */
    val weight: FloatArray = FloatArray(0),
    /** Weight once the drips settled after the shot, if a scale was connected. */
    val finalGrams: Float? = null,
    /** The profile's weight target, if it had one. */
    val targetGrams: Float? = null,
)

/** Profiles, button assignments and shot history, all kept locally on the device. */
class Store(context: Context) : SQLiteOpenHelper(context, "ebarlite.db", null, 3) {

    private val prefs = context.getSharedPreferences("ebarlite", Context.MODE_PRIVATE)
    val buttons = ButtonSettings(context)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE profiles(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, segments TEXT NOT NULL, target_tenths INTEGER NOT NULL DEFAULT 0)")
        db.execSQL(
            "CREATE TABLE shots(id INTEGER PRIMARY KEY AUTOINCREMENT, started_at INTEGER NOT NULL, button TEXT, profile TEXT NOT NULL, " +
                "grind INTEGER, duration_s REAL NOT NULL, cup_g REAL NOT NULL, pump_ml REAL NOT NULL, peak_bar REAL NOT NULL, " +
                "brew_temp REAL NOT NULL, curve BLOB NOT NULL, curve_fmt INTEGER NOT NULL DEFAULT 4, segments TEXT, " +
                "final_g REAL, target_g REAL)"
        )
        val edit = prefs.edit()
        for (b in ShotButton.values()) {
            val id = db.insert("profiles", null, values(Profile.captured(b.defaultLabel)))
            edit.putLong("button_${b.name}", id)
        }
        edit.apply()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE shots ADD COLUMN curve_fmt INTEGER NOT NULL DEFAULT 3")
            db.execSQL("ALTER TABLE shots ADD COLUMN segments TEXT")

            // Profiles: stages "sec:tenths,..." + max_s -> segments. The last block was a timed flow segment (1.3 ml/s), not a max time.
            db.execSQL("CREATE TABLE profiles_v2(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, segments TEXT NOT NULL)")
            db.query("profiles", null, null, null, null, null, "id").use { c ->
                while (c.moveToNext()) {
                    val segments = ArrayList<Segment>()
                    for (stage in c.getString(c.getColumnIndexOrThrow("stages")).split(",")) {
                        val (sec, tenths) = stage.split(":").map { it.toInt() }
                        if (sec > 0) segments.add(Segment(sec, Mode.PRESSURE, tenths))
                    }
                    val tail = c.getInt(c.getColumnIndexOrThrow("max_s"))
                    if (tail > 0) segments.add(Segment(tail, Mode.FLOW, 13))
                    db.insert("profiles_v2", null, ContentValues().apply {
                        put("id", c.getLong(c.getColumnIndexOrThrow("id")))
                        put("name", c.getString(c.getColumnIndexOrThrow("name")))
                        put("segments", Profile.encode(segments))
                    })
                }
            }
            db.execSQL("DROP TABLE profiles")
            db.execSQL("ALTER TABLE profiles_v2 RENAME TO profiles")

            // Two app windows once recorded every shot twice (the copy without a button); keep the one that knows its button.
            db.execSQL(
                "DELETE FROM shots WHERE button IS NULL AND EXISTS " +
                    "(SELECT 1 FROM shots b WHERE b.button IS NOT NULL AND abs(b.started_at - shots.started_at) < 2000)"
            )
            // Rinse shots no longer get a history entry.
            db.execSQL("DELETE FROM shots WHERE button = 'Rinse'")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE profiles ADD COLUMN target_tenths INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE shots ADD COLUMN final_g REAL")
            db.execSQL("ALTER TABLE shots ADD COLUMN target_g REAL")
        }
    }

    // --- profiles -------------------------------------------------------------------------

    fun profiles(): List<Profile> = readableDatabase.query("profiles", null, null, null, null, null, "id").use { c ->
        buildList { while (c.moveToNext()) add(profile(c)) }
    }

    fun profile(id: Long): Profile? =
        readableDatabase.query("profiles", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) profile(c) else null
        }

    /** Inserts when [p].id is 0, otherwise updates; returns the id. */
    fun saveProfile(p: Profile): Long {
        if (p.id == 0L) return writableDatabase.insert("profiles", null, values(p))
        writableDatabase.update("profiles", values(p), "id=?", arrayOf(p.id.toString()))
        return p.id
    }

    fun deleteProfile(id: Long) {
        writableDatabase.delete("profiles", "id=?", arrayOf(id.toString()))
    }

    fun profileFor(button: ShotButton): Profile =
        profile(prefs.getLong("button_${button.name}", -1)) ?: profiles().first()

    fun assignedId(button: ShotButton): Long = prefs.getLong("button_${button.name}", -1)

    fun assign(button: ShotButton, profileId: Long) {
        prefs.edit().putLong("button_${button.name}", profileId).apply()
    }

    private fun profile(c: Cursor) = Profile(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        name = c.getString(c.getColumnIndexOrThrow("name")),
        segments = Profile.decode(c.getString(c.getColumnIndexOrThrow("segments"))),
        targetTenths = c.getInt(c.getColumnIndexOrThrow("target_tenths")),
    )

    private fun values(p: Profile) = ContentValues().apply {
        put("name", p.name)
        put("segments", p.encode())
        put("target_tenths", p.targetTenths)
    }

    // --- shot history ---------------------------------------------------------------------

    fun addShot(s: ShotRecord): Long {
        val withWeight = s.weight.size == s.t.size && s.weight.any { !it.isNaN() }
        val buf = ByteBuffer.allocate(s.t.size * if (withWeight) 20 else 16)
        for (i in s.t.indices) {
            buf.putFloat(s.t[i]).putFloat(s.bar[i]).putFloat(s.cup[i]).putFloat(s.pump[i])
            if (withWeight) buf.putFloat(s.weight[i])
        }
        val v = ContentValues().apply {
            put("started_at", s.startedAt)
            put("button", s.button)
            put("profile", s.profile)
            put("grind", s.grind)
            put("duration_s", s.durationS)
            put("cup_g", 0f)
            put("pump_ml", 0f)
            put("peak_bar", s.peakBar)
            put("brew_temp", s.brewTemp)
            put("curve", buf.array())
            put("curve_fmt", if (withWeight) 5 else 4)
            put("segments", s.segments)
            put("final_g", s.finalGrams)
            put("target_g", s.targetGrams)
        }
        return writableDatabase.insert("shots", null, v)
    }

    /** Newest first. Lists include the curves (a few KB each) so the history can draw its small graphs. */
    fun shots(): List<ShotRecord> = readableDatabase.query("shots", null, null, null, null, null, "started_at DESC")
        .use { c -> buildList { while (c.moveToNext()) add(shot(c)) } }

    fun shot(id: Long): ShotRecord? =
        readableDatabase.query("shots", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) shot(c) else null
        }

    /** Records the settled weight once the drips have stopped, which is after the shot itself was saved. */
    fun setFinalWeight(id: Long, grams: Float) {
        writableDatabase.update("shots", ContentValues().apply { put("final_g", grams) }, "id=?", arrayOf(id.toString()))
    }

    fun deleteShot(id: Long) {
        writableDatabase.delete("shots", "id=?", arrayOf(id.toString()))
    }

    private fun shot(c: Cursor): ShotRecord {
        fun col(n: String) = c.getColumnIndexOrThrow(n)
        val fmt = c.getInt(col("curve_fmt"))
        val width = when { fmt >= 5 -> 20; fmt >= 4 -> 16; else -> 12 }
        val buf = ByteBuffer.wrap(c.getBlob(col("curve")))
        val n = buf.remaining() / width
        val t = FloatArray(n)
        val bar = FloatArray(n)
        val cup = FloatArray(n)
        val pump = if (fmt >= 4) FloatArray(n) else FloatArray(0)
        val weight = if (fmt >= 5) FloatArray(n) else FloatArray(0)
        for (i in 0 until n) {
            t[i] = buf.getFloat(); bar[i] = buf.getFloat(); cup[i] = buf.getFloat()
            if (fmt >= 4) pump[i] = buf.getFloat()
            if (fmt >= 5) weight[i] = buf.getFloat()
        }
        fun optFloat(n: String) = if (c.isNull(col(n))) null else c.getFloat(col(n))
        return ShotRecord(
            id = c.getLong(col("id")),
            startedAt = c.getLong(col("started_at")),
            button = c.getString(col("button")),
            profile = c.getString(col("profile")),
            grind = if (c.isNull(col("grind"))) null else c.getInt(col("grind")),
            durationS = c.getFloat(col("duration_s")),
            peakBar = c.getFloat(col("peak_bar")),
            brewTemp = c.getFloat(col("brew_temp")),
            segments = c.getString(col("segments")),
            t = t, bar = bar, cup = cup, pump = pump, weight = weight,
            finalGrams = optFloat("final_g"), targetGrams = optFloat("target_g"),
        )
    }
}
