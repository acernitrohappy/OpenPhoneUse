# Release builds are shrunk with R8 to keep the APK small. The app's own classes and osmdroid stay whole.

# Claude: the Anthropic SDK ships its own rules for Jackson and Kotlin reflection (META-INF/proguard in the jar).
-dontwarn com.fasterxml.jackson.**
-dontwarn com.anthropic.**

# Our own @Serializable classes and anything the accessibility/MCP layers look up by name.
-keep class com.phoneuse.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# Map tiles.
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**

# Compile-time only references in the SDK's dependencies (OpenTelemetry, the JSON schema generator).
-dontwarn com.google.auto.value.**
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn java.lang.reflect.AnnotatedType

# GOLOS K30 (release with R8, audit finding 15).
# LiteRT-LM (model/local): its JNI library looks up InputData$*, BenchmarkInfo, EmbeddingResponse,
# LiteRtLmJniException and the callback methods (onMessage, onDone, onError, ...) by name, and its tool layer reads
# @Tool functions with Kotlin reflection; keep the package whole, as sherpa-onnx-rules.pro does for sherpa-onnx.
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
# Kotlin reflection (LiteRT-LM tools, the Anthropic SDK's Jackson Kotlin module) reads @Metadata.
-keep class kotlin.Metadata { *; }
# Any class with native methods keeps them and its name (JNI binds them by name).
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
# Apache Commons Compress (model/manager/ModelUnpacker, bzip2 + tar only): optional codecs it can call when present.
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
