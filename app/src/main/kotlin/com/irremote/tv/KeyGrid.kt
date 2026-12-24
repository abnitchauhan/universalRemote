package com.irremote.tv

import kotlin.math.abs

/**
 * An on-screen keyboard of a TV, as [rows] of characters, for typing on it with the arrow buttons.
 * [SPACE], [ERASE] and [ENTER] stand for those keys, and [OTHER] for any key that is only in the way.
 */
class KeyGrid(val rows: List<String>) {
    data class Place(val row: Int, val column: Int)

    operator fun get(p: Place) = rows[p.row][p.column]

    /** The buttons that lead [from] one key [to] another and press it. */
    fun path(from: Place, to: Place): List<String> {
        val between = rows.subList(minOf(from.row, to.row), maxOf(from.row, to.row) + 1)
        // Where rows differ in length, nobody knows which key is below which, except at the left edge.
        val turn = if (from.row == to.row) from.column else if (between.all { it.length == between[0].length }) from.column else 0
        return sideways(turn - from.column) +
            List(abs(to.row - from.row)) { if (to.row > from.row) "down" else "up" } +
            sideways(to.column - turn) + "ok"
    }

    private fun sideways(steps: Int) = List(abs(steps)) { if (steps > 0) "right" else "left" }

    override fun toString() = rows.joinToString("\n")

    companion object {
        const val SPACE = '_'
        const val ERASE = '<'
        const val ENTER = '>'
        const val OTHER = '*'

        /** By name, which is a string resource. */
        val PRESETS = listOf(
            R.string.grid_qwerty to "qwertyuiop\nasdfghjkl\nzxcvbnm",
            R.string.grid_qwerty_numbers to "1234567890\nqwertyuiop\nasdfghjkl\nzxcvbnm",
            R.string.grid_abc6 to "abcdef\nghijkl\nmnopqr\nstuvwx\nyz1234\n567890",
            R.string.grid_abc7 to "abcdefg\nhijklmn\nopqrstu\nvwxyz",
        )

        /** Null if [text] has no rows. */
        fun parse(text: String): KeyGrid? =
            text.lowercase().lines().map { line -> line.filterNot(Char::isWhitespace).take(14) }.filter { it.isNotEmpty() }.take(8)
                .takeIf { it.isNotEmpty() }?.let(::KeyGrid)
    }
}
