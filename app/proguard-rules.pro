# Keep Room database implementations and entity classes
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep Android notification listener service entry point
-keep class com.hdhr.nibs.service.HonestNotificationListenerService { *; }

# Preserve source file & line numbers for readable stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
