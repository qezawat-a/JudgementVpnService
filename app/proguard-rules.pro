# Keep kotlinx.serialization generated serializers
-keepattributes Serializable, Signature
-keepclassmembers class * implements kotlinx.serialization.KnownSerializer { *** serializer(); }
-keep class kotlinx.serialization.** { *; }
# gomobile cores (libbox/libv2ray) use JNI entry points - never obfuscate them.
-keep class io.nekohasekai.libbox.** { *; }
-keep class go.** { *; }
-keep class go.libv2ray.** { *; }
-keep class libv2ray.** { *; }
