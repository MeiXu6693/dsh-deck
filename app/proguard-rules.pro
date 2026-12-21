# Appine registers JNI names at library load. WebView invokes annotated methods by name.
-keep class io.github.mthli.appine.Native { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod
