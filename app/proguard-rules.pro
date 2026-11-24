# Methods called from JavaScript must keep their names.
-keepclassmembers class app.mediathek.phone.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
