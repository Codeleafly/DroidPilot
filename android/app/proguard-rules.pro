# Keep kotlinx.serialization serializers & models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class dev.droidpilot.app.protocol.**$$serializer { *; }
-keepclassmembers class dev.droidpilot.app.protocol.** {
    *** Companion;
}
-keepclasseswithmembers class dev.droidpilot.app.protocol.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.droidpilot.app.files.**$$serializer { *; }
-keepclassmembers class dev.droidpilot.app.files.** {
    *** Companion;
}
-keepclasseswithmembers class dev.droidpilot.app.files.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
