# Keep kotlinx.serialization models and generated serializers used across wire contracts.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class com.backup.mobile.wire.** {
    *** Companion;
}
-keepclasseswithmembers class com.backup.mobile.wire.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.backup.mobile.wire.**$$serializer { *; }
-keep class com.backup.mobile.data.Connection { *; }
-keepclasseswithmembers class com.backup.mobile.data.Connection {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.backup.mobile.data.Candidate { *; }
-keepclasseswithmembers class com.backup.mobile.data.Candidate {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.backup.mobile.data.Evidence { *; }
-keepclasseswithmembers class com.backup.mobile.data.Evidence {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities, DAOs, and database implementations.
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# WorkManager workers instantiated via reflection.
-keep class com.backup.mobile.data.BackupWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# OkHttp optional platform / Conscrypt / SLF4J references.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
