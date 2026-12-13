package com.example.notifications

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val Context.notificationFilterDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "rivia_notification_filter")

/**
 * User-chosen filter for Notifications for Rivia.
 *
 * Starts completely EMPTY (no packages allowed, no pre-filled apps).
 * Empty contact set for an allowed package means all senders from that package are kept.
 * Mode is fixed to [MODE_ONLY_WHEN_ASKED] in v97.
 */
data class NotificationFilterSettings(
  val allowedPackages: Set<String> = emptySet(),
  val contactsByPackage: Map<String, Set<String>> = emptyMap(),
  val mode: String = MODE_ONLY_WHEN_ASKED,
) {
  companion object {
    const val MODE_ONLY_WHEN_ASKED = "only_when_asked"
  }

  fun isPackageAllowed(packageName: String): Boolean {
    val clean = packageName.trim()
    return clean.isNotEmpty() && clean in allowedPackages
  }

  fun isSenderAllowed(packageName: String, sender: String): Boolean {
    val cleanPkg = packageName.trim()
    if (!isPackageAllowed(cleanPkg)) return false
    val allowedContacts = contactsByPackage[cleanPkg].orEmpty()
    if (allowedContacts.isEmpty()) return true
    val cleanSender = sender.trim()
    if (cleanSender.isEmpty()) return false
    return allowedContacts.any { it.equals(cleanSender, ignoreCase = true) }
  }
}

/**
 * DataStore-backed filter settings for Notifications for Rivia.
 *
 * Stores ONLY package names, user-selected contact filter names, and mode (never notification text).
 * The DataStore folder is already excluded from Android cloud backup and device transfer.
 */
class NotificationFilterStore(
  private val dataStore: DataStore<Preferences>,
) {
  companion object {
    private val ALLOWED_PACKAGES = stringSetPreferencesKey("allowed_packages")
    private val CONTACTS_BY_PACKAGE_JSON = stringPreferencesKey("contacts_by_package_json")
    private val MODE = stringPreferencesKey("mode")

    @Volatile private var INSTANCE: NotificationFilterStore? = null

    fun getInstance(context: Context): NotificationFilterStore {
      return INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: NotificationFilterStore(context.applicationContext.notificationFilterDataStore)
              .also { store ->
                INSTANCE = store
                store.startSync()
              }
        }
    }

    internal fun parseContactsMap(rawJson: String?): Map<String, Set<String>> {
      if (rawJson.isNullOrBlank()) return emptyMap()
      return try {
        val obj = JSONObject(rawJson)
        val out = LinkedHashMap<String, Set<String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
          val pkg = keys.next().trim()
          if (pkg.isEmpty()) continue
          val arr = obj.optJSONArray(pkg) ?: continue
          val names = LinkedHashSet<String>()
          for (i in 0 until arr.length()) {
            if (!arr.isNull(i)) {
              val n = arr.optString(i, "").trim()
              if (n.isNotEmpty()) names.add(n)
            }
          }
          if (names.isNotEmpty()) {
            out[pkg] = names
          }
        }
        out
      } catch (_: Exception) {
        emptyMap()
      }
    }

    internal fun serializeContactsMap(map: Map<String, Set<String>>): String {
      val obj = JSONObject()
      for ((pkg, names) in map) {
        val cleanPkg = pkg.trim()
        if (cleanPkg.isEmpty()) continue
        val cleanNames = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanNames.isEmpty()) continue
        val arr = JSONArray()
        cleanNames.forEach { arr.put(it) }
        obj.put(cleanPkg, arr)
      }
      return obj.toString()
    }

    private fun fromPreferences(prefs: Preferences): NotificationFilterSettings {
      val allowed =
        prefs[ALLOWED_PACKAGES]
          ?.map { it.trim() }
          ?.filter { it.isNotEmpty() }
          ?.toSet()
          ?: emptySet()
      val contacts = parseContactsMap(prefs[CONTACTS_BY_PACKAGE_JSON])
      // In v97 "only_when_asked" is the only mode.
      val rawMode = prefs[MODE]?.trim()
      val mode =
        if (rawMode == NotificationFilterSettings.MODE_ONLY_WHEN_ASKED) {
          rawMode
        } else {
          NotificationFilterSettings.MODE_ONLY_WHEN_ASKED
        }
      return NotificationFilterSettings(
        allowedPackages = allowed,
        contactsByPackage = contacts,
        mode = mode,
      )
    }
  }

  private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _current = MutableStateFlow(NotificationFilterSettings())

  /** Latest settings snapshot in memory (starts empty/fail-closed before DataStore loads). */
  val currentSettings: StateFlow<NotificationFilterSettings> = _current.asStateFlow()

  val settingsFlow: Flow<NotificationFilterSettings> =
    dataStore.data.map { prefs ->
      val parsed = fromPreferences(prefs)
      _current.value = parsed
      parsed
    }

  private fun startSync() {
    syncScope.launch {
      runCatching { settingsFlow.collect { _current.value = it } }
    }
  }

  suspend fun getSettings(): NotificationFilterSettings {
    val loaded = settingsFlow.first()
    _current.value = loaded
    return loaded
  }

  suspend fun setPackageAllowed(packageName: String, allowed: Boolean) {
    val cleanPkg = packageName.trim()
    if (cleanPkg.isEmpty()) return
    val updatedPrefs =
      dataStore.edit { prefs ->
        val next =
          prefs[ALLOWED_PACKAGES]
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toMutableSet()
            ?: mutableSetOf()
        if (allowed) {
          next.add(cleanPkg)
        } else {
          next.remove(cleanPkg)
        }
        prefs[ALLOWED_PACKAGES] = next
        prefs[MODE] = NotificationFilterSettings.MODE_ONLY_WHEN_ASKED
      }
    _current.value = fromPreferences(updatedPrefs)
  }

  suspend fun setContactsForPackage(packageName: String, contacts: Set<String>) {
    val cleanPkg = packageName.trim()
    if (cleanPkg.isEmpty()) return
    val cleanContacts = contacts.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val updatedPrefs =
      dataStore.edit { prefs ->
        val map = parseContactsMap(prefs[CONTACTS_BY_PACKAGE_JSON]).toMutableMap()
        if (cleanContacts.isEmpty()) {
          map.remove(cleanPkg)
        } else {
          map[cleanPkg] = cleanContacts
        }
        prefs[CONTACTS_BY_PACKAGE_JSON] = serializeContactsMap(map)
        prefs[MODE] = NotificationFilterSettings.MODE_ONLY_WHEN_ASKED
      }
    _current.value = fromPreferences(updatedPrefs)
  }

  suspend fun addContact(packageName: String, contactName: String) {
    val cleanPkg = packageName.trim()
    val cleanName = contactName.trim()
    if (cleanPkg.isEmpty() || cleanName.isEmpty()) return
    val cur = getSettings().contactsByPackage[cleanPkg].orEmpty()
    if (cur.any { it.equals(cleanName, ignoreCase = true) }) return
    setContactsForPackage(cleanPkg, cur + cleanName)
  }

  suspend fun removeContact(packageName: String, contactName: String) {
    val cleanPkg = packageName.trim()
    val cleanName = contactName.trim()
    if (cleanPkg.isEmpty() || cleanName.isEmpty()) return
    val cur = getSettings().contactsByPackage[cleanPkg].orEmpty()
    val next = cur.filterNot { it.equals(cleanName, ignoreCase = true) }.toSet()
    setContactsForPackage(cleanPkg, next)
  }

  suspend fun clearContacts(packageName: String) {
    setContactsForPackage(packageName, emptySet())
  }
}
