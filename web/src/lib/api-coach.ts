// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { apiFetch } from "./api-client";
import type { CoachChatResponse } from "./types";

// --- W3: Coach -----------------------------------------------------------
// POST /api/coach/chat → backend POST /coach/chat → agent-brain POST /chat.
// Synchronous; the agent-brain returns the reply, RAG citations and the
// specialists it used (contract §2). The access token is forwarded by
// apiFetch exactly like every other BFF call.
export async function sendCoachMessage(message: string): Promise<CoachChatResponse> {
  return apiFetch<CoachChatResponse>("/coach/chat", {
    method: "POST",
    body: JSON.stringify({ message }),
  });
}
