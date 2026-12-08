package com.phoneuse.model.local

import android.content.Context
import com.phoneuse.model.ModelClient
import java.io.File

/**
 * The app's one local model: where its file lives and the shared [LocalRuntime] that loads it on first use.
 * Wiring it into the provider choice (AuthMode, ModelBackend) is outside this package; a backend calls [client].
 */
object LocalModel {
    @Volatile private var runtime: LocalRuntime? = null
    @Volatile var lastBackend: String? = null
        private set

    /**
     * GOLOS K62 «Ускорение: повторное использование контекста» (Settings, off by default): the runner sets it from
     * the setting before each task on the phone's model; [LocalRuntime] reads it at each step.
     */
    @Volatile var reuseContext: Boolean = false

    /**
     * GOLOS K69 «Короткие ответы модели» (Settings → Скорость, off by default): AppGraph keeps it equal to the setting;
     * every client of the app's runtime reads it at each step ([ShortReplies]).
     */
    @Volatile var shortReplies: Boolean = false

    /**
     * GOLOS K72 «безопасный режим»: the task running now on the phone's model is the one after a native crash on the GPU
     * without vision ([afterExit]): its steps go on in no conversation and without «Короткие ответы». Set by
     * [beginTask], cleared by [endTask].
     */
    @Volatile var safeTask: Boolean = false
        private set

    /**
     * K72: a task on the phone's model starts: it takes the safe mode when one is due (once), and the owner is told why
     * (the returned line goes on the reply). Never throws.
     */
    fun beginTask(context: Context): String? {
        val due = runCatching { files(context).takeSafeMode() }.getOrDefault(false)
        safeTask = due
        return if (due) LocalAccel.safeModeText else null
    }

    /** K72: the task on the phone's model ended (any way): the next one runs as the settings say. */
    fun endTask() {
        safeTask = false
    }

    /**
     * GOLOS K62: the phone's model will not see pictures: the engine is loaded without its vision part, or (not loaded
     * yet) none of its tries loads one. Then a screen read needs no screenshot. False when unknown.
     */
    fun noVision(context: Context): Boolean = runCatching {
        val loaded = lastBackend
        if (loaded != null) !loaded.contains("vision") else LocalAccel.attempts(files(context).accel()).none { it.vision }
    }.getOrDefault(false)

    fun files(context: Context): LocalModelFiles = LocalModelFiles(File(context.applicationContext.filesDir, "local_model"))

    fun isInstalled(context: Context): Boolean = files(context).installed() != null

    /** A client for one run; [screenshots] false = the "text only" screen setting. */
    fun client(context: Context, screenshots: Boolean, config: LocalModelConfig = LocalModelConfig()): ModelClient =
        LocalModelClient(runtime(context, config), config, images = screenshots, frames = TaskFrames(context.applicationContext), short = { shortReplies && !safeTask })

    /**
     * K53: the running task's mark says «vision: первый кадр» (no step with a picture went well yet on this phone with
     * this version) or «vision: кадр» while a picture of the screen is with the model, and nothing once the step ended.
     */
    private class TaskFrames(private val app: Context) : FrameMarks {
        private val version: Int get() = com.phoneuse.BuildConfig.VERSION_CODE

        override fun before() {
            val proven = runCatching { files(app).visionProven(version) }.getOrDefault(false)
            com.phoneuse.crash.AppExits.markFrame(app, com.phoneuse.crash.ExitReasons.frame(proven))
        }

        override fun after(ok: Boolean) {
            if (ok) runCatching { files(app).setVisionProven(version) }
            com.phoneuse.crash.AppExits.markFrame(app, null)
        }
    }

    @Synchronized
    fun runtime(context: Context, config: LocalModelConfig = LocalModelConfig()): LocalRuntime =
        runtime ?: run {
            val app = context.applicationContext
            LocalRuntime(reuseShrunk = { reuseContext && !safeTask }, safe = { safeTask }) {
                val f = files(app)
                // K51: the tries follow «Ускоритель» and its protection; each is written on the running task's mark first.
                LiteRtLmEngine.load(
                    f.modelFile, File(app.cacheDir, "litertlm").apply { mkdirs() }, config,
                    attempts = LocalAccel.attempts(f.accel()),
                    onAttempt = { com.phoneuse.crash.AppExits.markAccel(app, it) },
                ).also {
                    lastBackend = label(it)
                    com.phoneuse.crash.AppExits.markAccel(app, label(it))
                }
            }.also { runtime = it }
        }

    private fun label(e: LiteRtLmEngine): String = e.backendName + if (e.supportsImages) " + vision" else ""

    /** Frees the loaded model (before the file is replaced or removed). */
    suspend fun unload() {
        runtime?.unload()
        lastBackend = null
    }

    /**
     * K51/K52: what the last death of the process means for the next load ([com.phoneuse.crash.AppExits.collect]). When
     * the protection changes the tries (the GPU without vision), an engine still loaded with vision is freed. Never throws.
     */
    suspend fun afterExit(
        context: Context,
        verdict: com.phoneuse.crash.EngineVerdict,
        /** K72: the crash came on the GPU without vision ([com.phoneuse.crash.ExitReasons.safeModeDue]): the next task runs safe. */
        safeMode: Boolean = false,
    ) {
        if (safeMode) runCatching { files(context).setSafeMode() }
        if (verdict == com.phoneuse.crash.EngineVerdict.NONE) return
        runCatching {
            val f = files(context)
            val before = f.accel()
            val after = LocalAccel.after(before, verdict)
            if (after != before) f.saveAccel(after)
            // K52: the engine loaded with vision is freed when the protection drops vision (it loads again without it).
            if (LocalAccel.attempts(after) != LocalAccel.attempts(before)) unload()
        }
    }

    /** K51: the notice of [afterExit] for the owner, once (null when there is none). */
    fun takeNotice(context: Context): String? = runCatching { files(context).takeNotice()?.let(LocalAccel::noticeText) }.getOrNull()

    /**
     * K51, S5 «на процессоре»: a runtime of its own on [attempts], for one sandbox run. The app's engine is freed
     * first (two models do not fit in memory); it loads again on the next task. [SeparateRuntime.close] frees this one.
     */
    suspend fun separate(
        context: Context,
        attempts: List<LocalAccel.Attempt>,
        config: LocalModelConfig = LocalModelConfig(),
        /** K69, S8: the engine's benchmark on, so its turns report prefill and decode apart ([LocalTurn.stats]). */
        measure: Boolean = false,
    ): SeparateRuntime {
        unload()
        val app = context.applicationContext
        val holder = SeparateRuntime(config)
        holder.runtime = LocalRuntime(reuseShrunk = { holder.reuse }) {
            val f = files(app)
            LiteRtLmEngine.load(f.modelFile, File(app.cacheDir, "litertlm").apply { mkdirs() }, config, attempts = attempts, measure = measure)
                .also { holder.backend = label(it) }
        }
        return holder
    }

    /** K69, S8: the tries of the app's own engine now («Ускоритель» and its protection), for a separate one like it. */
    fun attempts(context: Context): List<LocalAccel.Attempt> = LocalAccel.attempts(files(context).accel())

    /** A runtime outside the app's own ([separate]) and the engine it loaded. */
    class SeparateRuntime internal constructor(private val config: LocalModelConfig) {
        lateinit var runtime: LocalRuntime
            internal set

        @Volatile var backend: String? = null
            internal set

        /**
         * K69, S8: the context reuse of this runtime (K62's setting, here only for this runtime; the owner's setting is
         * not touched) and its clients' short replies ([ShortReplies]), switched between S8's ways.
         */
        @Volatile var reuse: Boolean = false
        @Volatile var short: Boolean = false

        /** K53: [images] true for «S5 со зрением» (the sandbox's synthetic picture goes to the vision part). */
        fun client(images: Boolean = false): ModelClient = LocalModelClient(runtime, config, images = images, short = { short })

        suspend fun close() = runtime.unload()
    }
}
