# Keep kotlinx.serialization serializers & models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class dev.omnipilot.app.protocol.**$$serializer { *; }
-keepclassmembers class dev.omnipilot.app.protocol.** {
    *** Companion;
}
-keepclasseswithmembers class dev.omnipilot.app.protocol.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.omnipilot.app.files.**$$serializer { *; }
-keepclassmembers class dev.omnipilot.app.files.** {
    *** Companion;
}
-keepclasseswithmembers class dev.omnipilot.app.files.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
