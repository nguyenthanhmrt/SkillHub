# org.json / HttpURLConnection only; nothing reflective.
# ML Kit có thể kéo theo WorkManager/Room: R8 xoá *_Impl tạo bằng reflection -> văng khi mở app.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.** { *; }
-keep class androidx.room.** { *; }
