# Keep Room database implementations and entity classes
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep Android notification listener service and WorkManager worker entry points
-keep class com.hdhr.nibs.service.HonestNotificationListenerService { *; }
-keep class com.hdhr.nibs.data.bridge.BridgeForwardWorker { *; }

# Preserve source file & line numbers for readable stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
