package com.irremote.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The user's remotes. Codes are stored with them, so a later database update cannot break one. */
class SavedRemotes(context: Context) {
    private val prefs = context.getSharedPreferences("remotes", Context.MODE_PRIVATE)

    var list: List<Remote> = JSONArray(prefs.getString("list", "[]")).objects()
        .map { o ->
            fun tv(key: String) = o.optJSONObject(key)?.let { WifiTv(it.getString("service"), it.getString("host")) }
            val wifi = tv("wifi")
            // Wi-Fi codes are the same for every TV, so they need no copy.
            Remote(o.getString("name"), if (wifi != null) WifiSender.KEYS else Codes.keys(o.getJSONObject("keys")), wifi,
                o.optString("bluetooth").ifEmpty { null }, tv("cursor"))
        }
        private set

    var selected: Int = prefs.getInt("selected", 0)
        get() = field.coerceIn(0, maxOf(0, list.lastIndex))
        set(value) {
            field = value
            save()
        }

    val current: Remote? get() = list.getOrNull(selected)

    fun add(remote: Remote) {
        list = list + remote
        selected = list.lastIndex
    }

    /** Adds a paired TV, or selects it if it was paired before. */
    fun addWifi(tv: WifiTv, name: String) {
        val known = list.indexOfFirst { it.wifi != null && (it.wifi.host == tv.host || tv.service.isNotEmpty() && it.wifi.service == tv.service) }
        if (known < 0) return add(Remote(name, WifiSender.KEYS, tv))
        selected = known
        moveWifi(tv.copy(service = tv.service.ifEmpty { list[known].wifi!!.service }))
    }

    /** The selected TV has a new address. */
    fun moveWifi(tv: WifiTv) = change {
        it.copy(wifi = tv, cursor = if (it.cursor?.host == it.wifi?.host) it.cursor?.copy(host = tv.host) else it.cursor)
    }

    /** The selected TV shows a pointer for this phone. */
    fun linkCursor(tv: WifiTv) = change { it.copy(cursor = tv) }

    /** Adds a TV that is controlled through the companion app alone, or selects it if it is known. */
    fun addCursor(tv: WifiTv, name: String) {
        val known = list.indexOfFirst {
            it.keys == CursorLink.KEYS && (it.cursor?.host == tv.host || tv.service.isNotEmpty() && it.cursor?.service == tv.service)
        }
        if (known < 0) return add(Remote(name, CursorLink.KEYS, cursor = tv))
        selected = known
        linkCursor(tv)
    }

    /** The selected TV accepts this phone as its Bluetooth mouse and keyboard. */
    fun linkBluetooth(address: String) = change { it.copy(bluetooth = address) }

    /** Gives the selected infrared remote another button. */
    fun setKey(id: String, code: String) = change { it.copy(keys = it.keys + (id to code)) }

    fun rename(name: String) = change { it.copy(name = name) }

    private fun change(edit: (Remote) -> Remote) {
        val index = selected
        list = list.mapIndexed { i, r -> if (i == index) edit(r) else r }
        save()
    }

    fun delete() {
        val index = selected
        list = list.filterIndexed { i, _ -> i != index }
        selected = 0
    }

    private fun save() {
        val json = JSONArray(list.map { r ->
            JSONObject().put("name", r.name).apply {
                fun json(tv: WifiTv) = JSONObject().put("service", tv.service).put("host", tv.host)
                if (r.cursor != null) put("cursor", json(r.cursor))
                if (r.wifi != null) put("wifi", json(r.wifi))
                else put("keys", JSONObject(r.keys as Map<*, *>))
                if (r.bluetooth != null) put("bluetooth", r.bluetooth)
            }
        })
        prefs.edit().putString("list", json.toString()).putInt("selected", selected).apply()
    }
}
