# Keep the JavaScript bridges when a release build is minified later.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
