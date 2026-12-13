# =========================================================================================
# Obsidian Custom R8 / ProGuard Configuration
# Tuned for R8 Full Mode with surgical symbol minimization across Media3 & Room.
# =========================================================================================

# -----------------------------------------------------------------------------------------
# 1. Android / Application / Service / Widget / WorkManager Entry Points
# -----------------------------------------------------------------------------------------
-keep class com.anuj.obsidian.ObsidianApplication { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianPlaybackService { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianPlaybackTileService { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianNotificationDismissReceiver { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianWidgetProvider { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianExpandedWidgetProvider { <init>(); }
-keep class com.anuj.obsidian.ui.player.ObsidianWidgetActionReceiver { <init>(); }
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# JNI native entry points (keep exact Java<->C++ bridge class & native method symbols)
-keep class com.anuj.obsidian.ui.visualizer.ProjectMNative {
    native <methods>;
}
-keep class com.anuj.obsidian.util.AlacNativeDecoder {
    native <methods>;
}
-keepclasseswithmembernames class * {
    native <methods>;
}

# -----------------------------------------------------------------------------------------
# 2. Room Persistence Symbol Optimization (Zero-Bloat KSP Strategy)
# -----------------------------------------------------------------------------------------
# Room 2.8+ generates compile-time AppDatabase_Impl and *_Impl DAO classes via KSP; neither
# SQLite nor Room reflects on @Entity fields, @Dao methods, or abstract @Database accessors.
# Only Room.getGeneratedImplementation(...) resolves "${klass.canonicalName}_Impl.<init>()".
# Keeping only the no-arg constructor on RoomDatabase subclasses with allowoptimization lets
# R8 shrink dead queries/columns, inline DAO helpers, and obfuscate all Entity & DAO symbols.
-keep,allowoptimization class * extends androidx.room.RoomDatabase {
    void <init>();
}
-dontnote androidx.room.**
-dontwarn androidx.room.paging.**
-dontwarn androidx.lifecycle.LiveData

# -----------------------------------------------------------------------------------------
# 3. Media3 Symbol & Footprint Optimization (Audio-Only Engine Strategy)
# -----------------------------------------------------------------------------------------
# R8 Full Mode obfuscates and shrinks all internal androidx.media3.* classes, fields, and
# methods instead of retaining raw ExoPlayer class/member names in the DEX string pool.
# Keep ONLY the exact reflective constructors probed by DefaultMediaSourceFactory &
# DefaultExtractorsFactory for adaptive audio streams actually used by Obsidian (HLS & DASH).
-dontnote androidx.media3.exoplayer.hls.HlsMediaSource$Factory
-keepclasseswithmembers class androidx.media3.exoplayer.hls.HlsMediaSource$Factory {
    <init>(androidx.media3.datasource.DataSource$Factory);
}
-dontnote androidx.media3.exoplayer.dash.DashMediaSource$Factory
-keepclasseswithmembers class androidx.media3.exoplayer.dash.DashMediaSource$Factory {
    <init>(androidx.media3.datasource.DataSource$Factory);
}
-dontnote androidx.media3.exoplayer.smoothstreaming.SsMediaSource$Factory
-dontnote androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory
-dontnote androidx.media3.exoplayer.dash.offline.DashDownloader$Factory
-dontnote androidx.media3.exoplayer.hls.offline.HlsDownloader$Factory
-dontnote androidx.media3.exoplayer.smoothstreaming.offline.SsDownloader$Factory
-dontnote androidx.media3.datasource.RawResourceDataSource
-keepclassmembers class androidx.media3.datasource.RawResourceDataSource {
    public static android.net.Uri buildRawResourceUri(int);
}

# All 3 Obsidian ExoPlayer instances override buildVideoRenderers() as an empty no-op and
# disable ffmpeg/opus/flac/midi extension renderers, so allow R8 to strip dead optional hooks.
-dontnote androidx.media3.decoder.**
-dontnote androidx.media3.effect.**
-dontnote androidx.media3.datasource.rtmp.RtmpDataSource
-dontwarn androidx.media3.decoder.**
-dontwarn androidx.media3.effect.**
-dontwarn androidx.media3.exoplayer.video.**
-dontwarn androidx.media3.exoplayer.text.**

# Strip verbose Media3 debug/info logs and Perfetto TraceUtil spans in release builds
-assumenosideeffects class androidx.media3.common.util.Log {
    public static void d(...);
    public static void v(...);
    public static void i(...);
}
-assumenosideeffects class androidx.media3.common.util.TraceUtil {
    public static void beginSection(java.lang.String);
    public static void endSection();
}

# Strip verbose android.util.Log.v/d calls in release while preserving i/w/e crash telemetry
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# Strip Kotlin Intrinsics parameter/expression null-check string constants in release DEX
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
}

# -----------------------------------------------------------------------------------------
# 4. Tagging / Networking / Guava / Annotations Hygiene
# -----------------------------------------------------------------------------------------
# JAudioTagger reflection-safe rules (replaces broad package-wide wildcards so R8 strips unused AWT/swing/test/formatter classes and obfuscates internal symbols):
# 1. AbstractID3v2Frame, ID3v22Frame, and ID3Tags reflectively instantiate FrameBody* classes by class name ("org.jaudiotagger.tag.id3.framebody.FrameBody" + identifier)
-keep class org.jaudiotagger.tag.id3.framebody.FrameBody* {
    public <init>();
    public <init>(java.nio.ByteBuffer, int);
    public <init>(org.jaudiotagger.tag.id3.framebody.FrameBody*);
    public <init>(org.jaudiotagger.tag.id3.framebody.AbstractID3v2FrameBody);
}
-keep class * extends org.jaudiotagger.tag.id3.AbstractTagFrameBody {
    public <init>();
    public <init>(java.nio.ByteBuffer, int);
    public <init>(org.jaudiotagger.tag.id3.framebody.AbstractID3v2FrameBody);
}
# 2. ChunkContainerReader registers ASF ChunkReader implementations and reflects on their no-arg constructors
-keep class * implements org.jaudiotagger.audio.asf.io.ChunkReader {
    public <init>();
}
# 3. ID3Tags.copyObject reflectively calls copy constructors on AbstractDataType subclasses during ID3 tag edits
-keepclassmembers class * extends org.jaudiotagger.tag.datatype.AbstractDataType {
    public <init>(org.jaudiotagger.tag.datatype.*);
}
# 4. Preserve FieldKey and Tag enums used for dynamic tag lookup across FLAC/MP3/M4A/OGG/WAV
-keepclassmembers enum org.jaudiotagger.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-dontwarn org.jaudiotagger.**
-dontwarn java.awt.**
-dontwarn java.beans.**
-dontwarn javax.imageio.**

# OkHttp / Conscrypt / Coil / Checker / Guava compile-only annotations
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.checkerframework.**
-dontwarn kotlin.annotations.jvm.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement

# -----------------------------------------------------------------------------------------
# 5. Chaquopy Embedded Python & yt-dlp Bridge Preservation (Release R8 Safety)
# -----------------------------------------------------------------------------------------
# Preserve @Keep classes/members and all Kotlin callbacks invoked reflectively by obsidian_ytdlp.py
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
-keep class com.anuj.obsidian.data.remote.ytdlp.AndroidJsBridge { *; }
-keep class com.anuj.obsidian.data.remote.ytdlp.CancelSignalCallback { *; }
-keep class com.anuj.obsidian.data.remote.ytdlp.DownloadProgressCallback { *; }
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**
-keep class androidx.javascriptengine.** { *; }
-dontwarn androidx.javascriptengine.**

