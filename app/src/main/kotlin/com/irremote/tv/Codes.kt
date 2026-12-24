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

    /**
     * Codes that the TV of [remote] might understand but that [remote] has no button for: every command at the
     * address its other buttons use. Commands that other remotes give a name come last, except known mouse buttons,
     * which come first. Empty if the codes are mere recordings, which cannot be varied.
     */
    fun unnamed(remote: Remote, brands: List<Brand>): List<String> {
        val prefix = remote.keys.values.filter { it.substringBefore(',') in COMMANDS }
            .groupingBy { it.substringBeforeLast(',') }.eachCount().maxByOrNull { it.value }?.key ?: return emptyList()
        val protocol = prefix.substringBefore(',')
        fun command(code: String) = code.substringAfterLast(',').toInt(16)
        val used = remote.keys.filter { it.key != "mouse" && it.value.substringBeforeLast(',') == prefix }.values.map(::command)
        // The second byte is usually the inverse of the first, or else (nearly) always the same.
        val inverse = protocol == "NECext" && used.count { it shr 8 == it.inv() and 0xFF } * 2 > used.size
        val high = if (protocol == "NECext") used.groupingBy { it and 0xFF00 }.eachCount().maxBy { it.value }.key else 0
        val all = (0 until COMMANDS.getValue(protocol)).map { if (inverse) it or (it.inv() and 0xFF shl 8) else it or high }

        val others = brands.flatMap { it.remotes }.flatMap { it.keys.entries }
        val mice = others.filter { it.key == "mouse" && it.value.substringBefore(',') == protocol }.map { command(it.value) }.toSet()
        val named = others.filter { it.key != "mouse" && it.value.substringBeforeLast(',') == prefix }.map { command(it.value) }.toSet()
        return (all - used.toSet()).sortedBy { if (it in mice) 0 else if (it !in named) 1 else 2 }.map { "$prefix,${"%X".format(it)}" }
    }

    /** How many commands a protocol has. */
    private val COMMANDS = mapOf(
        "NEC" to 256, "NECext" to 256, "NEC42" to 256, "Samsung32" to 256, "Pioneer" to 256, "RCA" to 256, "RC6" to 256,
        "Kaseikyo" to 256, "RC5" to 64, "RC5X" to 64, "SIRC" to 128, "SIRC15" to 128, "SIRC20" to 128,
    )

    private val TEST_KEYS = listOf("power", "mute", "vol_up", "home", "menu", "up")
}

fun org.json.JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
