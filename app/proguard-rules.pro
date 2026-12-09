# JSch loads ciphers, KEX and signature classes by name from its config.
-keep class com.jcraft.jsch.** { *; }
# BouncyCastle is installed as a JCA provider and looked up by reflection.
-keep class org.bouncycastle.** { *; }
# Optional integrations JSch and BouncyCastle reference but the app doesn't ship.
-dontwarn com.jcraft.jsch.**
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn com.sun.jna.**
-dontwarn org.newsclub.net.unix.**
-dontwarn javax.naming.**
-dontwarn org.ietf.jgss.**
# Stack traces stay readable in bug reports.
-keepattributes SourceFile,LineNumberTable
-dontobfuscate
