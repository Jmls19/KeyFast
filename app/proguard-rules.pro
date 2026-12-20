# Se o build acusar "Missing classes", copiar as regras de app/build/outputs/mapping/release/missing_rules.txt.

# Apache POI, XMLBeans e esquemas OOXML: manter classes e membros usados por reflexão.
-keep class org.apache.poi.** { *; }
-keep class org.apache.xmlbeans.** { *; }
-keep class org.openxmlformats.** { *; }
-keep class com.microsoft.schemas.** { *; }
-keep class schemasMicrosoftCom** { *; }
-dontwarn org.apache.poi.**
-dontwarn org.apache.xmlbeans.**
-dontwarn org.openxmlformats.**
-dontwarn com.microsoft.schemas.**
-dontwarn schemasMicrosoftCom**

# PDFBox Android e FontBox: manter classes e membros usados dinamicamente.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.gemalto.jp2.**

# Dependências opcionais de desktop, logging, compressão e XML.
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn javax.xml.stream.**
-dontwarn javax.naming.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.osgi.**
-dontwarn aQute.**
-dontwarn org.bouncycastle.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.**
-dontwarn org.tukaani.xz.**
-dontwarn net.sf.saxon.**
-dontwarn org.etsi.**
-dontwarn org.w3.**
