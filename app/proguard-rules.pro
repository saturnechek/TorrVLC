# libVLC держит JNI-классы через рефлексию — не трогаем.
-keep class org.videolan.** { *; }
-dontwarn org.videolan.**
