package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.network.DreamReport
import com.example.network.MemoryItem
import com.example.network.MemoryItems
import com.example.network.MemoryResult
import com.example.network.MemorySnapshot
import com.example.network.MemoryStep
import com.example.network.TabletDoors
import com.example.network.TabletMemoryClient
import com.example.network.TabletPingClient
import com.example.ui.theme.AppUiMode
import com.example.ui.theme.ChivoMonoFontFamily as MonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaMutedText as RiviaSecondaryText
import com.example.ui.theme.RiviaSurface2 as RiviaPanelSurface
import com.example.ui.theme.RiviaTextPrimary
import com.example.viewmodel.RiviaViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Memory suite (Jordan, Dec 3: "Change Layers name to Personality Suite and this new option to Memory suite").
// Its own screen beside the Personality Suite, built the same way: a top bar with the mode badge, then layer cards.
// The Day Log is the first card (Jordan, Dec 4: renamed from "Layer 9"): its switch (tablet id l9, set on the tablet
// through /phone/v1/toggles, like every layer switch) and counts only from GET /phone/v1/memory. Never shows a message. The second card lists the build steps from the spec, so
// it's clear what is live and what comes next (the dream, recall, the memory screen).

internal class MemoryCardState(private val viewModel: RiviaViewModel, private val scope: CoroutineScope) {
  private val client = TabletMemoryClient()
  var snapshot by mutableStateOf<MemorySnapshot?>(null)
  /** M6 (Dec 4): her memories, questions and recent dream reports; null until read or on a problem. */
  var items by mutableStateOf<MemoryItems?>(null)
  var itemsMessage by mutableStateOf<String?>(null)

  fun loadItems() {
    val missing =
      TabletPingClient.routeMissingMessage(
        viewModel.tabletPing.value,
        TabletDoors.Screens.MEMORY_ITEMS,
        TabletMemoryClient.NOT_INSTALLED_MESSAGE,
      )
    if (missing != null) {
      items = null
      itemsMessage = missing
      return
    }
    scope.launch {
      val got = client.getItems(viewModel.keyRepository.getTabletServerUrl(), token())
      items = got
      itemsMessage = if (got == null) "Couldn't read her memories from the tablet." else null
    }
  }

  fun act(sub: String, body: org.json.JSONObject) {
    scope.launch {
      val okay = client.post(viewModel.keyRepository.getTabletServerUrl(), token(), sub, body)
      itemsMessage = if (okay) null else "The tablet didn't save that."
      loadItems()
      load()
    }
  }
  var isLoading by mutableStateOf(false)
  var message by mutableStateOf<String?>(null)

  fun load() {
    val missing =
      TabletPingClient.routeMissingMessage(
        viewModel.tabletPing.value,
        TabletDoors.Screens.MEMORY,
        TabletMemoryClient.NOT_INSTALLED_MESSAGE,
      )
    if (missing != null) {
      message = missing
      return
    }
    if (isLoading) return
    isLoading = true
    scope.launch {
      try {
        when (val res = client.getMemory(viewModel.keyRepository.getTabletServerUrl(), token())) {
          is MemoryResult.Success -> {
            snapshot = res.snapshot
            message = null
          }
          is MemoryResult.Failure -> {
            message = res.message
            if (res.errorCode == "http_401" && token().isNotBlank()) {
              viewModel.signOutGoogleAccount()
              viewModel.showError("Signed out, sign in again")
            }
          }
        }
      } finally {
        isLoading = false
      }
    }
  }

  private suspend fun token() = viewModel.keyRepository.getTabletAppToken()
}

/** The plain words for one count line, e.g. "1 night archived" / "3 nights archived". */
internal fun memoryCountLine(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemorySuiteScreen(viewModel: RiviaViewModel, onNavigateBack: () -> Unit) {
  val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val card = remember { MemoryCardState(viewModel, scope) }
  var layer9Expanded by rememberSaveable { mutableStateOf(true) }
  var dreamExpanded by rememberSaveable { mutableStateOf(true) }
  var stepsExpanded by rememberSaveable { mutableStateOf(true) }
  LayerSwitchesHost(viewModel)
  LaunchedEffect(Unit) {
    card.load()
    card.loadItems()
  }
  var memoriesExpanded by rememberSaveable { mutableStateOf(true) }
  var editing by remember { mutableStateOf<MemoryItem?>(null) }
  var editText by remember { mutableStateOf("") }
  var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

  val modeBadgeText =
    when (appUiMode) {
      AppUiMode.LABS -> "LABS SANDBOX"
      AppUiMode.DEV -> "DEV · RIVIA"
      AppUiMode.RIVIA -> "RIVIA"
    }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "Memory Suite",
              style = MaterialTheme.typography.titleMedium,
              color = RiviaTextPrimary,
              fontWeight = FontWeight.SemiBold,
            )
            Surface(
              shape = RoundedCornerShape(50),
              color = RiviaPanelSurface,
              border = BorderStroke(1.dp, RiviaBorder),
              modifier = Modifier.testTag("memory_mode_badge"),
            ) {
              Text(
                text = modeBadgeText,
                color = RiviaSecondaryText,
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
              )
            }
          }
        },
        navigationIcon = {
          IconButton(onClick = onNavigateBack, modifier = Modifier.testTag("memory_back_button")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to chat", tint = RiviaTextPrimary)
          }
        },
        actions = {
          IconButton(onClick = { card.load(); card.loadItems() }, modifier = Modifier.testTag("memory_refresh_button")) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = RiviaSecondaryText)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
      )
    }
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(innerPadding).background(MaterialTheme.colorScheme.background),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      item {
        MemoryLayerCard(
          title = "Day Log",
          subtitle =
            "Keeps today's chat word for word on the tablet, so she can look things up. Each night the dream will " +
              "sort it into long-term memory and clear it. Never backed up to Drive.",
          tag = "memory_layer_9",
          layer = 9,
          expanded = layer9Expanded,
          onToggleExpanded = { layer9Expanded = !layer9Expanded },
        ) {
          val snap = card.snapshot
          when {
            card.isLoading && snap == null -> TrustHint("Asking the tablet…")
            snap == null && card.message != null -> TrustHint(card.message!!, error = true)
          }
          if (snap != null) {
            if (snap.problem.isNotBlank()) TrustHint(snap.problem.replaceFirstChar { it.uppercase() } + ".", error = true)
            TrustHint(
              if (snap.on) "Logging: your typed messages and her replies are being kept for today."
              else "Not logging. Switch the Day Log on to start keeping today's chat."
            )
            snap.counts?.let { c ->
              TrustHint("• Today's log: " + memoryCountLine(c.todayEvents, "message or reply", "messages and replies"))
              if (c.todayDays > 1) TrustHint("• Holding ${c.todayDays} days (the dream hasn't cleared them yet)")
              TrustHint("• Long-term: " + memoryCountLine(c.memories, "memory", "memories"))
              TrustHint("• Waiting to ask you: " + memoryCountLine(c.openQuestions, "question", "questions"))
              TrustHint("• Safety copies: " + memoryCountLine(c.archives, "night archived", "nights archived"))
            }
            TrustHint(
              "Keeps your raw words ${snap.rawDays} day, plus ${snap.archiveNights} nights of safety copies. " +
                "Dream time: ${snap.dreamAt.ifBlank { "03:30" }} New York."
            )
          }
        }
      }
      item {
        MemoryLayerCard(
          title = "Dream",
          subtitle =
            if (card.snapshot?.savesOn == true)
              "Each night at 03:30 a stronger model reads the day log, saves what she should remember, keeps a " +
                "3-night safety copy of the day and clears it."
            else
              "Each night at 03:30 a stronger model reads the day log and decides what she'd remember. With saving " +
                "(9.4) off it only writes a report of what it would keep and ask, and saves nothing.",
          tag = "memory_dream",
          layer = null,
          expanded = dreamExpanded,
          onToggleExpanded = { dreamExpanded = !dreamExpanded },
        ) {
          // The dream's switches: 9.2 runs it; 9.4 lets it save memories and clear the day (on since Dec 5).
          PieceSwitches("memory_dream_step_9_2")
          PieceSwitches("memory_dream_step_9_4")
          val snap = card.snapshot
          val d = snap?.lastDream
          when {
            snap == null -> TrustHint(if (card.isLoading) "Asking the tablet…" else "Shown once the tablet answers.")
            d == null -> TrustHint("No dream yet. The first one runs at 03:30 once the Day Log has something in it.")
            else -> DreamReportView(d, snap.savesOn)
          }
        }
      }
      item {
        MemoryLayerCard(
          title = "Memories",
          subtitle =
            "What she remembers about you, in her words, and what she wants to ask. Recall (9.3) puts the relevant " +
              "ones in her replies. Forget hides one from her; Delete removes it for good.",
          tag = "memory_items",
          layer = null,
          expanded = memoriesExpanded,
          onToggleExpanded = { memoriesExpanded = !memoriesExpanded },
        ) {
          PieceSwitches("memory_recall_step_9_3")
          // 9.5 (Dec 4): search her memories by meaning with a small model on the tablet, not only by shared words.
          PieceSwitches("memory_recall_step_9_5")
          card.itemsMessage?.let { TrustHint(it, error = true) }
          val it = card.items
          if (it == null && card.itemsMessage == null) TrustHint("Asking the tablet…")
          if (it != null) {
            if (it.memories.isEmpty())
              TrustHint(
                if (card.snapshot?.savesOn == true) "No memories yet. The next dream, at 03:30, saves the first ones."
                else "No memories yet. They start once the dream saves them (9.4)."
              )
            it.memories.forEach { m ->
              MemoryItemRow(
                m,
                onEdit = {
                  editing = m
                  editText = m.text
                },
                onForget = {
                  confirm = ("Forget this? She won't see it anymore." to {
                    card.act(TabletDoors.Settings.MEMORY_ITEM, org.json.JSONObject().put("id", m.id).put("action", "forget"))
                  })
                },
                onDelete = {
                  confirm = ("Delete this for good? It can't be brought back." to {
                    card.act(TabletDoors.Settings.MEMORY_ITEM, org.json.JSONObject().put("id", m.id).put("action", "delete"))
                  })
                },
              )
            }
            if (it.questions.isNotEmpty()) {
              Text("She wants to ask you", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
              it.questions.forEach { q ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                  Text("• ${q.text}", style = MaterialTheme.typography.bodySmall, color = RiviaTextPrimary, modifier = Modifier.weight(1f))
                  TextButton(onClick = {
                    card.act(TabletDoors.Settings.MEMORY_QUESTION, org.json.JSONObject().put("id", q.id).put("action", "drop"))
                  }, modifier = Modifier.testTag("memory_q_drop_${q.id}")) {
                    Text("Drop", color = RiviaSecondaryText)
                  }
                }
              }
            }
            if (it.reports.size > 1) {
              Text("Earlier dreams", style = MaterialTheme.typography.labelMedium, color = RiviaTextPrimary)
              it.reports.drop(1).forEach { r ->
                TrustHint("${r.night} (${r.status}): " + (r.lines.firstOrNull() ?: ""))
              }
            }
          }
        }
      }
      item {
        MemoryLayerCard(
          title = "Build steps",
          subtitle = "What each part does and whether it's on.",
          tag = "memory_steps",
          layer = null,
          expanded = stepsExpanded,
          onToggleExpanded = { stepsExpanded = !stepsExpanded },
        ) {
          val steps = card.snapshot?.steps.orEmpty()
          if (steps.isEmpty()) TrustHint("Shown once the tablet answers.")
          steps.forEach { MemoryStepRow(it) }
        }
      }
    }
  }

  confirm?.let { (words, onYes) ->
    AlertDialog(
      onDismissRequest = { confirm = null },
      title = { Text(words) },
      confirmButton = {
        TextButton(onClick = { onYes(); confirm = null }, modifier = Modifier.testTag("memory_confirm_yes")) { Text("Yes") }
      },
      dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
    )
  }
  editing?.let { m ->
    AlertDialog(
      onDismissRequest = { editing = null },
      title = { Text("Edit memory") },
      text = {
        OutlinedTextField(
          value = editText,
          onValueChange = { if (it.length <= 300) editText = it },
          modifier = Modifier.fillMaxWidth().testTag("memory_edit_field"),
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            if (editText.isNotBlank()) {
              card.act(TabletDoors.Settings.MEMORY_ITEM, org.json.JSONObject().put("id", m.id).put("action", "edit").put("text", editText.trim()))
            }
            editing = null
          },
          modifier = Modifier.testTag("memory_edit_save"),
        ) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun MemoryItemRow(m: MemoryItem, onEdit: () -> Unit, onForget: () -> Unit, onDelete: () -> Unit) {
  Column(modifier = Modifier.fillMaxWidth().testTag("memory_item_${m.id}")) {
    Text(m.text, style = MaterialTheme.typography.bodyMedium, color = RiviaTextPrimary)
    Text(
      m.kind + (if (m.happened.isNotBlank()) " · ${m.happened}" else "") +
        " · sure " + String.format(java.util.Locale.US, "%.2f", m.confidence),
      style = MaterialTheme.typography.bodySmall,
      color = RiviaSecondaryText,
    )
    Row {
      TextButton(onClick = onEdit, modifier = Modifier.testTag("memory_edit_${m.id}")) { Text("Edit", color = RiviaSecondaryText) }
      TextButton(onClick = onForget, modifier = Modifier.testTag("memory_forget_${m.id}")) { Text("Forget", color = RiviaSecondaryText) }
      TextButton(onClick = onDelete, modifier = Modifier.testTag("memory_delete_${m.id}")) { Text("Delete", color = RiviaSecondaryText) }
    }
  }
}

/** A card in the Personality Suite's style: title, the layer's switch, a line of what it does, then its body. */
@Composable
private fun MemoryLayerCard(
  title: String,
  subtitle: String,
  tag: String,
  layer: Int?,
  expanded: Boolean,
  onToggleExpanded: () -> Unit,
  content: @Composable () -> Unit,
) {
  Surface(color = RiviaPanelSurface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().testTag(tag)) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleExpanded).testTag("${tag}_header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = RiviaTextPrimary)
          if (layer != null) LayerSwitchLine(layer)
          Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RiviaSecondaryText)
        }
        IconButton(onClick = onToggleExpanded, modifier = Modifier.testTag("${tag}_toggle")) {
          Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "Collapse $title" else "Expand $title",
            tint = RiviaSecondaryText,
          )
        }
      }
      AnimatedVisibility(visible = expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
      }
    }
  }
}

/** The newest dream report: which night, how it went, its own plain lines, and a few counts. */
@Composable
private fun DreamReportView(d: DreamReport, savesOn: Boolean?) {
  val saved = d.mode == "live"
  val head =
    when (d.status) {
      "ok" -> "Night of ${d.night}: " + if (saved) "what it kept" else "what it would keep"
      "skipped" -> "Night of ${d.night}: skipped"
      else -> "Night of ${d.night}: didn't finish"
    } + (if (d.manual) " (run by hand)" else "")
  Text(head, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = RiviaTextPrimary)
  d.lines.forEach { TrustHint("• $it", error = d.status == "failed") }
  if (d.status == "ok") {
    val cost = d.costUsd?.let { String.format(java.util.Locale.US, ", about \$%.2f", it) } ?: ""
    TrustHint(
      "Read ${memoryCountLine(d.events, "line", "lines")}; " + (if (saved) "kept " else "would keep ") +
        memoryCountLine(d.newMemories, "memory", "memories") + (if (saved) " and will ask " else " and ask ") +
        memoryCountLine(d.questions, "question", "questions") + cost + "."
    )
  }
  TrustHint(
    when (savesOn) {
      true -> "Saving memories (9.4) is on. Good nights so far: ${d.okNights}."
      false -> "Saving memories (9.4) is off, so the dream only reports. Good nights so far: ${d.okNights}."
      null -> "Good nights so far: ${d.okNights}."
    }
  )
}

@Composable
private fun MemoryStepRow(step: MemoryStep) {
  Row(
    modifier = Modifier.fillMaxWidth().testTag("memory_step_${step.id}"),
    verticalAlignment = Alignment.Top,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Surface(shape = RoundedCornerShape(6.dp), color = RiviaPanelSurface, border = BorderStroke(1.dp, RiviaBorder)) {
      Text(
        // Dec 5: LIVE or OFF from whether its switch runs now; a tablet that doesn't say falls back to the build state.
        text =
          when {
            step.on == true -> "LIVE"
            step.on == false -> "OFF"
            step.state == "built" -> "BUILT"
            step.state == "next" -> "NEXT"
            else -> "LATER"
          },
        color = if (step.on == true || (step.on == null && step.state == "built")) RiviaTextPrimary else RiviaSecondaryText,
        fontFamily = MonoFontFamily,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).width(40.dp),
      )
    }
    Column(modifier = Modifier.weight(1f)) {
      Text("${step.id} · ${step.title}", style = MaterialTheme.typography.bodyMedium, color = RiviaTextPrimary)
      if (step.what.isNotBlank()) {
        Text(step.what, style = MaterialTheme.typography.bodySmall, color = RiviaSecondaryText)
      }
    }
  }
}
