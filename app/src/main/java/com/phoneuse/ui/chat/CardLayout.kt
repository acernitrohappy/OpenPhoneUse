package com.phoneuse.ui.chat

/** Short answers sit side by side; the most options in one row. */
private const val ROW_MAX_OPTIONS = 3
private const val ROW_MAX_CHARS = 8

/** K99: from this font scale two buttons side by side break their words; they are stacked instead. */
private const val STACK_FROM = 1.3f

/** Whether a card's buttons go one under another at [fontScale] (the scale the text is drawn with). */
fun stackCardButtons(fontScale: Float): Boolean = fontScale >= STACK_FROM

/** True when [options] are few and short enough to share one row; otherwise each gets a full-width button. */
fun optionsFitOneRow(options: List<String>, fontScale: Float = 1f): Boolean =
    !stackCardButtons(fontScale) && options.size in 1..ROW_MAX_OPTIONS && options.all { it.trim().length <= ROW_MAX_CHARS }
