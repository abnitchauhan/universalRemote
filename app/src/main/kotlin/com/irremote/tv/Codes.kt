package com.irremote.tv

import android.content.Context
import org.json.JSONObject

/**
 * A set of buttons: [keys] maps their ids ("power", "vol_up") to codes. The codes are infrared ones
 * (see [IrEncoder]), or if [wifi] is set, those of [AndroidTvSession.send] for that TV.
 * [cursor] is the same TV if it runs the companion app that shows a pointer and can type; "tv," codes go there too.
 * [bluetooth] is the address of the same TV if the phone is its Bluetooth mouse and keyboard.
 */
data class Remote(
    val name: String, val keys: Map<String, String>, val wifi: WifiTv? = null, val bluetooth: String? = null,
    val cursor: WifiTv? = null,
)

data class Brand(val name: String, val remotes: List<Remote>)

/** Remotes that share the same test signal; a TV reacts to all of them or none. */
data class Candidate(val key: String, val code: String, val remotes: List<Remote>)

object Codes {
    private var cached: List<Brand>? = null

    fun load(context: Context): List<Brand> = cached
        ?: parse(context.assets.open("codes.json").bufferedReader().use { it.readText() }).also { cached = it }

    fun parse(json: String): List<Brand> = JSONObject(json).getJSONArray("brands").objects().map { b ->
        val name = b.getString("name")
        Brand(name, b.getJSONArray("sets").objects().map { Remote("$name ${it.getString("name")}", keys(it.getJSONObject("keys"))) })
    }

    /** Also completes remotes that were saved before the app knew the buttons in [SAMSUNG]. */
    fun keys(o: JSONObject): Map<String, String> {
        val keys = o.keys().asSequence().associateWith { o.getString(it) }
        return if (keys.values.count { it.startsWith("Samsung32,7,") } * 2 > keys.size) SAMSUNG + keys else keys
    }

    /** All Samsung TVs share one set of codes, but few published remotes list these buttons. */
    private val SAMSUNG = mapOf("ttx" to "2C", "hdmi" to "8B", "media" to "8C", "ch_list" to "6B", "tools" to "4B")
        .mapValues { "Samsung32,7,${it.value}" }

    /**
     * Distinct signals to try, in order. Power comes first because its effect is obvious; remotes
     * without a power code are only offered when [includeWithoutPower] (a brand was picked).
     */
    fun candidates(brands: List<Brand>, includeWithoutPower: Boolean): List<Candidate> {
        val groups = LinkedHashMap<Pair<String, String>, MutableList<Remote>>()
        for (remote in brands.flatMap { it.remotes }) {
            val key = TEST_KEYS.firstOrNull { it in remote.keys } ?: continue
            if (key != "power" && !includeWithoutPower) continue
            groups.getOrPut(key to remote.keys.getValue(key)) { ArrayList() } += remote
        }
        return groups.map { (k, remotes) -> Candidate(k.first, k.second, remotes.distinctBy { it.keys }) }
    }

    private val TEST_KEYS = listOf("power", "mute", "vol_up", "home", "menu", "up")
}

fun org.json.JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
