# Keep Android manifest components & ViewModel
-keep public class com.ahmed.khatwa.MainActivity
-keep public class com.ahmed.khatwa.KhatwaWidget
-keep public class com.ahmed.khatwa.notify.AlarmReceiver
-keep public class com.ahmed.khatwa.notify.BootReceiver
-keep public class com.ahmed.khatwa.notify.GeofenceReceiver
-keep class com.ahmed.khatwa.ui.KhatwaViewModel { *; }

# Keep Room database, generated impl, and entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep class com.ahmed.khatwa.data.** { *; }

# Keep enum values used with valueOf()
-keepclassmembers enum com.ahmed.khatwa.core.* {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Play Services Location / SafeParcelable
-keep class com.google.android.gms.location.** { *; }
-dontwarn com.google.android.gms.**
