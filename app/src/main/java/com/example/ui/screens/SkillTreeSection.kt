package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.network.SkillRow
import com.example.network.SkillTree
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaMint as RiviaTeal
import com.example.ui.theme.RiviaMutedText as RiviaSecondaryText
import com.example.ui.theme.RiviaTextPrimary
import java.util.Locale

// Skill tree (Layers 5 and 6 redesign, approved Dec 4): Layer 6's card shows every skill's level and, for tools, its
// mode. Jordan steps a tool skill up only when the tablet says it's earned ("Step up" shows then), and down any time.
// Core skills have no modes; their level 2 says what it can open. Shadow: modes are saved and shown, nothing acts yet.

internal fun skillLine(r: SkillRow): String =
  "Level ${r.level} · score ${String.format(Locale.US, "%.2f", r.score)} · ${r.chatDays} chat day" +
    (if (r.chatDays == 1) "" else "s")

@Composable
internal fun SkillTreeSection(tree: SkillTree, onSetMode: (SkillRow, Int) -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.background,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("trust_skill_tree"),
  ) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text("Skill tree", style = MaterialTheme.typography.labelLarge, color = RiviaTextPrimary, fontWeight = FontWeight.SemiBold)
      Text(
        "Each skill levels up from how well she does it. You step tool skills up by hand. Shadow: nothing she does " +
          "changes yet. Satisfaction ${String.format(Locale.US, "%.2f", tree.satisfaction)}.",
        style = MaterialTheme.typography.bodySmall,
        color = RiviaSecondaryText,
      )
      Text("Core skills", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
      for (r in tree.skills.filter { it.core }) {
        Column(modifier = Modifier.fillMaxWidth().testTag("skill_${r.id}")) {
          Text(r.name, style = MaterialTheme.typography.bodyMedium, color = RiviaTextPrimary)
          Text(skillLine(r), style = MaterialTheme.typography.bodySmall, color = RiviaSecondaryText)
          if (r.openReady) TrustHint("Level 2 can open: ${r.opens}")
        }
      }
      val tools = tree.skills.filter { !it.core }
      Text("Tool skills", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
      // Dec 4 (Jordan: "Right now she should have 0 active tools"): the tablet lists only tools switched on for her.
      if (tools.isEmpty()) TrustHint("No tools are switched on for her right now. Each one shows up here when it is.")
      for (r in tools) {
        Row(
          modifier = Modifier.fillMaxWidth().testTag("skill_${r.id}"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(r.name, style = MaterialTheme.typography.bodyMedium, color = RiviaTextPrimary)
            Text(
              skillLine(r) + " · mode ${r.mode}: ${r.modeWords}" + if (r.hardLimit) " (hard limit)" else "",
              style = MaterialTheme.typography.bodySmall,
              color = RiviaSecondaryText,
            )
          }
          r.nextMode?.let { next ->
            TextButton(onClick = { onSetMode(r, next) }, modifier = Modifier.testTag("skill_up_${r.id}")) {
              Text("Step up", color = RiviaTeal)
            }
          }
          if (r.mode > 1) {
            TextButton(onClick = { onSetMode(r, r.mode - 1) }, modifier = Modifier.testTag("skill_down_${r.id}")) {
              Text("Step down", color = RiviaSecondaryText)
            }
          }
        }
      }
      tree.log.forEach { TrustHint("• $it") }
    }
  }
}
