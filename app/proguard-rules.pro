# WebView invokes annotated methods by name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature,InnerClasses,EnclosingMethod

# app_process loads this entry point by the literal name in HelperHandoff.HELPER_CLASS.
-keep class com.meixu6693.dshdeck.shell.HelperMain {
    public static void main(java.lang.String[]);
}
