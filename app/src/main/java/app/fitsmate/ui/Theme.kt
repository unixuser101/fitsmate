package app.fitsmate.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    secondary = Color(0xFFB0C4DE),
    background = Color(0xFF0B0E14),
    surface = Color(0xFF121722),
    surfaceVariant = Color(0xFF1C2230),
)

/** All red on black, to keep night vision at the telescope. */
private val Night = darkColorScheme(
    primary = Color(0xFFFF3B30),
    onPrimary = Color.Black,
    secondary = Color(0xFFB71C1C),
    background = Color.Black,
    onBackground = Color(0xFFD32F2F),
    surface = Color.Black,
    onSurface = Color(0xFFD32F2F),
    surfaceVariant = Color(0xFF1A0000),
    onSurfaceVariant = Color(0xFFB71C1C),
    error = Color(0xFFFF5252),
)

@Composable
fun FitsMateTheme(night: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (night) Night else Dark, content = content)
}
