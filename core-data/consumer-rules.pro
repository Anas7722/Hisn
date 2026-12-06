# Consumer ProGuard rules for :core-data
-keep class net.zetetic.database.** { *; }
-keep class androidx.sqlite.** { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn javax.annotation.concurrent.GuardedBy
