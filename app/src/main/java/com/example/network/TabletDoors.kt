package com.example.network

/**
 * One place for the tablet server's door addresses (refactor pieces 4 and 7).
 *
 * Rivia's MCP door is /rivia/v1/mcp. The phone's plain HTTP routes live under /phone/v1/,
 * grouped into turn/, screens/, and settings/ (plus login and ping). Every client and screen
 * builds its phone URL from here instead of hard-coding a path string of its own.
 * OLD_MCP_PATH is only here to move an old saved address over.
 */
object TabletDoors {
  const val RIVIA_MCP_PATH = "/rivia/v1/mcp"
  const val PHONE_PREFIX = "/phone/v1"
  const val OLD_MCP_PATH = "/app/mcp"
  const val DEFAULT_SERVER_URL = "https://mcp.rivia.observer/rivia/v1/mcp"
  const val URL_RULE = "Server URL must start with https:// and end in /rivia/v1/mcp"

  // Routes that stay at their current paths.
  const val LOGIN = "/phone/v1/login"
  const val PING = "/phone/v1/ping"

  /** Routes that run around each reply (must never hold up a reply). */
  object Turn {
    const val CONTEXT = "/phone/v1/turn/context"
    const val WORDS = "/phone/v1/turn/words"
    const val REPLY = "/phone/v1/turn/reply"
    const val IMAGE = "/phone/v1/turn/image"
    const val USAGE = "/phone/v1/turn/usage"
  }

  /** GET-only routes for cards and lists. */
  object Screens {
    const val EMOTION = "/phone/v1/screens/emotion"
    const val PROGRESS = "/phone/v1/screens/progress"
    const val PROGRESS_USAGE = "/phone/v1/screens/progress/usage"
    const val TRUST = "/phone/v1/screens/trust"
    const val STYLE = "/phone/v1/screens/style"
    const val APPRAISAL = "/phone/v1/screens/appraisal"
    const val TOGGLES = "/phone/v1/screens/toggles"
    const val MEMORY = "/phone/v1/screens/memory"
    const val MEMORY_ITEMS = "/phone/v1/screens/memory/items"
    const val READING = "/phone/v1/screens/reading"
    const val APPS = "/phone/v1/screens/apps"
    const val APPS_PENDING = "/phone/v1/screens/apps/pending"
    const val PLUGIN_RULES = "/phone/v1/screens/plugin_rules"
  }

  /** POST-only routes for Jordan's edits. */
  object Settings {
    const val EMOTION = "/phone/v1/settings/emotion"
    const val PROGRESS = "/phone/v1/settings/progress"
    const val TRUST = "/phone/v1/settings/trust"
    const val TRUST_FEEDBACK = "/phone/v1/settings/trust/feedback"
    const val TRUST_SKILL = "/phone/v1/settings/trust/skill"
    const val TRUST_KILL = "/phone/v1/settings/trust/kill"
    const val STYLE = "/phone/v1/settings/style"
    const val APPRAISAL = "/phone/v1/settings/appraisal"
    const val TOGGLES = "/phone/v1/settings/toggles"
    const val MEMORY_ITEM = "/phone/v1/settings/memory/item"
    const val MEMORY_QUESTION = "/phone/v1/settings/memory/question"
    const val READING = "/phone/v1/settings/reading"
    const val READING_PATTERN = "/phone/v1/settings/reading/pattern"
    const val APPS = "/phone/v1/settings/apps"
    const val APPS_CONFIRM = "/phone/v1/settings/apps/confirm"
    const val PLUGIN_RULES = "/phone/v1/settings/plugin_rules"
    const val PLUGIN_RULES_SUGGESTION = "/phone/v1/settings/plugin_rules/suggestion"
  }

  /** Retired before-reply paths kept only for fallback against older tablets that don't list Turn.CONTEXT. */
  object LegacyFallback {
    const val EMOTION_LINE = "/phone/v1/emotion/line"
    const val MEMORY_CONTEXT = "/phone/v1/memory/context"
  }

  /** Every new path in tablet/rivia_phone_paths.py ROUTE_MAP. */
  val ROUTE_MAP_NEW_PATHS: Set<String> =
    setOf(
      Turn.WORDS,
      Turn.REPLY,
      Turn.IMAGE,
      Turn.USAGE,
      Screens.EMOTION,
      Screens.PROGRESS,
      Screens.PROGRESS_USAGE,
      Screens.TRUST,
      Screens.STYLE,
      Screens.APPRAISAL,
      Screens.TOGGLES,
      Screens.MEMORY,
      Screens.MEMORY_ITEMS,
      Screens.READING,
      Screens.APPS,
      Screens.APPS_PENDING,
      Screens.PLUGIN_RULES,
      Settings.EMOTION,
      Settings.PROGRESS,
      Settings.TRUST,
      Settings.TRUST_FEEDBACK,
      Settings.TRUST_SKILL,
      Settings.TRUST_KILL,
      Settings.STYLE,
      Settings.APPRAISAL,
      Settings.TOGGLES,
      Settings.MEMORY_ITEM,
      Settings.MEMORY_QUESTION,
      Settings.READING,
      Settings.READING_PATTERN,
      Settings.APPS,
      Settings.APPS_CONFIRM,
      Settings.PLUGIN_RULES,
      Settings.PLUGIN_RULES_SUGGESTION,
    )

  /** Strips \r, \n and spaces at the ends; an address ending in the old MCP path moves to the new one. */
  fun migrate(raw: String): String {
    val clean = raw.replace("\r", "").replace("\n", "").trim()
    return if (clean.endsWith(OLD_MCP_PATH)) {
      clean.removeSuffix(OLD_MCP_PATH) + RIVIA_MCP_PATH
    } else {
      clean
    }
  }

  fun validate(raw: String): Result<String> {
    val clean = migrate(raw)
    if (!clean.startsWith("https://") ||
      !clean.endsWith(RIVIA_MCP_PATH) ||
      clean.length <= ("https://" + RIVIA_MCP_PATH).length
    ) {
      return Result.failure(IllegalArgumentException(URL_RULE))
    }
    return Result.success(clean)
  }

  /** The server address without the MCP path, so a route can be added to it. */
  fun origin(cleanMcpUrl: String): String = cleanMcpUrl.removeSuffix(RIVIA_MCP_PATH)

  /** Validates [rawServerUrl] and joins its origin with [path]. */
  fun url(rawServerUrl: String, path: String): Result<String> =
    validate(rawServerUrl).map { origin(it) + path }
}
