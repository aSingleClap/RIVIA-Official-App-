package com.example

import android.os.Bundle
import androidx.core.content.IntentCompat
import android.net.Uri
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.network.MoodLine
import com.example.ui.components.LocalRiviaParticleFieldController
import com.example.ui.components.RiviaParticleFieldCanvas
import com.example.ui.components.rememberRiviaParticleFieldController
import com.example.ui.screens.AppsScreen
import com.example.ui.screens.BotsScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ComingSoonScreen
import com.example.ui.screens.LayersScreen
import com.example.ui.screens.LiveModeScreen
import com.example.ui.screens.MemorySuiteScreen
import com.example.ui.screens.NotificationsForRiviaScreen
import com.example.ui.screens.PipelineScreen
import com.example.ui.screens.RunSettingsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TestsScreen
import com.example.ui.theme.RiviaBackground
import com.example.ui.theme.RiviaTheme
import com.example.viewmodel.RiviaViewModel

enum class RiviaDestination {
  CHAT,
  PIPELINE,
  APPS,
  NOTIFICATIONS_FOR_RIVIA,
  LAYERS_COMING_SOON,
  LAYERS,
  MEMORY,
  TESTS,
  BOTS,
  RUN_SETTINGS_CHAT,
  RUN_SETTINGS_DEFAULT,
  SETTINGS,
  LIVE_MODE,
}

class MainActivity : ComponentActivity() {
  private val viewModel: RiviaViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Dec 6: her voice's media controls (notification, lock screen, earbuds) for read-aloud and Live
    com.example.notify.RiviaVoiceSession.start(this)
    if (savedInstanceState == null) takeSharedImages(intent)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(0xFF0A0E0D.toInt()),
      navigationBarStyle = SystemBarStyle.dark(0xFF0A0E0D.toInt()),
    )
    setContent {
      val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
      RiviaTheme(appUiMode = appUiMode) {
        // Dec 6 (refactor piece 2, Jordan: "Get rid of zones"): no location permission gate any more
        RiviaAppRoot(viewModel = viewModel)
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    takeSharedImages(intent)
  }

  /**
   * Dec 6 (Jordan: "Let's give rivia the ability you see my screen and images"): a photo or screenshot shared to Rivia
   * from another app goes straight into the message bar (copied into app storage first).
   */
  private fun takeSharedImages(intent: Intent?) {
    if (intent == null) return
    // Dec 6: "Show Rivia" (the quick-settings tile) captured the screen; it's already saved in app storage
    if (intent.action == com.example.capture.ScreenCaptureActivity.ACTION_SHOW_RIVIA) {
      intent.getStringExtra(com.example.capture.ScreenCaptureActivity.EXTRA_IMAGE_PATH)?.let { viewModel.addPendingImagePath(it) }
      intent.removeExtra(com.example.capture.ScreenCaptureActivity.EXTRA_IMAGE_PATH)
      return
    }
    if (intent.type?.startsWith("image/") != true) return
    val uris =
      when (intent.action) {
        Intent.ACTION_SEND ->
          listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE ->
          IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
      }
    if (uris.isNotEmpty()) viewModel.addPendingImages(uris)
  }

}

@Composable
fun RiviaAppRoot(viewModel: RiviaViewModel) {
  val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
  var currentDestination by rememberSaveable { mutableStateOf(RiviaDestination.CHAT) }
  var previousDestinationBeforeLive by rememberSaveable { mutableStateOf(RiviaDestination.CHAT) }
  var layersFocusTarget by rememberSaveable { mutableStateOf<String?>(null) }

  val particleController = rememberRiviaParticleFieldController()
  // Dec 5 (Rivia's idea, passed on by Jordan): the home sphere and its outlines hold themselves according to her
  // temperament now (MoodLine.temperament); each orb beside her replies keeps the one from its own reply (Dec 6)
  val temperamentNow = MoodLine.temperament
  LaunchedEffect(temperamentNow) {
    particleController.temperament = temperamentNow
  }
  // Dec 6: a photo shared to Rivia or a "Show Rivia" screen capture waits in the chat's message bar, so open the chat
  // if he was in Settings, Memory or another page (Live keeps going; the picture waits for typed chat)
  val pendingImageCount by viewModel.pendingImages.collectAsStateWithLifecycle()
  LaunchedEffect(pendingImageCount.size) {
    if (pendingImageCount.isNotEmpty() &&
      currentDestination != RiviaDestination.CHAT && currentDestination != RiviaDestination.LIVE_MODE
    ) {
      currentDestination = RiviaDestination.CHAT
    }
  }
  val sphereVisibleOnDestination =
    currentDestination == RiviaDestination.CHAT || currentDestination == RiviaDestination.LIVE_MODE

  LaunchedEffect(sphereVisibleOnDestination) {
    particleController.hostVisible = sphereVisibleOnDestination
    if (!sphereVisibleOnDestination) {
      particleController.elevateAboveDrawerScrim = false
    }
  }

  RiviaTheme(appUiMode = appUiMode) {
    CompositionLocalProvider(LocalRiviaParticleFieldController provides particleController) {
      Box(
        modifier = Modifier.fillMaxSize().background(RiviaBackground),
      ) {
        // Single persistent sphere + transition particle system living above all screens
        RiviaParticleFieldCanvas(
          controller = particleController,
          modifier =
            Modifier.fillMaxSize()
              .zIndex(if (particleController.elevateAboveDrawerScrim) 2f else 0f),
        )

        Box(
          modifier = Modifier.fillMaxSize().zIndex(1f),
        ) {
          when (currentDestination) {
            RiviaDestination.CHAT -> {
              ChatScreen(
                viewModel = viewModel,
                onOpenRunSettings = { currentDestination = RiviaDestination.RUN_SETTINGS_CHAT },
                onOpenGlobalSettings = { currentDestination = RiviaDestination.SETTINGS },
                onOpenLiveMode = {
                  previousDestinationBeforeLive = RiviaDestination.CHAT
                  currentDestination = RiviaDestination.LIVE_MODE
                },
                onOpenPipeline = {
                  currentDestination = RiviaDestination.PIPELINE
                },
                onOpenApps = {
                  currentDestination = RiviaDestination.APPS
                },
                onOpenLayers = { focusLayer ->
                  layersFocusTarget = focusLayer
                  currentDestination = RiviaDestination.LAYERS
                },
                onOpenMemory = { currentDestination = RiviaDestination.MEMORY },
                onOpenTests = { currentDestination = RiviaDestination.TESTS },
                onOpenBots = { currentDestination = RiviaDestination.BOTS },
              )
            }
            RiviaDestination.PIPELINE -> {
              val ping by viewModel.tabletPing.collectAsStateWithLifecycle()
              PipelineScreen(
                appUiMode = appUiMode,
                ping = ping,
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.LAYERS_COMING_SOON -> {
              ComingSoonScreen(
                title = "Personality Suite",
                subtitle =
                  "Consumer-friendly visual layer overview is coming soon. Switch to Dev or Labs mode to inspect or edit Persona, Style, Engine, and Hard Rules.",
                isPipeline = false,
                appUiMode = appUiMode,
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.TESTS -> {
              BackHandler { currentDestination = RiviaDestination.CHAT }
              TestsScreen(
                viewModel = viewModel,
                onOpenLiveMode = {
                  previousDestinationBeforeLive = RiviaDestination.TESTS
                  currentDestination = RiviaDestination.LIVE_MODE
                },
                onOpenLabSettings = { currentDestination = RiviaDestination.SETTINGS },
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.BOTS -> {
              BotsScreen(
                viewModel = viewModel,
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.LAYERS -> {
              BackHandler { currentDestination = RiviaDestination.CHAT }
              LayersScreen(
                viewModel = viewModel,
                initialFocusLayer = layersFocusTarget,
                onNavigateBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.MEMORY -> {
              BackHandler { currentDestination = RiviaDestination.CHAT }
              MemorySuiteScreen(
                viewModel = viewModel,
                onNavigateBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.APPS -> {
              BackHandler { currentDestination = RiviaDestination.CHAT }
              AppsScreen(
                viewModel = viewModel,
                onNavigateBack = { currentDestination = RiviaDestination.CHAT },
                onOpenNotifications = {
                  currentDestination = RiviaDestination.NOTIFICATIONS_FOR_RIVIA
                },
              )
            }
            RiviaDestination.NOTIFICATIONS_FOR_RIVIA -> {
              BackHandler { currentDestination = RiviaDestination.APPS }
              NotificationsForRiviaScreen(
                viewModel = viewModel,
                onNavigateBack = { currentDestination = RiviaDestination.APPS },
              )
            }
            RiviaDestination.RUN_SETTINGS_CHAT -> {
              RunSettingsScreen(
                viewModel = viewModel,
                isEditingDefaultsOnly = false,
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.RUN_SETTINGS_DEFAULT -> {
              RunSettingsScreen(
                viewModel = viewModel,
                isEditingDefaultsOnly = true,
                onBack = { currentDestination = RiviaDestination.SETTINGS },
              )
            }
            RiviaDestination.SETTINGS -> {
              SettingsScreen(
                viewModel = viewModel,
                onOpenDefaultRunSettings = {
                  currentDestination = RiviaDestination.RUN_SETTINGS_DEFAULT
                },
                onBack = { currentDestination = RiviaDestination.CHAT },
              )
            }
            RiviaDestination.LIVE_MODE -> {
              LiveModeScreen(
                viewModel = viewModel,
                onEndLive = { currentDestination = previousDestinationBeforeLive },
              )
            }
          }
        }
      }
    }
  }
}
