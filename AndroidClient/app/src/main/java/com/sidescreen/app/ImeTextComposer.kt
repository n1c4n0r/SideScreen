package com.sidescreen.app

/**
 * Turns the edits of an Android keyboard into plain typing. A keyboard keeps rewriting the word
 * being composed (predictions, swipe, accents), but the Mac only understands keys: this sends the
 * difference as backspaces plus new text.
 */
class ImeTextComposer(
    private val sendText: (String) -> Unit,
    private val sendBackspace: () -> Unit,
) {
    private var composing = ""

    fun setComposing(text: String) {
        rewrite(text)
        composing = text
    }

    fun commit(text: String) {
        rewrite(text)
        composing = ""
    }

    /** The current word stays as it is on the Mac; the next edit starts a new one. */
    fun finish() {
        composing = ""
    }

    fun deleteBefore(count: Int) {
        repeat(count) { sendBackspace() }
    }

    private fun rewrite(target: String) {
        var common = composing.commonPrefixWith(target).length
        // Never keep half of an emoji.
        if (common > 0 && Character.isHighSurrogate(composing[common - 1])) common--
        val stale = composing.substring(common)
        repeat(stale.codePointCount(0, stale.length)) { sendBackspace() }
        if (common < target.length) sendText(target.substring(common))
    }
}
