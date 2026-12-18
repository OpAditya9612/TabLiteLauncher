package com.tablite.launcher

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class AppEntry(val originalLabel: String, val label: String, val packageName: String, val activityName: String)
data class FolderEntry(val id: String, var name: String, val packages: MutableList<String>)
sealed class HomeItem {
    data class App(val entry: AppEntry) : HomeItem()
    data class Folder(val folder: FolderEntry) : HomeItem()
}

class LauncherStore(private val prefs: SharedPreferences) {

    var glassTint = 42; var iconStyle = 0; var tintHue = 210
    var largeNoLabels = false; var wallpaperMode = 0; var gridDensity = 1
    var showWidgets = true; var showDockRecents = true; var drawerSortMode = 0
    var doubleTapAction = 0; var quickNote = ""
    private var vaultPinHash = ""

    val customNames = HashMap<String, String>()
    val usageCounts = HashMap<String, Int>()
    val folders = mutableListOf<FolderEntry>()

    fun load() {
        glassTint = prefs.getInt("glass_tint", 42).coerceIn(0, 100)
        iconStyle = prefs.getInt("icon_style", 0).coerceIn(0, 3)
        tintHue = prefs.getInt("tint_hue", 210).coerceIn(0, 359)
        largeNoLabels = prefs.getBoolean("large_no_labels", false)
        wallpaperMode = prefs.getInt("wallpaper_mode", 0).coerceIn(0, 3)
        gridDensity = prefs.getInt("grid_density", 1).coerceIn(0, 2)
        showWidgets = prefs.getBoolean("show_widgets", true)
        showDockRecents = prefs.getBoolean("show_dock_recents", true)
        drawerSortMode = prefs.getInt("drawer_sort_mode", 0).coerceIn(0, 2)
        doubleTapAction = prefs.getInt("double_tap_action", 0).coerceIn(0, 3)
        quickNote = prefs.getString("quick_note", "").orEmpty()

        val legacy = prefs.getString("vault_pin", "").orEmpty()
        vaultPinHash = prefs.getString("vault_pin_hash_v1", "").orEmpty()
        if (legacy.isNotEmpty() && vaultPinHash.isEmpty()) { setPin(legacy); prefs.edit().remove("vault_pin").apply() }

        customNames.clear()
        prefs.getString("custom_names_json", null)?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { JSONObject(raw) }.getOrNull()?.let { obj ->
                obj.keys().forEach { k -> obj.optString(k, "").trim().takeIf { it.isNotEmpty() }?.let { customNames[k] = it } }
            }
        }
        usageCounts.clear()
        prefs.getString("usage_counts_json", null)?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { JSONObject(raw) }.getOrNull()?.let { obj -> obj.keys().forEach { k -> usageCounts[k] = obj.optInt(k, 0) } }
        }
        folders.clear()
        prefs.getString("folders_json", null)?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { JSONArray(raw) }.getOrNull()?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pkgs = mutableListOf<String>()
                    val pa = o.optJSONArray("pkgs") ?: JSONArray()
                    for (j in 0 until pa.length()) pa.optString(j, "").trim().takeIf { it.isNotEmpty() && !pkgs.contains(it) }?.let { pkgs.add(it) }
                    if (pkgs.isNotEmpty()) folders.add(FolderEntry(o.optString("id", "f_$i"), o.optString("name", "Folder").trim().ifEmpty { "Folder" }, pkgs))
                }
            }
        }
    }

    fun saveInt(k: String, v: Int) = prefs.edit().putInt(k, v).apply()
    fun saveBool(k: String, v: Boolean) = prefs.edit().putBoolean(k, v).apply()
    fun saveNote(t: String) { quickNote = t; prefs.edit().putString("quick_note", t).apply() }

    fun hasPin() = vaultPinHash.isNotEmpty()
    fun verifyPin(pin: String) = hashPin(pin) == vaultPinHash
    fun setPin(pin: String) { vaultPinHash = hashPin(pin); prefs.edit().putString("vault_pin_hash_v1", vaultPinHash).apply() }
    fun clearPin() { vaultPinHash = ""; prefs.edit().remove("vault_pin_hash_v1").remove("vault_pin").apply() }
    private fun hashPin(pin: String) = MessageDigest.getInstance("SHA-256").digest("tablite_pin_v1:$pin".toByteArray()).joinToString("") { "%02x".format(it) }

    fun getDockApps(): List<String> = prefs.getString("dock_order", "").orEmpty().split(",").filter { it.isNotBlank() }.distinct()
    fun setDockApps(list: List<String>) = prefs.edit().putString("dock_order", list.distinct().take(6).joinToString(",")).apply()

    fun moveDockApp(pkg: String, delta: Int): Boolean {
        val list = getDockApps().toMutableList()
        val idx = list.indexOf(pkg); if (idx < 0) return false
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return false
        list.removeAt(idx); list.add(target, pkg); setDockApps(list); return true
    }

    fun seedDockIfNeeded(pkgs: List<String>) {
        if (!prefs.getBoolean("dock_seeded", false)) {
            prefs.edit().putString("dock_order", pkgs.take(5).joinToString(",")).putBoolean("dock_seeded", true).apply()
        }
    }

    fun getRecentApps(): List<String> = prefs.getString("recent_apps", "").orEmpty().split(",").filter { it.isNotBlank() }.distinct()

    fun recordUsage(pkg: String) {
        val rec = getRecentApps().toMutableList().apply { remove(pkg); add(0, pkg) }
        usageCounts[pkg] = (usageCounts[pkg] ?: 0) + 1
        val obj = JSONObject().apply { usageCounts.forEach { (k, v) -> put(k, v) } }
        prefs.edit().putString("recent_apps", rec.take(8).joinToString(",")).putString("usage_counts_json", obj.toString()).apply()
    }

    fun getHiddenApps(): Set<String> = HashSet(prefs.getStringSet("hidden_apps", emptySet()) ?: emptySet())
    fun setHiddenApps(set: Set<String>) = prefs.edit().putStringSet("hidden_apps", set).apply()

    fun setCustomName(pkg: String, custom: String?) {
        if (custom.isNullOrBlank()) customNames.remove(pkg) else customNames[pkg] = custom
        val obj = JSONObject().apply { customNames.forEach { (k, v) -> put(k, v) } }
        prefs.edit().putString("custom_names_json", obj.toString()).apply()
    }

    fun saveFolders() {
        val arr = JSONArray()
        folders.forEach { f -> if (f.packages.isNotEmpty()) arr.put(JSONObject().put("id", f.id).put("name", f.name).put("pkgs", JSONArray(f.packages.distinct()))) }
        prefs.edit().putString("folders_json", arr.toString()).apply()
    }

    fun pruneMissingPackages(installed: Set<String>) {
        var changed = false
        val it = folders.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.packages.removeAll { !installed.contains(it) }) changed = true
            if (f.packages.isEmpty()) { it.remove(); changed = true }
        }
        if (changed) saveFolders()
        val dock = getDockApps(); val clean = dock.filter { installed.contains(it) }
        if (clean.size != dock.size) setDockApps(clean)
    }

    fun exportJson(): String {
        val fa = JSONArray()
        folders.forEach { f -> fa.put(JSONObject().put("id", f.id).put("name", f.name).put("pkgs", JSONArray(f.packages.distinct()))) }
        return JSONObject().apply {
            put("glass_tint", glassTint); put("icon_style", iconStyle); put("tint_hue", tintHue)
            put("large_no_labels", largeNoLabels); put("wallpaper_mode", wallpaperMode); put("grid_density", gridDensity)
            put("show_widgets", showWidgets); put("show_dock_recents", showDockRecents); put("double_tap_action", doubleTapAction)
            put("dock_order", getDockApps().joinToString(",")); put("hidden_apps", JSONArray(getHiddenApps().toList()))
            put("folders", fa); put("quick_note", quickNote)
            put("custom_names", JSONObject().apply { customNames.forEach { (k, v) -> put(k, v) } })
        }.toString()
    }

    fun importJson(raw: String): Boolean = runCatching {
        val o = JSONObject(raw); val e = prefs.edit()
        if (o.has("glass_tint")) e.putInt("glass_tint", o.getInt("glass_tint").coerceIn(0, 100))
        if (o.has("icon_style")) e.putInt("icon_style", o.getInt("icon_style").coerceIn(0, 3))
        if (o.has("tint_hue")) e.putInt("tint_hue", o.getInt("tint_hue").coerceIn(0, 359))
        if (o.has("large_no_labels")) e.putBoolean("large_no_labels", o.getBoolean("large_no_labels"))
        if (o.has("wallpaper_mode")) e.putInt("wallpaper_mode", o.getInt("wallpaper_mode").coerceIn(0, 3))
        if (o.has("grid_density")) e.putInt("grid_density", o.getInt("grid_density").coerceIn(0, 2))
        if (o.has("show_widgets")) e.putBoolean("show_widgets", o.getBoolean("show_widgets"))
        if (o.has("show_dock_recents")) e.putBoolean("show_dock_recents", o.getBoolean("show_dock_recents"))
        if (o.has("double_tap_action")) e.putInt("double_tap_action", o.getInt("double_tap_action").coerceIn(0, 3))
        if (o.has("quick_note")) e.putString("quick_note", o.optString("quick_note", ""))
        if (o.has("dock_order")) {
            val clean = o.optString("dock_order", "").split(",").filter { it.isNotBlank() }.distinct().take(6).joinToString(",")
            e.putString("dock_order", clean); e.putBoolean("dock_seeded", true)
        }
        if (o.has("folders")) e.putString("folders_json", o.getJSONArray("folders").toString())
        if (o.has("custom_names")) e.putString("custom_names_json", o.getJSONObject("custom_names").toString())
        if (o.has("hidden_apps")) {
            val arr = o.getJSONArray("hidden_apps"); val set = HashSet<String>()
            for (i in 0 until arr.length()) arr.optString(i, "").trim().takeIf { it.isNotEmpty() }?.let { set.add(it) }
            e.putStringSet("hidden_apps", set)
        }
        e.apply(); true
    }.getOrDefault(false)
}
