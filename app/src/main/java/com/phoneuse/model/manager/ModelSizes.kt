package com.phoneuse.model.manager

import com.phoneuse.i18n.tr

/**
 * Sizes of models and of free space as the model manager shows them (GOLOS K21): decimal gigabytes with two
 * decimals ("2.59 GB", "2,59 ГБ" in Russian, the decimal mark of the default locale), and under a gigabyte whole
 * megabytes ("24 MB", "24 МБ"), so a voice model does not read "0.02 GB". The unit follows the app's language.
 */
object ModelSizes {
    fun format(bytes: Long): String =
        if (bytes >= 1_000_000_000L) "%.2f".format(bytes / 1_000_000_000.0) + " " + GB
        else "%.0f".format(bytes / 1_000_000.0) + " " + MB

    val GB: String get() = tr("GB", "GB")
    val MB: String get() = tr("MB", "MB")
}
