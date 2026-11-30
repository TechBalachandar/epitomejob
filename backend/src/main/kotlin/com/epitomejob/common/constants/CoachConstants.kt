package com.epitomejob.common.constants

/**
 * Coach proxy (M7, W3 contract §3) constants: Java → agent-brain.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Coach] re-exports them one-for-one
 * so every existing `AppConstants.Coach.*` reference keeps compiling
 * unchanged.
 */
object CoachConstants {
  /** Agent-brain chat path (relative to app.agent-brain.url). */
  const val CHAT_PATH = "/chat"

  /** Read timeout matches the agent-brain's Ollama timeout (120s). */
  const val AGENT_BRAIN_READ_TIMEOUT_SECONDS = 120
  const val AGENT_BRAIN_CONNECT_TIMEOUT_SECONDS = 10
}
