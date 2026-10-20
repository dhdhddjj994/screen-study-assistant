package com.local.screenstudy.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val StudyColors=darkColorScheme(
    primary=Color(0xFFFFB56B),onPrimary=Color(0xFF28180D),primaryContainer=Color(0xFF3D2C1C),onPrimaryContainer=Color(0xFFFFDDBB),
    secondary=Color(0xFFFFB56B),onSecondary=Color(0xFF28180D),secondaryContainer=Color(0xFF3D2C1C),onSecondaryContainer=Color(0xFFFFDDBB),
    background=Color(0xFF141414),onBackground=Color(0xFFF1EDE6),surface=Color(0xFF202020),onSurface=Color(0xFFF1EDE6),
    surfaceVariant=Color(0xFF2A2A2A),onSurfaceVariant=Color(0xFFB7B1A7),outline=Color(0xFF6A645B),error=Color(0xFFFFB4AB))
@Composable fun StudyTheme(content: @Composable ()->Unit) { MaterialTheme(colorScheme=StudyColors,content=content) }
