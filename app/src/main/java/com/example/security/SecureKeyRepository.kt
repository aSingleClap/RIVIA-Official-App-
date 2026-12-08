package com.example.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.network.TabletDoors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.secureKeyDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "rivia_secure_keys")

data class VoicePreferences(
  val voiceId: String = "",
  val voiceName: String = "",
  val voiceCategory: String = "",
  val readAloudModelId: String = "eleven_v4",
  val liveModelId: String = "eleven_v4_turbo",
  val stability: Float = 0.5f,
  val similarityBoost: Float = 0.75f,
  val useSpeakerBoost: Boolean = true,
  val style: Float = 0.0f,
  val speed: Float = 1.0f,
  val cloneStrength: Float = 0.8f,
  val isProfessionalClone: Boolean = false,
  val textNormalization: String = "auto", // auto, on, off
  val outputFormat: String = "mp3_44100_128",
  val sendAudioTags: Boolean = true,
  val sttLanguage: String = "en-US",
  val preferOnDeviceRecognition: Boolean = false,
  val keepScreenOnInLive: Boolean = true,
  val useEarbudMicInLive: Boolean = false,
  val interruptByVoiceInLive: Boolean = true,
  val echoCancelInLive: Boolean = true,
  val openInLive: Boolean = false,
  val vibrateOnLiveChanges: Boolean = true,
  val liveTipSeen: Boolean = false,
)

data class LabMicTestPreferences(
  val recordAlongsideRecognizer: Boolean = true, // default ON per Pass 2 spec
  val micTestMode: String = "B", // Mode B is the Live default
  val saveWavClips: Boolean = false, // keeps last 10 clips as WAV for playback
  val vadStartThreshold: Float = 0.50f, // Speech starts at prob >= 0.5
  val vadStartDurationMs: Int = 250, // for 250 ms
  val vadEndThreshold: Float = 0.35f, // Turn ends below 0.35
  val vadEndSilenceMs: Int = 1200, // after 1200 ms
  val emotionBaselineResetAt: Long = 0L, // Timestamp of last "Reset emotion baseline"
  val callStopListeningOnPipeClose: Boolean = false, // Fix 1: default false = skip stopListening() and let pipe EOF finish
)

class SecureKeyRepository(private val context: Context) {
  companion object {
    const val DEFAULT_TABLET_SERVER_URL = TabletDoors.DEFAULT_SERVER_URL

    fun normalizeNoWhitespace(raw: String): String {
      return raw.replace("\r", "").replace("\n", "").trim()
    }

    private val ENC_GEMINI_KEY = stringPreferencesKey("enc_gemini_api_key")
    private val ENC_ELEVEN_KEY = stringPreferencesKey("enc_elevenlabs_api_key")
    private val TABLET_SERVER_URL = stringPreferencesKey("tablet_server_url")
    private val ENC_TABLET_APP_TOKEN = stringPreferencesKey("enc_tablet_app_token")
    private val GOOGLE_ACCOUNT_EMAIL = stringPreferencesKey("google_account_email")
    private val GOOGLE_ACCOUNT_PICTURE_URL = stringPreferencesKey("google_account_picture_url")
    private val TABLET_TOOLS_ENABLED = booleanPreferencesKey("tablet_tools_enabled")

    private val ACTIVE_UI_MODE = stringPreferencesKey("active_ui_mode")

    // Rivia / Dev shared Voice preferences
    private val VOICE_ID = stringPreferencesKey("voice_id")
    private val VOICE_NAME = stringPreferencesKey("voice_name")
    private val VOICE_CATEGORY = stringPreferencesKey("voice_category")
    private val READ_ALOUD_MODEL = stringPreferencesKey("read_aloud_model_id")
    private val LIVE_MODEL = stringPreferencesKey("live_model_id")
    private val STABILITY = floatPreferencesKey("voice_stability")
    private val SIMILARITY_BOOST = floatPreferencesKey("voice_similarity_boost")
    private val USE_SPEAKER_BOOST = booleanPreferencesKey("voice_use_speaker_boost")
    private val STYLE = floatPreferencesKey("voice_style")
    private val SPEED = floatPreferencesKey("voice_speed")
    private val CLONE_STRENGTH = floatPreferencesKey("voice_clone_strength")
    private val IS_PRO_CLONE = booleanPreferencesKey("voice_is_pro_clone")
    private val TEXT_NORM = stringPreferencesKey("voice_text_normalization")
    private val OUTPUT_FORMAT = stringPreferencesKey("voice_output_format")
    private val SEND_AUDIO_TAGS = booleanPreferencesKey("voice_send_audio_tags")
    private val STT_LANGUAGE = stringPreferencesKey("stt_language")
    private val PREFER_ON_DEVICE = booleanPreferencesKey("prefer_on_device_stt")
    private val KEEP_SCREEN_ON_LIVE = booleanPreferencesKey("keep_screen_on_live")
    private val USE_EARBUD_MIC_LIVE = booleanPreferencesKey("use_earbud_mic_live")
    private val INTERRUPT_BY_VOICE_LIVE = booleanPreferencesKey("interrupt_by_voice_live")
    private val ECHO_CANCEL_LIVE = booleanPreferencesKey("echo_cancel_live")
    private val OPEN_IN_LIVE = booleanPreferencesKey("open_in_live")
    private val VIBRATE_ON_LIVE_CHANGES = booleanPreferencesKey("vibrate_on_live_changes")
    private val LIVE_TIP_SEEN = booleanPreferencesKey("live_tip_seen")

    // Labs sandboxed Voice preferences (seeded from Rivia defaults until edited in Labs)
    private val LABS_VOICE_ID = stringPreferencesKey("labs_voice_id")
    private val LABS_VOICE_NAME = stringPreferencesKey("labs_voice_name")
    private val LABS_VOICE_CATEGORY = stringPreferencesKey("labs_voice_category")
    private val LABS_READ_ALOUD_MODEL = stringPreferencesKey("labs_read_aloud_model_id")
    private val LABS_LIVE_MODEL = stringPreferencesKey("labs_live_model_id")
    private val LABS_STABILITY = floatPreferencesKey("labs_voice_stability")
    private val LABS_SIMILARITY_BOOST = floatPreferencesKey("labs_voice_similarity_boost")
    private val LABS_USE_SPEAKER_BOOST = booleanPreferencesKey("labs_voice_use_speaker_boost")
    private val LABS_STYLE = floatPreferencesKey("labs_voice_style")
    private val LABS_SPEED = floatPreferencesKey("labs_voice_speed")
    private val LABS_CLONE_STRENGTH = floatPreferencesKey("labs_voice_clone_strength")
    private val LABS_IS_PRO_CLONE = booleanPreferencesKey("labs_voice_is_pro_clone")
    private val LABS_TEXT_NORM = stringPreferencesKey("labs_voice_text_normalization")
    private val LABS_OUTPUT_FORMAT = stringPreferencesKey("labs_voice_output_format")
    private val LABS_SEND_AUDIO_TAGS = booleanPreferencesKey("labs_voice_send_audio_tags")
    private val LABS_STT_LANGUAGE = stringPreferencesKey("labs_stt_language")
    private val LABS_PREFER_ON_DEVICE = booleanPreferencesKey("labs_prefer_on_device_stt")
    private val LABS_KEEP_SCREEN_ON_LIVE = booleanPreferencesKey("labs_keep_screen_on_live")
    private val LABS_USE_EARBUD_MIC_LIVE = booleanPreferencesKey("labs_use_earbud_mic_live")
    private val LABS_INTERRUPT_BY_VOICE_LIVE =
      booleanPreferencesKey("labs_interrupt_by_voice_live")
    private val LABS_ECHO_CANCEL_LIVE = booleanPreferencesKey("labs_echo_cancel_live")
    private val LABS_OPEN_IN_LIVE = booleanPreferencesKey("labs_open_in_live")
    private val LABS_VIBRATE_ON_LIVE_CHANGES =
      booleanPreferencesKey("labs_vibrate_on_live_changes")

    private val PRESETS_JSON = stringPreferencesKey("mode_presets_json")

    // Rivia / Dev shared Mic & Emotion test preferences + Silero VAD settings
    private val LAB_RECORD_ALONGSIDE_RECOGNIZER =
      booleanPreferencesKey("lab_record_alongside_recognizer")
    private val LAB_MIC_TEST_MODE_V2 = stringPreferencesKey("lab_mic_test_mode_v2")
    private val LAB_SAVE_WAV_CLIPS = booleanPreferencesKey("lab_save_wav_clips")
    private val LAB_VAD_START_THRESHOLD = floatPreferencesKey("lab_vad_start_threshold")
    private val LAB_VAD_START_DURATION_MS = intPreferencesKey("lab_vad_start_duration_ms")
    private val LAB_VAD_END_THRESHOLD = floatPreferencesKey("lab_vad_end_threshold")
    private val LAB_VAD_END_SILENCE_MS = intPreferencesKey("lab_vad_end_silence_ms")
    private val LAB_EMOTION_BASELINE_RESET_AT =
      androidx.datastore.preferences.core.longPreferencesKey("lab_emotion_baseline_reset_at")
    private val LAB_CALL_STOP_LISTENING_ON_PIPE_CLOSE =
      booleanPreferencesKey("lab_call_stop_listening_on_pipe_close")

    // Labs sandboxed Mic & VAD settings (seeded from Rivia defaults until edited in Labs)
    private val LABS_SANDBOX_RECORD_ALONGSIDE_RECOGNIZER =
      booleanPreferencesKey("labs_sandbox_record_alongside_recognizer")
    private val LABS_SANDBOX_MIC_TEST_MODE_V2 =
      stringPreferencesKey("labs_sandbox_mic_test_mode_v2")
    private val LABS_SANDBOX_SAVE_WAV_CLIPS =
      booleanPreferencesKey("labs_sandbox_save_wav_clips")
    private val LABS_SANDBOX_VAD_START_THRESHOLD =
      floatPreferencesKey("labs_sandbox_vad_start_threshold")
    private val LABS_SANDBOX_VAD_START_DURATION_MS =
      intPreferencesKey("labs_sandbox_vad_start_duration_ms")
    private val LABS_SANDBOX_VAD_END_THRESHOLD =
      floatPreferencesKey("labs_sandbox_vad_end_threshold")
    private val LABS_SANDBOX_VAD_END_SILENCE_MS =
      intPreferencesKey("labs_sandbox_vad_end_silence_ms")
    private val LABS_SANDBOX_EMOTION_BASELINE_RESET_AT =
      androidx.datastore.preferences.core.longPreferencesKey("labs_sandbox_emotion_baseline_reset_at")
    private val LABS_SANDBOX_CALL_STOP_LISTENING_ON_PIPE_CLOSE =
      booleanPreferencesKey("labs_sandbox_call_stop_listening_on_pipe_close")

    private val DISABLED_LAYERS = stringPreferencesKey("disabled_layers")
    private val LABS_DISABLED_LAYERS = stringPreferencesKey("labs_disabled_layers")
    private val LAYER_LOCK_OVERRIDES = stringPreferencesKey("layer_lock_overrides")
    private val LABS_LAYER_LOCK_OVERRIDES = stringPreferencesKey("labs_layer_lock_overrides")

    fun redactText(
      input: String,
      geminiKey: String,
      elevenKey: String,
      tabletToken: String = "",
    ): String {
      var result = input
      if (geminiKey.isNotBlank() && geminiKey.length >= 4) {
        result = result.replace(geminiKey, "[REDACTED_GEMINI_KEY]")
      }
      if (elevenKey.isNotBlank() && elevenKey.length >= 4) {
        result = result.replace(elevenKey, "[REDACTED_ELEVENLABS_KEY]")
      }
      if (tabletToken.isNotBlank() && tabletToken.length >= 4) {
        result = result.replace(tabletToken, "[REDACTED_TABLET_TOKEN]")
      }
      // Also redact any header representations if present
      result =
        result.replace(
          Regex("""("x-goog-api-key"\s*:\s*")([^"]+)(")""", RegexOption.IGNORE_CASE),
          "$1[REDACTED]$3",
        )
      result =
        result.replace(
          Regex("""("xi-api-key"\s*:\s*")([^"]+)(")""", RegexOption.IGNORE_CASE),
          "$1[REDACTED]$3",
        )
      result =
        result.replace(
          Regex("""("authorization"\s*:\s*"Bearer\s+)([^"]+)(")""", RegexOption.IGNORE_CASE),
          "$1[REDACTED]$3",
        )
      result =
        result.replace(
          Regex("""(Bearer\s+)([0-9A-Za-z\-_.~+/=]{6,})""", RegexOption.IGNORE_CASE),
          "$1[REDACTED]",
        )
      result =
        result.replace(
          Regex("""(AIza[0-9A-Za-z\-_]{20,})"""),
          "[REDACTED_KEY]",
        )
      result =
        result.replace(
          Regex("""(sk_[0-9A-Za-z]{20,})"""),
          "[REDACTED_KEY]",
        )
      return result
    }
  }

  val uiModeFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs -> prefs[ACTIVE_UI_MODE] ?: "RIVIA" }

  suspend fun setUiMode(modeKey: String) {
    val clean =
      when (modeKey.trim().uppercase()) {
        "DEV" -> "DEV"
        "LABS" -> "LABS"
        else -> "RIVIA"
      }
    context.secureKeyDataStore.edit { prefs -> prefs[ACTIVE_UI_MODE] = clean }
  }

  val geminiKeyFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs ->
      val enc = prefs[ENC_GEMINI_KEY].orEmpty()
      KeystoreCrypto.decrypt(enc)
    }

  val elevenLabsKeyFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs ->
      val enc = prefs[ENC_ELEVEN_KEY].orEmpty()
      KeystoreCrypto.decrypt(enc)
    }

  val tabletServerUrlFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs ->
      prefs[TABLET_SERVER_URL]?.takeIf { it.isNotBlank() }?.let { TabletDoors.migrate(it) } ?: DEFAULT_TABLET_SERVER_URL
    }

  val tabletAppTokenFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs ->
      val enc = prefs[ENC_TABLET_APP_TOKEN].orEmpty()
      KeystoreCrypto.decrypt(enc)
    }

  val googleAccountEmailFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs -> prefs[GOOGLE_ACCOUNT_EMAIL].orEmpty() }

  val googleAccountPictureUrlFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs -> prefs[GOOGLE_ACCOUNT_PICTURE_URL].orEmpty() }

  val tabletToolsEnabledFlow: Flow<Boolean> =
    context.secureKeyDataStore.data.map { prefs -> prefs[TABLET_TOOLS_ENABLED] ?: false }

  suspend fun setTabletToolsEnabled(enabled: Boolean) {
    context.secureKeyDataStore.edit { prefs -> prefs[TABLET_TOOLS_ENABLED] = enabled }
  }

  val voicePreferencesFlow: Flow<VoicePreferences> =
    context.secureKeyDataStore.data.map { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      if (isLabs) {
        VoicePreferences(
          voiceId = prefs[LABS_VOICE_ID] ?: prefs[VOICE_ID] ?: "",
          voiceName = prefs[LABS_VOICE_NAME] ?: prefs[VOICE_NAME] ?: "",
          voiceCategory = prefs[LABS_VOICE_CATEGORY] ?: prefs[VOICE_CATEGORY] ?: "",
          readAloudModelId = prefs[LABS_READ_ALOUD_MODEL] ?: prefs[READ_ALOUD_MODEL] ?: "eleven_v4",
          liveModelId = prefs[LABS_LIVE_MODEL] ?: prefs[LIVE_MODEL] ?: "eleven_v4_turbo",
          stability = prefs[LABS_STABILITY] ?: prefs[STABILITY] ?: 0.5f,
          similarityBoost = prefs[LABS_SIMILARITY_BOOST] ?: prefs[SIMILARITY_BOOST] ?: 0.75f,
          useSpeakerBoost = prefs[LABS_USE_SPEAKER_BOOST] ?: prefs[USE_SPEAKER_BOOST] ?: true,
          style = prefs[LABS_STYLE] ?: prefs[STYLE] ?: 0.0f,
          speed = prefs[LABS_SPEED] ?: prefs[SPEED] ?: 1.0f,
          cloneStrength = prefs[LABS_CLONE_STRENGTH] ?: prefs[CLONE_STRENGTH] ?: 0.8f,
          isProfessionalClone = prefs[LABS_IS_PRO_CLONE] ?: prefs[IS_PRO_CLONE] ?: false,
          textNormalization = prefs[LABS_TEXT_NORM] ?: prefs[TEXT_NORM] ?: "auto",
          outputFormat = prefs[LABS_OUTPUT_FORMAT] ?: prefs[OUTPUT_FORMAT] ?: "mp3_44100_128",
          sendAudioTags = prefs[LABS_SEND_AUDIO_TAGS] ?: prefs[SEND_AUDIO_TAGS] ?: true,
          sttLanguage = prefs[LABS_STT_LANGUAGE] ?: prefs[STT_LANGUAGE] ?: "en-US",
          preferOnDeviceRecognition = prefs[LABS_PREFER_ON_DEVICE] ?: prefs[PREFER_ON_DEVICE] ?: false,
          keepScreenOnInLive = prefs[LABS_KEEP_SCREEN_ON_LIVE] ?: prefs[KEEP_SCREEN_ON_LIVE] ?: true,
          useEarbudMicInLive = prefs[LABS_USE_EARBUD_MIC_LIVE] ?: prefs[USE_EARBUD_MIC_LIVE] ?: false,
          interruptByVoiceInLive =
            prefs[LABS_INTERRUPT_BY_VOICE_LIVE] ?: prefs[INTERRUPT_BY_VOICE_LIVE] ?: true,
          echoCancelInLive =
            prefs[LABS_ECHO_CANCEL_LIVE] ?: prefs[ECHO_CANCEL_LIVE] ?: true,
          openInLive = prefs[LABS_OPEN_IN_LIVE] ?: prefs[OPEN_IN_LIVE] ?: false,
          vibrateOnLiveChanges =
            prefs[LABS_VIBRATE_ON_LIVE_CHANGES] ?: prefs[VIBRATE_ON_LIVE_CHANGES] ?: true,
          liveTipSeen = prefs[LIVE_TIP_SEEN] ?: false,
        ).also {
          com.example.audio.MicSharingRecorder.bargeInEnabled = it.interruptByVoiceInLive
          com.example.audio.MicSharingRecorder.echoCancelEnabled = it.echoCancelInLive
        }
      } else {
        VoicePreferences(
          voiceId = prefs[VOICE_ID] ?: "",
          voiceName = prefs[VOICE_NAME] ?: "",
          voiceCategory = prefs[VOICE_CATEGORY] ?: "",
          readAloudModelId = prefs[READ_ALOUD_MODEL] ?: "eleven_v4",
          liveModelId = prefs[LIVE_MODEL] ?: "eleven_v4_turbo",
          stability = prefs[STABILITY] ?: 0.5f,
          similarityBoost = prefs[SIMILARITY_BOOST] ?: 0.75f,
          useSpeakerBoost = prefs[USE_SPEAKER_BOOST] ?: true,
          style = prefs[STYLE] ?: 0.0f,
          speed = prefs[SPEED] ?: 1.0f,
          cloneStrength = prefs[CLONE_STRENGTH] ?: 0.8f,
          isProfessionalClone = prefs[IS_PRO_CLONE] ?: false,
          textNormalization = prefs[TEXT_NORM] ?: "auto",
          outputFormat = prefs[OUTPUT_FORMAT] ?: "mp3_44100_128",
          sendAudioTags = prefs[SEND_AUDIO_TAGS] ?: true,
          sttLanguage = prefs[STT_LANGUAGE] ?: "en-US",
          preferOnDeviceRecognition = prefs[PREFER_ON_DEVICE] ?: false,
          keepScreenOnInLive = prefs[KEEP_SCREEN_ON_LIVE] ?: true,
          useEarbudMicInLive = prefs[USE_EARBUD_MIC_LIVE] ?: false,
          interruptByVoiceInLive = prefs[INTERRUPT_BY_VOICE_LIVE] ?: true,
          echoCancelInLive = prefs[ECHO_CANCEL_LIVE] ?: true,
          openInLive = prefs[OPEN_IN_LIVE] ?: false,
          vibrateOnLiveChanges = prefs[VIBRATE_ON_LIVE_CHANGES] ?: true,
          liveTipSeen = prefs[LIVE_TIP_SEEN] ?: false,
        ).also {
          com.example.audio.MicSharingRecorder.bargeInEnabled = it.interruptByVoiceInLive
          com.example.audio.MicSharingRecorder.echoCancelEnabled = it.echoCancelInLive
        }
      }
    }

  val presetsJsonFlow: Flow<String> =
    context.secureKeyDataStore.data.map { prefs -> prefs[PRESETS_JSON].orEmpty() }

  val labMicTestPreferencesFlow: Flow<LabMicTestPreferences> =
    context.secureKeyDataStore.data.map { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      if (isLabs) {
        LabMicTestPreferences(
          recordAlongsideRecognizer =
            prefs[LABS_SANDBOX_RECORD_ALONGSIDE_RECOGNIZER]
              ?: prefs[LAB_RECORD_ALONGSIDE_RECOGNIZER]
              ?: true,
          micTestMode =
            (prefs[LABS_SANDBOX_MIC_TEST_MODE_V2] ?: prefs[LAB_MIC_TEST_MODE_V2] ?: "B").let {
              if (it == "A") "A" else "B"
            },
          saveWavClips =
            prefs[LABS_SANDBOX_SAVE_WAV_CLIPS] ?: prefs[LAB_SAVE_WAV_CLIPS] ?: false,
          vadStartThreshold =
            (prefs[LABS_SANDBOX_VAD_START_THRESHOLD]
                ?: prefs[LAB_VAD_START_THRESHOLD]
                ?: 0.50f)
              .coerceIn(0.05f, 0.95f),
          vadStartDurationMs =
            (prefs[LABS_SANDBOX_VAD_START_DURATION_MS]
                ?: prefs[LAB_VAD_START_DURATION_MS]
                ?: 250)
              .coerceIn(32, 2000),
          vadEndThreshold =
            (prefs[LABS_SANDBOX_VAD_END_THRESHOLD] ?: prefs[LAB_VAD_END_THRESHOLD] ?: 0.35f)
              .coerceIn(0.05f, 0.90f),
          vadEndSilenceMs =
            (prefs[LABS_SANDBOX_VAD_END_SILENCE_MS] ?: prefs[LAB_VAD_END_SILENCE_MS] ?: 1200)
              .coerceIn(100, 4000),
          emotionBaselineResetAt =
            prefs[LABS_SANDBOX_EMOTION_BASELINE_RESET_AT]
              ?: prefs[LAB_EMOTION_BASELINE_RESET_AT]
              ?: 0L,
          callStopListeningOnPipeClose =
            prefs[LABS_SANDBOX_CALL_STOP_LISTENING_ON_PIPE_CLOSE]
              ?: prefs[LAB_CALL_STOP_LISTENING_ON_PIPE_CLOSE]
              ?: false,
        )
      } else {
        LabMicTestPreferences(
          recordAlongsideRecognizer = prefs[LAB_RECORD_ALONGSIDE_RECOGNIZER] ?: true,
          micTestMode = (prefs[LAB_MIC_TEST_MODE_V2] ?: "B").let { if (it == "A") "A" else "B" },
          saveWavClips = prefs[LAB_SAVE_WAV_CLIPS] ?: false,
          vadStartThreshold = (prefs[LAB_VAD_START_THRESHOLD] ?: 0.50f).coerceIn(0.05f, 0.95f),
          vadStartDurationMs = (prefs[LAB_VAD_START_DURATION_MS] ?: 250).coerceIn(32, 2000),
          vadEndThreshold = (prefs[LAB_VAD_END_THRESHOLD] ?: 0.35f).coerceIn(0.05f, 0.90f),
          vadEndSilenceMs = (prefs[LAB_VAD_END_SILENCE_MS] ?: 1200).coerceIn(100, 4000),
          emotionBaselineResetAt = prefs[LAB_EMOTION_BASELINE_RESET_AT] ?: 0L,
          callStopListeningOnPipeClose = prefs[LAB_CALL_STOP_LISTENING_ON_PIPE_CLOSE] ?: false,
        )
      }
    }

  suspend fun updateLabMicTestPreferences(
    transform: (LabMicTestPreferences) -> LabMicTestPreferences
  ) {
    val current = labMicTestPreferencesFlow.first()
    val updated = transform(current)
    context.secureKeyDataStore.edit { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      if (isLabs) {
        prefs[LABS_SANDBOX_RECORD_ALONGSIDE_RECOGNIZER] = updated.recordAlongsideRecognizer
        prefs[LABS_SANDBOX_MIC_TEST_MODE_V2] = if (updated.micTestMode == "A") "A" else "B"
        prefs[LABS_SANDBOX_SAVE_WAV_CLIPS] = updated.saveWavClips
        prefs[LABS_SANDBOX_VAD_START_THRESHOLD] = updated.vadStartThreshold.coerceIn(0.05f, 0.95f)
        prefs[LABS_SANDBOX_VAD_START_DURATION_MS] = updated.vadStartDurationMs.coerceIn(32, 2000)
        prefs[LABS_SANDBOX_VAD_END_THRESHOLD] = updated.vadEndThreshold.coerceIn(0.05f, 0.90f)
        prefs[LABS_SANDBOX_VAD_END_SILENCE_MS] = updated.vadEndSilenceMs.coerceIn(100, 4000)
        prefs[LABS_SANDBOX_EMOTION_BASELINE_RESET_AT] = updated.emotionBaselineResetAt
        prefs[LABS_SANDBOX_CALL_STOP_LISTENING_ON_PIPE_CLOSE] = updated.callStopListeningOnPipeClose
      } else {
        prefs[LAB_RECORD_ALONGSIDE_RECOGNIZER] = updated.recordAlongsideRecognizer
        prefs[LAB_MIC_TEST_MODE_V2] = if (updated.micTestMode == "A") "A" else "B"
        prefs[LAB_SAVE_WAV_CLIPS] = updated.saveWavClips
        prefs[LAB_VAD_START_THRESHOLD] = updated.vadStartThreshold.coerceIn(0.05f, 0.95f)
        prefs[LAB_VAD_START_DURATION_MS] = updated.vadStartDurationMs.coerceIn(32, 2000)
        prefs[LAB_VAD_END_THRESHOLD] = updated.vadEndThreshold.coerceIn(0.05f, 0.90f)
        prefs[LAB_VAD_END_SILENCE_MS] = updated.vadEndSilenceMs.coerceIn(100, 4000)
        prefs[LAB_EMOTION_BASELINE_RESET_AT] = updated.emotionBaselineResetAt
        prefs[LAB_CALL_STOP_LISTENING_ON_PIPE_CLOSE] = updated.callStopListeningOnPipeClose
      }
    }
  }

  suspend fun saveGeminiKey(plainKey: String) {
    val trimmed = plainKey.trim()
    val encrypted = if (trimmed.isEmpty()) "" else KeystoreCrypto.encrypt(trimmed)
    context.secureKeyDataStore.edit { prefs -> prefs[ENC_GEMINI_KEY] = encrypted }
  }

  suspend fun saveElevenLabsKey(plainKey: String) {
    val trimmed = plainKey.trim()
    val encrypted = if (trimmed.isEmpty()) "" else KeystoreCrypto.encrypt(trimmed)
    context.secureKeyDataStore.edit { prefs -> prefs[ENC_ELEVEN_KEY] = encrypted }
  }

  suspend fun saveTabletServerUrl(rawUrl: String): Result<String> {
    val clean = rawUrl.replace("\r", "").replace("\n", "").trim()
    val effective = if (clean.isEmpty()) DEFAULT_TABLET_SERVER_URL else clean
    val validated = TabletDoors.validate(effective).getOrElse {
      return Result.failure(IllegalArgumentException(TabletDoors.URL_RULE))
    }
    context.secureKeyDataStore.edit { prefs -> prefs[TABLET_SERVER_URL] = validated }
    return Result.success(validated)
  }

  suspend fun saveTabletAppToken(rawToken: String) {
    val clean = rawToken.replace("\r", "").replace("\n", "").trim()
    val encrypted = if (clean.isEmpty()) "" else KeystoreCrypto.encrypt(clean)
    context.secureKeyDataStore.edit { prefs -> prefs[ENC_TABLET_APP_TOKEN] = encrypted }
  }

  suspend fun saveGoogleAccountProfile(email: String, pictureUrl: String) {
    context.secureKeyDataStore.edit { prefs ->
      prefs[GOOGLE_ACCOUNT_EMAIL] = email.trim()
      prefs[GOOGLE_ACCOUNT_PICTURE_URL] = pictureUrl.trim()
    }
  }

  suspend fun clearTabletAuthAndProfile() {
    context.secureKeyDataStore.edit { prefs ->
      prefs[ENC_TABLET_APP_TOKEN] = ""
      prefs[GOOGLE_ACCOUNT_EMAIL] = ""
      prefs[GOOGLE_ACCOUNT_PICTURE_URL] = ""
    }
  }

  suspend fun getGeminiKey(): String = geminiKeyFlow.first()

  suspend fun getElevenLabsKey(): String = elevenLabsKeyFlow.first()

  suspend fun getTabletServerUrl(): String {
    // A phone that saved the old address (TabletDoors.OLD_MCP_PATH) moves over once, without retyping it.
    val stored = context.secureKeyDataStore.data.first()[TABLET_SERVER_URL]
    if (stored != null && stored.trim().endsWith(TabletDoors.OLD_MCP_PATH)) {
      val migrated = TabletDoors.migrate(stored)
      context.secureKeyDataStore.edit { prefs -> prefs[TABLET_SERVER_URL] = migrated }
    }
    return tabletServerUrlFlow.first()
  }

  suspend fun getTabletAppToken(): String = tabletAppTokenFlow.first()

  suspend fun redact(text: String): String {
    val gKey = getGeminiKey()
    val eKey = getElevenLabsKey()
    val tToken = getTabletAppToken()
    return redactText(text, gKey, eKey, tToken)
  }

  suspend fun updateVoicePreferences(transform: (VoicePreferences) -> VoicePreferences) {
    val current = voicePreferencesFlow.first()
    val updated = transform(current)
    context.secureKeyDataStore.edit { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      if (isLabs) {
        prefs[LABS_VOICE_ID] = updated.voiceId
        prefs[LABS_VOICE_NAME] = updated.voiceName
        prefs[LABS_VOICE_CATEGORY] = updated.voiceCategory
        prefs[LABS_READ_ALOUD_MODEL] = updated.readAloudModelId
        prefs[LABS_LIVE_MODEL] = updated.liveModelId
        prefs[LABS_STABILITY] = updated.stability
        prefs[LABS_SIMILARITY_BOOST] = updated.similarityBoost
        prefs[LABS_USE_SPEAKER_BOOST] = updated.useSpeakerBoost
        prefs[LABS_STYLE] = updated.style
        prefs[LABS_SPEED] = updated.speed
        prefs[LABS_CLONE_STRENGTH] = updated.cloneStrength
        prefs[LABS_IS_PRO_CLONE] = updated.isProfessionalClone
        prefs[LABS_TEXT_NORM] = updated.textNormalization
        prefs[LABS_OUTPUT_FORMAT] = updated.outputFormat
        prefs[LABS_SEND_AUDIO_TAGS] = updated.sendAudioTags
        prefs[LABS_STT_LANGUAGE] = updated.sttLanguage
        prefs[LABS_PREFER_ON_DEVICE] = updated.preferOnDeviceRecognition
        prefs[LABS_KEEP_SCREEN_ON_LIVE] = updated.keepScreenOnInLive
        prefs[LABS_USE_EARBUD_MIC_LIVE] = updated.useEarbudMicInLive
        prefs[LABS_INTERRUPT_BY_VOICE_LIVE] = updated.interruptByVoiceInLive
        prefs[LABS_ECHO_CANCEL_LIVE] = updated.echoCancelInLive
        prefs[LABS_OPEN_IN_LIVE] = updated.openInLive
        prefs[LABS_VIBRATE_ON_LIVE_CHANGES] = updated.vibrateOnLiveChanges
        prefs[LIVE_TIP_SEEN] = updated.liveTipSeen
      } else {
        prefs[VOICE_ID] = updated.voiceId
        prefs[VOICE_NAME] = updated.voiceName
        prefs[VOICE_CATEGORY] = updated.voiceCategory
        prefs[READ_ALOUD_MODEL] = updated.readAloudModelId
        prefs[LIVE_MODEL] = updated.liveModelId
        prefs[STABILITY] = updated.stability
        prefs[SIMILARITY_BOOST] = updated.similarityBoost
        prefs[USE_SPEAKER_BOOST] = updated.useSpeakerBoost
        prefs[STYLE] = updated.style
        prefs[SPEED] = updated.speed
        prefs[CLONE_STRENGTH] = updated.cloneStrength
        prefs[IS_PRO_CLONE] = updated.isProfessionalClone
        prefs[TEXT_NORM] = updated.textNormalization
        prefs[OUTPUT_FORMAT] = updated.outputFormat
        prefs[SEND_AUDIO_TAGS] = updated.sendAudioTags
        prefs[STT_LANGUAGE] = updated.sttLanguage
        prefs[PREFER_ON_DEVICE] = updated.preferOnDeviceRecognition
        prefs[KEEP_SCREEN_ON_LIVE] = updated.keepScreenOnInLive
        prefs[USE_EARBUD_MIC_LIVE] = updated.useEarbudMicInLive
        prefs[INTERRUPT_BY_VOICE_LIVE] = updated.interruptByVoiceInLive
        prefs[ECHO_CANCEL_LIVE] = updated.echoCancelInLive
        prefs[OPEN_IN_LIVE] = updated.openInLive
        prefs[VIBRATE_ON_LIVE_CHANGES] = updated.vibrateOnLiveChanges
        prefs[LIVE_TIP_SEEN] = updated.liveTipSeen
      }
    }
    com.example.audio.MicSharingRecorder.bargeInEnabled = updated.interruptByVoiceInLive
    com.example.audio.MicSharingRecorder.echoCancelEnabled = updated.echoCancelInLive
  }

  suspend fun savePresetsJson(json: String) {
    context.secureKeyDataStore.edit { prefs -> prefs[PRESETS_JSON] = json }
  }

  val disabledLayersFlow: Flow<Set<String>> =
    context.secureKeyDataStore.data.map { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      val raw = if (isLabs) prefs[LABS_DISABLED_LAYERS] else prefs[DISABLED_LAYERS]
      raw
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.toSet()
        ?: emptySet()
    }

  val layerLockOverridesFlow: Flow<Map<String, Boolean>> =
    context.secureKeyDataStore.data.map { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      val raw = if (isLabs) prefs[LABS_LAYER_LOCK_OVERRIDES] else prefs[LAYER_LOCK_OVERRIDES]
      val map = mutableMapOf<String, Boolean>()
      raw
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.contains(":") }
        ?.forEach { entry ->
          val parts = entry.split(":", limit = 2)
          val k = parts[0].trim()
          val v = parts[1].trim().toBooleanStrictOrNull()
          if (k.isNotEmpty() && v != null) {
            map[k] = v
          }
        }
      map
    }

  suspend fun setLayerEnabled(layerKey: String, enabled: Boolean) {
    val cleanKey = layerKey.trim()
    if (cleanKey.isEmpty()) return
    context.secureKeyDataStore.edit { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      val prefKey = if (isLabs) LABS_DISABLED_LAYERS else DISABLED_LAYERS
      val current =
        prefs[prefKey]
          ?.split(",")
          ?.map { it.trim() }
          ?.filter { it.isNotEmpty() }
          ?.toMutableSet()
          ?: mutableSetOf()
      if (enabled) {
        current.remove(cleanKey)
      } else {
        current.add(cleanKey)
      }
      prefs[prefKey] = current.joinToString(",")
    }
  }

  suspend fun setLayerLockOverride(layerKey: String, locked: Boolean?) {
    val cleanKey = layerKey.trim()
    if (cleanKey.isEmpty()) return
    context.secureKeyDataStore.edit { prefs ->
      val isLabs = prefs[ACTIVE_UI_MODE] == "LABS"
      val prefKey = if (isLabs) LABS_LAYER_LOCK_OVERRIDES else LAYER_LOCK_OVERRIDES
      val current = mutableMapOf<String, Boolean>()
      prefs[prefKey]
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.contains(":") }
        ?.forEach { entry ->
          val parts = entry.split(":", limit = 2)
          val k = parts[0].trim()
          val v = parts[1].trim().toBooleanStrictOrNull()
          if (k.isNotEmpty() && v != null) {
            current[k] = v
          }
        }
      if (locked == null) {
        current.remove(cleanKey)
      } else {
        current[cleanKey] = locked
      }
      prefs[prefKey] = current.entries.joinToString(",") { "${it.key}:${it.value}" }
    }
  }
}
