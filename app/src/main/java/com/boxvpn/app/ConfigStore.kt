package com.boxvpn.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Profile(val name: String, val link: String)

class ConfigStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("box", Context.MODE_PRIVATE)

    fun profiles(): List<Profile> {
        val arr = JSONArray(sp.getString("profiles", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Profile(o.getString("name"), o.getString("link"))
        }
    }

    private fun save(list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("link", it.link)) }
        sp.edit().putString("profiles", arr.toString()).apply()
    }

    /** Returns how many new profiles were added. */
    fun add(links: List<String>): Int {
        val cur = profiles().toMutableList()
        var n = 0
        for (l in links) {
            if (cur.none { it.link == l }) {
                cur.add(Profile(LinkParser.name(l), l)); n++
            }
        }
        save(cur)
        return n
    }

    fun remove(index: Int) {
        val cur = profiles().toMutableList()
        if (index !in cur.indices) return
        cur.removeAt(index)
        save(cur)
        if (selected >= cur.size) selected = (cur.size - 1).coerceAtLeast(0)
    }

    var selected: Int
        get() = sp.getInt("selected", 0)
        set(v) = sp.edit().putInt("selected", v).apply()

    fun selectedProfile(): Profile? = profiles().getOrNull(selected)

    var hotspot: Boolean
        get() = sp.getBoolean("hotspot", false)
        set(v) = sp.edit().putBoolean("hotspot", v).apply()

    var hotspotPort: Int
        get() = sp.getInt("hotspot_port", 2080)
        set(v) = sp.edit().putInt("hotspot_port", v).apply()
}
