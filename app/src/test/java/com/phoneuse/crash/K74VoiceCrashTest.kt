package com.phoneuse.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K74: on the owner's phone (08.12 12:40 and 15:08) the native crashes «во время задачи · мозг: на телефоне (GPU)»
 * were the local voice: SIGABRT on thread «sherpa-tts», CheckJNI NewPrimitiveArray under
 * Java_com_k2fsa_sherpa_onnx_OfflineTts_generateWithConfigImpl. The model's engine is not blamed for them.
 */
class K74VoiceCrashTest {
    private fun rec(digest: CrashDigest.Digest?) = ExitRecord(
        2_000, ExitReasons.CRASH_NATIVE, 6, ExitReasons.FOREGROUND, 1L, 1L, null, "com.phoneuse", null, digest,
    )

    private val voice = CrashDigest.Digest(
        "сигнал SIGABRT (SI_QUEUE) · поток «sherpa-tts» · #09 libsherpa-onnx-jni.so",
        listOf("#00 libc.so (abort+160)", "#09 libsherpa-onnx-jni.so (Java_com_k2fsa_sherpa_onnx_OfflineTts_generateWithConfigImpl+1076)"),
    )
    private val model = CrashDigest.Digest(
        "сигнал SIGABRT · поток «Thread-32» · #03 liblitertlm_jni.so",
        listOf("#00 libc.so (abort+160)", "#03 liblitertlm_jni.so"),
    )
    private val task = TaskMark(1_500, "PHONE", "GPU")

    @Test fun aVoiceCrashIsNotTheModels() {
        assertTrue(ExitReasons.voiceCrash(rec(voice)))
        assertEquals(EngineVerdict.NONE, ExitReasons.engineVerdict(listOf(rec(voice) to task)))
        assertFalse(ExitReasons.safeModeDue(listOf(rec(voice) to task)))
    }

    @Test fun aModelCrashStillCounts() {
        assertFalse(ExitReasons.voiceCrash(rec(model)))
        assertEquals(EngineVerdict.GPU_CRASH, ExitReasons.engineVerdict(listOf(rec(model) to task)))
        assertTrue(ExitReasons.safeModeDue(listOf(rec(model) to task)))
    }

    @Test fun noDigestKeepsTheOldVerdict() {
        assertFalse(ExitReasons.voiceCrash(rec(null)))
        assertEquals(EngineVerdict.GPU_CRASH, ExitReasons.engineVerdict(listOf(rec(null) to task)))
    }
}
