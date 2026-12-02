package com.phoneuse.diagnostics

import java.io.File

/**
 * Which step of the check is running, kept where it survives the app closing (GOLOS K23): a native crash (the GPU
 * driver) ends the process with no chance to report, so the step is written before it starts and cleared when the
 * check ends. A step found written when the screen opens is where the last check died.
 */
interface StepJournal {
    /** The step the last check was in when it stopped without finishing, or null. */
    fun last(): DiagnosticStep?

    fun begin(step: DiagnosticStep)

    fun clear()

    companion object {
        /** Keeps nothing. */
        val NONE = object : StepJournal {
            override fun last(): DiagnosticStep? = null
            override fun begin(step: DiagnosticStep) {}
            override fun clear() {}
        }
    }
}

/**
 * [StepJournal] in one small file of the app's private storage (filesDir/[FILE_NAME]): only the step's name, nothing
 * else. It is the only file the check writes or removes.
 */
class FileStepJournal(dir: File) : StepJournal {
    private val file = File(dir, FILE_NAME)

    override fun last(): DiagnosticStep? {
        if (!file.isFile) return null
        val name = runCatching { file.readText().trim() }.getOrNull() ?: return null
        return DiagnosticStep.entries.firstOrNull { it.name == name }
    }

    override fun begin(step: DiagnosticStep) {
        file.parentFile?.mkdirs()
        file.writeText(step.name)
    }

    override fun clear() {
        file.delete()
    }

    companion object {
        const val FILE_NAME = "diagnostics_step.txt"
    }
}
