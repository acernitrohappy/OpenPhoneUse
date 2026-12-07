package com.phoneuse.model

/**
 * GOLOS K48: a token count from characters, for budgeting a small model's window before a call (no tokenizer on the
 * phone outside the engine). About 3 characters a token, on the safe side for Russian and Korean text; digits count
 * one token each, since Gemma's tokenizer splits numbers into digits and a screen tree is full of coordinates.
 */
object TokenEstimate {
    fun tokens(text: String): Int {
        var digits = 0
        for (c in text) if (c in '0'..'9') digits++
        return digits + (text.length - digits) / 3 + 1
    }
}
