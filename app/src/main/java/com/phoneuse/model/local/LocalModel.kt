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

    fun files(context: Context): LocalModelFiles = LocalModelFiles(File(context.applicationContext.filesDir, "local_model"))

    fun isInstalled(context: Context): Boolean = files(context).installed() != null

    /** A client for one run; [screenshots] false = the "text only" screen setting. */
    fun client(context: Context, screenshots: Boolean, config: LocalModelConfig = LocalModelConfig()): ModelClient =
        LocalModelClient(runtime(context, config), config, images = screenshots)

    @Synchronized
    fun runtime(context: Context, config: LocalModelConfig = LocalModelConfig()): LocalRuntime =
        runtime ?: run {
            val app = context.applicationContext
            LocalRuntime {
                val f = files(app)
                LiteRtLmEngine.load(f.modelFile, File(app.cacheDir, "litertlm").apply { mkdirs() }, config, gpu = f.gpu)
                    .also { lastBackend = it.backendName + if (it.supportsImages) " + vision" else "" }
            }.also { runtime = it }
        }

    /** Frees the loaded model (before the file is replaced or removed). */
    suspend fun unload() {
        runtime?.unload()
        lastBackend = null
    }
}
