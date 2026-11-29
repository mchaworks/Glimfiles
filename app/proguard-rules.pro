# Archive + glass libraries use reflection / service lookup / optional codecs: keep them whole, shrink only our own code.
-keep class org.apache.commons.compress.** { *; }
-keep class org.tukaani.xz.** { *; }
-keep class net.lingala.zip4j.** { *; }
-keep class com.github.junrar.** { *; }
-keep class com.github.luben.zstd.** { *; }
-keep class com.example.liquidglass.** { *; }

# optional dependencies these libraries mention but we do not ship
-dontwarn org.apache.commons.compress.**
-dontwarn org.slf4j.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn javax.annotation.**
-dontwarn org.osgi.annotation.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.junrar.**
-dontwarn net.lingala.zip4j.**
-dontwarn com.example.liquidglass.**

# the Kotlin enum is iterated with values() in the compress dialog
-keepclassmembers enum dev.glimfiles.** { public static **[] values(); public static ** valueOf(java.lang.String); }
