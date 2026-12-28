# Keep JavascriptInterface methods for WebView bridge
-keepclassmembers class cz.pergamen.reader.ReaderActivity$ReaderJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
