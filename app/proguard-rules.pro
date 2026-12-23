# JNI entry points and their listener interface.
-keep class com.videotbd.nativelib.** { *; }
-dontobfuscate

# WorkManager comes in with MediaPipe's Play-services/LiteRT dependencies and starts at launch. Room finds its
# generated database implementation by reflection, so R8 must keep it.
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { <init>(); }
