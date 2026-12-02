# Release builds are shrunk by R8. ML Kit discovers its components by reflection (class names in manifest
# metadata), so R8 must not strip or rename them: without this, ImageLabeling.getClient() crashed with an NPE
# in the release APK while the debug APK worked (found on the emulator, 1 Dec 2026).
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-dontwarn com.google.mlkit.**
# Vosk calls its native library through JNA, which finds Java classes/methods by reflection: keep them intact.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
