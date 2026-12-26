-dontobfuscate
-keep class org.mozilla.** { *; }
-keep class org.yaml.snakeyaml.** { *; }
-dontwarn org.mozilla.**
-dontwarn org.yaml.snakeyaml.**
-dontwarn java.beans.**
-dontwarn javax.annotation.**

-keep class org.schabi.newpipe.extractor.** { *; }
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-dontwarn com.google.re2j.**
-dontwarn javax.script.**

-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-dontwarn com.fasterxml.jackson.**
-dontwarn org.apache.commons.compress.**
