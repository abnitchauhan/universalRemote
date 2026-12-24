package com.irremote.cursor

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Acts out remote control buttons and typing. Android lets no app press real keys for others, so every button
 * takes the nearest thing an accessibility service may do.
 */
class TvButtons(private val service: AccessibilityService) {
    private val audio = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Password fields only show dots, so what was typed must be remembered. */
    private var secretField: AccessibilityNodeInfo? = null
    private var secret = ""

    fun press(id: String) {
        when (id) {
            "back" -> global(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> global(AccessibilityService.GLOBAL_ACTION_HOME)
            "power" -> global(if (Build.VERSION.SDK_INT >= 28) AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN else AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            "up" -> arrow(View.FOCUS_UP, 16)
            "down" -> arrow(View.FOCUS_DOWN, 17)
            "left" -> arrow(View.FOCUS_LEFT, 18)
            "right" -> arrow(View.FOCUS_RIGHT, 19)
            "ok" -> if (Build.VERSION.SDK_INT >= 33) global(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER) else clickFocus()
            "vol_up" -> volume(AudioManager.ADJUST_RAISE)
            "vol_down" -> volume(AudioManager.ADJUST_LOWER)
            "mute" -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            "play_pause" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "stop" -> media(KeyEvent.KEYCODE_MEDIA_STOP)
            "rewind" -> media(KeyEvent.KEYCODE_MEDIA_REWIND)
            "forward" -> media(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            "settings" -> service.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "erase" -> edit { text, start, end -> if (start < end) text.removeRange(start, end) to start else if (start > 0) text.removeRange(start - 1, start) to start - 1 else null }
            "enter" -> enter()
            else -> APPS[id]?.let(::open)
        }
    }

    fun type(typed: String) = edit { text, start, end -> text.replaceRange(start, end, typed) to start + typed.length }

    private fun global(action: Int) { service.performGlobalAction(action) }

    private fun volume(direction: Int) = audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)

    private fun media(key: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    private fun open(packages: List<String>) {
        val manager = service.packageManager
        val app = packages.firstNotNullOfOrNull { manager.getLeanbackLaunchIntentForPackage(it) ?: manager.getLaunchIntentForPackage(it) }
        if (app != null) service.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else say(R.string.no_app)
    }

    private fun say(text: Int) = Toast.makeText(service, text, Toast.LENGTH_SHORT).show()

    private fun focus(): AccessibilityNodeInfo? =
        service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: service.rootInActiveWindow?.let { find(it) { n -> n.isFocused } }

    private fun find(node: AccessibilityNodeInfo, wanted: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (wanted(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, wanted) }?.let { return it }
        return null
    }

    /** Android 13 has real arrow keys for this ([action]); before that, move the focus as an arrow key would. */
    private fun arrow(direction: Int, action: Int) {
        if (Build.VERSION.SDK_INT >= 33) return global(action)
        val from = focus()
        if (from == null) {
            service.rootInActiveWindow?.let { find(it) { n -> n.isFocusable && n.isVisibleToUser } }?.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return
        }
        val next = from.focusSearch(direction)
        if (next != null && next != from && next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return
        val back = direction == View.FOCUS_UP || direction == View.FOCUS_LEFT
        ancestor(from) { it.isScrollable }
            ?.performAction(if (back) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun clickFocus() {
        focus()?.let { f -> ancestor(f) { it.isClickable } }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun ancestor(node: AccessibilityNodeInfo, wanted: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        generateSequence(node) { it.parent }.firstOrNull(wanted)

    private fun enter() {
        val field = focus()
        when {
            field?.isEditable != true -> press("ok")
            Build.VERSION.SDK_INT >= 30 -> field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            else -> arrow(View.FOCUS_DOWN, 0) // no Enter before Android 11: go on to the next field or button
        }
    }

    /** Changes the focused text field; [change] gets its text and selection, and returns the new text and cursor. */
    private fun edit(change: (String, Int, Int) -> Pair<String, Int>?) {
        val field = focus()?.takeIf { it.isEditable } ?: return say(R.string.no_field)
        val shown = if (Build.VERSION.SDK_INT >= 26 && field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val text = when {
            !field.isPassword -> shown
            field == secretField && secret.length == shown.length -> secret
            else -> "" // typed by other means: start again
        }
        val cursor = field.textSelectionStart to field.textSelectionEnd
        val known = !field.isPassword && cursor.first in 0..text.length && cursor.second in 0..text.length
        val (start, end) = if (known) minOf(cursor.first, cursor.second) to maxOf(cursor.first, cursor.second) else text.length to text.length
        val (result, at) = change(text, start, end) ?: return
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, result)
        })
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at)
        })
        secretField = field.takeIf { it.isPassword }
        secret = if (field.isPassword) result else ""
    }

    private companion object {
        /** TV version first. */
        val APPS = mapOf(
            "netflix" to listOf("com.netflix.ninja", "com.netflix.mediaclient"),
            "youtube" to listOf("com.google.android.youtube.tv", "com.google.android.youtube"),
            "prime" to listOf("com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient"),
            "disney" to listOf("com.disney.disneyplus"),
        )
    }
}
