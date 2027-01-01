# Zachovat anotace pro WebView JavascriptInterface
-keepattributes *Annotation*

-keepclassmembers class cz.pergamen.reader.ReaderActivity$ReaderJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}

-keep class cz.pergamen.reader.ReaderActivity$ReaderJsBridge { *; }
