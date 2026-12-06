package dev.aliva.app

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.sp

val Cream=Color(0xFFFCF8EF)
val Paper=Color(0xFFFFFDF8)
val Ink=Color(0xFF302D29)
val Muted=Color(0xFF70675D)
val Terra=Color(0xFF955638)
val Soft=Color(0xFFF3ECE1)
val Line=Color(0xFFE0D5C8)
val Manrope=FontFamily(Font(R.font.manrope_400,FontWeight.Normal),Font(R.font.manrope_500,FontWeight.Medium),Font(R.font.manrope_600,FontWeight.SemiBold))
val Editorial=FontFamily(Font(R.font.cormorant_italic,style=FontStyle.Italic))
@Composable fun AlivaTheme(content:@Composable ()->Unit){
    MaterialTheme(colorScheme=lightColorScheme(primary=Terra,onPrimary=Paper,primaryContainer=Soft,onPrimaryContainer=Terra,secondary=Terra,onSecondary=Paper,secondaryContainer=Soft,onSecondaryContainer=Terra,tertiary=Terra,tertiaryContainer=Soft,background=Cream,onBackground=Ink,surface=Paper,onSurface=Ink,surfaceVariant=Soft,onSurfaceVariant=Muted,surfaceTint=Terra,surfaceContainerLowest=Paper,surfaceContainerLow=Paper,surfaceContainer=Cream,surfaceContainerHigh=Paper,surfaceContainerHighest=Soft,surfaceBright=Paper,surfaceDim=Soft,outline=Line,error=Color(0xFFA73529)), typography=Typography(
        headlineLarge=TextStyle(fontFamily=FontFamily.Serif,fontSize=34.sp,lineHeight=39.sp),
        headlineMedium=TextStyle(fontFamily=FontFamily.Serif,fontSize=28.sp,lineHeight=34.sp),
        titleLarge=TextStyle(fontFamily=Manrope,fontSize=20.sp,fontWeight=FontWeight.Medium),
        titleMedium=TextStyle(fontFamily=Manrope,fontSize=16.sp,fontWeight=FontWeight.SemiBold,lineHeight=24.sp),
        bodyLarge=TextStyle(fontFamily=Manrope,fontSize=16.sp,lineHeight=25.sp),
        bodyMedium=TextStyle(fontFamily=Manrope,fontSize=14.sp,lineHeight=22.sp),
        bodySmall=TextStyle(fontFamily=Manrope,fontSize=12.sp,lineHeight=18.sp),
        labelLarge=TextStyle(fontFamily=Manrope,fontSize=14.sp,fontWeight=FontWeight.SemiBold),
        labelMedium=TextStyle(fontFamily=Manrope,fontSize=12.sp,lineHeight=18.sp)
    ),content=content)
}
