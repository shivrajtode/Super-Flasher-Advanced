# Default ProGuard rules for the release build.
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# vc57 R8: Shizuku server instantiates the UserService class by name in
# its own process; the name + constructors must survive obfuscation.
-keep class com.shivrajtode.superflasher.core.ShizukuShellService { <init>(...); *; }
# Manifest-declared components are kept by AAPT rules; keep enum
# valueOf/values used for persisted job state.
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
# Miuix blur uses runtime shaders / reflection internally.
-keep class top.yukonga.miuix.** { *; }
-dontwarn top.yukonga.miuix.**
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**
