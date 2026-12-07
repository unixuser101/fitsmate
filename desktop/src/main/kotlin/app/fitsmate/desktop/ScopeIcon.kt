package app.fitsmate.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fitsmate.core.ScopeIdentity
import app.fitsmate.core.Session

/** A small drawing of the telescope: a dark DWARF with its green ring, a white Seestar on a tripod, or a plain refractor. */
@Composable
fun ScopeIcon(kind: ScopeIdentity.Kind, size: Dp = 28.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        when (kind) {
            ScopeIdentity.Kind.DWARF -> dwarf()
            ScopeIdentity.Kind.SEESTAR -> seestar()
            ScopeIdentity.Kind.OTHER -> refractor()
        }
    }
}

private fun DrawScope.dwarf() {
    val w = size.width; val h = size.height
    val body = Color(0xFF4A4D52); val dark = Color(0xFF2A2C30)
    // Base disc, upright arm, lens head tilted up and to the right.
    drawOval(dark, Offset(w * 0.22f, h * 0.88f), Size(w * 0.46f, h * 0.1f))
    drawRoundRect(body, Offset(w * 0.2f, h * 0.12f), Size(w * 0.3f, h * 0.78f), CornerRadius(w * 0.1f))
    drawRoundRect(body, Offset(w * 0.2f, h * 0.62f), Size(w * 0.52f, h * 0.28f), CornerRadius(w * 0.08f))
    rotate(-20f, Offset(w * 0.62f, h * 0.38f)) {
        drawRoundRect(Color(0xFF6B6F75), Offset(w * 0.46f, h * 0.24f), Size(w * 0.38f, h * 0.26f), CornerRadius(w * 0.05f))
        drawCircle(Color(0xFF15171A), w * 0.08f, Offset(w * 0.74f, h * 0.37f))
    }
    drawCircle(Color(0xFF3DDC84), w * 0.07f, Offset(w * 0.3f, h * 0.42f), style = Stroke(w * 0.035f))
}

private fun DrawScope.seestar() {
    val w = size.width; val h = size.height
    val leg = Color(0xFF26272A)
    // Tripod legs, then the white body with the tube block and its dark lens on top.
    val top = Offset(w * 0.5f, h * 0.68f)
    for (x in listOf(0.14f, 0.5f, 0.86f)) drawLine(leg, top, Offset(w * x, h * 0.98f), w * 0.07f, StrokeCap.Round)
    drawRoundRect(Color(0xFFF2F2F2), Offset(w * 0.2f, h * 0.44f), Size(w * 0.6f, h * 0.26f), CornerRadius(w * 0.06f))
    drawRoundRect(Color.White, Offset(w * 0.26f, h * 0.04f), Size(w * 0.48f, h * 0.48f), CornerRadius(w * 0.14f))
    drawRoundRect(Color(0xFFBDBDBD), Offset(w * 0.26f, h * 0.04f), Size(w * 0.48f, h * 0.48f), CornerRadius(w * 0.14f), style = Stroke(w * 0.02f))
    drawCircle(Color(0xFF1B1B1B), w * 0.1f, Offset(w * 0.5f, h * 0.17f))
}

private fun DrawScope.refractor() {
    val w = size.width; val h = size.height
    val c = Color(0xFFB0B4BA)
    val top = Offset(w * 0.5f, h * 0.6f)
    for (x in listOf(0.18f, 0.5f, 0.82f)) drawLine(c, top, Offset(w * x, h * 0.98f), w * 0.05f, StrokeCap.Round)
    rotate(-30f, Offset(w * 0.5f, h * 0.45f)) {
        drawRoundRect(c, Offset(w * 0.12f, h * 0.36f), Size(w * 0.7f, h * 0.18f), CornerRadius(w * 0.04f))
        drawRect(c, Offset(w * 0.78f, h * 0.32f), Size(w * 0.1f, h * 0.26f))
    }
    val p = Path().apply { moveTo(w * 0.44f, h * 0.5f); lineTo(w * 0.56f, h * 0.5f); lineTo(w * 0.5f, h * 0.62f); close() }
    drawPath(p, c)
}

/** The telescope picture and its name for [session], worked out once and remembered. */
@Composable
fun ScopeBadge(state: AppState, session: Session, size: Dp = 26.dp, onImage: Boolean = false, modifier: Modifier = Modifier) {
    LaunchedEffect(session.path) { state.identifyScope(session) }
    val scope = state.scopes[session.path] ?: return
    Row(
        (if (onImage) modifier.background(Color(0xCC000000), MaterialTheme.shapes.small).padding(horizontal = 6.dp, vertical = 3.dp) else modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ScopeIcon(scope.kind, size)
        Text(scope.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = if (onImage) Color.White else MaterialTheme.colorScheme.onSurface)
    }
}
