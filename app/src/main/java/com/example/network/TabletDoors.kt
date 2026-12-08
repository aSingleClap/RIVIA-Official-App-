package com.example.network

/**
 * One place for the tablet server's door addresses (refactor piece 4).
 *
 * Rivia's MCP door is /rivia/v1/mcp. The phone's plain HTTP routes live under /phone/v1/<route>,
 * and sign-in is /phone/v1/login. The old /app/... names are gone from the server, so nothing else
 * in the app may use them. OLD_MCP_PATH is only here to move an old saved address over.
 */
object TabletDoors {
  const val RIVIA_MCP_PATH = "/rivia/v1/mcp"
  const val PHONE_PREFIX = "/phone/v1"
  const val OLD_MCP_PATH = "/app/mcp"
  const val DEFAULT_SERVER_URL = "https://mcp.rivia.observer/rivia/v1/mcp"
  const val URL_RULE = "Server URL must start with https:// and end in /rivia/v1/mcp"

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
}
