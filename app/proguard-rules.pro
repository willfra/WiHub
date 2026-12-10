# Keep WiHub data classes and standard OkHttp/Media3/Coil/Kotlin rules
-keep class com.wihub.tv.data.** { *; }
-keep class com.wihub.tv.billing.** { *; }
-keep class com.wihub.tv.iptv.** { *; }
-keep class com.wihub.tv.catalog.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
