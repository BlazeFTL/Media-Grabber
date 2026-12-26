package com.blazeftl.grabber

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp

class Accent(val name: String, val start: Color, val end: Color = start)

object Themes {
    val solid = listOf(
        Accent("Violet", Color(0xFF5E35B1)), Accent("Blue", Color(0xFF1565C0)),
        Accent("Teal", Color(0xFF00796B)), Accent("Green", Color(0xFF2E7D32)),
        Accent("Orange", Color(0xFFD84315)), Accent("Red", Color(0xFFC62828)),
        Accent("Pink", Color(0xFFAD1457)), Accent("Slate", Color(0xFF455A64)))
    val mixed = listOf(
        Accent("Sunset", Color(0xFFD84315), Color(0xFFC2185B)), Accent("Ocean", Color(0xFF1565C0), Color(0xFF00897B)),
        Accent("Aurora", Color(0xFF00796B), Color(0xFF6A1B9A)), Accent("Berry", Color(0xFF6A1B9A), Color(0xFFD81B60)),
        Accent("Fire", Color(0xFFB71C1C), Color(0xFFEF6C00)), Accent("Galaxy", Color(0xFF283593), Color(0xFF8E24AA)),
        Accent("Forest", Color(0xFF1B5E20), Color(0xFF00838F)), Accent("Royal", Color(0xFF4527A0), Color(0xFF1976D2)))
    val all = solid + mixed
    val current get() = all.getOrElse(Config["theme"]) { all[0] }

    fun brush(accent: Accent = current): Brush =
        if (accent.start == accent.end) SolidColor(accent.start) else Brush.linearGradient(listOf(accent.start, accent.end))

    fun scheme() = current.let { a ->
        fun light(c: Color, white: Float) = lerp(c, Color.White, white)
        fun dark(c: Color) = lerp(c, Color.Black, 0.55f)
        val page = light(a.start, 0.955f)
        lightColorScheme(
            primary = a.start, primaryContainer = light(a.start, 0.88f), onPrimaryContainer = dark(a.start),
            secondary = a.end, secondaryContainer = light(a.end, 0.88f), onSecondaryContainer = dark(a.end),
            tertiary = a.end, surfaceTint = a.start, surfaceVariant = light(a.start, 0.87f),
            background = page, surface = page, surfaceContainerLow = page,
            surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
            surfaceContainerHighest = light(a.start, 0.87f))
    }
}

@Composable
fun AccentButton(click: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Button(click, if (enabled) modifier.clip(CircleShape).background(Themes.brush()) else modifier, enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White), content = content)
}
