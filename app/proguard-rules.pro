# Serialización JSON de la configuración y del resultado del worker (kotlinx.serialization).
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class com.example.unityport.**$$serializer { *; }
-keepclassmembers class com.example.unityport.** { *** Companion; }
-keepclasseswithmembers class com.example.unityport.** { kotlinx.serialization.KSerializer serializer(...); }

# apksig se conserva completa: firma el APK y algunas rutas se resuelven por nombre.
-keep class com.android.apksig.** { *; }

# Códecs opcionales de Commons Compress que no se incluyen en la app.
-dontwarn com.github.luben.zstd.**
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**
-dontwarn org.apache.commons.codec.**
-dontwarn org.apache.commons.io.**
-dontwarn org.apache.commons.lang3.**
