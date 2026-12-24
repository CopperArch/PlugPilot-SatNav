package uk.sealnav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*

// Shared pieces: text colours, buttons, panels, rows and the logo.

internal val HM = DateTimeFormatter.ofPattern("HH:mm")

fun clock(min: Double): String = LocalTime.now().plusSeconds((min * 60).toLong()).format(HM)

internal val soft
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
fun Big(
    text: String,
    icon: Int? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) =
    Button(
        onClick,
        modifier.heightIn(min = 54.dp),
        enabled,
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color),
    ) {
        if (icon != null) {
            Ic(icon, size = 22.dp)
            Spacer(Modifier.width(9.dp))
        }
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    FilledTonalButton(
        onClick,
        modifier.heightIn(min = 54.dp),
        shape = RoundedCornerShape(18.dp),
        colors =
            ButtonDefaults.filledTonalButtonColors(
                MaterialTheme.colorScheme.surfaceVariant,
                MaterialTheme.colorScheme.onSurface,
            ),
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }

/** The app's own icon, for headings. */
@Composable
fun Logo(size: androidx.compose.ui.unit.Dp) =
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(size * .24f))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(Color(0xFF12405F), Color(0xFF071826))
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(R.drawable.ic_launcher_fg),
            null,
            Modifier.requiredSize(size * 1.5f),
        )
    }

@Composable
fun Ic(
    id: Int,
    label: String? = null,
    tint: Color = LocalContentColor.current,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier,
) = Icon(painterResource(id), label, modifier.size(size), tint)

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(24.dp),
    content: @Composable () -> Unit,
) =
    Surface(
        modifier,
        shape,
        color,
        contentColorFor(color).let { if (it == Color.Unspecified) Color.White else it },
        shadowElevation = 8.dp,
        content = content,
    )

@Composable
fun Round(
    icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 54.dp,
    color: Color = MaterialTheme.colorScheme.surface,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) =
    Surface(
        onClick,
        modifier.size(size).semantics {
            contentDescription = label
            role = Role.Button
        },
        shape = CircleShape,
        color = color,
        shadowElevation = 6.dp,
    ) {
        Box(contentAlignment = Alignment.Center) { Ic(icon, null, tint, size * 0.46f) }
    }

@Composable
fun Line(
    icon: Int,
    title: String,
    detail: String = "",
    tint: Color = MaterialTheme.colorScheme.primary,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) =
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).background(tint.copy(alpha = 0.13f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Ic(icon, tint = tint, size = 22.dp)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotEmpty())
                Text(
                    detail,
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        trailing()
    }

fun socColour(p: Int) =
    when {
        p >= 30 -> Teal
        p >= 12 -> Amber
        else -> Red
    }

/** Battery level as a bar with the number on it. */
@Composable
fun BatteryPill(p: Int, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = socColour(p)
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(c.copy(alpha = 0.16f))
            .then(
                if (onClick != null)
                    Modifier.clickable(onClickLabel = "Set battery", onClick = onClick)
                else Modifier
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(24.dp)
                .height(12.dp)
                .border(1.6.dp, c, RoundedCornerShape(4.dp))
                .padding(2.5.dp)
        ) {
            Box(
                Modifier.fillMaxHeight()
                    .fillMaxWidth((p / 100f).coerceIn(0.06f, 1f))
                    .background(c, RoundedCornerShape(1.5.dp))
            )
        }
        Text(
            "$p%",
            Modifier.padding(start = 7.dp),
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
