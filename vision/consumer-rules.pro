# MediaPipe Tasks (JNI + protobuf lite).
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.mediapipe.**
-dontwarn com.google.protobuf.**
-dontwarn com.google.auto.value.**
-dontwarn javax.annotation.**
# OpenCV (native methods look up Java classes by name).
-keep class org.opencv.** { *; }
# sherpa-onnx: the JNI code reads config fields and builds GeneratedAudio by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
# commons-compress optional codecs.
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
