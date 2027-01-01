package com.phonepad.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class ControlKind { STICK, FACE, DPAD, BUMPER, TRIGGER, SMALL }

/**
 * A control definition: identity, look, and default placement.
 * [defaultX]/[defaultY] are normalized center coordinates (0..1 across the
 * controller surface) so the layout survives different screen sizes.
 * [sizeDp] is the base size; the placed copy carries a sizeScale (0.6..1.8)
 * adjusted in edit mode.
 */
data class ControlDef(
    val id: String,
    val label: String,
    /** Button bit for FACE/BUMPER/SMALL controls; null for sticks/dpad/triggers. */
    val buttonBit: Int? = null,
    val kind: ControlKind,
    val defaultX: Float,
    val defaultY: Float,
    val sizeDp: Float,
)

data class PlacedControl(
    val def: ControlDef,
    val x: Float,
    val y: Float,
    val sizeScale: Float = 1f,
) {
    /** Width/height in dp, derived from kind so bumpers/triggers render as pills. */
    val widthDp: Float get() = def.sizeDp * sizeScale * if (def.kind == ControlKind.BUMPER || def.kind == ControlKind.TRIGGER) 1.45f else 1f
    val heightDp: Float get() = def.sizeDp * sizeScale * if (def.kind == ControlKind.BUMPER || def.kind == ControlKind.TRIGGER) 0.62f else 1f
}

object LayoutDefaults {
    val controls: List<ControlDef> = listOf(
        ControlDef("leftStick", "L", kind = ControlKind.STICK, defaultX = 0.14f, defaultY = 0.60f, sizeDp = 124f),
        ControlDef("rightStick", "R", kind = ControlKind.STICK, defaultX = 0.86f, defaultY = 0.66f, sizeDp = 124f),

        ControlDef("btnY", "Y", buttonBit = Btn.Y, kind = ControlKind.FACE, defaultX = 0.865f, defaultY = 0.25f, sizeDp = 62f),
        ControlDef("btnX", "X", buttonBit = Btn.X, kind = ControlKind.FACE, defaultX = 0.785f, defaultY = 0.40f, sizeDp = 62f),
        ControlDef("btnB", "B", buttonBit = Btn.B, kind = ControlKind.FACE, defaultX = 0.945f, defaultY = 0.40f, sizeDp = 62f),
        ControlDef("btnA", "A", buttonBit = Btn.A, kind = ControlKind.FACE, defaultX = 0.865f, defaultY = 0.55f, sizeDp = 62f),

        ControlDef("dpad", "DPad", kind = ControlKind.DPAD, defaultX = 0.30f, defaultY = 0.66f, sizeDp = 118f),

        ControlDef("btnLT", "LT", kind = ControlKind.TRIGGER, defaultX = 0.10f, defaultY = 0.20f, sizeDp = 78f),
        ControlDef("btnLB", "LB", buttonBit = Btn.LB, kind = ControlKind.BUMPER, defaultX = 0.24f, defaultY = 0.20f, sizeDp = 78f),
        ControlDef("btnRB", "RB", buttonBit = Btn.RB, kind = ControlKind.BUMPER, defaultX = 0.76f, defaultY = 0.20f, sizeDp = 78f),
        ControlDef("btnRT", "RT", kind = ControlKind.TRIGGER, defaultX = 0.90f, defaultY = 0.20f, sizeDp = 78f),

        // 48dp matches Android's recommended minimum touch target; the previous
        // 42-46dp defaults were a common source of missed taps on these controls.
        ControlDef("btnBack", "Back", buttonBit = Btn.BACK, kind = ControlKind.SMALL, defaultX = 0.43f, defaultY = 0.18f, sizeDp = 48f),
        ControlDef("btnStart", "Start", buttonBit = Btn.START, kind = ControlKind.SMALL, defaultX = 0.57f, defaultY = 0.18f, sizeDp = 48f),
        ControlDef("btnL3", "L3", buttonBit = Btn.L3, kind = ControlKind.SMALL, defaultX = 0.14f, defaultY = 0.35f, sizeDp = 48f),
        ControlDef("btnR3", "R3", buttonBit = Btn.R3, kind = ControlKind.SMALL, defaultX = 0.86f, defaultY = 0.90f, sizeDp = 48f),
    )

    fun placed(): List<PlacedControl> =
        controls.map { PlacedControl(it, it.defaultX, it.defaultY, 1f) }
}

/**
 * Persists placed controls (normalized position + size scale) in SharedPreferences,
 * and mirrors them to a JSON file so the layout survives an uninstall/reinstall and
 * can be exported/imported by the user via the Storage Access Framework.
 */
object LayoutStore {
    private const val PREFS = "phonepad_layout"
    private const val KEY = "layout_v1"

    /** Current pretty-JSON file format version. Readers also accept the legacy bare array. */
    private const val FILE_FORMAT_VERSION = 2

    /** Suggested file name for SAF export/import and the app-specific external backup. */
    const val FILE_NAME = "mousey-layout.json"

    fun load(context: Context): List<PlacedControl> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        if (!raw.isNullOrBlank()) {
            parseControls(raw)?.let { return it }
        }
        // SharedPreferences is empty (e.g. fresh install after the app was previously
        // uninstalled) but a backup file may still exist in app-specific external storage.
        readExternalBackup(context)?.let { placed ->
            // Re-seed SharedPreferences so future loads don't need the file.
            saveToPrefs(context, placed)
            return placed
        }
        return LayoutDefaults.placed()
    }

    fun save(context: Context, placed: List<PlacedControl>) {
        saveToPrefs(context, placed)
        // Best-effort mirror to app-specific external storage; failures (e.g. no external
        // storage mounted) must never break the in-app save flow.
        try {
            writeExternalBackup(context, placed)
        } catch (_: Exception) {
        }
    }

    private fun saveToPrefs(context: Context, placed: List<PlacedControl>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, controlsToJsonArray(placed).toString()).apply()
    }

    /** App-specific external file, e.g. /Android/data/com.phonepad.app/files/mousey-layout.json. */
    private fun externalBackupFile(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: return null
        return File(dir, FILE_NAME)
    }

    private fun writeExternalBackup(context: Context, placed: List<PlacedControl>) {
        val file = externalBackupFile(context) ?: return
        file.writeText(layoutJson(placed))
    }

    private fun readExternalBackup(context: Context): List<PlacedControl>? {
        val file = externalBackupFile(context) ?: return null
        if (!file.exists()) return null
        return try {
            parseControls(file.readText())
        } catch (_: Exception) {
            null
        }
    }

    /** Writes the current layout to a user-picked SAF destination (e.g. Downloads, Drive). */
    fun exportToUri(context: Context, uri: Uri, placed: List<PlacedControl>) {
        val resolver = context.contentResolver
        resolver.openOutputStream(uri)?.use { out ->
            out.write(layoutJson(placed).toByteArray(Charsets.UTF_8))
        } ?: throw IllegalStateException("Could not open destination for writing")
    }

    /** Reads a layout from a user-picked SAF source. Returns null if the file is not a valid layout. */
    fun importFromUri(context: Context, uri: Uri): List<PlacedControl>? {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IllegalStateException("Could not open file for reading")
        return parseControls(text)
    }

    /** Builds human-readable, pretty-printed JSON with a version field. */
    private fun layoutJson(placed: List<PlacedControl>): String {
        val root = JSONObject()
        root.put("version", FILE_FORMAT_VERSION)
        root.put("controls", controlsToJsonArray(placed))
        return root.toString(2)
    }

    private fun controlsToJsonArray(placed: List<PlacedControl>): JSONArray {
        val arr = JSONArray()
        for (p in placed) {
            arr.put(JSONObject().apply {
                put("id", p.def.id)
                put("x", p.x.toDouble())
                put("y", p.y.toDouble())
                put("s", p.sizeScale.toDouble())
            })
        }
        return arr
    }

    /**
     * Accepts either the current `{"version":N,"controls":[...]}` object format or the
     * legacy bare `layout_v1` JSONArray, so old SharedPreferences values, old exported
     * files, and new ones all load the same way. Returns null if [raw] isn't a recognizable
     * layout (callers fall back to defaults or report an import failure).
     */
    private fun parseControls(raw: String): List<PlacedControl>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val arr = if (trimmed.startsWith("{")) {
                JSONObject(trimmed).getJSONArray("controls")
            } else {
                JSONArray(trimmed)
            }
            jsonArrayToPlaced(arr)
        } catch (_: Exception) {
            null
        }
    }

    private fun jsonArrayToPlaced(arr: JSONArray): List<PlacedControl> {
        val byId = mutableMapOf<String, PlacedControl>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("id")
            val def = LayoutDefaults.controls.firstOrNull { it.id == id } ?: continue
            byId[id] = PlacedControl(
                def = def,
                x = o.getDouble("x").toFloat().coerceIn(0f, 1f),
                y = o.getDouble("y").toFloat().coerceIn(0f, 1f),
                sizeScale = o.getDouble("s").toFloat().coerceIn(0.5f, 2f),
            )
        }
        // Any control missing from the saved layout falls back to its default.
        return LayoutDefaults.controls.map { def -> byId[def.id] ?: PlacedControl(def, def.defaultX, def.defaultY, 1f) }
    }
}
