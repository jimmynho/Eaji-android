# Eaji — règles pour R8 (réduction de taille du .aab).
# Le code de l'application Eaji est gardé tel quel (aucun nom changé, rien retiré) :
# seules les bibliothèques sont allégées. Ainsi rien ne change dans le fonctionnement.
-keep class org.eaji.app.** { *; }

# Le pont JavaScript (window.EajiNative) doit garder ses noms de fonctions.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface, *Annotation*, Signature, InnerClasses, EnclosingMethod

# Numéros de ligne dans les rapports de plantage (lisibles grâce au fichier de désobscurcissement).
-keepattributes SourceFile, LineNumberTable
