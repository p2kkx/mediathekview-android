# Methods called from JavaScript must keep their names.
-keepclassmembers class app.mediathek.phone.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
# Only named in the manifest.
-keep class app.mediathek.phone.CastOptionsProvider
