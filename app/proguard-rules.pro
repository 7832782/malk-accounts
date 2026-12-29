# Keep Kotlin metadata and Compose runtime classes safe under R8
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn kotlin.jvm.functions.**
