# sherpa-onnx (voice/Sherpa*): its JNI library reads the Kotlin config classes' fields by name and calls back into
# its Kotlin classes, so R8 must keep them whole. The AAR ships no consumer rules of its own.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
