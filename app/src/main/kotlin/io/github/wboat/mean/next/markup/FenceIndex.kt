package io.github.wboat.mean.next.markup

/** Only the state at each checkpoint is retained. Even a single unbroken line is resumable. */
internal class FenceIndex {
    private val checkpoints = arrayListOf(FenceState())

    /** State just before the edited character is still valid. */
    fun invalidate(at: Int) {
        val keep = at / STEP + 1
        if (keep < checkpoints.size) checkpoints.subList(keep, checkpoints.size).clear()
    }

    /** Return null on a distant jump. Continue from the last checkpoint on the next frame. */
    fun before(text: CharSequence, offset: Int): FenceState? {
        val index = minOf(checkpoints.lastIndex, offset / STEP)
        val state = checkpoints[index].copy()
        var i = index * STEP
        val stop = minOf(offset, i + BUDGET)
        while (i < stop) {
            val c = text[i++]
            if (c == '\n') state.finishLine() else state.accept(c)
            if (i % STEP == 0) checkpoints.add(state.copy())
        }
        return state.takeIf { i == offset }
    }

    private companion object {
        const val STEP = 2048
        const val BUDGET = STEP * 12
    }
}

/** A fence closes only on a bare run of the same character at least as long as the opener. */
internal data class FenceState(
    private var fence: Char = ' ', private var width: Int = 0,
    private var indent: Int = 0, private var marker: Char = ' ', private var run: Int = 0,
    private var trailing: Boolean = false, private var rejected: Boolean = false,
) {
    val inside get() = width > 0
    val atLineStart get() = indent == 0 && run == 0 && !rejected

    fun accept(c: Char) {
        if (rejected) return
        when {
            run == 0 && c == ' ' && indent < 3 -> indent++
            run == 0 && (c == '`' || c == '~') -> { marker = c; run = 1 }
            run == 0 -> rejected = true
            !trailing && c == marker -> run++
            inside && !c.isWhitespace() -> rejected = true
            !inside && marker == '`' && c == '`' -> rejected = true
            else -> trailing = true
        }
    }

    /** True on the opening and closing lines themselves. */
    fun finishLine(): Boolean {
        val boundary = !rejected && run >= 3 && (!inside || marker == fence && run >= width)
        if (boundary) {
            width = if (inside) 0 else run
            fence = marker
        }
        indent = 0
        run = 0
        trailing = false
        rejected = false
        return boundary
    }
}
