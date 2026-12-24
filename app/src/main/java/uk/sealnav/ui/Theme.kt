package uk.sealnav.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

val Teal = Color(0xFF00A88F); val Blue = Color(0xFF1A6DFF); val Red = Color(0xFFE5484D); val Amber = Color(0xFFF0A000)
val Guide = Color(0xFF0B5D54)

private val Day = lightColorScheme(primary = Color(0xFF00796B), onPrimary = Color.White, secondary = Blue, background = Color(0xFFF2F4F7), surface = Color.White, onSurface = Color(0xFF16202C),
    surfaceVariant = Color(0xFFEDF1F5), onSurfaceVariant = Color(0xFF566273), outlineVariant = Color(0xFFDDE3EA), error = Color(0xFFC62F36), secondaryContainer = Color(0xFFD9E2EA), onSecondaryContainer = Color(0xFF16202C), primaryContainer = Color(0xFFD5F3EE), onPrimaryContainer = Color(0xFF004D43))
private val Night = darkColorScheme(primary = Color(0xFF35D0B8), onPrimary = Color(0xFF00201B), secondary = Color(0xFF5AA2FF), background = Color(0xFF0E141C), surface = Color(0xFF18212D), onSurface = Color(0xFFE8EDF4),
    surfaceVariant = Color(0xFF243040), onSurfaceVariant = Color(0xFFA3B0C2), outlineVariant = Color(0xFF2E3B4D), error = Color(0xFFFF7B80), secondaryContainer = Color(0xFF33465C), onSecondaryContainer = Color(0xFFE8EDF4), primaryContainer = Color(0xFF0E4A42), onPrimaryContainer = Color(0xFFB9F5EA))

@Composable fun SealTheme(night: Boolean, content: @Composable () -> Unit) = MaterialTheme(if (night) Night else Day, content = content)

@Composable fun Ic(id: Int, label: String? = null, tint: Color = LocalContentColor.current, size: Dp = 24.dp, modifier: Modifier = Modifier) =
    Icon(painterResource(id), label, modifier.size(size), tint)

@Composable fun Panel(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(24.dp), content: @Composable () -> Unit) =
    Surface(modifier, shape, color, contentColorFor(color).let { if (it == Color.Unspecified) Color.White else it }, shadowElevation = 8.dp, content = content)

@Composable fun Round(icon: Int, label: String, modifier: Modifier = Modifier, size: Dp = 54.dp, color: Color = MaterialTheme.colorScheme.surface, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) =
    Surface(onClick, modifier.size(size).semantics { contentDescription = label; role = Role.Button }, shape = CircleShape, color = color, shadowElevation = 6.dp) {
        Box(contentAlignment = Alignment.Center) { Ic(icon, null, tint, size * 0.46f) } }

@Composable fun Line(icon: Int, title: String, detail: String = "", tint: Color = MaterialTheme.colorScheme.primary, trailing: @Composable () -> Unit = {}, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(tint.copy(alpha = 0.13f), CircleShape), contentAlignment = Alignment.Center) { Ic(icon, tint = tint, size = 22.dp) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }

fun socColour(p: Int) = when { p >= 30 -> Teal; p >= 12 -> Amber; else -> Red }

/** Battery level as a bar with the number on it. */
@Composable fun BatteryPill(p: Int, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = socColour(p)
    Row(modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.16f)).then(if (onClick != null) Modifier.clickable(onClickLabel = "Set battery", onClick = onClick) else Modifier)
        .padding(horizontal = 11.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp).height(12.dp).border(1.6.dp, c, RoundedCornerShape(4.dp)).padding(2.5.dp)) { Box(Modifier.fillMaxHeight().fillMaxWidth((p / 100f).coerceIn(0.06f, 1f)).background(c, RoundedCornerShape(1.5.dp))) }
        Text("$p%", Modifier.padding(start = 7.dp), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}
