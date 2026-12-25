-keep class dev.rikka.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class android.content.IClipboard** { *; }
-keep class android.content.IOnPrimaryClipChangedListener** { *; }

# OkHttp optional platform providers
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
