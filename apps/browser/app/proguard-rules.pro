# BrowserUserScriptInjection retains the existing guarded WebKit reflection adapter.
-keep class androidx.webkit.WebViewFeature { public static *; }
-keep class androidx.webkit.WebViewCompat { public static *; }
-keep class * implements androidx.webkit.ScriptHandler { public void remove(); }
-keep interface androidx.webkit.ScriptHandler { *; }
