package com.irremote.tv

import android.content.Context
import android.view.View

/** How each button id looks and behaves. */
object Keys {
    val REPEATING = setOf("vol_up", "vol_down", "ch_up", "ch_down", "up", "down", "left", "right", "rewind", "forward")

    private class Look(val label: Int, val icon: Int = 0)

    private val LOOKS = mapOf(
        "power" to Look(R.string.key_power, R.drawable.ic_power),
        "mute" to Look(R.string.key_mute, R.drawable.ic_mute),
        "input" to Look(R.string.key_input),
        "vol_up" to Look(R.string.key_vol_up, R.drawable.ic_add),
        "vol_down" to Look(R.string.key_vol_down, R.drawable.ic_remove),
        "ch_up" to Look(R.string.key_ch_up, R.drawable.ic_up),
        "ch_down" to Look(R.string.key_ch_down, R.drawable.ic_down),
        "up" to Look(R.string.key_up, R.drawable.ic_up),
        "down" to Look(R.string.key_down, R.drawable.ic_down),
        "left" to Look(R.string.key_left, R.drawable.ic_left),
        "right" to Look(R.string.key_right, R.drawable.ic_right),
        "ok" to Look(R.string.key_ok),
        "back" to Look(R.string.key_back, R.drawable.ic_back),
        "home" to Look(R.string.key_home, R.drawable.ic_home),
        "menu" to Look(R.string.key_menu, R.drawable.ic_menu),
        "exit" to Look(R.string.key_exit),
        "info" to Look(R.string.key_info),
        "guide" to Look(R.string.key_guide),
        "settings" to Look(R.string.key_settings),
        "prev_ch" to Look(R.string.key_prev_ch),
        "subtitle" to Look(R.string.key_subtitle),
        "sleep" to Look(R.string.key_sleep),
        "netflix" to Look(R.string.key_netflix),
        "youtube" to Look(R.string.key_youtube),
        "prime" to Look(R.string.key_prime),
        "disney" to Look(R.string.key_disney),
        "rewind" to Look(R.string.key_rewind, R.drawable.ic_rewind),
        "play" to Look(R.string.key_play, R.drawable.ic_play),
        "pause" to Look(R.string.key_pause, R.drawable.ic_pause),
        "play_pause" to Look(R.string.key_play_pause, R.drawable.ic_play_pause),
        "stop" to Look(R.string.key_stop, R.drawable.ic_stop),
        "forward" to Look(R.string.key_forward, R.drawable.ic_forward),
        "mouse" to Look(R.string.key_mouse),
        "ttx" to Look(R.string.key_ttx),
        "hdmi" to Look(R.string.key_hdmi),
        "media" to Look(R.string.key_media),
        "ch_list" to Look(R.string.key_ch_list),
        "tools" to Look(R.string.key_tools),
        "red" to Look(R.string.key_red),
        "green" to Look(R.string.key_green),
        "yellow" to Look(R.string.key_yellow),
        "blue" to Look(R.string.key_blue),
    )

    fun label(context: Context, id: String): String =
        LOOKS[id]?.let { context.getString(it.label) } ?: id.removePrefix("num_")

    fun fill(id: String) = when (id) {
        "power" -> R.color.power
        "red" -> R.color.key_red
        "green" -> R.color.key_green
        "yellow" -> R.color.key_yellow
        "blue" -> R.color.key_blue
        else -> R.color.key
    }

    fun view(context: Context, id: String, fill: Int): View {
        val icon = LOOKS[id]?.icon ?: 0
        val label = label(context, id)
        if (icon != 0) return context.iconButton(icon, label, fill) {}
        val colourKey = id in setOf("red", "green", "yellow", "blue")
        return context.textButton(if (colourKey) "" else label, fill) {}.apply {
            contentDescription = label
            maxLines = 1
            textSize = if (id.startsWith("num_")) 20f else 14f
            if (colourKey) { minHeight = context.dp(28) }
        }
    }
}
