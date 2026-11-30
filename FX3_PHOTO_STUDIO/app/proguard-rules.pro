# App code is kept as-is (reflection-free, but keeps stack traces readable for field reports).
-keep class com.fx3studio.** { *; }
# kotlinx.serialization: keep generated serializers.
-keepattributes *Annotation*, InnerClasses, Signature
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * { kotlinx.serialization.KSerializer serializer(...); }
# ML Kit / Play Services ship their own consumer rules.
-dontwarn com.google.android.gms.**
-dontwarn org.slf4j.**
