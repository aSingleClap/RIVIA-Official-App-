package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities =
    [
      ChatEntity::class,
      MessageEntity::class,
      CachedModelEntity::class,
      RequestLogEntity::class,
      DefaultSettingsEntity::class,
      LayerDraftEntity::class,
      LayerLockEntity::class,
      LayerTestRunEntity::class,
      RuleEventEntity::class,
      LayerSettingsEntity::class,
      VoiceEmotionLogEntity::class,
      TurnDispatchLogEntity::class,
      OutboxItem::class,
    ],
  version = 15,
  exportSchema = true,
)
abstract class RiviaDatabase : RoomDatabase() {
  abstract fun riviaDao(): RiviaDao

  abstract fun outboxDao(): OutboxDao

  companion object {
    @Volatile private var INSTANCE: RiviaDatabase? = null

    val MIGRATION_1_2: Migration =
      object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
          // 1. Alter chats and turn every existing chat into a Lab chat with Run settings untouched
          db.execSQL("ALTER TABLE `chats` ADD COLUMN `isLabChat` INTEGER NOT NULL DEFAULT 0")
          db.execSQL("UPDATE `chats` SET `isLabChat` = 1")
          db.execSQL(
            "ALTER TABLE `chats` ADD COLUMN `riviaProfile` TEXT NOT NULL DEFAULT 'balanced'"
          )
          db.execSQL("ALTER TABLE `chats` ADD COLUMN `pendingH7Notice` TEXT")

          // 2. Alter messages and mark existing messages as Lab
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `chatKind` TEXT NOT NULL DEFAULT 'Rivia'")
          db.execSQL("UPDATE `messages` SET `chatKind` = 'Lab'")
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `profile` TEXT NOT NULL DEFAULT ''")
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `channel` TEXT NOT NULL DEFAULT 'text'")
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `fingerprint` TEXT NOT NULL DEFAULT ''")
          db.execSQL(
            "ALTER TABLE `messages` ADD COLUMN `ruleEventsSummary` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `h7TrimmedFrom` INTEGER")
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `h7TrimmedTo` INTEGER")

          // 3. Alter request_logs
          db.execSQL(
            "ALTER TABLE `request_logs` ADD COLUMN `chatKind` TEXT NOT NULL DEFAULT 'Lab'"
          )
          db.execSQL("ALTER TABLE `request_logs` ADD COLUMN `profile` TEXT NOT NULL DEFAULT ''")
          db.execSQL("ALTER TABLE `request_logs` ADD COLUMN `channel` TEXT NOT NULL DEFAULT ''")
          db.execSQL(
            "ALTER TABLE `request_logs` ADD COLUMN `fingerprint` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL("ALTER TABLE `request_logs` ADD COLUMN `ruleEvents` TEXT NOT NULL DEFAULT ''")

          // 4. Create new layer tables
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `layer_drafts` (`layerKey` TEXT NOT NULL, `jsonContent` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`layerKey`))"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `layer_locks` (`layerKey` TEXT NOT NULL, `pendingCanonicalSha256` TEXT, `lastSeenBundledSha256` TEXT, `mismatchWarning` TEXT, `exportedJson` TEXT, PRIMARY KEY(`layerKey`))"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `layer_test_runs` (`id` TEXT NOT NULL, `testId` TEXT NOT NULL, `profile` TEXT NOT NULL, `fingerprint` TEXT NOT NULL, `passed` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `layerVersionsJson` TEXT NOT NULL, `detailsJson` TEXT NOT NULL, `notes` TEXT NOT NULL, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `rule_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `requestId` TEXT NOT NULL, `chatId` TEXT NOT NULL, `ruleId` TEXT NOT NULL, `eventType` TEXT NOT NULL, `detail` TEXT NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `layer_settings` (`id` INTEGER NOT NULL, `spokenMaxSentences` INTEGER, `h11WatchWordsJson` TEXT NOT NULL, PRIMARY KEY(`id`))"
          )
        }
      }

    val MIGRATION_2_3: Migration =
      object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `voice_emotion_logs` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `requestId` TEXT NOT NULL,
              `mode` TEXT NOT NULL,
              `recognizerOk` INTEGER NOT NULL,
              `recognizerErrorCode` INTEGER,
              `recognizerPackage` TEXT NOT NULL,
              `clipLengthSec` REAL NOT NULL,
              `rms` REAL NOT NULL,
              `peak` REAL NOT NULL,
              `silentCapture` INTEGER NOT NULL,
              `arousal` REAL,
              `dominance` REAL,
              `valence` REAL,
              `inferenceMs` INTEGER,
              `captureStatus` TEXT NOT NULL,
              `wavFilePath` TEXT,
              `errorMessage` TEXT,
              `timestamp` INTEGER NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_voice_emotion_logs_requestId` ON `voice_emotion_logs` (`requestId`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_voice_emotion_logs_timestamp` ON `voice_emotion_logs` (`timestamp`)"
          )
        }
      }

    val MIGRATION_3_4: Migration =
      object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `audioRecordStarted` INTEGER NOT NULL DEFAULT 1"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `pipeBytesWritten` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `partialResultsCount` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `callbacksFired` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `usedPartialFallback` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `vadSpeechDetected` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `vadEndedTurn` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `vadMaxProb` REAL NOT NULL DEFAULT 0.0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `transcriptPreview` TEXT NOT NULL DEFAULT ''"
          )
        }
      }

    val MIGRATION_4_5: Migration =
      object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `finalText` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `pipeCloseToFinalMs` INTEGER"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `lastPartialText` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `transcriptSource` TEXT NOT NULL DEFAULT ''"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `audioSource` TEXT NOT NULL DEFAULT 'VOICE_RECOGNITION'"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `inputDevice` TEXT NOT NULL DEFAULT 'unknown'"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `speechDurationSec` REAL NOT NULL DEFAULT 0.0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `wordCount` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `speakingRateWps` REAL"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `isShortSpeech` INTEGER NOT NULL DEFAULT 0"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `scoredWindowsCount` INTEGER NOT NULL DEFAULT 1"
          )
        }
      }

    val MIGRATION_5_6: Migration =
      object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `turn_dispatch_logs` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `request_id` TEXT NOT NULL,
              `created_at` INTEGER NOT NULL,
              `payload_json` TEXT NOT NULL,
              `triage_json` TEXT,
              `corrected_json` TEXT,
              `tool_name` TEXT,
              `tool_args_json` TEXT,
              `tool_result_json` TEXT,
              `reply_text` TEXT,
              `status` TEXT NOT NULL,
              `error` TEXT,
              `timings_json` TEXT NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_turn_dispatch_logs_request_id` ON `turn_dispatch_logs` (`request_id`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_turn_dispatch_logs_created_at` ON `turn_dispatch_logs` (`created_at`)"
          )
        }
      }

    val MIGRATION_6_7: Migration =
      object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `calibration_label` TEXT"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `rms_after_gain` REAL"
          )
          db.execSQL(
            "ALTER TABLE `voice_emotion_logs` ADD COLUMN `applied_gain_db` REAL"
          )
        }
      }

    val MIGRATION_7_8: Migration =
      object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `schedule_alerts` (
              `id` TEXT NOT NULL,
              `epoch_seconds` INTEGER NOT NULL,
              `trigger_at_ms` INTEGER NOT NULL,
              `local_time` TEXT NOT NULL,
              `spoken_time` TEXT NOT NULL,
              `iso_time` TEXT NOT NULL,
              `fallback_text` TEXT NOT NULL,
              `message_json` TEXT NOT NULL,
              `created_at` INTEGER NOT NULL,
              PRIMARY KEY(`id`)
            )
            """.trimIndent()
          )
        }
      }

    val MIGRATION_8_9: Migration =
      object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `zone_configs` (
              `id` TEXT NOT NULL,
              `spoken_name` TEXT NOT NULL,
              `lat` REAL,
              `lng` REAL,
              `radius_m` REAL NOT NULL,
              `registered` INTEGER NOT NULL,
              `status_note` TEXT NOT NULL,
              `updated_at` INTEGER NOT NULL,
              PRIMARY KEY(`id`)
            )
            """.trimIndent()
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `zone_events` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `place_id` TEXT NOT NULL,
              `spoken_name` TEXT NOT NULL,
              `transition` TEXT NOT NULL,
              `event_time_ms` INTEGER NOT NULL,
              `source` TEXT NOT NULL,
              `is_bounce` INTEGER NOT NULL,
              `ride_id` TEXT,
              `arrival_status` TEXT NOT NULL
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_zone_events_event_time_ms` ON `zone_events` (`event_time_ms`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_zone_events_place_id` ON `zone_events` (`place_id`)"
          )
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `pending_arrival_calls` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `place_id` TEXT NOT NULL,
              `event_time_ms` INTEGER NOT NULL,
              `source` TEXT NOT NULL,
              `ride_id` TEXT,
              `ride_from_place` TEXT,
              `ride_departed_epoch_sec` INTEGER,
              `ride_arrived_epoch_sec` INTEGER,
              `zone_event_id` INTEGER NOT NULL,
              `created_at` INTEGER NOT NULL
            )
            """.trimIndent()
          )
        }
      }

    val MIGRATION_9_10: Migration =
      object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE `zone_configs` ADD COLUMN `custom` INTEGER NOT NULL DEFAULT 0"
          )
        }
      }

    /** Dec 6: each reply keeps the temperament she had for it (null for older replies). */
    val MIGRATION_10_11: Migration =
      object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `temperament` REAL")
        }
      }

    /** Dec 6: messages can carry photos and screenshots (file paths, one per line; "" for none). */
    val MIGRATION_11_12: Migration =
      object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("ALTER TABLE `messages` ADD COLUMN `imagePaths` TEXT NOT NULL DEFAULT ''")
        }
      }

    /**
     * Dec 6 (refactor piece 2, Jordan: "Get rid of zones"): Zones and the leave-by alarms are gone, and so are their
     * tables (alarms, places, enter/exit events, the offline arrival queue). Chats and messages are untouched.
     */
    val MIGRATION_12_13: Migration =
      object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("DROP TABLE IF EXISTS `schedule_alerts`")
          db.execSQL("DROP TABLE IF EXISTS `zone_configs`")
          db.execSQL("DROP TABLE IF EXISTS `zone_events`")
          db.execSQL("DROP TABLE IF EXISTS `pending_arrival_calls`")
        }
      }

    /** Refactor piece 5: persistent outbox for words, reply and photo copies to the tablet. */
    val MIGRATION_13_14: Migration =
      object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `tablet_outbox` (
              `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
              `kind` TEXT NOT NULL,
              `messageId` TEXT NOT NULL,
              `chatId` TEXT,
              `bodyJson` TEXT NOT NULL,
              `createdAtMs` INTEGER NOT NULL,
              `attempts` INTEGER NOT NULL,
              `nextTryAtMs` INTEGER NOT NULL,
              `lastError` TEXT
            )
            """.trimIndent()
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_tablet_outbox_nextTryAtMs` ON `tablet_outbox` (`nextTryAtMs`)"
          )
          db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_tablet_outbox_createdAtMs` ON `tablet_outbox` (`createdAtMs`)"
          )
        }
      }

    /** Dec 13 (app v97): mark assistant replies after recent_notifications for note-only copies and 24 h shrink. */
    val MIGRATION_14_15: Migration =
      object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "ALTER TABLE `messages` ADD COLUMN `afterNotifications` INTEGER NOT NULL DEFAULT 0"
          )
        }
      }

    // Future schema changes must add explicit Migration(from, to) objects here;
    // fallbackToDestructiveMigration is never used so chats are never wiped.
    private val ALL_MIGRATIONS: Array<Migration> =
      arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_10_11,
        MIGRATION_11_12,
        MIGRATION_12_13,
        MIGRATION_13_14,
        MIGRATION_14_15,
      )

    fun getInstance(context: Context): RiviaDatabase {
      return INSTANCE
        ?: synchronized(this) {
          INSTANCE
            ?: Room.databaseBuilder(
                context.applicationContext,
                RiviaDatabase::class.java,
                "rivia_database.db",
              )
              .addMigrations(*ALL_MIGRATIONS)
              .build()
              .also { INSTANCE = it }
        }
    }
  }
}
