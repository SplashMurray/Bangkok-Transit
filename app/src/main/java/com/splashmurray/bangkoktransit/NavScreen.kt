package com.splashmurray.bangkoktransit

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.splashmurray.bangkoktransit.core.Guide
import com.splashmurray.bangkoktransit.core.RideLeg
import com.splashmurray.bangkoktransit.core.WalkLeg
import java.time.LocalTime

/** The instruction to follow now, large enough to read at arm's length. */
@Composable
fun NavCard(s: Guide.State) = Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), shadowElevation = 6.dp,
    color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
    Row(Modifier.padding(18.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        val l = s.leg
        Icon(if (l is RideLeg) icon(l.route.mode) else s.turn?.let(::turnIcon) ?: turnIcon(com.splashmurray.bangkoktransit.core.Turn.STRAIGHT), null, Modifier.size(44.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(s.headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (s.thai.isNotEmpty()) Text(s.thai, style = MaterialTheme.typography.titleMedium)
            if (l is RideLeg) Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(l.route); Text("  to ${l.pattern.headsignEn}", style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
            if (s.detail.isNotEmpty()) Text(s.detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun NavPanel(s: Guide.State) {
    val c = LocalContext.current
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (s.finished) Text("Journey finished", style = MaterialTheme.typography.titleLarge)
                else {
                    Text("Arrive around ${clock(LocalTime.now(BANGKOK).toSecondOfDay() + s.secondsLeft)}", style = MaterialTheme.typography.titleLarge)
                    Text("About ${mins(s.secondsLeft)} left", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!s.finished) {
                IconButton({ Nav.repeat(c) }, enabled = !Nav.muted && Nav.voice != false) { Icon(Icons.Filled.Replay, "Say that again") }
                IconButton({ Nav.mute(c, !Nav.muted) }, enabled = Nav.voice != false) {
                    Icon(if (Nav.muted || Nav.voice == false) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, if (Nav.muted) "Turn voice on" else "Turn voice off")
                }
            }
        }
        if (Nav.voice == false) Text("This phone has no English voice installed. You can add one in the phone's text-to-speech settings.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!s.finished) {
                // for underground stretches, where the phone can't tell
                FilledTonalButton({ Nav.next(c) }, Modifier.weight(1f)) { Text(when { s.leg is RideLeg -> "I've got off"; (s.leg as? WalkLeg)?.toStop == -1 -> "I'm there"; else -> "I'm at the stop" }) }
            }
            Button({ Nav.stop(c) }, Modifier.weight(1f)) { Text(if (s.finished) "Done" else "End") }
        }
    }
}
