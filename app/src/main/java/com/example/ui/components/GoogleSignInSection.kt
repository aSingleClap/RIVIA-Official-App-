package com.example.ui.components

import android.app.Activity
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.network.GoogleRiviaAuthHelper
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaErrorRed
import com.example.ui.theme.RiviaIconDefault
import com.example.ui.theme.RiviaMutedText
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.viewmodel.RiviaViewModel
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes

private const val RIVIA_SIGN_IN_LOG_TAG = "RiviaSignIn"

class GoogleAuthLauncher internal constructor(
  private val startFn: (extraScopes: Collection<String>) -> Unit,
) {
  fun launch(extraScopes: Collection<String> = emptyList()) {
    startFn(extraScopes)
  }
}

/**
 * Reusable Play Services AuthorizationClient launcher shared by Settings sign-in and incremental
 * Google permission prompts. Always includes any previously remembered extra scopes so a normal
 * sign-in never drops granted app permissions, and finishes via
 * [RiviaViewModel.completeGoogleSignInWithAuthCode].
 */
@Composable
fun rememberGoogleAuthLauncher(
  viewModel: RiviaViewModel,
  currentServerUrlProvider: (() -> String)? = null,
  onBeforeStart: (() -> Unit)? = null,
  onPermissionGranted: ((List<String>) -> Unit)? = null,
): GoogleAuthLauncher {
  val context = LocalContext.current
  val isSignInRunning by viewModel.googleSignInRunning.collectAsStateWithLifecycle()
  val isSignInError by viewModel.googleSignInIsError.collectAsStateWithLifecycle()
  val signInStatus by viewModel.googleSignInStatusText.collectAsStateWithLifecycle()

  val latestUrlProvider by rememberUpdatedState(currentServerUrlProvider)
  val latestOnBeforeStart by rememberUpdatedState(onBeforeStart)
  val latestOnPermissionGranted by rememberUpdatedState(onPermissionGranted)

  var pendingAttemptScopes by remember { mutableStateOf<List<String>>(emptyList()) }
  var awaitingLoginGrantScopes by remember { mutableStateOf<List<String>?>(null) }

  LaunchedEffect(awaitingLoginGrantScopes, isSignInRunning, signInStatus, isSignInError) {
    val grantedScopes = awaitingLoginGrantScopes
    if (grantedScopes != null && !isSignInRunning && signInStatus != null) {
      awaitingLoginGrantScopes = null
      if (!isSignInError) {
        GoogleRiviaAuthHelper.rememberExtraScopes(context, grantedScopes)
        viewModel.showNotice("Permission added")
        latestOnPermissionGranted?.invoke(grantedScopes)
      }
    }
  }

  // Scopes this attempt asked for: in memory, or (after the activity was recreated) the saved copy.
  fun attemptScopes(): List<String> =
    pendingAttemptScopes.ifEmpty { GoogleRiviaAuthHelper.loadPendingExtraScopes(context) }

  fun clearAttempt() {
    pendingAttemptScopes = emptyList()
    GoogleRiviaAuthHelper.clearPendingExtraScopes(context)
  }

  fun handleApiException(source: String, e: ApiException) {
    val wasPermissionPrompt = attemptScopes().isNotEmpty()
    clearAttempt()
    awaitingLoginGrantScopes = null
    val code = e.statusCode
    val statusName = CommonStatusCodes.getStatusCodeString(code)
    Log.w(RIVIA_SIGN_IN_LOG_TAG, "$source ApiException statusCode=$code ($statusName)")
    if (wasPermissionPrompt) {
      viewModel.setGooglePermissionNotAdded()
    } else if (code == CommonStatusCodes.CANCELED) {
      viewModel.setGoogleSignInCancelled()
    } else {
      viewModel.setGoogleSignInFailed("Google sign-in failed (code $code)")
    }
  }

  val authResolutionLauncher =
    rememberLauncherForActivityResult(
      ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
      val resultCode = activityResult.resultCode
      val data = activityResult.data

      if (data != null) {
        try {
          val authResult =
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
          val authCode = authResult.serverAuthCode
          if (authCode.isNullOrBlank()) {
            val wasPermissionPrompt = attemptScopes().isNotEmpty()
            clearAttempt()
            awaitingLoginGrantScopes = null
            if (resultCode == Activity.RESULT_CANCELED) {
              Log.i(RIVIA_SIGN_IN_LOG_TAG, "Resolution cancelled (RESULT_CANCELED, empty code)")
              if (wasPermissionPrompt) {
                viewModel.setGooglePermissionNotAdded()
              } else {
                viewModel.setGoogleSignInCancelled()
              }
            } else {
              Log.w(
                RIVIA_SIGN_IN_LOG_TAG,
                "Resolution returned no serverAuthCode (resultCode=$resultCode)",
              )
              if (wasPermissionPrompt) {
                viewModel.setGooglePermissionNotAdded()
              } else {
                viewModel.setGoogleSignInFailed("Google sign-in failed (result $resultCode)")
              }
            }
          } else {
            val grantedAttemptScopes = attemptScopes()
            if (grantedAttemptScopes.isNotEmpty()) {
              awaitingLoginGrantScopes = grantedAttemptScopes
            }
            clearAttempt()
            viewModel.completeGoogleSignInWithAuthCode(
              serverAuthCode = authCode,
              accessToken = authResult.accessToken,
              customRawUrl = latestUrlProvider?.invoke(),
            )
          }
        } catch (e: ApiException) {
          handleApiException("getAuthorizationResultFromIntent", e)
        } catch (e: Exception) {
          val wasPermissionPrompt = attemptScopes().isNotEmpty()
          clearAttempt()
          awaitingLoginGrantScopes = null
          Log.w(
            RIVIA_SIGN_IN_LOG_TAG,
            "getAuthorizationResultFromIntent unexpected error: ${e.javaClass.simpleName}",
          )
          if (wasPermissionPrompt) {
            viewModel.setGooglePermissionNotAdded()
          } else {
            viewModel.setGoogleSignInFailed("Google sign-in failed (result $resultCode)")
          }
        }
      } else {
        val wasPermissionPrompt = attemptScopes().isNotEmpty()
        clearAttempt()
        awaitingLoginGrantScopes = null
        if (resultCode == Activity.RESULT_CANCELED) {
          Log.i(RIVIA_SIGN_IN_LOG_TAG, "Resolution cancelled (RESULT_CANCELED, no data)")
          if (wasPermissionPrompt) {
            viewModel.setGooglePermissionNotAdded()
          } else {
            viewModel.setGoogleSignInCancelled()
          }
        } else {
          Log.w(RIVIA_SIGN_IN_LOG_TAG, "Resolution returned no data (resultCode=$resultCode)")
          if (wasPermissionPrompt) {
            viewModel.setGooglePermissionNotAdded()
          } else {
            viewModel.setGoogleSignInFailed("Google sign-in failed (result $resultCode)")
          }
        }
      }
    }

  fun startAuthorize(extraScopes: Collection<String>) {
    val cleanRequested = extraScopes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    pendingAttemptScopes = cleanRequested
    // Persist before Google's consent screen opens, so a recreated activity still knows the extras.
    GoogleRiviaAuthHelper.savePendingExtraScopes(context, cleanRequested)
    awaitingLoginGrantScopes = null
    latestOnBeforeStart?.invoke()
    viewModel.setGoogleSignInStarted()

    val allExtraScopes = buildList {
      addAll(GoogleRiviaAuthHelper.loadRememberedExtraScopes(context))
      for (scope in cleanRequested) {
        if (scope !in this) add(scope)
      }
    }

    val authorizeTask =
      if (allExtraScopes.isEmpty()) {
        Identity.getAuthorizationClient(context)
          .authorize(GoogleRiviaAuthHelper.buildAuthorizationRequest())
      } else {
        Identity.getAuthorizationClient(context)
          .authorize(GoogleRiviaAuthHelper.buildAuthorizationRequest(allExtraScopes))
      }

    authorizeTask
      .addOnSuccessListener { result ->
        if (result.hasResolution()) {
          val pendingIntent = result.pendingIntent
          if (pendingIntent != null) {
            try {
              authResolutionLauncher.launch(
                IntentSenderRequest.Builder(pendingIntent.intentSender).build()
              )
            } catch (e: Exception) {
              val wasPermissionPrompt = attemptScopes().isNotEmpty()
              clearAttempt()
              awaitingLoginGrantScopes = null
              Log.w(
                RIVIA_SIGN_IN_LOG_TAG,
                "Failed to launch authorization resolution: ${e.javaClass.simpleName}",
              )
              if (wasPermissionPrompt) {
                viewModel.setGooglePermissionNotAdded()
              } else {
                viewModel.setGoogleSignInFailed("Google sign-in failed (could not open prompt)")
              }
            }
          } else {
            val wasPermissionPrompt = attemptScopes().isNotEmpty()
            clearAttempt()
            awaitingLoginGrantScopes = null
            Log.w(RIVIA_SIGN_IN_LOG_TAG, "authorize() had resolution=true but null pendingIntent")
            if (wasPermissionPrompt) {
              viewModel.setGooglePermissionNotAdded()
            } else {
              viewModel.setGoogleSignInFailed("Google sign-in resolution was unavailable.")
            }
          }
        } else {
          val authCode = result.serverAuthCode
          if (authCode.isNullOrBlank()) {
            val wasPermissionPrompt = attemptScopes().isNotEmpty()
            clearAttempt()
            awaitingLoginGrantScopes = null
            Log.w(RIVIA_SIGN_IN_LOG_TAG, "authorize() succeeded without resolution or serverAuthCode")
            if (wasPermissionPrompt) {
              viewModel.setGooglePermissionNotAdded()
            } else {
              viewModel.setGoogleSignInFailed("Google did not return an authorization code.")
            }
          } else {
            val grantedAttemptScopes = attemptScopes()
            if (grantedAttemptScopes.isNotEmpty()) {
              awaitingLoginGrantScopes = grantedAttemptScopes
            }
            clearAttempt()
            viewModel.completeGoogleSignInWithAuthCode(
              serverAuthCode = authCode,
              accessToken = result.accessToken,
              customRawUrl = latestUrlProvider?.invoke(),
            )
          }
        }
      }
      .addOnFailureListener { e ->
        if (e is ApiException) {
          handleApiException("authorize", e)
        } else {
          val wasPermissionPrompt = attemptScopes().isNotEmpty()
          clearAttempt()
          awaitingLoginGrantScopes = null
          Log.w(
            RIVIA_SIGN_IN_LOG_TAG,
            "authorize() failure: ${e.javaClass.simpleName}",
          )
          if (wasPermissionPrompt) {
            viewModel.setGooglePermissionNotAdded()
          } else {
            viewModel.setGoogleSignInFailed(
              e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Google sign-in failed"
            )
          }
        }
      }
  }

  return remember(viewModel, context, authResolutionLauncher) {
    GoogleAuthLauncher { scopes -> startAuthorize(scopes) }
  }
}

/**
 * Reusable "Sign in with Google" action block backed by Play Services AuthorizationClient.
 * Requests offline access for the Rivia server Web client ID, fetches Google OIDC profile
 * (email + picture), and posts serverAuthCode to /phone/v1/login to receive and save a fresh
 * Rivia app_token. Driven by saved token and email state so sign-out updates all instances.
 */
@Composable
fun GoogleSignInActionBlock(
  viewModel: RiviaViewModel,
  currentServerUrlProvider: (() -> String)? = null,
  onBeforeStart: (() -> Unit)? = null,
  buttonTestTag: String = "google_sign_in_button",
  statusTestTag: String = "google_sign_in_status_text",
  modifier: Modifier = Modifier,
) {
  val focusManager = LocalFocusManager.current
  val isRunning by viewModel.googleSignInRunning.collectAsStateWithLifecycle()
  val statusText by viewModel.googleSignInStatusText.collectAsStateWithLifecycle()
  val isError by viewModel.googleSignInIsError.collectAsStateWithLifecycle()
  val savedToken by viewModel.tabletAppToken.collectAsStateWithLifecycle()
  val savedEmail by viewModel.googleAccountEmail.collectAsStateWithLifecycle()
  val savedPictureUrl by viewModel.googleAccountPictureUrl.collectAsStateWithLifecycle()

  var showSignOutConfirm by remember { mutableStateOf(false) }

  val isSignedInWithGoogle = savedToken.isNotBlank() && savedEmail.isNotBlank()

  val authLauncher =
    rememberGoogleAuthLauncher(
      viewModel = viewModel,
      currentServerUrlProvider = currentServerUrlProvider,
      onBeforeStart = {
        focusManager.clearFocus()
        onBeforeStart?.invoke()
      },
    )

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (isSignedInWithGoogle) {
      val fallbackPainter = rememberVectorPainter(Icons.Outlined.AccountCircle)
      Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        AsyncImage(
          model = savedPictureUrl.takeIf { it.isNotBlank() },
          contentDescription = "Google account profile picture",
          placeholder = fallbackPainter,
          error = fallbackPainter,
          fallback = fallbackPainter,
          contentScale = ContentScale.Crop,
          modifier = Modifier.size(40.dp).clip(CircleShape),
        )
        Text(
          text = savedEmail,
          style = MaterialTheme.typography.bodyMedium,
          color = RiviaTextPrimary,
          fontWeight = FontWeight.Medium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).testTag("${buttonTestTag}_email"),
        )
      }

      OutlinedButton(
        onClick = { showSignOutConfirm = true },
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, RiviaBorder),
        colors =
          ButtonDefaults.outlinedButtonColors(
            containerColor = RiviaSurface2,
            contentColor = RiviaTextPrimary,
          ),
        modifier =
          Modifier.fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("${buttonTestTag}_sign_out"),
      ) {
        Text(
          text = "Sign out",
          color = RiviaTextPrimary,
          fontWeight = FontWeight.SemiBold,
        )
      }

      if (!statusText.isNullOrBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
          StatusShape(
            status = if (isError) StatusType.ERROR else StatusType.OK,
            size = 8.dp,
          )
          Text(
            text = statusText!!,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = ChivoMonoFontFamily,
            color = if (isError) RiviaErrorRed else RiviaMutedText,
            modifier = Modifier.testTag(statusTestTag),
          )
        }
      }
    } else {
      OutlinedButton(
        onClick = { authLauncher.launch() },
        enabled = !isRunning,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, RiviaBorder),
        colors =
          ButtonDefaults.outlinedButtonColors(
            containerColor = RiviaSurface2,
            contentColor = RiviaTextPrimary,
          ),
        modifier =
          Modifier.fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(buttonTestTag),
      ) {
        Icon(
          imageVector = Icons.Outlined.AccountCircle,
          contentDescription = "Sign in with Google",
          tint = RiviaIconDefault,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = if (isRunning) "Signing in…" else "Sign in with Google",
          color = RiviaTextPrimary,
          fontWeight = FontWeight.SemiBold,
        )
      }

      val displayStatus = statusText ?: if (savedToken.isNotBlank()) "Token saved" else null
      if (!displayStatus.isNullOrBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
          StatusShape(
            status =
              when {
                isError -> StatusType.ERROR
                displayStatus == "Sign-in cancelled" || displayStatus == "Signed out" ->
                  StatusType.WARNING
                else -> StatusType.OK
              },
            size = 8.dp,
          )
          Text(
            text = displayStatus,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = ChivoMonoFontFamily,
            color = if (isError) RiviaErrorRed else RiviaMutedText,
            modifier = Modifier.testTag(statusTestTag),
          )
        }
      }
    }
  }

  if (showSignOutConfirm) {
    AlertDialog(
      onDismissRequest = { showSignOutConfirm = false },
      containerColor = RiviaSurface1,
      title = {
        Text(
          text = "Sign out?",
          color = RiviaTextPrimary,
          fontWeight = FontWeight.SemiBold,
        )
      },
      text = {
        Text(
          text = "Clear the saved token and disconnect this device from your Rivia server?",
          color = RiviaMutedText,
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            showSignOutConfirm = false
            viewModel.signOutGoogleAccount()
          },
          modifier = Modifier.testTag("${buttonTestTag}_sign_out_confirm"),
        ) {
          Text("Sign out", color = RiviaErrorRed, fontWeight = FontWeight.SemiBold)
        }
      },
      dismissButton = {
        TextButton(
          onClick = { showSignOutConfirm = false },
          modifier = Modifier.testTag("${buttonTestTag}_sign_out_cancel"),
        ) {
          Text("Cancel", color = RiviaTextPrimary)
        }
      },
    )
  }
}
