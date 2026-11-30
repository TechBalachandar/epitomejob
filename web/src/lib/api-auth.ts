// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useAuthStore } from "./auth-store";
import { apiFetch } from "./api-client";
import { clearCachedUserData } from "./query-client";
import type { AuthResponse } from "./types";

// --- Auth -----------------------------------------------------------------

export async function loginRequest(input: {
  email: string;
  password: string;
}): Promise<AuthResponse> {
  const session = await apiFetch<AuthResponse>("/auth/login", {
    method: "POST",
    body: JSON.stringify(input),
  });
  // A new identity is signing in: drop everything cached for the previous
  // user so no stale row (resumes, profile, tracker) can be shown to them.
  clearCachedUserData();
  return session;
}

export async function registerRequest(input: {
  email: string;
  fullName: string;
  password: string;
}): Promise<AuthResponse> {
  const session = await apiFetch<AuthResponse>("/auth/register", {
    method: "POST",
    body: JSON.stringify(input),
  });
  clearCachedUserData();
  return session;
}

/** Revoke the refresh token at the backend and clear the local session. */
export async function signOut(): Promise<void> {
  try {
    await apiFetch("/auth/logout", { method: "POST" });
  } catch {
    // Logout is best-effort: the local session is cleared either way.
  }
  useAuthStore.getState().logout();
  // Drop every cached query so the next login starts from an empty cache
  // and the signed-out user's data never lingers in memory.
  clearCachedUserData();
}
