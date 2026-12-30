package com.phonepad.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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

        ControlDef("btnBack", "Back", buttonBit = Btn.BACK, kind = ControlKind.SMALL, defaultX = 0.43f, defaultY = 0.18f, sizeDp = 46f),
        ControlDef("btnStart", "Start", buttonBit = Btn.START, kind = ControlKind.SMALL, defaultX = 0.57f, defaultY = 0.18f, sizeDp = 46f),
        ControlDef("btnL3", "L3", buttonBit = Btn.L3, kind = ControlKind.SMALL, defaultX = 0.14f, defaultY = 0.35f, sizeDp = 42f),
        ControlDef("btnR3", "R3", buttonBit = Btn.R3, kind = ControlKind.SMALL, defaultX = 0.86f, defaultY = 0.90f, sizeDp = 42f),
    )

    fun placed(): List<PlacedControl> =
        controls.map { PlacedControl(it, it.defaultX, it.defaultY, 1f) }
}

/** Persists placed controls (normalized position + size scale) in SharedPreferences as JSON. */
object LayoutStore {
    private const val PREFS = "phonepad_layout"
    private const val KEY = "layout_v1"

    fun load(context: Context): List<PlacedControl> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return LayoutDefaults.placed()
        return try {
            val byId = mutableMapOf<String, PlacedControl>()
            val arr = JSONArray(raw)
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
            LayoutDefaults.controls.map { def -> byId[def.id] ?: PlacedControl(def, def.defaultX, def.defaultY, 1f) }
        } catch (e: Exception) {
            LayoutDefaults.placed()
        }
    }

    fun save(context: Context, placed: List<PlacedControl>) {
        val arr = JSONArray()
        for (p in placed) {
            arr.put(JSONObject().apply {
                put("id", p.def.id)
                put("x", p.x.toDouble())
                put("y", p.y.toDouble())
                put("s", p.sizeScale.toDouble())
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }
}
