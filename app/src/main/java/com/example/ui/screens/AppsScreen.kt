package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.network.AppInfo
import com.example.network.AppRememberResult
import com.example.network.AppsDisplayHelpers
import com.example.network.AppsResult
import com.example.network.AppsSnapshot
import com.example.network.GooglePermissionRequest
import com.example.network.LayerSwitches
import com.example.network.PendingAction
import com.example.network.TabletAppsClient
import com.example.network.TabletDoors
import com.example.network.TabletPingClient
import com.example.network.TogglePiece
import com.example.network.TogglesResult
import com.example.ui.components.StatusShape
import com.example.ui.components.StatusType
import com.example.ui.components.isSystemRemoveAnimationsEnabled
import com.example.ui.components.rememberGoogleAuthLauncher
import com.example.ui.theme.AppUiMode
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaErrorRed
import com.example.ui.theme.RiviaMint
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.RiviaWarningAmber
import com.example.ui.theme.accentColorForMode
import com.example.viewmodel.RiviaViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Phone app v93: Apps page (switches, remember setting, abilities, Google permission, and open confirmations).

internal class AppsCardState(
  private val viewModel: RiviaViewModel,
  private val scope: CoroutineScope,
) {
  private val client = TabletAppsClient()
  var snapshot by mutableStateOf<AppsSnapshot?>(null)
  var isLoading by mutableStateOf(false)
  var errorMessage by mutableStateOf<String?>(null)
  var busySwitchApps by mutableStateOf<Set<String>>(emptySet())
  var busyRememberApps by mutableStateOf<Set<String>>(emptySet())
  var busySkills by mutableStateOf<Set<String>>(emptySet())

  fun load() {
    val missing =
      TabletPingClient.routeMissingMessage(
        viewModel.tabletPing.value,
        TabletDoors.Screens.APPS,
        TabletAppsClient.NOT_INSTALLED_MESSAGE,
      )
    if (missing != null) {
      errorMessage = missing
      return
    }
    if (isLoading) return
    isLoading = true
    scope.launch {
      try {
        fetchSnapshot()
      } finally {
        isLoading = false
      }
    }
  }

  private suspend fun fetchSnapshot() {
    val url = viewModel.keyRepository.getTabletServerUrl()
    val token = viewModel.keyRepository.getTabletAppToken()
    LayerSwitches.refresh(url, token) // v98: also reads the skill switches; quiet on failure
    when (val res = client.getApps(url, token)) {
      is AppsResult.Success -> {
        snapshot = res.snapshot
        errorMessage = null
        viewModel.updateAppsLabels(res.snapshot.apps)
      }
      is AppsResult.Failure -> {
        errorMessage = res.message
        if (res.errorCode == "http_401" && token.isNotBlank()) {
          viewModel.signOutGoogleAccount()
          viewModel.showError("Signed out, sign in again")
        }
      }
    }
  }

  fun setSwitch(app: AppInfo, on: Boolean) {
    if (app.name in busySwitchApps) return
    busySwitchApps = busySwitchApps + app.name
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = LayerSwitches.setTablet(url, token, app.switch.id, on)) {
          is TogglesResult.Success -> {
            fetchSnapshot()
            viewModel.pingTablet()
          }
          is TogglesResult.Failure -> {
            if (res.errorCode == "http_401" && token.isNotBlank()) {
              viewModel.signOutGoogleAccount()
              viewModel.showError("Signed out, sign in again")
            } else {
              viewModel.showError(res.message)
            }
          }
        }
      } finally {
        busySwitchApps = busySwitchApps - app.name
      }
    }
  }

  fun setSkill(piece: TogglePiece, on: Boolean) {
    if (piece.id in busySkills) return
    busySkills = busySkills + piece.id
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = LayerSwitches.setTablet(url, token, piece.id, on)) {
          is TogglesResult.Success -> viewModel.pingTablet()
          is TogglesResult.Failure -> {
            if (res.errorCode == "http_401" && token.isNotBlank()) {
              viewModel.signOutGoogleAccount()
              viewModel.showError("Signed out, sign in again")
            } else {
              viewModel.showError(res.message)
            }
          }
        }
      } finally {
        busySkills = busySkills - piece.id
      }
    }
  }

  fun setRemember(app: AppInfo, remember: String) {
    if (app.name in busyRememberApps || app.remember == remember) return
    busyRememberApps = busyRememberApps + app.name
    scope.launch {
      try {
        val url = viewModel.keyRepository.getTabletServerUrl()
        val token = viewModel.keyRepository.getTabletAppToken()
        when (val res = client.setRemember(url, token, app.name, remember)) {
          is AppRememberResult.Success -> {
            snapshot =
              snapshot?.let { snap ->
                snap.copy(
                  apps =
                    snap.apps.map { item ->
                      if (item.name == res.app) item.copy(remember = res.remember) else item
                    }
                )
              }
            fetchSnapshot()
          }
          is AppRememberResult.Failure -> {
            if (res.errorCode == "http_401" && token.isNotBlank()) {
              viewModel.signOutGoogleAccount()
              viewModel.showError("Signed out, sign in again")
            } else {
              viewModel.showError(res.message)
            }
          }
        }
      } finally {
        busyRememberApps = busyRememberApps - app.name
      }
    }
  }
}

/** Shared acting-tool confirmation card used in both ChatScreen's confirm bar and AppsScreen. */
@Composable
internal fun PendingActionCard(
  action: PendingAction,
  isBusy: Boolean,
  nowMs: Long,
  removeAnimations: Boolean,
  onConfirm: () -> Unit,
  onDecline: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = modifier.fillMaxWidth().testTag("pending_card_${action.id}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = action.label.ifBlank { action.app },
          style = MaterialTheme.typography.labelSmall,
          fontFamily = ChivoMonoFontFamily,
          fontWeight = FontWeight.SemiBold,
          color = RiviaTextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = AppsDisplayHelpers.pendingExpiryText(action.expiresAt, nowMs),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = ChivoMonoFontFamily,
          color = RiviaTextTertiary,
          maxLines = 1,
        )
      }
      Text(
        text = action.summary,
        style = MaterialTheme.typography.bodySmall,
        color = RiviaTextPrimary,
      )
      if (isBusy) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(vertical = 4.dp),
        ) {
          if (!removeAnimations) {
            CircularProgressIndicator(
              modifier = Modifier.size(16.dp),
              strokeWidth = 2.dp,
              color = RiviaMint,
            )
          }
          Text(
            text = "Working…",
            style = MaterialTheme.typography.labelSmall,
            color = RiviaTextSecondary,
          )
        }
      } else {
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Button(
            onClick = onConfirm,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = RiviaMint,
                contentColor = RiviaOnAccent,
              ),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = Modifier.testTag("confirm_${action.id}"),
          ) {
            Text(
              text = "Confirm",
              fontSize = 12.sp,
              fontWeight = FontWeight.SemiBold,
            )
          }
          OutlinedButton(
            onClick = onDecline,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, RiviaBorder),
            colors =
              ButtonDefaults.outlinedButtonColors(
                containerColor = RiviaSurface1,
                contentColor = RiviaTextPrimary,
              ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = Modifier.testTag("decline_${action.id}"),
          ) {
            Text(
              text = "Decline",
              fontSize = 12.sp,
              fontWeight = FontWeight.Medium,
            )
          }
        }
      }
    }
  }
}

/** Chat card shown above the composer when a tool needs a Google permission the sign-in lacks. */
@Composable
internal fun GooglePermissionPromptCard(
  request: GooglePermissionRequest,
  isRunning: Boolean,
  onApprove: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val wording = AppsDisplayHelpers.scopesToPlainWording(request.scopes)
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaWarningAmber.copy(alpha = 0.6f)),
    modifier = modifier.fillMaxWidth().testTag("google_permission_card"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        StatusShape(status = StatusType.WARNING, size = 9.dp)
        Text(
          text = "${request.label} needs your OK to $wording",
          style = MaterialTheme.typography.bodySmall,
          color = RiviaTextPrimary,
        )
      }
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onApprove,
          enabled = !isRunning,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = RiviaMint,
              contentColor = RiviaOnAccent,
            ),
          shape = RoundedCornerShape(10.dp),
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
          modifier = Modifier.testTag("google_permission_approve"),
        ) {
          Text(
            text = if (isRunning) "Opening…" else "Approve",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
          )
        }
        TextButton(
          onClick = onDismiss,
          enabled = !isRunning,
          modifier = Modifier.testTag("google_permission_not_now"),
        ) {
          Text(
            text = "Not now",
            fontSize = 12.sp,
            color = RiviaTextSecondary,
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(
  viewModel: RiviaViewModel,
  onNavigateBack: () -> Unit,
  onOpenRules: () -> Unit = {},
) {
  val context = LocalContext.current
  val removeAnimations = remember(context) { isSystemRemoveAnimationsEnabled(context) }
  val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
  val accent = accentColorForMode(appUiMode)
  val scope = rememberCoroutineScope()
  val card = remember { AppsCardState(viewModel, scope) }

  val pendingActions by viewModel.pendingActions.collectAsStateWithLifecycle()
  val decidingIds by viewModel.decidingPendingIds.collectAsStateWithLifecycle()
  val appsRefreshVersion by viewModel.appsRefreshVersion.collectAsStateWithLifecycle()
  val isGoogleRunning by viewModel.googleSignInRunning.collectAsStateWithLifecycle()
  val statusBanner by viewModel.statusBannerMessage.collectAsStateWithLifecycle()
  val isErrorBanner by viewModel.isErrorBanner.collectAsStateWithLifecycle()

  val authLauncher =
    rememberGoogleAuthLauncher(
      viewModel = viewModel,
      onPermissionGranted = {
        viewModel.onGooglePermissionGranted()
        card.load()
      },
    )

  var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(pendingActions.isNotEmpty()) {
    if (!pendingActions.isNotEmpty()) return@LaunchedEffect
    while (true) {
      nowMs = System.currentTimeMillis()
      delay(30_000L)
    }
  }

  LaunchedEffect(Unit) {
    card.load()
    viewModel.refreshPendingActions()
  }

  LaunchedEffect(appsRefreshVersion) {
    if (appsRefreshVersion > 0) {
      card.load()
      viewModel.refreshPendingActions()
    }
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
              text = "Plugins",
              style = MaterialTheme.typography.titleMedium,
              color = RiviaTextPrimary,
              fontWeight = FontWeight.SemiBold,
            )
            Surface(
              shape = RoundedCornerShape(50),
              color = RiviaSurface2,
              border = BorderStroke(1.dp, RiviaBorder),
              modifier = Modifier.testTag("apps_mode_badge"),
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
            onClick = onNavigateBack,
            modifier = Modifier.testTag("apps_back_button"),
          ) {
            Icon(
              Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back to chat",
              tint = RiviaTextPrimary,
            )
          }
        },
        actions = {
          IconButton(
            onClick = {
              card.load()
              viewModel.refreshPendingActions()
            },
            modifier = Modifier.testTag("apps_refresh_button"),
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
      item(key = "open_rules_row") {
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenRules).testTag("open_rules_button"),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Text(
              text = "Rules",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
            )
            Text(
              text = "What Rivia must and mustn't do with each plugin's tools.",
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextSecondary,
            )
          }
        }
      }

      if (!statusBanner.isNullOrBlank()) {
        item(key = "apps_status_banner") {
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

      if (pendingActions.isNotEmpty()) {
        item(key = "apps_pending_header") {
          Text(
            text = "Waiting for your OK",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextSecondary,
          )
        }
        items(items = pendingActions, key = { "pending_${it.id}" }) { action ->
          PendingActionCard(
            action = action,
            isBusy = action.id in decidingIds,
            nowMs = nowMs,
            removeAnimations = removeAnimations,
            onConfirm = { viewModel.decidePendingAction(action.id, "confirm") },
            onDecline = { viewModel.decidePendingAction(action.id, "decline") },
          )
        }
      }

      val snap = card.snapshot
      when {
        card.isLoading && snap == null -> {
          item(key = "apps_loading") {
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
        }
        snap == null && card.errorMessage != null -> {
          item(key = "apps_error") {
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
                  text = card.errorMessage!!,
                  style = MaterialTheme.typography.bodyMedium,
                  color = RiviaErrorRed,
                )
                OutlinedButton(
                  onClick = {
                    card.load()
                    viewModel.refreshPendingActions()
                  },
                  shape = RoundedCornerShape(12.dp),
                  border = BorderStroke(1.dp, RiviaBorder),
                  colors =
                    ButtonDefaults.outlinedButtonColors(
                      containerColor = RiviaSurface1,
                      contentColor = RiviaTextPrimary,
                    ),
                  modifier = Modifier.testTag("apps_retry_button"),
                ) {
                  Text("Retry", fontWeight = FontWeight.SemiBold)
                }
              }
            }
          }
        }
        snap != null -> {
          if (card.errorMessage != null) {
            item(key = "apps_inline_error") {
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
                    text = card.errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = RiviaErrorRed,
                    modifier = Modifier.weight(1f),
                  )
                  TextButton(
                    onClick = {
                      card.load()
                      viewModel.refreshPendingActions()
                    },
                    modifier = Modifier.testTag("apps_retry_button"),
                  ) {
                    Text("Retry", color = RiviaTextPrimary, fontWeight = FontWeight.SemiBold)
                  }
                }
              }
            }
          }

          if (snap.apps.isEmpty()) {
            item(key = "apps_empty") {
              Surface(
                color = RiviaSurface2,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, RiviaBorder),
                modifier = Modifier.fillMaxWidth().testTag("apps_empty_state"),
              ) {
                Text(
                  text = "No plugins installed on the tablet yet.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = RiviaTextSecondary,
                  modifier = Modifier.padding(16.dp),
                )
              }
            }
          } else {
            items(items = snap.apps, key = { it.name }) { app ->
              AppInfoCard(
                app = app,
                accent = accent,
                switchBusy = app.name in card.busySwitchApps,
                rememberBusy = app.name in card.busyRememberApps,
                googleBusy = isGoogleRunning,
                onToggleSwitch = { on -> card.setSwitch(app, on) },
                onSelectRemember = { remember -> card.setRemember(app, remember) },
                onApproveGoogle = { authLauncher.launch(app.google.missing) },
              )
            }
          }
        }
      }

      // v98: skill switches (pieces "skill.<name>" from /phone/v1/screens/toggles)
      item(key = "skills_header") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = "Skills",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextSecondary,
          )
          Text(
            text =
              "Written instructions Rivia can read. She sees a skill only while its switch is on. " +
                "A skill that belongs to a plugin also needs that plugin on.",
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        }
      }
      val skillPieces = LayerSwitches.skillPieces()
      if (skillPieces.isEmpty()) {
        item(key = "skills_empty") {
          Surface(
            color = RiviaSurface2,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, RiviaBorder),
            modifier = Modifier.fillMaxWidth().testTag("skills_empty_state"),
          ) {
            Text(
              text =
                LayerSwitches.tabletMessage.ifBlank {
                  "No skills on the tablet yet. New skills arrive switched off."
                },
              style = MaterialTheme.typography.bodyMedium,
              color = RiviaTextSecondary,
              modifier = Modifier.padding(16.dp),
            )
          }
        }
      } else {
        items(items = skillPieces, key = { it.id }) { piece ->
          SkillSwitchCard(
            piece = piece,
            busy = piece.id in card.busySkills,
            onToggle = { on -> card.setSkill(piece, on) },
          )
        }
      }
    }
  }
}

@Composable
private fun AppInfoCard(
  app: AppInfo,
  accent: Color,
  switchBusy: Boolean,
  rememberBusy: Boolean,
  googleBusy: Boolean,
  onToggleSwitch: (Boolean) -> Unit,
  onSelectRemember: (String) -> Unit,
  onApproveGoogle: () -> Unit,
) {
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("app_card_${app.name}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Header: label, description, loaded/error status, and on/off Switch
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = app.label,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
            )
            if (app.version.isNotBlank()) {
              Text(
                text = app.version,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = ChivoMonoFontFamily,
                color = RiviaTextTertiary,
              )
            }
          }
          if (app.description.isNotBlank()) {
            Text(
              text = app.description,
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextSecondary,
            )
          }
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            StatusShape(
              status = if (app.loaded) StatusType.OK else StatusType.ERROR,
              size = 8.dp,
            )
            Text(
              text =
                if (app.loaded) "Loaded"
                else app.error?.ifBlank { null } ?: "Couldn't load this plugin.",
              style = MaterialTheme.typography.labelSmall,
              color = if (app.loaded) RiviaTextSecondary else RiviaErrorRed,
            )
          }
          if (app.loaded && !app.dependsMet) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              modifier = Modifier.testTag("app_needs_${app.name}"),
            ) {
              StatusShape(status = StatusType.WARNING, size = 8.dp)
              Text(
                text =
                  if (app.missingNeeds.isEmpty()) "Not available to Rivia yet: something it needs is missing."
                  else "Not available to Rivia yet. It needs: " + app.missingNeeds.joinToString(", "),
                style = MaterialTheme.typography.labelSmall,
                color = RiviaTextPrimary,
              )
            }
          }
        }
        Switch(
          checked = app.switch.isOn,
          onCheckedChange = onToggleSwitch,
          enabled = app.loaded && !switchBusy,
          modifier = Modifier.testTag("app_switch_${app.name}"),
        )
      }

      if (app.loaded) {
        HorizontalDivider(color = RiviaBorder, thickness = 1.dp)

        // What she remembers: Nothing / Note only / Details
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "What she remembers",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextPrimary,
          )
          RememberSegmentedControl(
            appName = app.name,
            selected = app.remember,
            accent = accent,
            enabled = !rememberBusy,
            onSelect = onSelectRemember,
          )
          Text(
            text = AppsDisplayHelpers.rememberChoiceExplanation(app.remember),
            style = MaterialTheme.typography.bodySmall,
            color = RiviaTextSecondary,
          )
        }

        HorizontalDivider(color = RiviaBorder, thickness = 1.dp)

        // Abilities: tool summary, Reads/Changes, and level in words (display only)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Abilities",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextPrimary,
          )
          if (app.tools.isEmpty()) {
            Text(
              text = "No tools listed.",
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextSecondary,
            )
          } else {
            app.tools.forEach { tool ->
              Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  text = tool.summary.ifBlank { tool.name },
                  style = MaterialTheme.typography.bodySmall,
                  color = RiviaTextPrimary,
                )
                Text(
                  text =
                    "${AppsDisplayHelpers.toolKindLabel(tool.kind)} · " +
                      AppsDisplayHelpers.toolModeWords(tool.kind, tool.mode),
                  style = MaterialTheme.typography.labelSmall,
                  color = RiviaTextSecondary,
                )
              }
            }
          }
        }

        HorizontalDivider(color = RiviaBorder, thickness = 1.dp)

        // Google permission
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Google permission",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextPrimary,
          )
          if (app.google.missing.isEmpty()) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              StatusShape(status = StatusType.OK, size = 8.dp)
              Text(
                text = "All set",
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextSecondary,
              )
            }
          } else {
            val wording = AppsDisplayHelpers.scopesToPlainWording(app.google.missing)
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              StatusShape(status = StatusType.WARNING, size = 8.dp)
              Text(
                text = "Needs your OK to $wording",
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextPrimary,
              )
            }
            Button(
              onClick = onApproveGoogle,
              enabled = !googleBusy,
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = accent,
                  contentColor = RiviaOnAccent,
                ),
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.minimumInteractiveComponentSize().testTag("app_google_${app.name}"),
            ) {
              Text(
                text = if (googleBusy) "Opening…" else "Approve",
                fontWeight = FontWeight.SemiBold,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SkillSwitchCard(
  piece: TogglePiece,
  busy: Boolean,
  onToggle: (Boolean) -> Unit,
) {
  val isOn = piece.state == "on" || piece.state == "waiting"
  val stateWords =
    when (piece.state) {
      "on" -> "On"
      "waiting" -> "On, waiting for what it needs"
      "off" -> "Off"
      else -> piece.why.ifBlank { piece.state }
    }
  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("skill_card_${piece.id}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = piece.title,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.SemiBold,
          color = RiviaTextPrimary,
        )
        Text(
          text = stateWords,
          style = MaterialTheme.typography.labelSmall,
          color = RiviaTextSecondary,
        )
      }
      Switch(
        checked = isOn,
        onCheckedChange = onToggle,
        enabled = piece.switchable && !busy,
        modifier = Modifier.testTag("skill_switch_${piece.id}"),
      )
    }
  }
}

@Composable
private fun RememberSegmentedControl(
  appName: String,
  selected: String,
  accent: Color,
  enabled: Boolean,
  onSelect: (String) -> Unit,
) {
  val options =
    listOf(
      "none" to "Nothing",
      "note" to "Note only",
      "details" to "Details",
    )
  Surface(
    color = RiviaSurface1,
    shape = RoundedCornerShape(10.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("app_remember_$appName"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(3.dp),
      horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      options.forEach { (value, label) ->
        val isSelected = selected == value
        val shape = RoundedCornerShape(7.dp)
        Box(
          contentAlignment = Alignment.Center,
          modifier =
            Modifier.weight(1f)
              .clip(shape)
              .background(if (isSelected) accent else Color.Transparent)
              .clickable(enabled = enabled) { onSelect(value) }
              .padding(horizontal = 6.dp, vertical = 8.dp)
              .testTag("app_remember_${appName}_$value"),
        ) {
          Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (isSelected) RiviaOnAccent else RiviaTextSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}
