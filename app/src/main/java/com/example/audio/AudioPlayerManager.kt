package com.example.audio

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.example.network.ElevenLabsClient
import com.example.security.SecureKeyRepository
import com.example.util.TextAudioTagProcessor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared ExoPlayer & Transient Audio Focus Manager.
 *
 * Fix #2: Every public AudioPlayerManager method switches to Dispatchers.Main itself
 * so ExoPlayer is never touched off the main thread even when called from Dispatchers.IO.
 * Fix #8: An ElevenLabs model fallback is a notice, not an error.
 * Fix #9: Audio tags are kept only for eleven_v3*, eleven_v4, and eleven_v4_turbo.
 */
class AudioPlayerManager(
  private val context: Context,
  private val keyRepository: SecureKeyRepository,
  private val elevenLabsClient: ElevenLabsClient,
) {
  companion object {
    @Volatile private var INSTANCE: AudioPlayerManager? = null

    fun getInstance(
      context: Context,
      keyRepository: SecureKeyRepository = SecureKeyRepository(context.applicationContext),
      elevenLabsClient: ElevenLabsClient = ElevenLabsClient(),
    ): AudioPlayerManager {
      return INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: AudioPlayerManager(
                context = context.applicationContext,
                keyRepository = keyRepository,
                elevenLabsClient = elevenLabsClient,
              )
              .also { INSTANCE = it }
        }
    }
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

  private val _isSpeaking = MutableStateFlow(false)
  val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

  private val _speakingMessageId = MutableStateFlow<String?>(null)
  val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

  private val _lastAudioError = MutableStateFlow<String?>(null)
  val lastAudioError: StateFlow<String?> = _lastAudioError.asStateFlow()

  private val _lastAudioNotice = MutableStateFlow<String?>(null)
  val lastAudioNotice: StateFlow<String?> = _lastAudioNotice.asStateFlow()

  private val _playbackAudioLevel = MutableStateFlow(0f)
  val playbackAudioLevel: StateFlow<Float> = _playbackAudioLevel.asStateFlow()
  @Volatile private var meterPcmEncoding: Int = C.ENCODING_PCM_16BIT

  private val exceptionHandler =
    CoroutineExceptionHandler { _, throwable ->
      if (throwable !is CancellationException) {
        Log.e("AudioPlayerManager", "Voice playback error: ${throwable.message}", throwable)
        _lastAudioError.value = throwable.message ?: "Couldn't play Rivia's voice. Try again."
        _isSpeaking.value = false
        _speakingMessageId.value = null
      }
    }

  private val scope =
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)

  private data class QueuedSpokenLine(
    val messageId: String?,
    val rawMarkdown: String,
    val isLiveChannel: Boolean,
  )

  private var exoPlayer: ExoPlayer? = null
  private var synthesisJob: Job? = null
  private var allChunksEnqueued = true
  private var pausedByTransientFocusLoss = false
  private var liveSessionHoldsFocus = false
  private var currentPlaybackIsLive = false
  private var onQueueFinishedCallback: (() -> Unit)? = null
  private val tempFiles = mutableListOf<File>()

  // Sentence queue for Live streaming mode
  private var livePreviousText: String? = null
  private val liveSentenceChannel = Channel<String>(Channel.UNLIMITED)
  private var liveQueueJob: Job? = null
  private val pendingQueuedLines = mutableListOf<QueuedSpokenLine>()

  // Dec 6 (Jordan: "a playback navigation bar ... giving the option to skip around spoken playback", and a notification
  // to control it when he leaves the app): where she is in a read-aloud, and his pause.
  private var timeline: PlaybackTimeline? = null
  private var playbackTitle = ""
  private var playbackMessageId: String? = null
  private var playbackFinished = false
  private var tickerJob: Job? = null
  private val _isPausedByUser = MutableStateFlow(false)
  /** He paused her (bar, notification); a new clip arriving doesn't start her again. Typed read-aloud and Live. */
  val isPausedByUser: StateFlow<Boolean> = _isPausedByUser.asStateFlow()
  private val _playback = MutableStateFlow<SpokenPlayback?>(null)
  /** Her typed read-aloud, for the playback bar and the notification; null when nothing is loaded (and during Live). */
  val playback: StateFlow<SpokenPlayback?> = _playback.asStateFlow()

  @Volatile var shouldHoldLiveQueuedLineProvider: (() -> Boolean)? = null
  @Volatile var onLiveTurnStreamSentencesCompleted: (() -> Unit)? = null
  @Volatile var onLiveQueuedLineStarted: ((String) -> Unit)? = null
  @Volatile var onAllLivePlaybackDrained: (() -> Unit)? = null

  private val focusChangeListener =
    AudioManager.OnAudioFocusChangeListener { focusChange ->
      scope.launch(Dispatchers.Main.immediate) {
        try {
          when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
              // Pause Rivia and resume where she left off when focus returns
              val player = exoPlayer
              if (player != null && (player.isPlaying || _isSpeaking.value)) {
                pausedByTransientFocusLoss = true
                player.pause()
              }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
              // Resume where she left off if paused by transient focus loss
              if (pausedByTransientFocusLoss) {
                pausedByTransientFocusLoss = false
                exoPlayer?.play()
              }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
              // Permanent focus loss stops her playback
              pausedByTransientFocusLoss = false
              stopPlaybackInternalOnMain(
                abandonFocus = !liveSessionHoldsFocus,
                clearPendingQueue = true,
                applyLiveTailGate = false,
              )
            }
          }
        } catch (_: Throwable) {}
      }
    }

  private val audioFocusRequest: AudioFocusRequest =
    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
      .setAudioAttributes(
        PlatformAudioAttributes.Builder()
          .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
          .setContentType(PlatformAudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
      )
      .setAcceptsDelayedFocusGain(true)
      .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
      .build()

  @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
  private fun getOrCreatePlayerOnMain(): ExoPlayer {
    exoPlayer?.let { return it }

    val loadControl =
      DefaultLoadControl.Builder()
        .setBufferDurationsMs(
          /* minBufferMs = */ 2500,
          /* maxBufferMs = */ 15000,
          /* bufferForPlaybackMs = */ 250,
          /* bufferForPlaybackAfterRebufferMs = */ 500,
        )
        .build()

    val media3AudioAttributes =
      AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
        .build()

    val playbackMeterSink =
      object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
          meterPcmEncoding = encoding
        }

        override fun handleBuffer(buffer: ByteBuffer) {
          try {
            if (!_isSpeaking.value) {
              _playbackAudioLevel.value = 0f
              return
            }
            val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val rem = dup.remaining()
            if (rem < 4) return
            var sumSq = 0.0
            var samples = 0
            when (meterPcmEncoding) {
              C.ENCODING_PCM_16BIT -> {
                val totalShorts = rem / 2
                val step = (totalShorts / 96).coerceAtLeast(1)
                var idx = 0
                val basePos = dup.position()
                while (idx < totalShorts) {
                  val s = dup.getShort(basePos + idx * 2).toFloat() / 32768f
                  sumSq += (s * s).toDouble()
                  samples++
                  idx += step
                }
              }
              C.ENCODING_PCM_FLOAT -> {
                val totalFloats = rem / 4
                val step = (totalFloats / 96).coerceAtLeast(1)
                var idx = 0
                val basePos = dup.position()
                while (idx < totalFloats) {
                  val s = dup.getFloat(basePos + idx * 4)
                  if (s.isFinite()) {
                    sumSq += (s * s).toDouble()
                    samples++
                  }
                  idx += step
                }
              }
            }
            if (samples > 0) {
              val rms = sqrt(sumSq / samples.toDouble()).toFloat()
              val norm = ((rms - 0.008f) / 0.21f).coerceIn(0f, 1f)
              val prev = _playbackAudioLevel.value
              _playbackAudioLevel.value =
                if (norm >= prev) prev * 0.40f + norm * 0.60f else prev * 0.72f + norm * 0.28f
            }
          } catch (_: Throwable) {}
        }
      }

    val renderersFactory =
      object : DefaultRenderersFactory(context.applicationContext) {
        override fun buildAudioSink(
          context: Context,
          enableFloatOutput: Boolean,
          enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
          return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf(TeeAudioProcessor(playbackMeterSink)))
            .build()
        }
      }

    return ExoPlayer.Builder(context.applicationContext, renderersFactory)
      .setLoadControl(loadControl)
      .build()
      .apply {
        setAudioAttributes(media3AudioAttributes, /* handleAudioFocus = */ false)
        addListener(
          object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
              if (playbackState == Player.STATE_ENDED && allChunksEnqueued) {
                onAllPlaybackCompletedOnMain()
              }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
              if (isPlaying) {
                _isSpeaking.value = true
                if (liveSessionHoldsFocus || currentPlaybackIsLive) {
                  MicSharingRecorder.setLivePlaybackActive(true)
                }
              } else {
                _playbackAudioLevel.value = 0f
                if (
                  playbackState == Player.STATE_ENDED &&
                    allChunksEnqueued &&
                    !pausedByTransientFocusLoss
                ) {
                  onAllPlaybackCompletedOnMain()
                }
              }
            }

            override fun onPlayerError(error: PlaybackException) {
              Log.e("AudioPlayerManager", "Audio playback error: ${error.message}", error)
              _playbackAudioLevel.value = 0f
              _lastAudioError.value = "Couldn't play Rivia's voice. Try again."
              if (allChunksEnqueued) {
                onAllPlaybackCompletedOnMain()
              }
            }
          }
        )
      }
      .also { exoPlayer = it }
  }

  private fun updatePlayerAudioAttributesForModeOnMain(player: ExoPlayer, isLive: Boolean) {
    val useVoiceComm = isLive && MicSharingRecorder.echoCancelEnabled
    val desiredUsage = if (useVoiceComm) C.USAGE_VOICE_COMMUNICATION else C.USAGE_MEDIA
    if (player.audioAttributes.usage != desiredUsage) {
      val attrs =
        AudioAttributes.Builder()
          .setUsage(desiredUsage)
          .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
          .build()
      player.setAudioAttributes(attrs, /* handleAudioFocus = */ false)
    }
  }

  private fun enqueueAudioFileOnMain(audioFile: File, firstChunkStarted: Boolean): Boolean {
    val player = getOrCreatePlayerOnMain()
    val isLive = liveSessionHoldsFocus || currentPlaybackIsLive
    updatePlayerAudioAttributesForModeOnMain(player, isLive)
    val mediaItem = MediaItem.fromUri(Uri.fromFile(audioFile))
    if (isLive) {
      MicSharingRecorder.setLivePlaybackActive(true)
    }
    if (!firstChunkStarted) {
      if (!liveSessionHoldsFocus) {
        requestTransientFocus()
      }
      player.setMediaItem(mediaItem)
      player.prepare()
      if (!pausedByTransientFocusLoss && !_isPausedByUser.value) {
        player.play()
      }
      return true
    } else {
      val wasEnded = player.playbackState == Player.STATE_ENDED
      val newIndex = player.mediaItemCount
      player.addMediaItem(mediaItem)
      if (wasEnded) {
        player.seekTo(newIndex, 0L)
      }
      if (player.playbackState == Player.STATE_IDLE) {
        player.prepare()
      }
      if (!pausedByTransientFocusLoss && !_isPausedByUser.value && !player.isPlaying) {
        player.play()
      }
      return true
    }
  }

  private fun requestTransientFocus(): Boolean {
    return try {
      val res = audioManager.requestAudioFocus(audioFocusRequest)
      res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
        res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
    } catch (_: Throwable) {
      false
    }
  }

  private fun abandonTransientFocus() {
    try {
      audioManager.abandonAudioFocusRequest(audioFocusRequest)
    } catch (_: Throwable) {}
  }

  /**
   * Fix #2: Public Live focus method switches to Main thread itself.
   */
  fun acquireLiveSessionAudioFocus() {
    scope.launch(Dispatchers.Main.immediate) {
      liveSessionHoldsFocus = true
      requestTransientFocus()
    }
  }

  /**
   * Fix #2: Public Live focus method switches to Main thread itself.
   */
  fun releaseLiveSessionAudioFocus() {
    scope.launch(Dispatchers.Main.immediate) {
      liveSessionHoldsFocus = false
      MicSharingRecorder.clearLivePlaybackGateImmediate()
      stopPlaybackInternalOnMain(
        abandonFocus = true,
        clearPendingQueue = true,
        applyLiveTailGate = false,
      )
    }
  }

  fun clearError() {
    scope.launch(Dispatchers.Main.immediate) {
      _lastAudioError.value = null
      _lastAudioNotice.value = null
    }
  }

  /**
   * Fix #2: Switches to Main thread itself before touching ExoPlayer or playback state.
   */
  fun speakMarkdownMessage(
    messageId: String?,
    rawMarkdown: String,
    isLiveChannel: Boolean = false,
    onFinished: (() -> Unit)? = null,
    onError: ((String) -> Unit)? = null,
  ) {
    scope.launch(Dispatchers.Main.immediate) {
      if (messageId != null && _speakingMessageId.value == messageId && _isSpeaking.value) {
        stopPlaybackInternalOnMain(
          abandonFocus = !liveSessionHoldsFocus,
          clearPendingQueue = true,
          applyLiveTailGate = isLiveChannel || liveSessionHoldsFocus,
        )
        return@launch
      }
      speakMarkdownMessageInternalOnMain(
        messageId = messageId,
        rawMarkdown = rawMarkdown,
        isLiveChannel = isLiveChannel,
        onFinished = onFinished,
        onError = onError,
        clearPendingQueue = true,
      )
    }
  }

  private fun speakMarkdownMessageInternalOnMain(
    messageId: String?,
    rawMarkdown: String,
    isLiveChannel: Boolean,
    onFinished: (() -> Unit)?,
    onError: ((String) -> Unit)?,
    clearPendingQueue: Boolean,
  ) {
    try {
      stopPlaybackInternalOnMain(
        abandonFocus = !liveSessionHoldsFocus,
        clearPendingQueue = clearPendingQueue,
        applyLiveTailGate = false,
      )
      _lastAudioError.value = null
      _lastAudioNotice.value = null
      _speakingMessageId.value = messageId
      currentPlaybackIsLive = isLiveChannel || liveSessionHoldsFocus
      onQueueFinishedCallback = onFinished

      synthesisJob =
        scope.launch(Dispatchers.Main) {
          var firstChunkStarted = false
          try {
            val apiKey = keyRepository.getElevenLabsKey()
            val voicePrefs = keyRepository.voicePreferencesFlow.first()
            if (apiKey.isBlank()) {
              val msg = "Rivia's voice key is missing. Add it in Dev mode → Settings → Keys."
              _lastAudioError.value = msg
              _speakingMessageId.value = null
              onError?.invoke(msg)
              onAllPlaybackCompletedOnMain(hadAudioStarted = false)
              return@launch
            }
            if (voicePrefs.voiceId.isBlank()) {
              val msg =
                "No voice picked for Rivia. Go to Settings → Voice → Her voice → Change."
              _lastAudioError.value = msg
              _speakingMessageId.value = null
              onError?.invoke(msg)
              onAllPlaybackCompletedOnMain(hadAudioStarted = false)
              return@launch
            }

            var activeModelId =
              if (isLiveChannel) voicePrefs.liveModelId else voicePrefs.readAloudModelId
            val keepTags =
              voicePrefs.sendAudioTags &&
                TextAudioTagProcessor.modelSupportsAudioTags(activeModelId)

            val speakable =
              TextAudioTagProcessor.toSpeakableText(
                markdown = rawMarkdown,
                keepAudioTags = keepTags,
              )
            val sentences = TextAudioTagProcessor.splitIntoSentences(speakable)
            if (sentences.isEmpty()) {
              _speakingMessageId.value = null
              onAllPlaybackCompletedOnMain(hadAudioStarted = false)
              return@launch
            }

            allChunksEnqueued = false
            _isSpeaking.value = true
            if (currentPlaybackIsLive) {
              MicSharingRecorder.setLivePlaybackActive(true)
            } else {
              timeline = PlaybackTimeline(sentences.map { it.length })
              playbackTitle = speakable.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(90).orEmpty()
              playbackMessageId = messageId
              playbackFinished = false
              publishPlayback()
              startPlaybackTicker()
            }

            var prevText: String? = null

            for ((index, sentence) in sentences.withIndex()) {
              val result =
                elevenLabsClient.streamSentenceToFile(
                  apiKey = apiKey,
                  voicePrefs = voicePrefs,
                  modelId = activeModelId,
                  text = sentence,
                  previousText = prevText,
                  cacheDir = context.cacheDir,
                )

              result.fold(
                onSuccess = { chunk ->
                  // Fix #8: Model fallback is a notice, not an error
                  if (!chunk.fallbackNotice.isNullOrBlank()) {
                    _lastAudioNotice.value = chunk.fallbackNotice
                  }
                  if (chunk.usedModelId.isNotBlank()) {
                    activeModelId = chunk.usedModelId
                  }
                  if (!chunk.skippedEmpty && chunk.audioFile != null) {
                    tempFiles.add(chunk.audioFile)
                    val clipMs =
                      if (timeline != null) withContext(Dispatchers.IO) { clipDurationMs(chunk.audioFile) } else null
                    firstChunkStarted =
                      enqueueAudioFileOnMain(chunk.audioFile, firstChunkStarted)
                    timeline?.addReady(clipMs)
                    publishPlayback()
                    prevText = sentence
                  } else {
                    timeline?.dropNext()
                  }
                },
                onFailure = { err ->
                  timeline?.truncateToReady()
                  Log.e("AudioPlayerManager", "ElevenLabs synthesis failed: ${err.message}", err)
                  val msg =
                    err.message ?: "Rivia's voice service didn't answer. Check your internet."
                  _lastAudioError.value = msg
                  onError?.invoke(msg)
                  allChunksEnqueued = true
                  if (!firstChunkStarted) {
                    onAllPlaybackCompletedOnMain(hadAudioStarted = false)
                  }
                  return@launch
                },
              )
              if (index == sentences.lastIndex) {
                allChunksEnqueued = true
                val player = exoPlayer
                if (
                  !firstChunkStarted ||
                    (player != null &&
                      !player.isPlaying &&
                      player.playbackState == Player.STATE_ENDED &&
                      !pausedByTransientFocusLoss)
                ) {
                  onAllPlaybackCompletedOnMain(hadAudioStarted = firstChunkStarted)
                }
              }
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Throwable) {
            Log.e("AudioPlayerManager", "Voice synthesis error: ${e.message}", e)
            val msg = e.message ?: "Couldn't play Rivia's voice. Try again."
            _lastAudioError.value = msg
            onError?.invoke(msg)
            allChunksEnqueued = true
            if (!firstChunkStarted) {
              onAllPlaybackCompletedOnMain(hadAudioStarted = false)
            }
          }
        }
    } catch (e: Throwable) {
      Log.e("AudioPlayerManager", "Voice playback error: ${e.message}", e)
      val msg = e.message ?: "Couldn't play Rivia's voice. Try again."
      _lastAudioError.value = msg
      _isSpeaking.value = false
      _speakingMessageId.value = null
      onError?.invoke(msg)
    }
  }

  /**
   * Fix #2 & Fix #8: Switches to Main thread itself, and reports model fallback as a notice
   * (onNotice) rather than an error so no error tone plays, no strike is added, and the mic reopens.
   */
  fun startLiveTurnStream(
    onTurnPlaybackFinished: () -> Unit,
    onNotice: (String) -> Unit,
    onError: (String) -> Unit,
    onFirstAudioStarted: (() -> Unit)? = null,
  ) {
    scope.launch(Dispatchers.Main.immediate) {
      try {
        stopPlaybackInternalOnMain(
          abandonFocus = false,
          clearPendingQueue = false,
          applyLiveTailGate = false,
        )
        allChunksEnqueued = false
        livePreviousText = null
        currentPlaybackIsLive = true
        onQueueFinishedCallback = onTurnPlaybackFinished

        liveQueueJob =
          scope.launch(Dispatchers.Main) {
            var firstChunkStarted = false
            try {
              val apiKey = keyRepository.getElevenLabsKey()
              val voicePrefs = keyRepository.voicePreferencesFlow.first()
              var activeLiveModelId = voicePrefs.liveModelId

              for (rawSentence in liveSentenceChannel) {
                if (rawSentence == "__END_OF_TURN__") {
                  allChunksEnqueued = true
                  onLiveTurnStreamSentencesCompleted?.invoke()
                  val player = exoPlayer
                  if (
                    !firstChunkStarted ||
                      (player != null &&
                        !player.isPlaying &&
                        player.playbackState == Player.STATE_ENDED &&
                        !pausedByTransientFocusLoss)
                  ) {
                    onAllPlaybackCompletedOnMain(hadAudioStarted = firstChunkStarted)
                  }
                  break
                }

                if (apiKey.isBlank() || voicePrefs.voiceId.isBlank()) {
                  onError(
                    if (apiKey.isBlank())
                      "Rivia's voice key is missing. Add it in Dev mode → Settings → Keys."
                    else "No voice picked for Rivia. Go to Settings → Voice → Her voice → Change."
                  )
                  allChunksEnqueued = true
                  onLiveTurnStreamSentencesCompleted?.invoke()
                  onAllPlaybackCompletedOnMain(hadAudioStarted = firstChunkStarted)
                  break
                }

                val keepTags =
                  voicePrefs.sendAudioTags &&
                    TextAudioTagProcessor.modelSupportsAudioTags(activeLiveModelId)
                val speakable =
                  TextAudioTagProcessor.toSpeakableText(
                    markdown = rawSentence,
                    keepAudioTags = keepTags,
                  )
                if (speakable.isBlank()) continue

                _isSpeaking.value = true
                MicSharingRecorder.setLivePlaybackActive(true)
                val res =
                  elevenLabsClient.streamSentenceToFile(
                    apiKey = apiKey,
                    voicePrefs = voicePrefs,
                    modelId = activeLiveModelId,
                    text = speakable,
                    previousText = livePreviousText,
                    cacheDir = context.cacheDir,
                  )

                res.fold(
                  onSuccess = { chunk ->
                    // Fix #8: Model fallback is a notice, not an error!
                    if (!chunk.fallbackNotice.isNullOrBlank()) {
                      onNotice(chunk.fallbackNotice)
                    }
                    if (chunk.usedModelId.isNotBlank()) {
                      activeLiveModelId = chunk.usedModelId
                    }
                    if (!chunk.skippedEmpty && chunk.audioFile != null) {
                      tempFiles.add(chunk.audioFile)
                      val wasStarted = firstChunkStarted
                      firstChunkStarted =
                        enqueueAudioFileOnMain(chunk.audioFile, firstChunkStarted)
                      if (!wasStarted && firstChunkStarted) {
                        onFirstAudioStarted?.invoke()
                      }
                      livePreviousText = speakable
                    }
                  },
                  onFailure = { err ->
                    Log.e("AudioPlayerManager", "ElevenLabs synthesis failed: ${err.message}", err)
                    onError(
                      err.message ?: "Rivia's voice service didn't answer. Check your internet."
                    )
                    allChunksEnqueued = true
                    onLiveTurnStreamSentencesCompleted?.invoke()
                    if (!firstChunkStarted) {
                      onAllPlaybackCompletedOnMain(hadAudioStarted = false)
                    }
                  },
                )
              }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Throwable) {
              Log.e("AudioPlayerManager", "Live voice playback error: ${e.message}", e)
              onError(e.message ?: "Couldn't play Rivia's voice. Try again.")
              allChunksEnqueued = true
              onLiveTurnStreamSentencesCompleted?.invoke()
              onAllPlaybackCompletedOnMain(hadAudioStarted = firstChunkStarted)
            }
          }
      } catch (e: Throwable) {
        Log.e("AudioPlayerManager", "Live audio stream initialization error: ${e.message}", e)
        onError(e.message ?: "Couldn't play Rivia's voice. Try again.")
      }
    }
  }

  /**
   * Fix #2: Switches to Main thread itself.
   */
  fun enqueueLiveSentence(sentence: String) {
    scope.launch(Dispatchers.Main.immediate) {
      liveSentenceChannel.trySend(sentence)
    }
  }

  /**
   * Fix #2: Switches to Main thread itself.
   */
  fun finishLiveTurnEnqueuing() {
    scope.launch(Dispatchers.Main.immediate) {
      liveSentenceChannel.trySend("__END_OF_TURN__")
    }
  }

  /**
   * Fix #2: Switches to Main thread itself.
   */
  fun playPreviewUrl(url: String) {
    scope.launch(Dispatchers.Main.immediate) {
      try {
        stopPlaybackInternalOnMain(
          abandonFocus = !liveSessionHoldsFocus,
          clearPendingQueue = true,
          applyLiveTailGate = false,
        )
        requestTransientFocus()
        allChunksEnqueued = true
        currentPlaybackIsLive = false
        _isSpeaking.value = true
        val player = getOrCreatePlayerOnMain()
        player.setMediaItem(MediaItem.fromUri(Uri.parse(url)))
        player.prepare()
        player.play()
      } catch (e: Throwable) {
        _lastAudioError.value = "Preview playback error: ${e.message}"
        _isSpeaking.value = false
      }
    }
  }

  /**
   * Plays a saved local WAV clip from Settings > Lab on the Main thread (or stops if already playing).
   */
  fun playLocalWavFile(filePath: String) {
    scope.launch(Dispatchers.Main.immediate) {
      try {
        val tagId = "wav:$filePath"
        if (_speakingMessageId.value == tagId && _isSpeaking.value) {
          stopPlaybackInternalOnMain(
            abandonFocus = !liveSessionHoldsFocus,
            clearPendingQueue = true,
            applyLiveTailGate = false,
          )
          return@launch
        }
        val wavFile = File(filePath)
        if (!wavFile.exists() || wavFile.length() == 0L) {
          _lastAudioError.value = "Saved WAV clip no longer exists on disk."
          return@launch
        }
        stopPlaybackInternalOnMain(
          abandonFocus = !liveSessionHoldsFocus,
          clearPendingQueue = true,
          applyLiveTailGate = false,
        )
        requestTransientFocus()
        allChunksEnqueued = true
        currentPlaybackIsLive = false
        _speakingMessageId.value = tagId
        _isSpeaking.value = true
        val player = getOrCreatePlayerOnMain()
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(wavFile)))
        player.prepare()
        player.play()
      } catch (e: Throwable) {
        _lastAudioError.value = "WAV playback error: ${e.message}"
        _isSpeaking.value = false
        _speakingMessageId.value = null
      }
    }
  }

  suspend fun playShortErrorTone() =
    withContext(Dispatchers.Default) {
      try {
        val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        toneGen.startTone(ToneGenerator.TONE_PROP_NACK, 180)
        kotlinx.coroutines.delay(200)
        toneGen.release()
      } catch (_: Throwable) {}
    }

  /**
   * Queues a spoken line after whatever Rivia is currently saying (never cutting her off)
   * and while Jordan is mid-sentence in Live, or speaks it immediately if neither is active.
   */
  fun enqueueOrSpeakLineWithoutInterrupting(
    messageId: String? = null,
    rawMarkdown: String,
    isLiveChannel: Boolean = true,
  ) {
    scope.launch(Dispatchers.Main.immediate) {
      if (rawMarkdown.isBlank()) return@launch
      val busy =
        _isSpeaking.value ||
          synthesisJob?.isActive == true ||
          liveQueueJob?.isActive == true ||
          exoPlayer?.isPlaying == true
      val holdForUserTurn =
        isLiveChannel && (shouldHoldLiveQueuedLineProvider?.invoke() == true)
      if (busy || holdForUserTurn) {
        pendingQueuedLines.add(QueuedSpokenLine(messageId, rawMarkdown, isLiveChannel))
      } else {
        if (isLiveChannel) {
          onLiveQueuedLineStarted?.invoke(rawMarkdown)
        }
        speakMarkdownMessageInternalOnMain(
          messageId = messageId,
          rawMarkdown = rawMarkdown,
          isLiveChannel = isLiveChannel,
          onFinished = null,
          onError = null,
          clearPendingQueue = false,
        )
      }
    }
  }

  /**
   * Plays any held Live lines once Jordan's turn has ended.
   */
  fun drainHeldLiveQueuedLinesIfReady() {
    scope.launch(Dispatchers.Main.immediate) {
      if (pendingQueuedLines.isEmpty()) return@launch
      val busy =
        _isSpeaking.value ||
          synthesisJob?.isActive == true ||
          liveQueueJob?.isActive == true ||
          exoPlayer?.isPlaying == true
      if (busy) return@launch
      val nextItem = pendingQueuedLines.first()
      if (nextItem.isLiveChannel && shouldHoldLiveQueuedLineProvider?.invoke() == true) {
        return@launch
      }
      val popped = pendingQueuedLines.removeAt(0)
      if (popped.isLiveChannel) {
        onLiveQueuedLineStarted?.invoke(popped.rawMarkdown)
      }
      speakMarkdownMessageInternalOnMain(
        messageId = popped.messageId,
        rawMarkdown = popped.rawMarkdown,
        isLiveChannel = popped.isLiveChannel,
        onFinished = null,
        onError = null,
        clearPendingQueue = false,
      )
    }
  }

  /**
   * Fix #2: Switches to Main thread itself.
   */
  fun stopPlayback() {
    scope.launch(Dispatchers.Main.immediate) {
      stopPlaybackInternalOnMain(
        abandonFocus = !liveSessionHoldsFocus,
        clearPendingQueue = true,
        applyLiveTailGate = false,
      )
    }
  }

  private fun stopPlaybackInternalOnMain(
    abandonFocus: Boolean,
    clearPendingQueue: Boolean = true,
    applyLiveTailGate: Boolean = false,
  ) {
    if (clearPendingQueue) {
      pendingQueuedLines.clear()
    }
    clearPlayback()
    synthesisJob?.cancel()
    synthesisJob = null
    liveQueueJob?.cancel()
    liveQueueJob = null
    while (liveSentenceChannel.tryReceive().isSuccess) {
      // drain channel
    }
    onQueueFinishedCallback = null
    pausedByTransientFocusLoss = false
    allChunksEnqueued = false
    val wasLivePlayback = currentPlaybackIsLive || liveSessionHoldsFocus
    currentPlaybackIsLive = false
    try {
      exoPlayer?.stop()
      exoPlayer?.clearMediaItems()
    } catch (_: Throwable) {}
    allChunksEnqueued = true
    _isSpeaking.value = false
    _playbackAudioLevel.value = 0f
    _speakingMessageId.value = null
    if (wasLivePlayback) {
      if (applyLiveTailGate) {
        MicSharingRecorder.setLivePlaybackActive(false, tailMs = MicSharingRecorder.LIVE_PLAYBACK_TAIL_MS)
      } else {
        MicSharingRecorder.clearLivePlaybackGateImmediate()
      }
    }
    cleanupTempFiles()
    if (abandonFocus) {
      abandonTransientFocus()
    }
  }

  private fun onAllPlaybackCompletedOnMain(hadAudioStarted: Boolean = true) {
    onLiveTurnStreamSentencesCompleted?.invoke()
    if (pendingQueuedLines.isNotEmpty()) {
      val nextItem = pendingQueuedLines.first()
      val holdForUser =
        nextItem.isLiveChannel && (shouldHoldLiveQueuedLineProvider?.invoke() == true)
      if (!holdForUser) {
        val popped = pendingQueuedLines.removeAt(0)
        val savedCallback = onQueueFinishedCallback
        if (popped.isLiveChannel) {
          onLiveQueuedLineStarted?.invoke(popped.rawMarkdown)
        }
        speakMarkdownMessageInternalOnMain(
          messageId = popped.messageId,
          rawMarkdown = popped.rawMarkdown,
          isLiveChannel = popped.isLiveChannel,
          onFinished = savedCallback,
          onError = null,
          clearPendingQueue = false,
        )
        return
      }
    }
    val wasLive = currentPlaybackIsLive || liveSessionHoldsFocus
    currentPlaybackIsLive = false
    _isSpeaking.value = false
    _playbackAudioLevel.value = 0f
    _speakingMessageId.value = null
    pausedByTransientFocusLoss = false
    if (wasLive) {
      if (hadAudioStarted) {
        MicSharingRecorder.setLivePlaybackActive(false, tailMs = MicSharingRecorder.LIVE_PLAYBACK_TAIL_MS)
      } else {
        MicSharingRecorder.setLivePlaybackActive(false, tailMs = 0L)
      }
    }
    // Dec 6: a finished read-aloud stays loaded (its clips kept) so the bar can play it again or go back to a part,
    // until something else plays; Live and failed starts are cleared as before
    val keepForReplay = !wasLive && hadAudioStarted && timeline != null && (exoPlayer?.mediaItemCount ?: 0) > 0
    if (keepForReplay) {
      playbackFinished = true
      _isPausedByUser.value = false
      publishPlayback()
    } else {
      clearPlayback()
      cleanupTempFiles()
    }
    if (!liveSessionHoldsFocus) {
      abandonTransientFocus()
    }
    val cb = onQueueFinishedCallback
    onQueueFinishedCallback = null
    cb?.invoke()
    if (wasLive) {
      onAllLivePlaybackDrained?.invoke()
    }
  }

  /** Dec 6: pause her (the playback bar, the notification). Play goes on from the same place. */
  fun pausePlayback() {
    scope.launch(Dispatchers.Main.immediate) {
      val p = exoPlayer ?: return@launch
      if (_playback.value == null && !_isSpeaking.value) return@launch
      _isPausedByUser.value = true
      p.pause()
      publishPlayback()
    }
  }

  /** Dec 6: go on from where she was paused; a finished read-aloud plays again from the start. */
  fun resumePlayback() {
    scope.launch(Dispatchers.Main.immediate) {
      val p = exoPlayer ?: return@launch
      if (playbackFinished) {
        restartFinishedAt(0, 0L)
        return@launch
      }
      if (_playback.value == null && !_isSpeaking.value) return@launch
      _isPausedByUser.value = false
      if (!liveSessionHoldsFocus) requestTransientFocus()
      if (p.playbackState == Player.STATE_IDLE) p.prepare()
      p.play()
      publishPlayback()
    }
  }

  fun togglePausePlayback() {
    scope.launch(Dispatchers.Main.immediate) {
      val playing = exoPlayer?.isPlaying == true && !_isPausedByUser.value
      if (playing) pausePlayback() else resumePlayback()
    }
  }

  /** Dec 6: jump to a point in the whole read-aloud (kept within the part that's made so far). */
  fun seekPlayback(overallMs: Long) {
    scope.launch(Dispatchers.Main.immediate) {
      val t = timeline ?: return@launch
      val (index, offset) = t.locate(overallMs) ?: return@launch
      if (playbackFinished) {
        restartFinishedAt(index, offset)
        return@launch
      }
      exoPlayer?.seekTo(index, offset)
      publishPlayback()
    }
  }

  /** Dec 6: the next sentence (+1) or back one (-1; more than 1.5 s into a sentence, back to its start). */
  fun skipSentence(delta: Int) {
    scope.launch(Dispatchers.Main.immediate) {
      val t = timeline ?: return@launch
      val p = exoPlayer ?: return@launch
      if (playbackFinished) {
        if (delta < 0) t.skipTarget(t.readyCount - 1, Long.MAX_VALUE, delta)?.let { restartFinishedAt(it, 0L) }
        return@launch
      }
      val index = p.currentMediaItemIndex
      val target = t.skipTarget(index, p.currentPosition, delta) ?: return@launch
      if (delta > 0 && target <= index) return@launch
      p.seekTo(target, 0L)
      publishPlayback()
    }
  }

  private fun restartFinishedAt(index: Int, offsetMs: Long) {
    val p = exoPlayer ?: return
    playbackFinished = false
    _isPausedByUser.value = false
    if (!liveSessionHoldsFocus) requestTransientFocus()
    _speakingMessageId.value = playbackMessageId
    _isSpeaking.value = true
    if (p.playbackState == Player.STATE_IDLE) p.prepare()
    p.seekTo(index, offsetMs)
    p.play()
    startPlaybackTicker()
    publishPlayback()
  }

  private fun publishPlayback() {
    val t = timeline
    if (t == null) {
      _playback.value = null
      return
    }
    val p = exoPlayer
    val last = (t.readyCount - 1).coerceAtLeast(0)
    val index = if (playbackFinished) last else (p?.currentMediaItemIndex ?: 0).coerceIn(0, last)
    val position =
      when {
        playbackFinished -> t.readyMs()
        t.readyCount == 0 -> 0L
        else -> t.overall(index, p?.currentPosition ?: 0L)
      }
    _playback.value =
      SpokenPlayback(
        messageId = playbackMessageId,
        title = playbackTitle,
        sentenceCount = t.sentenceCount,
        readyCount = t.readyCount,
        currentIndex = index,
        positionMs = position.coerceIn(0L, t.totalMs()),
        readyMs = t.readyMs(),
        totalMs = t.totalMs(),
        isPlaying = p?.isPlaying == true,
        isPaused = _isPausedByUser.value,
        finished = playbackFinished,
      )
  }

  private fun startPlaybackTicker() {
    if (tickerJob?.isActive == true) return
    tickerJob =
      scope.launch(Dispatchers.Main) {
        while (isActive && timeline != null && !playbackFinished) {
          publishPlayback()
          delay(200L)
        }
      }
  }

  private fun clearPlayback() {
    tickerJob?.cancel()
    tickerJob = null
    timeline = null
    playbackTitle = ""
    playbackMessageId = null
    playbackFinished = false
    _isPausedByUser.value = false
    _playback.value = null
  }

  private fun clipDurationMs(file: File): Long? =
    runCatching {
      val r = android.media.MediaMetadataRetriever()
      try {
        r.setDataSource(file.absolutePath)
        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
      } finally {
        r.release()
      }
    }.getOrNull()

  private fun cleanupTempFiles() {
    val copy = tempFiles.toList()
    tempFiles.clear()
    scope.launch(Dispatchers.IO) {
      copy.forEach { runCatching { it.delete() } }
    }
  }
}
