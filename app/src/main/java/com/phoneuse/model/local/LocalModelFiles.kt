package com.phoneuse.model.local

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Properties

/**
 * The local model file in app-private storage ([dir], e.g. filesDir/local_model). The model is never bundled:
 * the user picks a `.litertlm` file (system file picker or a path) and it is copied here, so it stays readable
 * after the picker's permission ends, or the model manager's verified download is moved here ([adopt]). A small properties file keeps the original name and the GPU choice.
 */
class LocalModelFiles(private val dir: File) {
    data class Info(val name: String, val bytes: Long)

    val modelFile: File get() = File(dir, MODEL_NAME)
    private val metaFile get() = File(dir, "model.properties")

    /** The installed model, or null when there is none. */
    fun installed(): Info? {
        val f = modelFile
        if (!f.isFile || f.length() == 0L) return null
        return Info(meta().getProperty("name") ?: MODEL_NAME, f.length())
    }

    /**
     * Use the GPU when loading (some phones' GPU drivers fail on large models; then turn it off). K51: the same as
     * [accelerator] not CPU; setting it sets «Авто» or «CPU».
     */
    var gpu: Boolean
        get() = accel().choice != Accelerator.CPU
        set(value) = setAccelerator(if (value) Accelerator.AUTO else Accelerator.CPU)

    /**
     * K51: the accelerator and its protection ([LocalAccel.State]). A file of an older version has only "gpu": false
     * there is «CPU», anything else «Авто».
     */
    @Synchronized
    fun accel(): LocalAccel.State {
        val p = meta()
        val choice = p.getProperty("accelerator")?.let { v -> Accelerator.entries.firstOrNull { it.name == v } }
            ?: if (p.getProperty("gpu") == "false") Accelerator.CPU else Accelerator.AUTO
        return LocalAccel.State(
            choice = choice,
            fallback = p.getProperty("gpu_fallback") == "true",
            cpuCrashes = p.getProperty("cpu_crashes")?.toIntOrNull() ?: 0,
            notice = p.getProperty("notice")?.let(::notice),
            noVisionCrashes = p.getProperty("no_vision_crashes")?.toIntOrNull() ?: 0,
            visionCrash = p.getProperty("vision_crash") == "true",
        )
    }

    /** A kept notice by name; 0.6.9's «TO_CPU» reads as K52's [LocalAccel.Notice.NO_VISION] (its fallback is now the GPU without vision). */
    private fun notice(v: String): LocalAccel.Notice? = when (v) {
        "TO_CPU" -> LocalAccel.Notice.NO_VISION
        else -> LocalAccel.Notice.entries.firstOrNull { it.name == v }
    }

    @Synchronized
    fun saveAccel(s: LocalAccel.State) = saveMeta {
        setProperty("accelerator", s.choice.name)
        setProperty("gpu", (s.choice != Accelerator.CPU).toString())
        setProperty("gpu_fallback", s.fallback.toString())
        setProperty("cpu_crashes", s.cpuCrashes.toString())
        setProperty("no_vision_crashes", s.noVisionCrashes.toString())
        setProperty("vision_crash", s.visionCrash.toString())
        if (s.notice == null) remove("notice") else setProperty("notice", s.notice.name)
    }

    /** The owner's choice in Settings (the protection starts over). */
    fun setAccelerator(choice: Accelerator) = saveAccel(LocalAccel.chosen(accel(), choice))

    /**
     * K53: whether a step with a picture of the screen already went well on this phone with app version [version]
     * (versionCode): until then the next such step is the «first frame» in the task mark.
     */
    @Synchronized
    fun visionProven(version: Int): Boolean = meta().getProperty("vision_ok_version") == version.toString()

    /** K53: a step with a picture went well with app version [version]. */
    @Synchronized
    fun setVisionProven(version: Int) {
        if (!visionProven(version)) saveMeta { setProperty("vision_ok_version", version.toString()) }
    }

    /**
     * K72: the next task on the phone's model runs in the safe mode (after a native crash on the GPU without vision);
     * kept until a task takes it ([takeSafeMode]).
     */
    @Synchronized
    fun setSafeMode() = saveMeta { setProperty("safe_mode", "pending") }

    /** K72: whether the safe mode was due, taken (the one task that runs in it). */
    @Synchronized
    fun takeSafeMode(): Boolean {
        if (meta().getProperty("safe_mode") != "pending") return false
        saveMeta { remove("safe_mode") }
        return true
    }

    /** K51: the notice waiting to be told, taken (it is told once). */
    @Synchronized
    fun takeNotice(): LocalAccel.Notice? {
        val s = accel()
        val n = s.notice ?: return null
        saveAccel(s.copy(notice = null))
        return n
    }

    /**
     * Copies [source] in as the model, replacing the one there. [name] is the file's name as the user saw it;
     * [size] its length when known (to check free space first). The copy goes to a temporary file that replaces
     * the model only when it is complete and starts like a LiteRT-LM file. [onProgress] gets the bytes copied.
     */
    fun install(source: InputStream, name: String, size: Long?, onProgress: (Long) -> Unit = {}): Info {
        check(name, size)?.let { throw IOException(it) }
        dir.mkdirs()
        val tmp = File(dir, "$MODEL_NAME.part")
        try {
            var copied = 0L
            val head = ByteArray(MAGIC.size)
            var headFilled = 0
            tmp.outputStream().buffered(BUFFER).use { out ->
                val buf = ByteArray(BUFFER)
                var lastReport = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw IOException("Copy stopped")
                    val n = source.read(buf)
                    if (n < 0) break
                    if (headFilled < head.size) {
                        val take = minOf(n, head.size - headFilled)
                        System.arraycopy(buf, 0, head, headFilled, take)
                        headFilled += take
                    }
                    out.write(buf, 0, n)
                    copied += n
                    if (copied - lastReport >= REPORT_EVERY) {
                        onProgress(copied)
                        lastReport = copied
                    }
                }
            }
            if (headFilled < MAGIC.size || !head.contentEquals(MAGIC)) throw IOException("This is not a LiteRT-LM model file (.litertlm)")
            if (size != null && size > 0 && copied != size) throw IOException("The copy is incomplete ($copied of $size bytes)")
            val target = modelFile
            if (target.exists() && !target.delete()) throw IOException("The old model file could not be replaced")
            if (!tmp.renameTo(target)) throw IOException("The model file could not be saved")
            saveMeta { setProperty("name", name) }
            onProgress(copied)
            return Info(name, copied)
        } finally {
            tmp.delete()
        }
    }

    /**
     * Makes [file] the model by moving it in (no second copy on the disk), replacing the one there. For a file the
     * app has already verified on the same disk (the model manager's download, checked by SHA-256); [name] is the
     * name Settings shows, e.g. "gemma-4-E2B-it.litertlm". A file that does not start like a LiteRT-LM file is
     * refused and left where it is.
     */
    fun adopt(file: File, name: String): Info {
        val head = ByteArray(MAGIC.size)
        val read = file.inputStream().use { input ->
            var n = 0
            while (n < head.size) {
                val r = input.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
            n
        }
        if (read < MAGIC.size || !head.contentEquals(MAGIC)) throw IOException("This is not a LiteRT-LM model file (.litertlm)")
        dir.mkdirs()
        val target = modelFile
        File(dir, "$MODEL_NAME.part").delete()
        if (target.exists() && !target.delete()) throw IOException("The old model file could not be replaced")
        if (!file.renameTo(target)) throw IOException("The model could not be connected")
        saveMeta { setProperty("name", name) }
        return Info(name, target.length())
    }

    /** Why [name] / [size] cannot be installed, or null when it can. */
    fun check(name: String, size: Long?): String? {
        if (!name.lowercase().endsWith(".litertlm")) return "Choose a .litertlm file"
        if (size != null && size > 0) {
            dir.mkdirs()
            val free = dir.usableSpace + (modelFile.takeIf { it.isFile }?.length() ?: 0L)
            if (free in 1 until size + SPARE) return "Not enough free space: the model needs ${size / MB} MB"
        }
        return null
    }

    fun remove() {
        modelFile.delete()
        File(dir, "$MODEL_NAME.part").delete()
        saveMeta { remove("name") }
    }

    private fun meta(): Properties = Properties().apply {
        val f = metaFile
        if (f.isFile) runCatching { f.inputStream().use { load(it) } }
    }

    private fun saveMeta(change: Properties.() -> Unit) {
        dir.mkdirs()
        val p = meta().apply(change)
        metaFile.outputStream().use { p.store(it, null) }
    }

    companion object {
        const val MODEL_NAME = "model.litertlm"
        /** The first bytes of every .litertlm file (schema/core/litertlm_read.cc). */
        val MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)
        private const val BUFFER = 1 shl 20
        private const val REPORT_EVERY = 16L shl 20
        private const val MB = 1L shl 20
        /** Room left beside the model for the engine's cache files. */
        private const val SPARE = 300L * MB
    }
}
