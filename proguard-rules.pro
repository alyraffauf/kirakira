# Keep stack traces readable while shrinking unused classes and kotlin-stdlib.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Manifest entry points.
-keep public class town.aly.kirakira.Home
-keep public class town.aly.kirakira.SecondaryHome
-keep public class town.aly.kirakira.Companion
-keep public class town.aly.kirakira.Companion$ReturnFocus
-keep public class town.aly.kirakira.RomProvider
-keep public class town.aly.kirakira.ShizukuProvider

# app_process entry point invoked by Enhanced Access.
-keep class town.aly.kirakira.TaskSnapshotHelper {
    public static void main(java.lang.String[]);
}

# Wire-compatible Shizuku Parcelable wrapper and standard Parcelable CREATORs.
-keep class moe.shizuku.api.BinderContainer { *; }
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Strip Kotlin's redundant runtime null-check throw helpers in release builds.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(java.lang.Object);
    public static void checkNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
}

-dontwarn org.jetbrains.annotations.**
-dontwarn moe.shizuku.**
