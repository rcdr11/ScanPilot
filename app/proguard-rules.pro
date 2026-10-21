# Anthropic SDK: Jackson (de)serialisiert die Modellklassen per Reflection.
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# PDFBox lädt Schriften/Ressourcen über Klassennamen.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }

-dontwarn com.fasterxml.jackson.**
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn java.beans.**
-dontwarn javax.**
-dontwarn com.google.errorprone.annotations.**

# JSON-Schema-Generator der SDK (nur für Structured Outputs) referenziert JVM-Reflection-APIs.
-dontwarn java.lang.reflect.AnnotatedType
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn com.github.victools.jsonschema.**
