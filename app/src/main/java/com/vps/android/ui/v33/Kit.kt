package com.vps.android.ui.v33

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vps.android.core.InstallJob
import com.vps.android.core.SvcStatus
import com.vps.android.ui.theme.VpsColors
import com.vps.android.ui.theme.vpsColors

@Composable
fun V33Card(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = vpsColors()
    Column(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(c.surface)
            .border(1.dp, c.line, RoundedCornerShape(24.dp))
            .padding(padding),
        content = content,
    )
}

@Composable
fun V33Row(
    title: String,
    subtitle: String? = null,
    monoSubtitle: Boolean = false,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = vpsColors()
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightInMin(52.dp)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = c.muted,
                    fontFamily = if (monoSubtitle) FontFamily.Monospace else FontFamily.SansSerif,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

private fun Modifier.heightInMin(min: Dp): Modifier = height(min)

@Composable
fun V33Divider() {
    Spacer(Modifier.height(1.dp).fillMaxWidth().background(vpsColors().line))
}

@Composable
fun V33Pill(text: String, tone: String = "idle", icon: ImageVector? = null) {
    val c = vpsColors()
    val (bg, fg) = when (tone) {
        "ok" -> c.okSoft to c.ok
        "warn" -> c.warnSoft to c.warn
        "bad" -> c.badSoft to c.bad
        "accent" -> c.accentSoft to c.accent2
        else -> c.surface2 to c.muted
    }
    Row(
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = fg)
        Text(text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
fun V33Chip(
    text: String,
    icon: ImageVector? = null,
    selected: Boolean = false,
    tone: String = "neutral",
    onClick: (() -> Unit)? = null,
) {
    val c = vpsColors()
    val bg = when {
        tone == "danger" -> c.badSoft
        selected -> c.accentSoft
        else -> c.surface2
    }
    val fg = when {
        tone == "danger" -> c.bad
        selected -> c.accent2
        else -> c.text
    }
    Row(
        modifier = Modifier.height(36.dp).clip(RoundedCornerShape(12.dp)).background(bg)
            .border(1.dp, if (selected) c.accentLine else c.line, RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = fg)
        Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
fun V33Button(
    text: String,
    primary: Boolean = true,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = vpsColors()
    val bg = when {
        danger -> c.badSoft
        primary -> c.accent
        else -> c.surface2
    }
    val fg = when {
        danger -> c.bad
        primary -> c.accentInk
        else -> c.text
    }
    Box(
        modifier = modifier.height(42.dp).clip(RoundedCornerShape(14.dp)).background(bg)
            .clickable { onClick() }.padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

@Composable
fun V33Switch(on: Boolean, onToggle: () -> Unit) {
    val c = vpsColors()
    val track = if (on) c.accent else c.surface3
    Box(
        modifier = Modifier.size(44.dp, 26.dp).clip(RoundedCornerShape(999.dp))
            .background(track).toggleable(value = on, role = Role.Switch) { onToggle() }
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(20.dp).clip(CircleShape).background(if (on) c.accentInk else c.muted))
    }
}

@Composable
fun V33Dot(tone: String) {
    val c = vpsColors()
    val color = when (tone) {
        "ok" -> c.ok
        "warn" -> c.warn
        "bad" -> c.bad
        "accent" -> c.accent
        else -> c.muted
    }
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
}

@Composable
fun V33InfoDot(onClick: () -> Unit) {
    val c = vpsColors()
    Box(
        modifier = Modifier.size(10.dp).clip(CircleShape)
            .border(0.7.dp, c.line, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text("i", fontSize = 7.sp, fontWeight = FontWeight.Bold, color = c.muted)
    }
}

@Composable
fun statusTone(status: SvcStatus): String = when (status) {
    SvcStatus.RUNNING -> "ok"
    SvcStatus.STARTING -> "accent"
    SvcStatus.ERROR -> "bad"
    SvcStatus.STOPPED -> "idle"
}

@Composable
fun V33Logo(size: Dp = 42.dp) {
    val c = vpsColors()
    Box(
        modifier = Modifier.size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(c.accent),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Bolt,
            contentDescription = null,
            modifier = Modifier.size(size * 0.52f),
            tint = c.accentInk,
        )
    }
}

@Composable
fun V33BackBar(label: String, onBack: () -> Unit) {
    val c = vpsColors()
    Row(
        modifier = Modifier.height(48.dp).clickable { onBack() }.padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("‹", fontSize = 24.sp, color = c.accent, modifier = Modifier.width(24.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = c.muted)
    }
}

@Composable
fun V33Sheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    val c = vpsColors()
    // Sheets are plain overlays (not Dialog), so without this the system back button would
    // leave the whole app instead of closing the sheet.
    BackHandler { onDismiss() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(c.scrim).clickable { onDismiss() })
        Column(
            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(c.surface)
                .border(1.dp, c.line, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Box(
                Modifier.size(38.dp, 4.dp).clip(CircleShape).background(c.surface3)
                    .align(Alignment.CenterHorizontally),
            )
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
fun V33Segmented(items: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val c = vpsColors()
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(c.surface).border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(4.dp),
    ) {
        items.forEachIndexed { i, label ->
            Box(
                modifier = Modifier.weight(1f).height(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (i == selected) c.accentSoft else Color.Unspecified)
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (i == selected) c.accent2 else c.muted,
                )
            }
        }
    }
}

@Composable
fun V33SectionTitle(title: String, trailing: @Composable (() -> Unit)? = null) {
    val c = vpsColors()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.text)
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * Visible install/operation panel shared by every screen that installs something:
 * running state, last log lines and a red error line when something failed.
 */
@Composable
fun V33InstallCard(job: InstallJob?, modifier: Modifier = Modifier, maxLines: Int = 8) {
    if (job == null) return
    val c = vpsColors()
    V33Card(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(job.label, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = c.text)
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        job.running -> "Installing — you can leave this screen, progress continues."
                        job.error != null -> "Failed — details below."
                        job.finishedAt != null -> "Last run finished."
                        else -> "Not run yet."
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = c.muted,
                )
            }
            Spacer(Modifier.width(10.dp))
            V33Pill(
                when {
                    job.running -> "Installing"
                    job.error != null -> "Failed"
                    job.finishedAt != null -> "Done"
                    else -> "Idle"
                },
                when {
                    job.running -> "warn"
                    job.error != null -> "bad"
                    job.finishedAt != null -> "ok"
                    else -> "idle"
                },
            )
        }
        if (job.error != null) {
            Spacer(Modifier.height(10.dp))
            Text(job.error, fontSize = 12.sp, lineHeight = 16.sp, color = c.bad)
        }
        if (job.log.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                job.log.takeLast(maxLines).joinToString("\n"),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = FontFamily.Monospace,
                color = c.muted,
            )
        }
    }
}
