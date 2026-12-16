package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.network.AppTool
import com.example.network.AppsResult
import com.example.network.AppsSnapshot
import com.example.network.PluginRule
import com.example.network.PluginRuleCount
import com.example.network.PluginRules
import com.example.network.RuleSuggestion
import com.example.network.RulesResult
import com.example.network.TabletAppsClient
import com.example.network.TabletDoors
import com.example.network.TabletPingClient
import com.example.network.TabletRulesClient
import com.example.ui.components.StatusShape
import com.example.ui.components.StatusType
import com.example.ui.components.isSystemRemoveAnimationsEnabled
import com.example.ui.theme.AppUiMode
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaErrorRed
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.accentColorForMode
import com.example.viewmodel.RiviaViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// Phone app v98: Rules screen (per-plugin hard/soft rules, Rivia's suggestions, and add/edit controls).

internal class RulesState(
  private val viewModel: RiviaViewModel,
  private val scope: CoroutineScope,
) {
  private val rulesClient = TabletRulesClient()
  private val appsClient = TabletAppsClient()

  var overview by mutableStateOf<List<PluginRuleCount>?>(null)
  var apps by mutableStateOf<AppsSnapshot?>(null)
  var selected by mutableStateOf<String?>(null)
  var detail by mutableStateOf<PluginRules?>(null)
  var isLoading by mutableStateOf(false)
  var errorMessage by mutableStateOf<String?>(null)
  var busyRuleIds by mutableStateOf<Set<Int>>(emptySet())
  var busySuggestionIds by mutableStateOf<Set<Int>>(emptySet())
  var isAdding by mutableStateOf(false)

  fun labelFor(plugin: String): String {
    if (plugin == "rivia") return "Rivia's own tools"
    return apps?.apps?.firstOrNull { it.name == plugin }?.label?.takeIf { it.isNotBlank() } ?: plugin
  }

  fun toolsFor(plugin: String): List<AppTool> =
    apps?.apps?.firstOrNull { it.name == plugin }?.tools.orEmpty()

  fun load() {
    val missing =
      TabletPingClient.routeMissingMessage(
        viewModel.tabletPing.value,
        TabletDoors.Screens.PLUGIN_RULES,
        TabletRulesClient.NOT_INSTALLED_MESSAGE,
      )
    if (missing != null) {
      errorMessage = missing
      return
    }
    if (isLoading) return
    isLoading = true
    scope.launch {
      try {
        fetchAll()
      } finally {
        isLoading = false
      }
    }
  }

  fun open(plugin: String) {
    selected = plugin
    detail = null
    errorMessage = null
    isLoading = true
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        fetchPlugin(url, token, plugin)
      } finally {
        isLoading = false
      }
    }
  }

  fun back() {
    selected = null
    detail = null
    if (overview != null) errorMessage = null
  }

  fun setActive(plugin: String, rule: PluginRule, on: Boolean) {
    if (rule.id in busyRuleIds) return
    busyRuleIds = busyRuleIds + rule.id
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = rulesClient.setActive(url, token, plugin, rule.id, on)) {
          is RulesResult.Success -> refreshPluginAndOverview(url, token, plugin)
          is RulesResult.Failure -> handleMutationError(res, token)
        }
      } finally {
        busyRuleIds = busyRuleIds - rule.id
      }
    }
  }

  fun editText(plugin: String, rule: PluginRule, text: String, onSaved: () -> Unit) {
    if (rule.id in busyRuleIds) return
    busyRuleIds = busyRuleIds + rule.id
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = rulesClient.editText(url, token, plugin, rule.id, text)) {
          is RulesResult.Success -> {
            onSaved()
            refreshPluginAndOverview(url, token, plugin)
          }
          is RulesResult.Failure -> handleMutationError(res, token)
        }
      } finally {
        busyRuleIds = busyRuleIds - rule.id
      }
    }
  }

  fun deleteRule(plugin: String, rule: PluginRule, onDeleted: () -> Unit) {
    if (rule.id in busyRuleIds) return
    busyRuleIds = busyRuleIds + rule.id
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = rulesClient.delete(url, token, plugin, rule.id)) {
          is RulesResult.Success -> {
            onDeleted()
            refreshPluginAndOverview(url, token, plugin)
          }
          is RulesResult.Failure -> handleMutationError(res, token)
        }
      } finally {
        busyRuleIds = busyRuleIds - rule.id
      }
    }
  }

  fun decideSuggestion(plugin: String, suggestion: RuleSuggestion, accept: Boolean) {
    if (suggestion.id in busySuggestionIds) return
    busySuggestionIds = busySuggestionIds + suggestion.id
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = rulesClient.decide(url, token, plugin, suggestion.id, accept)) {
          is RulesResult.Success -> refreshPluginAndOverview(url, token, plugin)
          is RulesResult.Failure -> handleMutationError(res, token)
        }
      } finally {
        busySuggestionIds = busySuggestionIds - suggestion.id
      }
    }
  }

  fun addRule(
    plugin: String,
    isHard: Boolean,
    text: String,
    check: JSONObject?,
    onSuccess: () -> Unit,
    onFailure: (String) -> Unit,
  ) {
    if (isAdding) return
    isAdding = true
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        val res =
          if (isHard) {
            if (check == null) {
              onFailure("Fill in the check details first.")
              return@launch
            }
            rulesClient.addHard(url, token, plugin, text, check)
          } else {
            rulesClient.addSoft(url, token, plugin, text)
          }
        when (res) {
          is RulesResult.Success -> {
            onSuccess()
            refreshPluginAndOverview(url, token, plugin)
          }
          is RulesResult.Failure -> {
            if (res.errorCode == "http_401" && token.isNotBlank()) {
              viewModel.signOutGoogleAccount()
              onFailure("Signed out, sign in again")
            } else {
              onFailure(res.message)
            }
          }
        }
      } finally {
        isAdding = false
      }
    }
  }

  private suspend fun fetchAll() {
    val url = viewModel.keyRepository.getTabletServerUrl()
    val token = viewModel.keyRepository.getTabletAppToken()
    when (val res = rulesClient.getOverview(url, token)) {
      is RulesResult.Success -> {
        overview = res.value
        errorMessage = null
      }
      is RulesResult.Failure -> {
        errorMessage = res.message
        handleAuthFailure(res, token)
      }
    }
    // Used only for labels and tool lists; if this read fails, keep going with plain names.
    when (val appsRes = appsClient.getApps(url, token)) {
      is AppsResult.Success -> {
        apps = appsRes.snapshot
        viewModel.updateAppsLabels(appsRes.snapshot.apps)
      }
      is AppsResult.Failure -> Unit
    }
    val currentPlugin = selected
    if (currentPlugin != null) {
      fetchPlugin(url, token, currentPlugin)
    }
  }

  private suspend fun fetchPlugin(url: String, token: String, plugin: String) {
    when (val res = rulesClient.getPlugin(url, token, plugin)) {
      is RulesResult.Success -> {
        if (selected == plugin) {
          detail = res.value
          errorMessage = null
        }
      }
      is RulesResult.Failure -> {
        if (selected == plugin) {
          errorMessage = res.message
          handleAuthFailure(res, token)
        }
      }
    }
  }

  private suspend fun refreshPluginAndOverview(url: String, token: String, plugin: String) {
    fetchPlugin(url, token, plugin)
    when (val res = rulesClient.getOverview(url, token)) {
      is RulesResult.Success -> overview = res.value
      is RulesResult.Failure -> handleAuthFailure(res, token)
    }
  }

  private fun handleMutationError(res: RulesResult.Failure, token: String) {
    if (res.errorCode == "http_401" && token.isNotBlank()) {
      viewModel.signOutGoogleAccount()
      viewModel.showError("Signed out, sign in again")
    } else {
      viewModel.showError(res.message)
    }
  }

  private fun handleAuthFailure(res: RulesResult.Failure, token: String) {
    if (res.errorCode == "http_401" && token.isNotBlank()) {
      viewModel.signOutGoogleAccount()
      viewModel.showError("Signed out, sign in again")
    }
  }
}

private data class HardCheckKindOption(
  val type: String,
  val label: String,
)

private val TIME_24H_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

private fun hardCheckKindsFor(plugin: String): List<HardCheckKindOption> = buildList {
  add(HardCheckKindOption("forbid_tool", "Never use a tool"))
  add(HardCheckKindOption("quiet_hours", "Quiet hours"))
  add(HardCheckKindOption("max_per_day", "At most N times a day"))
  if (plugin != "rivia") {
    add(HardCheckKindOption("needs_confirm", "Ask me first"))
  }
  add(HardCheckKindOption("forbid_arg", "Block a value"))
  add(HardCheckKindOption("only_when_asked", "Only when I ask"))
}

private fun buildHardCheck(
  kindType: String?,
  singleTool: String,
  quietTools: List<String>,
  quietStart: String,
  quietEnd: String,
  maxPerDayText: String,
  forbidArgName: String,
  forbidArgMode: String,
  forbidArgValuesText: String,
): JSONObject? {
  val tool = singleTool.trim()
  return when (kindType) {
    "forbid_tool" -> {
      if (tool.isEmpty()) null
      else JSONObject().put("type", "forbid_tool").put("tool", tool)
    }
    "quiet_hours" -> {
      val start = quietStart.trim()
      val end = quietEnd.trim()
      val tools = quietTools.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
      if (tools.isEmpty() || !TIME_24H_REGEX.matches(start) || !TIME_24H_REGEX.matches(end) || start == end) {
        null
      } else {
        JSONObject()
          .put("type", "quiet_hours")
          .put("start", start)
          .put("end", end)
          .put("tools", JSONArray(tools))
      }
    }
    "max_per_day" -> {
      val n = maxPerDayText.trim().toIntOrNull()
      if (tool.isEmpty() || n == null || n !in 1..1000) null
      else JSONObject().put("type", "max_per_day").put("tool", tool).put("n", n)
    }
    "needs_confirm" -> {
      if (tool.isEmpty()) null
      else JSONObject().put("type", "needs_confirm").put("tool", tool)
    }
    "forbid_arg" -> {
      val arg = forbidArgName.trim()
      val values = forbidArgValuesText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
      val key = if (forbidArgMode == "contains") "contains" else "equals"
      if (tool.isEmpty() || arg.length !in 1..64 || values.size !in 1..50 || values.any { it.length !in 1..200 }) {
        null
      } else {
        JSONObject()
          .put("type", "forbid_arg")
          .put("tool", tool)
          .put("arg", arg)
          .put(key, JSONArray(values))
      }
    }
    "only_when_asked" -> {
      if (tool.isEmpty()) null
      else JSONObject().put("type", "only_when_asked").put("tool", tool)
    }
    else -> null
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
  viewModel: RiviaViewModel,
  onNavigateBack: () -> Unit,
) {
  val context = LocalContext.current
  val removeAnimations = remember(context) { isSystemRemoveAnimationsEnabled(context) }
  val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
  val accent = accentColorForMode(appUiMode)
  val scope = rememberCoroutineScope()
  val state = remember { RulesState(viewModel, scope) }
  val statusBanner by viewModel.statusBannerMessage.collectAsStateWithLifecycle()
  val isErrorBanner by viewModel.isErrorBanner.collectAsStateWithLifecycle()

  var ruleToEdit by remember { mutableStateOf<PluginRule?>(null) }
  var editDraft by remember { mutableStateOf("") }
  var ruleToDelete by remember { mutableStateOf<PluginRule?>(null) }
  var showAddSheet by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    state.load()
  }

  val selectedPlugin = state.selected
  BackHandler(enabled = selectedPlugin != null) {
    state.back()
  }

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
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "Rules",
              style = MaterialTheme.typography.titleMedium,
              color = RiviaTextPrimary,
              fontWeight = FontWeight.SemiBold,
            )
            Surface(
              shape = RoundedCornerShape(50),
              color = RiviaSurface2,
              border = BorderStroke(1.dp, RiviaBorder),
              modifier = Modifier.testTag("rules_mode_badge"),
            ) {
              Text(
                text = modeBadgeText,
                color = RiviaTextSecondary,
                fontFamily = ChivoMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
              )
            }
          }
        },
        navigationIcon = {
          IconButton(
            onClick = {
              if (state.selected != null) state.back() else onNavigateBack()
            },
            modifier = Modifier.testTag("rules_back_button"),
          ) {
            Icon(
              Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = if (selectedPlugin != null) "Back to plugins list" else "Back to plugins",
              tint = RiviaTextPrimary,
            )
          }
        },
        actions = {
          IconButton(
            onClick = { state.load() },
            modifier = Modifier.testTag("rules_refresh_button"),
          ) {
            Icon(
              Icons.Default.Refresh,
              contentDescription = "Refresh",
              tint = RiviaTextSecondary,
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
      )
    },
  ) { innerPadding ->
    LazyColumn(
      modifier =
        Modifier.fillMaxSize()
          .padding(innerPadding)
          .background(MaterialTheme.colorScheme.background),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      if (!statusBanner.isNullOrBlank()) {
        item(key = "rules_status_banner") {
          Surface(
            color = RiviaSurface1,
            border = BorderStroke(1.dp, RiviaBorder),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
              ) {
                StatusShape(
                  status = if (isErrorBanner) StatusType.ERROR else StatusType.OK,
                  size = 10.dp,
                )
                Text(
                  text = statusBanner!!,
                  style = MaterialTheme.typography.bodySmall,
                  color = if (isErrorBanner) RiviaErrorRed else RiviaTextPrimary,
                )
              }
              TextButton(onClick = viewModel::clearStatusBanner) {
                Text("Dismiss", color = RiviaTextSecondary, fontSize = 12.sp)
              }
            }
          }
        }
      }

      if (selectedPlugin == null) {
        item(key = "rules_intro") {
          Text(
            text =
              "Hard rules are checked by the tablet before a tool runs and can stop it. " +
                "Soft rules are reminders Rivia reads when she plans.",
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        }

        val list = state.overview
        when {
          state.isLoading && list == null -> {
            item(key = "rules_loading") {
              RulesLoadingRow(accent = accent, removeAnimations = removeAnimations)
            }
          }
          list == null && state.errorMessage != null -> {
            item(key = "rules_error") {
              RulesErrorCard(message = state.errorMessage!!, onRetry = { state.load() })
            }
          }
          list != null -> {
            if (state.errorMessage != null) {
              item(key = "rules_inline_error") {
                RulesInlineErrorRow(message = state.errorMessage!!, onRetry = { state.load() })
              }
            }
            if (list.isEmpty()) {
              item(key = "rules_empty") {
                Surface(
                  color = RiviaSurface2,
                  shape = RoundedCornerShape(14.dp),
                  border = BorderStroke(1.dp, RiviaBorder),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Text(
                    text = "No plugins with rules yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = RiviaTextSecondary,
                    modifier = Modifier.padding(16.dp),
                  )
                }
              }
            } else {
              items(items = list, key = { it.plugin }) { item ->
                PluginRuleCountCard(
                  item = item,
                  label = state.labelFor(item.plugin),
                  onClick = { state.open(item.plugin) },
                )
              }
            }
          }
        }
      } else {
        item(key = "rules_plugin_header") {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = state.labelFor(selectedPlugin),
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
              modifier = Modifier.weight(1f),
            )
            Button(
              onClick = { showAddSheet = true },
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = accent,
                  contentColor = RiviaOnAccent,
                ),
              shape = RoundedCornerShape(10.dp),
              contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
              modifier = Modifier.testTag("rule_add_$selectedPlugin"),
            ) {
              Text(
                text = "Add rule",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
              )
            }
          }
        }

        val detail = state.detail
        when {
          state.isLoading && detail == null -> {
            item(key = "rules_detail_loading") {
              RulesLoadingRow(accent = accent, removeAnimations = removeAnimations)
            }
          }
          detail == null && state.errorMessage != null -> {
            item(key = "rules_detail_error") {
              RulesErrorCard(message = state.errorMessage!!, onRetry = { state.open(selectedPlugin) })
            }
          }
          detail != null -> {
            if (state.errorMessage != null) {
              item(key = "rules_detail_inline_error") {
                RulesInlineErrorRow(message = state.errorMessage!!, onRetry = { state.load() })
              }
            }

            val hardRules = detail.rules.filter { it.kind == "hard" }
            val softRules = detail.rules.filter { it.kind != "hard" }

            if (detail.suggestions.isNotEmpty()) {
              item(key = "rules_section_suggestions") {
                Text(
                  text = "Waiting for you",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = RiviaTextSecondary,
                )
              }
              items(items = detail.suggestions, key = { "suggestion_${it.id}" }) { suggestion ->
                SuggestionCard(
                  plugin = selectedPlugin,
                  suggestion = suggestion,
                  accent = accent,
                  busy = suggestion.id in state.busySuggestionIds,
                  onAccept = { state.decideSuggestion(selectedPlugin, suggestion, accept = true) },
                  onDecline = { state.decideSuggestion(selectedPlugin, suggestion, accept = false) },
                )
              }
            }

            if (hardRules.isNotEmpty()) {
              item(key = "rules_section_hard") {
                Text(
                  text = "Hard rules",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = RiviaTextSecondary,
                )
              }
              items(items = hardRules, key = { "rule_${it.id}" }) { rule ->
                RuleItemCard(
                  plugin = selectedPlugin,
                  rule = rule,
                  showCheckLine = true,
                  busy = rule.id in state.busyRuleIds,
                  onToggleActive = { on -> state.setActive(selectedPlugin, rule, on) },
                  onEditClick = {
                    ruleToEdit = rule
                    editDraft = rule.text
                  },
                  onDeleteClick = { ruleToDelete = rule },
                )
              }
            }

            if (softRules.isNotEmpty()) {
              item(key = "rules_section_soft") {
                Text(
                  text = "Soft rules",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = RiviaTextSecondary,
                )
              }
              items(items = softRules, key = { "rule_${it.id}" }) { rule ->
                RuleItemCard(
                  plugin = selectedPlugin,
                  rule = rule,
                  showCheckLine = false,
                  busy = rule.id in state.busyRuleIds,
                  onToggleActive = { on -> state.setActive(selectedPlugin, rule, on) },
                  onEditClick = {
                    ruleToEdit = rule
                    editDraft = rule.text
                  },
                  onDeleteClick = { ruleToDelete = rule },
                )
              }
            }

            if (detail.rules.isEmpty() && detail.suggestions.isEmpty()) {
              item(key = "rules_detail_empty") {
                Surface(
                  color = RiviaSurface2,
                  shape = RoundedCornerShape(14.dp),
                  border = BorderStroke(1.dp, RiviaBorder),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Text(
                    text = "No rules for this plugin yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = RiviaTextSecondary,
                    modifier = Modifier.padding(16.dp),
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  // Pass 6: Edit words dialog
  val editing = ruleToEdit
  if (editing != null && selectedPlugin != null) {
    val trimmed = editDraft.trim()
    val busy = editing.id in state.busyRuleIds
    AlertDialog(
      onDismissRequest = { if (!busy) ruleToEdit = null },
      containerColor = RiviaSurface2,
      title = {
        Text(
          text = "Change words",
          color = RiviaTextPrimary,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
        )
      },
      text = {
        OutlinedTextField(
          value = editDraft,
          onValueChange = { editDraft = it },
          label = { Text("The rule in your words") },
          supportingText = { Text("${trimmed.length}/300") },
          modifier = Modifier.fillMaxWidth(),
          enabled = !busy,
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            state.editText(selectedPlugin, editing, trimmed) {
              ruleToEdit = null
            }
          },
          enabled = !busy && trimmed.length in 1..300,
        ) {
          Text("Save", color = if (!busy && trimmed.length in 1..300) accent else RiviaTextTertiary)
        }
      },
      dismissButton = {
        TextButton(onClick = { ruleToEdit = null }, enabled = !busy) {
          Text("Cancel", color = RiviaTextSecondary)
        }
      },
    )
  }

  // Pass 6: Delete confirmation dialog
  val deleting = ruleToDelete
  if (deleting != null && selectedPlugin != null) {
    val busy = deleting.id in state.busyRuleIds
    AlertDialog(
      onDismissRequest = { if (!busy) ruleToDelete = null },
      containerColor = RiviaSurface2,
      title = {
        Text(
          text = "Delete this rule?",
          color = RiviaTextPrimary,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
        )
      },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            text = deleting.text,
            style = MaterialTheme.typography.bodyMedium,
            color = RiviaTextPrimary,
          )
          Text(
            text = "To pause it instead, use its switch.",
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            state.deleteRule(selectedPlugin, deleting) {
              ruleToDelete = null
            }
          },
          enabled = !busy,
        ) {
          Text("Delete", color = RiviaErrorRed)
        }
      },
      dismissButton = {
        TextButton(onClick = { ruleToDelete = null }, enabled = !busy) {
          Text("Cancel", color = RiviaTextSecondary)
        }
      },
    )
  }

  // Pass 7: Add rule sheet
  if (showAddSheet && selectedPlugin != null) {
    AddRuleBottomSheet(
      plugin = selectedPlugin,
      pluginLabel = state.labelFor(selectedPlugin),
      tools = state.toolsFor(selectedPlugin),
      accent = accent,
      isSaving = state.isAdding,
      onDismiss = { if (!state.isAdding) showAddSheet = false },
      onSave = { isHard, text, check, onError ->
        state.addRule(
          plugin = selectedPlugin,
          isHard = isHard,
          text = text,
          check = check,
          onSuccess = { showAddSheet = false },
          onFailure = onError,
        )
      },
    )
  }
}

@Composable
private fun RulesLoadingRow(
  accent: Color,
  removeAnimations: Boolean,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (!removeAnimations) {
        CircularProgressIndicator(
          modifier = Modifier.size(18.dp),
          strokeWidth = 2.dp,
          color = accent,
        )
      }
      Text(
        text = "Asking the tablet…",
        style = MaterialTheme.typography.bodyMedium,
        color = RiviaTextSecondary,
      )
    }
  }
}

@Composable
private fun RulesErrorCard(
  message: String,
  onRetry: () -> Unit,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = RiviaErrorRed,
      )
      OutlinedButton(
        onClick = onRetry,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, RiviaBorder),
        colors =
          ButtonDefaults.outlinedButtonColors(
            containerColor = RiviaSurface1,
            contentColor = RiviaTextPrimary,
          ),
        modifier = Modifier.testTag("rules_retry_button"),
      ) {
        Text("Retry", fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
private fun RulesInlineErrorRow(
  message: String,
  onRetry: () -> Unit,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = RiviaErrorRed,
        modifier = Modifier.weight(1f),
      )
      TextButton(
        onClick = onRetry,
        modifier = Modifier.testTag("rules_retry_button"),
      ) {
        Text("Retry", color = RiviaTextPrimary, fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
private fun PluginRuleCountCard(
  item: PluginRuleCount,
  label: String,
  onClick: () -> Unit,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("rules_plugin_${item.plugin}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = RiviaTextPrimary,
      )
      Text(
        text = "${item.hard} hard · ${item.soft} soft",
        style = MaterialTheme.typography.bodySmall,
        color = RiviaTextSecondary,
      )
      if (item.pending > 0) {
        val noun = if (item.pending == 1) "suggestion" else "suggestions"
        Text(
          text = "${item.pending} $noun from Rivia waiting for you",
          style = MaterialTheme.typography.labelSmall,
          color = RiviaTextPrimary,
        )
      }
    }
  }
}

@Composable
private fun SuggestionCard(
  plugin: String,
  suggestion: RuleSuggestion,
  accent: Color,
  busy: Boolean,
  onAccept: () -> Unit,
  onDecline: () -> Unit,
) {
  val kindLabel = if (suggestion.kind == "hard") "Hard" else "Soft"
  val checkWords = TabletRulesClient.checkInWords(suggestion.check)
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("suggestion_${plugin}_${suggestion.id}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = kindLabel,
        style = MaterialTheme.typography.labelSmall,
        fontFamily = ChivoMonoFontFamily,
        color = RiviaTextTertiary,
      )
      Text(
        text = suggestion.text,
        style = MaterialTheme.typography.bodyMedium,
        color = RiviaTextPrimary,
      )
      if (checkWords.isNotBlank()) {
        Text(
          text = checkWords,
          style = MaterialTheme.typography.labelSmall,
          color = RiviaTextSecondary,
        )
      }
      if (suggestion.why.isNotBlank()) {
        Text(
          text = "Why: ${suggestion.why}",
          style = MaterialTheme.typography.bodySmall,
          color = RiviaTextSecondary,
        )
      }
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 4.dp),
      ) {
        Button(
          onClick = onAccept,
          enabled = !busy,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = accent,
              contentColor = RiviaOnAccent,
            ),
          shape = RoundedCornerShape(10.dp),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
          modifier = Modifier.testTag("suggestion_accept_${plugin}_${suggestion.id}"),
        ) {
          Text("Accept", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        OutlinedButton(
          onClick = onDecline,
          enabled = !busy,
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          colors =
            ButtonDefaults.outlinedButtonColors(
              containerColor = RiviaSurface1,
              contentColor = RiviaTextPrimary,
            ),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
          modifier = Modifier.testTag("suggestion_decline_${plugin}_${suggestion.id}"),
        ) {
          Text("Decline", fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
      }
    }
  }
}

@Composable
private fun RuleItemCard(
  plugin: String,
  rule: PluginRule,
  showCheckLine: Boolean,
  busy: Boolean,
  onToggleActive: (Boolean) -> Unit,
  onEditClick: () -> Unit,
  onDeleteClick: () -> Unit,
) {
  val checkWords = if (showCheckLine) TabletRulesClient.checkInWords(rule.check) else ""
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("rule_${plugin}_${rule.id}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = rule.text,
            style = MaterialTheme.typography.bodyMedium,
            color = RiviaTextPrimary,
          )
          if (checkWords.isNotBlank()) {
            Text(
              text = checkWords,
              style = MaterialTheme.typography.labelSmall,
              color = RiviaTextSecondary,
            )
          }
          val metaParts = buildList {
            if (!rule.active) add("Off")
            if (rule.source == "suggestion") add("Suggested by Rivia")
          }
          if (metaParts.isNotEmpty()) {
            Text(
              text = metaParts.joinToString(" · "),
              style = MaterialTheme.typography.labelSmall,
              color = RiviaTextTertiary,
            )
          }
        }
        Switch(
          checked = rule.active,
          onCheckedChange = onToggleActive,
          enabled = !busy,
          modifier = Modifier.testTag("rule_switch_${plugin}_${rule.id}"),
        )
      }

      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TextButton(
          onClick = onEditClick,
          enabled = !busy,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
          modifier = Modifier.testTag("rule_edit_${plugin}_${rule.id}"),
        ) {
          Text("Change words", fontSize = 12.sp, color = RiviaTextSecondary)
        }
        TextButton(
          onClick = onDeleteClick,
          enabled = !busy,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
          modifier = Modifier.testTag("rule_delete_${plugin}_${rule.id}"),
        ) {
          Text("Delete", fontSize = 12.sp, color = RiviaErrorRed)
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRuleBottomSheet(
  plugin: String,
  pluginLabel: String,
  tools: List<AppTool>,
  accent: Color,
  isSaving: Boolean,
  onDismiss: () -> Unit,
  onSave: (isHard: Boolean, text: String, check: JSONObject?, onError: (String) -> Unit) -> Unit,
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var isHard by remember { mutableStateOf(false) }
  var words by remember { mutableStateOf("") }
  var selectedKind by remember { mutableStateOf<String?>(null) }
  var singleTool by remember { mutableStateOf("") }
  var quietToolsSelected by remember { mutableStateOf<Set<String>>(emptySet()) }
  var quietToolsManual by remember { mutableStateOf("") }
  var quietStart by remember { mutableStateOf("") }
  var quietEnd by remember { mutableStateOf("") }
  var maxPerDayText by remember { mutableStateOf("") }
  var forbidArgName by remember { mutableStateOf("") }
  var forbidArgMode by remember { mutableStateOf("equals") }
  var forbidArgValues by remember { mutableStateOf("") }
  var sheetError by remember { mutableStateOf<String?>(null) }

  val useManualToolInput = plugin == "rivia" || tools.isEmpty()
  val quietToolsList =
    if (useManualToolInput) {
      quietToolsManual.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    } else {
      tools.map { it.name }.filter { it in quietToolsSelected }
    }

  val builtCheck =
    if (isHard) {
      buildHardCheck(
        kindType = selectedKind,
        singleTool = singleTool,
        quietTools = quietToolsList,
        quietStart = quietStart,
        quietEnd = quietEnd,
        maxPerDayText = maxPerDayText,
        forbidArgName = forbidArgName,
        forbidArgMode = forbidArgMode,
        forbidArgValuesText = forbidArgValues,
      )
    } else {
      null
    }
  val preview = if (builtCheck != null) TabletRulesClient.checkInWords(builtCheck) else ""
  val wordsTrimmed = words.trim()
  val effectiveWords =
    if (isHard) wordsTrimmed.ifEmpty { preview }
    else wordsTrimmed
  val canSave =
    !isSaving &&
      wordsTrimmed.length <= 300 &&
      effectiveWords.length in 1..300 &&
      (!isHard || builtCheck != null)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = RiviaSurface1,
    contentColor = RiviaTextPrimary,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .fillMaxHeight(0.92f)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text(
        text = "Add rule · $pluginLabel",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = RiviaTextPrimary,
      )

      // Soft vs Hard choice
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        RuleTypeOptionRow(
          label = "Soft (a reminder she reads)",
          selected = !isHard,
          enabled = !isSaving,
          onClick = {
            isHard = false
            sheetError = null
          },
        )
        RuleTypeOptionRow(
          label = "Hard (the tablet checks it)",
          selected = isHard,
          enabled = !isSaving,
          onClick = {
            isHard = true
            sheetError = null
          },
        )
      }

      // Words input
      OutlinedTextField(
        value = words,
        onValueChange = {
          words = it
          sheetError = null
        },
        label = { Text("The rule in your words") },
        supportingText = {
          Text(
            if (isHard) "${wordsTrimmed.length}/300 · Leave blank to use the preview below."
            else "${wordsTrimmed.length}/300"
          )
        },
        enabled = !isSaving,
        modifier = Modifier.fillMaxWidth(),
      )

      if (isHard) {
        HorizontalDivider(color = RiviaBorder, thickness = 1.dp)
        Text(
          text = "What the tablet checks",
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = RiviaTextSecondary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          hardCheckKindsFor(plugin).forEach { opt ->
            val picked = selectedKind == opt.type
            Surface(
              color = if (picked) RiviaSurface2 else Color.Transparent,
              shape = RoundedCornerShape(10.dp),
              border = BorderStroke(1.dp, if (picked) accent else RiviaBorder),
              modifier =
                Modifier.fillMaxWidth()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable(enabled = !isSaving) {
                    if (selectedKind != opt.type) {
                      selectedKind = opt.type
                      singleTool = ""
                      quietToolsSelected = emptySet()
                      quietToolsManual = ""
                      sheetError = null
                    }
                  }
                  .testTag("rule_add_kind_${opt.type}"),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                RadioButton(
                  selected = picked,
                  onClick = null,
                  enabled = !isSaving,
                )
                Text(
                  text = opt.label,
                  style = MaterialTheme.typography.bodyMedium,
                  color = RiviaTextPrimary,
                )
              }
            }
          }
        }

        when (selectedKind) {
          "forbid_tool", "only_when_asked" -> {
            SingleToolPicker(
              useManualInput = useManualToolInput,
              tools = tools,
              selectedTool = singleTool,
              enabled = !isSaving,
              onSelect = {
                singleTool = it
                sheetError = null
              },
            )
          }
          "needs_confirm" -> {
            val actingTools = tools.filter { it.kind.trim().equals("acts", ignoreCase = true) }
            if (actingTools.isEmpty()) {
              Text(
                text = "This plugin has no acting tools.",
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextSecondary,
              )
            } else {
              SingleToolPicker(
                useManualInput = false,
                tools = actingTools,
                selectedTool = singleTool,
                enabled = !isSaving,
                onSelect = {
                  singleTool = it
                  sheetError = null
                },
              )
            }
          }
          "quiet_hours" -> {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              OutlinedTextField(
                value = quietStart,
                onValueChange = {
                  quietStart = it
                  sheetError = null
                },
                label = { Text("Start (HH:MM)") },
                placeholder = { Text("22:00") },
                singleLine = true,
                enabled = !isSaving,
                modifier = Modifier.weight(1f),
              )
              OutlinedTextField(
                value = quietEnd,
                onValueChange = {
                  quietEnd = it
                  sheetError = null
                },
                label = { Text("End (HH:MM)") },
                placeholder = { Text("07:00") },
                singleLine = true,
                enabled = !isSaving,
                modifier = Modifier.weight(1f),
              )
            }
            Text(
              text = "24-hour time (New York). Start and end must be different.",
              style = MaterialTheme.typography.labelSmall,
              color = RiviaTextSecondary,
            )
            if (useManualToolInput) {
              OutlinedTextField(
                value = quietToolsManual,
                onValueChange = {
                  quietToolsManual = it
                  sheetError = null
                },
                label = { Text("Tool name, exactly as the tablet lists it") },
                supportingText = { Text("Separate multiple tool names with commas.") },
                enabled = !isSaving,
                modifier = Modifier.fillMaxWidth(),
              )
            } else {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                  text = "Tools",
                  style = MaterialTheme.typography.labelMedium,
                  color = RiviaTextSecondary,
                )
                tools.forEach { tool ->
                  val checked = tool.name in quietToolsSelected
                  Surface(
                    color = RiviaSurface2,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, RiviaBorder),
                    modifier =
                      Modifier.fillMaxWidth().clickable(enabled = !isSaving) {
                        quietToolsSelected =
                          if (checked) quietToolsSelected - tool.name
                          else quietToolsSelected + tool.name
                        sheetError = null
                      },
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      Checkbox(
                        checked = checked,
                        onCheckedChange = null,
                        enabled = !isSaving,
                      )
                      Column(modifier = Modifier.weight(1f)) {
                        Text(
                          text = tool.summary.ifBlank { tool.name },
                          style = MaterialTheme.typography.bodySmall,
                          color = RiviaTextPrimary,
                        )
                        Text(
                          text = tool.name,
                          style = MaterialTheme.typography.labelSmall,
                          fontFamily = ChivoMonoFontFamily,
                          color = RiviaTextTertiary,
                        )
                      }
                    }
                  }
                }
              }
            }
          }
          "max_per_day" -> {
            SingleToolPicker(
              useManualInput = useManualToolInput,
              tools = tools,
              selectedTool = singleTool,
              enabled = !isSaving,
              onSelect = {
                singleTool = it
                sheetError = null
              },
            )
            OutlinedTextField(
              value = maxPerDayText,
              onValueChange = {
                maxPerDayText = it
                sheetError = null
              },
              label = { Text("Times per day (1 to 1000)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              enabled = !isSaving,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          "forbid_arg" -> {
            SingleToolPicker(
              useManualInput = useManualToolInput,
              tools = tools,
              selectedTool = singleTool,
              enabled = !isSaving,
              onSelect = {
                singleTool = it
                sheetError = null
              },
            )
            OutlinedTextField(
              value = forbidArgName,
              onValueChange = {
                forbidArgName = it
                sheetError = null
              },
              label = { Text("Setting name") },
              supportingText = { Text("1 to 64 characters") },
              singleLine = true,
              enabled = !isSaving,
              modifier = Modifier.fillMaxWidth(),
            )
            Surface(
              color = RiviaSurface2,
              shape = RoundedCornerShape(10.dp),
              border = BorderStroke(1.dp, RiviaBorder),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth().padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
              ) {
                listOf("equals" to "is exactly", "contains" to "contains").forEach { (value, label) ->
                  val picked = forbidArgMode == value
                  Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                      Modifier.weight(1f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (picked) accent else Color.Transparent)
                        .clickable(enabled = !isSaving) {
                          forbidArgMode = value
                          sheetError = null
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                  ) {
                    Text(
                      text = label,
                      fontSize = 12.sp,
                      fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Medium,
                      color = if (picked) RiviaOnAccent else RiviaTextSecondary,
                      textAlign = TextAlign.Center,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                }
              }
            }
            OutlinedTextField(
              value = forbidArgValues,
              onValueChange = {
                forbidArgValues = it
                sheetError = null
              },
              label = { Text("Blocked values (comma separated)") },
              supportingText = { Text("1 to 50 values, each 1 to 200 characters.") },
              enabled = !isSaving,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }

        if (preview.isNotBlank()) {
          Surface(
            color = RiviaSurface2,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, RiviaBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = "Preview",
                style = MaterialTheme.typography.labelSmall,
                color = RiviaTextTertiary,
              )
              Text(
                text = preview,
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            }
          }
        }
      }

      if (!sheetError.isNullOrBlank()) {
        Text(
          text = sheetError!!,
          style = MaterialTheme.typography.bodySmall,
          color = RiviaErrorRed,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        OutlinedButton(
          onClick = onDismiss,
          enabled = !isSaving,
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          colors =
            ButtonDefaults.outlinedButtonColors(
              containerColor = RiviaSurface2,
              contentColor = RiviaTextPrimary,
            ),
          modifier = Modifier.weight(1f),
        ) {
          Text("Cancel")
        }
        Button(
          onClick = {
            sheetError = null
            onSave(isHard, effectiveWords, builtCheck) { err -> sheetError = err }
          },
          enabled = canSave,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = accent,
              contentColor = RiviaOnAccent,
            ),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.weight(1f).testTag("rule_add_save"),
        ) {
          Text(
            text = if (isSaving) "Saving…" else "Save",
            fontWeight = FontWeight.SemiBold,
          )
        }
      }
      Spacer(modifier = Modifier.height(8.dp))
    }
  }
}

@Composable
private fun RuleTypeOptionRow(
  label: String,
  selected: Boolean,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Surface(
    color = if (selected) RiviaSurface2 else Color.Transparent,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      RadioButton(selected = selected, onClick = null, enabled = enabled)
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = RiviaTextPrimary,
      )
    }
  }
}

@Composable
private fun SingleToolPicker(
  useManualInput: Boolean,
  tools: List<AppTool>,
  selectedTool: String,
  enabled: Boolean,
  onSelect: (String) -> Unit,
) {
  if (useManualInput) {
    OutlinedTextField(
      value = selectedTool,
      onValueChange = onSelect,
      label = { Text("Tool name, exactly as the tablet lists it") },
      singleLine = true,
      enabled = enabled,
      modifier = Modifier.fillMaxWidth(),
    )
  } else {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(
        text = "Tool",
        style = MaterialTheme.typography.labelMedium,
        color = RiviaTextSecondary,
      )
      tools.forEach { tool ->
        val picked = selectedTool == tool.name
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(10.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { onSelect(tool.name) },
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            RadioButton(selected = picked, onClick = null, enabled = enabled)
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = tool.summary.ifBlank { tool.name },
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
              Text(
                text = tool.name,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = ChivoMonoFontFamily,
                color = RiviaTextTertiary,
              )
            }
          }
        }
      }
    }
  }
}
