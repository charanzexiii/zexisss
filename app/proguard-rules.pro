
# Keep Firebase Messaging registrar
-keep class com.google.firebase.messaging.FirebaseMessagingKtxRegistrar { *; }

# Keep Firebase component registrars
-keep class * implements com.google.firebase.components.ComponentRegistrar { *; }

# Preserve Gson reflection metadata
-keepattributes Signature
-keepattributes *Annotation*

# Preserve fields in ZexiTV model classes used by Gson
-keepclassmembers class com.zexi.tv.** {
    <fields>;
}
