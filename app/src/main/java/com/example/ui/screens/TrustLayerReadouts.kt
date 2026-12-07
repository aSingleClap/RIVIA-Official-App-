package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.example.network.TrustSnapshot
import com.example.ui.theme.RiviaErrorRed as RiviaDestructive
import com.example.ui.theme.RiviaMutedText as RiviaSecondaryText
import com.example.ui.theme.RiviaTextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Step 6.9: the read-outs inside Layer 6's tiles (TrustLayerCard.kt). Read-only text and the off switch;
// the off switch only asks TrustLayerCard to show its "are you sure" box, and never posts anything itself.

internal fun trustTwo(x: Double?): String = if (x == null) "not yet" else String.format(Locale.US, "%.2f", x)

private val TRUST_TIME = SimpleDateFormat("MMM d, h:mm a", Locale.US)

@Composable
internal fun TrustHint(text: String, error: Boolean = false) {
  Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = if (error) RiviaDestructive else RiviaSecondaryText,
  )
}

@Composable
private fun TrustLine(label: String, value: String) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = RiviaSecondaryText, modifier = Modifier.weight(1f))
    Text(value, style = MaterialTheme.typography.bodySmall, color = RiviaTextPrimary)
  }
}

@Composable
internal fun TrustStepReadout(
  shows: String,
  snap: TrustSnapshot,
  onKill: (Boolean) -> Unit,
) {
  when (shows) {
    "days" ->
      if (snap.days.isEmpty()) TrustHint("No judged days yet.")
      else
        snap.days.take(7).forEach { d ->
          TrustLine(d.day, "${d.hits} right, ${d.herMisses} hers wrong" + if (d.quiet) ", quiet day" else "")
        }
    "satisfaction" ->
      TrustLine("Satisfaction", "${trustTwo(snap.satisfaction)} (from ${trustTwo(snap.satisfactionEvidence)} marks)")
    "areas" ->
      if (snap.areas.isEmpty()) TrustHint("Every area is at full confidence.")
      else snap.areas.take(6).forEach { TrustLine(it.words, trustTwo(it.value)) }
    "flags" ->
      if (snap.flags.isEmpty()) TrustHint("Nothing flagged.")
      else snap.flags.forEach { TrustHint(it.say, error = false) }
    "kill" -> {
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
          if (snap.killed) "Off switch is ON: every tool skill asks first" else "Off switch",
          style = MaterialTheme.typography.bodySmall,
          color = if (snap.killed) RiviaDestructive else RiviaTextPrimary,
          modifier = Modifier.weight(1f),
        )
        Switch(checked = snap.killed, onCheckedChange = onKill, modifier = Modifier.testTag("trust_kill_switch"))
      }
      Text("Hard limits", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
      snap.hardLimits.forEach { (_, why) -> TrustHint(why) }
      if (snap.actions.isNotEmpty()) {
        Text("Recent log", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
        snap.actions.take(8).forEach { a ->
          TrustLine("${TRUST_TIME.format(Date(a.at * 1000))}: ${a.what}", a.reason.take(60))
        }
      }
    }
  }
}
