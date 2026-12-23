package com.example.skyline

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Элемент главного экрана: приложение или папка. */
sealed class Item

class AppItem(val appId: String) : Item()

class FolderItem(var name: String, val apps: MutableList<String>) : Item()

/** Раскладка: список страниц (каждая страница — список элементов) и док. */
class HomeLayout(
    val pages: MutableList<MutableList<Item>>,
    val dock: MutableList<Item>
)

object LayoutStore {

    private const val KEY = "layout_v2"

    fun save(prefs: SharedPreferences, layout: HomeLayout) {
        val root = JSONObject()
        val pages = JSONArray()
        layout.pages.forEach { page ->
            val arr = JSONArray()
            page.forEach { arr.put(toJson(it)) }
            pages.put(arr)
        }
        val dock = JSONArray()
        layout.dock.forEach { dock.put(toJson(it)) }
        root.put("pages", pages)
        root.put("dock", dock)
        prefs.edit().putString(KEY, root.toString()).apply()
    }

    fun load(prefs: SharedPreferences): HomeLayout? {
        val text = prefs.getString(KEY, null) ?: return null
        return try {
            val root = JSONObject(text)
            val pagesJson = root.getJSONArray("pages")
            val pages = ArrayList<MutableList<Item>>()
            for (i in 0 until pagesJson.length()) {
                val arr = pagesJson.getJSONArray(i)
                val list = ArrayList<Item>()
                for (j in 0 until arr.length()) {
                    fromJson(arr.getJSONObject(j))?.let { list.add(it) }
                }
                pages.add(list)
            }
            val dockJson = root.getJSONArray("dock")
            val dock = ArrayList<Item>()
            for (j in 0 until dockJson.length()) {
                fromJson(dockJson.getJSONObject(j))?.let { dock.add(it) }
            }
            HomeLayout(pages, dock)
        } catch (e: Exception) {
            null
        }
    }

    private fun toJson(item: Item): JSONObject = when (item) {
        is AppItem -> JSONObject().put("t", "a").put("id", item.appId)
        is FolderItem -> JSONObject()
            .put("t", "f")
            .put("n", item.name)
            .put("a", JSONArray(item.apps))
    }

    private fun fromJson(o: JSONObject): Item? = when (o.optString("t")) {
        "a" -> AppItem(o.getString("id"))
        "f" -> {
            val arr = o.getJSONArray("a")
            val apps = ArrayList<String>()
            for (i in 0 until arr.length()) apps.add(arr.getString(i))
            FolderItem(o.optString("n", "Папка"), apps)
        }
        else -> null
    }
}
