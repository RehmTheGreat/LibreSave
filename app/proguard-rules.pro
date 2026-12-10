# LibreSave R8 / ProGuard keep rules for smooth release builds
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod

# Native JNI llama.cpp bindings via Llamatik 2.6.0 (preserve native method names & GenStream callbacks)
-keep class com.llamatik.** { *; }
-keep interface com.llamatik.core.platform.GenStream { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Room Database entities & DAOs
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }

# Android Manifest Services, Receivers & Workers
-keep class com.example.LibreSaveApplication { *; }
-keep class com.example.capture.BankNotificationListenerService { *; }
-keep class com.example.capture.BankSmsReceiver { *; }
-keep class com.example.updater.UpdateCheckWorker { *; }
-keep class com.example.notifications.DownloadForegroundService { *; }
-keep class com.example.notifications.NotificationActionReceiver { *; }
-keep class com.example.notifications.SubscriptionReminderWorker { *; }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
