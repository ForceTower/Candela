# R8 rules for Candela release builds, on top of proguard-android-optimize.txt and the rules
# libraries ship themselves (Media3, OkHttp, Coil, Compose, kotlinx.serialization, DataStore).
# The FFmpeg module's JNI rules live in ffmpeg/proguard-rules.txt (consumer rules).

# Readable stack traces; deobfuscate with app/build/outputs/mapping/release/mapping.txt.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization: Plex JSON models, the saved per-show track memory and Navigation 3
# routes (back stacks are saved through their serializers). The library's embedded rules cover
# most of this; these keep serializers reached through companions and object INSTANCE fields.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class dev.forcetower.candela.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.forcetower.candela.**$$serializer { *; }
-keepclasseswithmembers class dev.forcetower.candela.** {
    kotlinx.serialization.KSerializer serializer(...);
}
