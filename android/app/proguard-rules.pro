# GrandSumo Release R8 / ProGuard Rules

# Preserve source file & line numbers for clean crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Jsoup optional nullability / RE2J / Java 9+ classes not present on Android runtime
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.jsoup.helper.W3CDom
-dontwarn org.jsoup.helper.W3CDom$**
-dontwarn javax.xml.**
-dontwarn org.w3c.dom.**

# Strip verbose debug logging calls in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
