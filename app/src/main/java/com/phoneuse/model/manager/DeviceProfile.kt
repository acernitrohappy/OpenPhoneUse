package com.phoneuse.model.manager

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File

/** Why a model may not suit this phone. None of them blocks a download: the user decides. */
enum class FitWarning {
    /** Less memory than the model is meant for: it may run slowly or not start. */
    LOW_MEMORY,
    /** Not enough free storage for the file and the engine's cache. */
    NOT_ENOUGH_SPACE,
    /** The runtime has no native library for this phone's processor. */
    UNSUPPORTED_ABI,
    /** Android older than the model's runtime needs. */
    OLD_ANDROID,
}

data class Fit(val model: CatalogModel, val warnings: List<FitWarning>)

/** The model to suggest, with the warnings that still apply to it (null model: the catalog has no LLM to offer). */
data class Recommendation(val model: CatalogModel?, val warnings: List<FitWarning>)

/**
 * What the model manager needs to know about the phone: total memory, free space in app storage, native ABIs and
 * the Android version. Pure logic over these values (tests build it directly); [read] fills it on the phone.
 */
data class DeviceProfile(
    val totalRamBytes: Long,
    val freeBytes: Long,
    val abis: List<String>,
    val sdkInt: Int,
) {
    /**
     * The memory as phones are sold (4, 6, 8, 12 GB…). Android reports less than that (the kernel and firmware keep
     * some), e.g. about 7.3 GiB on an 8 GB phone, so this is the smallest marketing size at or above the reported one.
     */
    val ramGb: Int get() = ramClassGb(totalRamBytes)

    fun fit(model: CatalogModel): Fit {
        val w = mutableListOf<FitWarning>()
        if (model.minRamGb > 0 && ramGb < model.minRamGb) w += FitWarning.LOW_MEMORY
        model.sizeBytes?.let { if (freeBytes < it + SPARE_BYTES) w += FitWarning.NOT_ENOUGH_SPACE }
        if (model.abis.isNotEmpty() && abis.none { it in model.abis }) w += FitWarning.UNSUPPORTED_ABI
        if (model.minSdk > 0 && sdkInt < model.minSdk) w += FitWarning.OLD_ANDROID
        return Fit(model, w)
    }

    /**
     * The LLM to suggest: the largest downloadable one whose memory minimum this phone meets; when it meets none,
     * the smallest one, with [FitWarning.LOW_MEMORY]. Space, ABI and Android warnings are reported, not used to pick.
     */
    fun recommend(models: List<CatalogModel> = ModelCatalog.all): Recommendation {
        val llms = models.filter { it.purpose == ModelPurpose.LLM && it.downloadable }
        val pick = llms.filter { FitWarning.LOW_MEMORY !in fit(it).warnings }.maxByOrNull { it.minRamGb }
            ?: llms.minByOrNull { it.minRamGb }
            ?: return Recommendation(null, emptyList())
        return Recommendation(pick, fit(pick).warnings)
    }

    companion object {
        /** Room beside a model for the engine's cache files (as LocalModelFiles keeps). */
        const val SPARE_BYTES = 300L shl 20
        private const val GIB = 1L shl 30
        private val SIZES = intArrayOf(1, 2, 3, 4, 6, 8, 10, 12, 16, 18, 20, 24, 32, 48, 64)

        fun ramClassGb(totalBytes: Long): Int {
            if (totalBytes <= 0) return 0
            val gib = totalBytes.toDouble() / GIB
            return SIZES.firstOrNull { it + 0.02 >= gib } ?: kotlin.math.ceil(gib).toInt()
        }

        /** This phone's values; free space is that of the app's private storage, where models are kept. */
        fun read(context: Context): DeviceProfile {
            val info = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(info)
            val dir: File = context.applicationContext.filesDir
            return DeviceProfile(info.totalMem, dir.usableSpace, Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT)
        }
    }
}
