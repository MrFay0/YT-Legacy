# Keep entry points and Android component classes intact for release minification.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keep public class com.tabtube.app.MainActivity
-keep public class com.tabtube.app.PlayerActivity
-dontwarn javax.net.ssl.**
