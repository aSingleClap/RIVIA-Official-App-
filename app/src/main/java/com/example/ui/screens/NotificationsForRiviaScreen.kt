package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notifications.NotificationFilterSettings
import com.example.notifications.NotificationIngest
import com.example.notifications.NotificationSeenStore
import com.example.notifications.RiviaNotificationListener
import com.example.notifications.SeenAppInfo
import com.example.ui.components.StatusShape
import com.example.ui.components.StatusType
import com.example.ui.theme.ChivoMonoFontFamily
import com.example.ui.theme.RiviaBorder
import com.example.ui.theme.RiviaOnAccent
import com.example.ui.theme.RiviaSurface1
import com.example.ui.theme.RiviaSurface2
import com.example.ui.theme.RiviaTextPrimary
import com.example.ui.theme.RiviaTextSecondary
import com.example.ui.theme.RiviaTextTertiary
import com.example.ui.theme.accentColorForMode
import com.example.viewmodel.RiviaViewModel
import java.util.Locale
import kotlinx.coroutines.launch

/** One row in the Notifications for Rivia apps filter list. */
internal data class NotificationAppRowItem(
  val packageName: String,
  val label: String,
  val allowed: Boolean,
  val looksLikeMessaging: Boolean,
  val selectedContacts: Set<String>,
  val seenSenders: Set<String>,
)

internal object NotificationsScreenHelpers {
  const val PRIVACY_STATEMENT =
    "When Rivia reads your notifications, the ones you allowed are sent to Google's Gemini at that moment so she can summarize them. They are never saved on your phone or the tablet."

  const val EMPTY_ALLOW_LIST_TEXT =
    "No apps allowed yet. Nothing reaches Rivia until you switch an app on."

  const val MODE_TITLE = "Only when you ask"
  const val MODE_FUTURE_HINT = "She may mention important ones on her own after she levels up"

  const val SIDELOAD_STEPS_TEXT =
    "If Android blocks access for a sideloaded app: open App info, tap the ⋮ menu at the top right, then tap \"Allow restricted settings\"."

  fun buildAppRows(
    seenApps: Map<String, SeenAppInfo>,
    seenSendersByPackage: Map<String, Set<String>>,
    settings: NotificationFilterSettings,
    labelLookup: (String) -> String = { it },
  ): List<NotificationAppRowItem> {
    val allPackages = LinkedHashSet<String>()
    allPackages.addAll(settings.allowedPackages)
    allPackages.addAll(seenApps.keys)

    return allPackages
      .map { pkg ->
        val seen = seenApps[pkg]
        val label = seen?.appLabel?.takeIf { it.isNotBlank() } ?: labelLookup(pkg).ifBlank { pkg }
        val selectedContacts = settings.contactsByPackage[pkg].orEmpty()
        val seenSenders = seenSendersByPackage[pkg].orEmpty()
        NotificationAppRowItem(
          packageName = pkg,
          label = label,
          allowed = pkg in settings.allowedPackages,
          looksLikeMessaging = (seen?.looksLikeMessaging == true) || selectedContacts.isNotEmpty(),
          selectedContacts = selectedContacts,
          seenSenders = seenSenders,
        )
      }
      .sortedWith(
        compareByDescending<NotificationAppRowItem> { it.allowed }
          .thenBy { it.label.lowercase(Locale.US) }
          .thenBy { it.packageName }
      )
  }

  fun openNotificationListenerSettings(context: Context) {
    runCatching {
      val intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(intent)
    }
  }

  fun openAppInfoSettings(context: Context) {
    runCatching {
      val intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
          data = Uri.fromParts("package", context.packageName, null)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(intent)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsForRiviaScreen(
  viewModel: RiviaViewModel,
  onNavigateBack: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val appUiMode by viewModel.appUiMode.collectAsStateWithLifecycle()
  val accent = accentColorForMode(appUiMode)

  val filterSettings by
    viewModel.notificationFilterStore.settingsFlow.collectAsStateWithLifecycle(
      initialValue = viewModel.notificationFilterStore.currentSettings.value
    )
  val seenApps by NotificationSeenStore.shared.seenApps.collectAsStateWithLifecycle()
  val seenSendersByPackage by
    NotificationSeenStore.shared.seenSendersByPackage.collectAsStateWithLifecycle()

  var hasAccess by remember { mutableStateOf(RiviaNotificationListener.isAccessGranted(context)) }
  DisposableEffect(lifecycleOwner, context) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        hasAccess = RiviaNotificationListener.isAccessGranted(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val appRows =
    remember(seenApps, seenSendersByPackage, filterSettings) {
      NotificationsScreenHelpers.buildAppRows(
        seenApps = seenApps,
        seenSendersByPackage = seenSendersByPackage,
        settings = filterSettings,
        labelLookup = { pkg -> NotificationIngest.resolveAppLabel(context, pkg) },
      )
    }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = "Notifications for Rivia",
            style = MaterialTheme.typography.titleMedium,
            color = RiviaTextPrimary,
            fontWeight = FontWeight.SemiBold,
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onNavigateBack,
            modifier = Modifier.testTag("notifications_back_button"),
          ) {
            Icon(
              Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back to Apps",
              tint = RiviaTextPrimary,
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
      // 1. Setup card
      item(key = "notif_setup_card") {
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          modifier = Modifier.fillMaxWidth().testTag("notif_setup_card"),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = "Setup",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
            )

            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              StatusShape(
                status = if (hasAccess) StatusType.OK else StatusType.WARNING,
                size = 9.dp,
              )
              Text(
                text =
                  if (hasAccess) "Notification access is granted"
                  else "Notification access is off",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = RiviaTextPrimary,
                modifier = Modifier.testTag("notif_access_status"),
              )
            }

            Row(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Button(
                onClick = { NotificationsScreenHelpers.openNotificationListenerSettings(context) },
                colors =
                  ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = RiviaOnAccent,
                  ),
                shape = RoundedCornerShape(10.dp),
                modifier =
                  Modifier.minimumInteractiveComponentSize().testTag("notif_open_settings_button"),
              ) {
                Text(
                  text = if (hasAccess) "Notification settings" else "Turn on notification access",
                  fontSize = 13.sp,
                  fontWeight = FontWeight.SemiBold,
                )
              }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              Surface(
                color = RiviaSurface1,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, RiviaBorder),
                modifier = Modifier.fillMaxWidth().testTag("notif_sideload_help"),
              ) {
                Column(
                  modifier = Modifier.fillMaxWidth().padding(12.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Text(
                    text = NotificationsScreenHelpers.SIDELOAD_STEPS_TEXT,
                    style = MaterialTheme.typography.bodySmall,
                    color = RiviaTextSecondary,
                  )
                  OutlinedButton(
                    onClick = { NotificationsScreenHelpers.openAppInfoSettings(context) },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, RiviaBorder),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("notif_open_app_info_button"),
                  ) {
                    Text(
                      text = "Open App info",
                      fontSize = 12.sp,
                      color = RiviaTextPrimary,
                    )
                  }
                }
              }
            }

            HorizontalDivider(color = RiviaBorder, thickness = 1.dp)

            Text(
              text = NotificationsScreenHelpers.PRIVACY_STATEMENT,
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextSecondary,
              modifier = Modifier.testTag("notif_privacy_statement"),
            )
          }
        }
      }

      // 2. Mode row (fixed to "Only when you ask" in v97; future proactive hint disabled)
      item(key = "notif_mode_card") {
        Surface(
          color = RiviaSurface2,
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, RiviaBorder),
          modifier = Modifier.fillMaxWidth().testTag("notif_mode_card"),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "When she checks",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Text(
                  text = NotificationsScreenHelpers.MODE_TITLE,
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Medium,
                  color = RiviaTextPrimary,
                )
                Text(
                  text = NotificationsScreenHelpers.MODE_FUTURE_HINT,
                  style = MaterialTheme.typography.bodySmall,
                  color = RiviaTextTertiary,
                )
              }
              Spacer(modifier = Modifier.width(8.dp))
              Switch(
                checked = false,
                onCheckedChange = null,
                enabled = false,
                modifier = Modifier.testTag("notif_mode_future_switch"),
              )
            }
          }
        }
      }

      // 3. Apps list header + empty state when nothing is allowed
      item(key = "notif_apps_header") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "Allowed apps",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextPrimary,
          )
          if (filterSettings.allowedPackages.isEmpty()) {
            Surface(
              color = RiviaSurface2,
              shape = RoundedCornerShape(14.dp),
              border = BorderStroke(1.dp, RiviaBorder),
              modifier = Modifier.fillMaxWidth().testTag("notif_empty_allow_list"),
            ) {
              Text(
                text = NotificationsScreenHelpers.EMPTY_ALLOW_LIST_TEXT,
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextSecondary,
                modifier = Modifier.padding(14.dp),
              )
            }
          }
        }
      }

      if (appRows.isEmpty()) {
        item(key = "notif_no_seen_apps") {
          Surface(
            color = RiviaSurface1,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, RiviaBorder),
            modifier = Modifier.fillMaxWidth().testTag("notif_no_seen_apps"),
          ) {
            Text(
              text =
                "Apps will appear here as they post notifications while notification access is on.",
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextTertiary,
              modifier = Modifier.padding(14.dp),
            )
          }
        }
      } else {
        items(items = appRows, key = { it.packageName }) { row ->
          NotificationAppRowCard(
            row = row,
            accent = accent,
            onToggleAllowed = { allowed ->
              scope.launch {
                viewModel.notificationFilterStore.setPackageAllowed(row.packageName, allowed)
              }
            },
            onAddContact = { name ->
              scope.launch {
                viewModel.notificationFilterStore.addContact(row.packageName, name)
              }
            },
            onRemoveContact = { name ->
              scope.launch {
                viewModel.notificationFilterStore.removeContact(row.packageName, name)
              }
            },
            onClearContacts = {
              scope.launch {
                viewModel.notificationFilterStore.clearContacts(row.packageName)
              }
            },
          )
        }
      }
    }
  }
}

@Composable
private fun NotificationAppRowCard(
  row: NotificationAppRowItem,
  accent: Color,
  onToggleAllowed: (Boolean) -> Unit,
  onAddContact: (String) -> Unit,
  onRemoveContact: (String) -> Unit,
  onClearContacts: () -> Unit,
) {
  var contactsExpanded by remember(row.packageName) { mutableStateOf(false) }
  var typedContact by remember(row.packageName) { mutableStateOf("") }

  Surface(
    color = RiviaSurface2,
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, RiviaBorder),
    modifier = Modifier.fillMaxWidth().testTag("notif_app_${row.packageName}"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text(
            text = row.label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = RiviaTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = row.packageName,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = ChivoMonoFontFamily,
            color = RiviaTextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
          checked = row.allowed,
          onCheckedChange = onToggleAllowed,
          modifier = Modifier.testTag("notif_switch_${row.packageName}"),
        )
      }

      if (row.looksLikeMessaging) {
        HorizontalDivider(color = RiviaBorder, thickness = 1.dp)
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .clickable { contactsExpanded = !contactsExpanded }
              .padding(vertical = 2.dp)
              .testTag("notif_contacts_toggle_${row.packageName}"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Contacts",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = RiviaTextPrimary,
            )
            Text(
              text =
                if (row.selectedContacts.isEmpty()) "All senders"
                else "${row.selectedContacts.size} selected",
              style = MaterialTheme.typography.bodySmall,
              color = RiviaTextSecondary,
            )
          }
          Text(
            text = if (contactsExpanded) "Hide" else "Edit",
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.SemiBold,
          )
        }

        if (contactsExpanded) {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val allNames =
              remember(row.selectedContacts, row.seenSenders) {
                (row.selectedContacts + row.seenSenders)
                  .distinctBy { it.lowercase(Locale.US) }
                  .sortedBy { it.lowercase(Locale.US) }
              }

            if (allNames.isEmpty()) {
              Text(
                text = "No sender names seen yet. Type a name below, or leave empty for all senders.",
                style = MaterialTheme.typography.bodySmall,
                color = RiviaTextTertiary,
              )
            } else {
              allNames.forEach { senderName ->
                val isSelected =
                  row.selectedContacts.any { it.equals(senderName, ignoreCase = true) }
                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .clickable {
                        if (isSelected) onRemoveContact(senderName) else onAddContact(senderName)
                      },
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                  ) {
                    Checkbox(
                      checked = isSelected,
                      onCheckedChange = { checked ->
                        if (checked) onAddContact(senderName) else onRemoveContact(senderName)
                      },
                    )
                    Text(
                      text = senderName,
                      style = MaterialTheme.typography.bodySmall,
                      color = RiviaTextPrimary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                    )
                  }
                  if (isSelected) {
                    IconButton(
                      onClick = { onRemoveContact(senderName) },
                      modifier = Modifier.size(32.dp),
                    ) {
                      Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove $senderName",
                        tint = RiviaTextSecondary,
                        modifier = Modifier.size(16.dp),
                      )
                    }
                  }
                }
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = typedContact,
                onValueChange = { typedContact = it },
                placeholder = { Text("Add sender name", fontSize = 13.sp) },
                singleLine = true,
                modifier =
                  Modifier.weight(1f).testTag("notif_contact_input_${row.packageName}"),
              )
              Button(
                onClick = {
                  val clean = typedContact.trim()
                  if (clean.isNotEmpty()) {
                    onAddContact(clean)
                    typedContact = ""
                  }
                },
                enabled = typedContact.trim().isNotEmpty(),
                colors =
                  ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = RiviaOnAccent,
                  ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("notif_contact_add_${row.packageName}"),
              ) {
                Text("Add", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
              }
            }

            if (row.selectedContacts.isNotEmpty()) {
              TextButton(
                onClick = onClearContacts,
                modifier = Modifier.testTag("notif_contacts_clear_${row.packageName}"),
              ) {
                Text("Allow all senders", fontSize = 12.sp, color = RiviaTextSecondary)
              }
            }
          }
        }
      }
    }
  }
}
