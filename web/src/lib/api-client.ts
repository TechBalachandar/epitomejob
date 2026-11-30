// API transport for the whole app: the BFF fetch wrapper (Bearer
// token, single 401-refresh retry), the single-flight token
// refresh, and the Blob variant for file exports. Domain modules
// (api-auth, api-jobs, ...) build on apiFetch / apiFetchBlob;
// components import from ./api, which re-exports them all.
import { useAuthStore } from "./auth-store";
import type { AuthResponse } from "./types";
import { filenameFromContentDisposition } from "./resume-builder";

const BFF = "/api";

export class ApiError extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

// --- Token refresh (single-flight) ---------------------------------------
// Concurrent 401s share one refresh call: the first caller starts it, the
// rest await the same promise. Exported for tests.
let refreshPromise: Promise<boolean> | null = null;

export function refreshAccessToken(): Promise<boolean> {
  if (refreshPromise) return refreshPromise;
  refreshPromise = (async () => {
    try {
      const res = await fetch(`${BFF}/auth/refresh`, {
        method: "POST",
        credentials: "same-origin",
      });
      if (!res.ok) return false;
      const data = (await res.json()) as AuthResponse;
      // Restore the full session, not just the token: the refresh
      // response carries the user identity, so a page reload re-hydrates
      // the store (userId/email/role) as well as the access token. For
      // the 401-retry path this is a no-op (same user); for a reload it
      // is what keeps the user logged in. Logout always clears the
      // refresh cookie, so a refresh can never re-login a logged-out user.
      useAuthStore.getState().login({
        userId: data.userId,
        email: data.email,
        role: data.role,
        accessToken: data.accessToken,
      });
      return true;
    } catch {
      return false;
    }
  })();
  void refreshPromise.finally(() => {
    refreshPromise = null;
  });
  return refreshPromise;
}

/** Restore the session on app load: refresh via the httpOnly cookie and
 * re-hydrate the user. Returns true when a session is now active. The
 * AppShell redirects to /login only when this returns false — a reload
 * with a live refresh cookie keeps the user on the same page. */
export async function restoreSession(): Promise<boolean> {
  const ok = await refreshAccessToken();
  return ok && useAuthStore.getState().isAuthenticated;
}

export async function apiFetch<T>(
  path: string,
  init: RequestInit = {},
  retried = false,
): Promise<T> {
  const token = useAuthStore.getState().accessToken;
  const headers = new Headers(init.headers);
  if (!(init.body instanceof FormData)) {
    headers.set("Content-Type", "application/json");
  }
  if (token) headers.set("Authorization", `Bearer ${token}`);
  const res = await fetch(`${BFF}${path}`, {
    ...init,
    headers,
    credentials: "same-origin",
  });
  // Expired access token: refresh once (via the httpOnly cookie) and retry.
  // Auth endpoints are excluded — a 401 there means bad credentials, and
  // refreshing would only loop. A failed refresh ends the session.
  if (res.status === 401 && !retried && !path.startsWith("/auth/")) {
    const ok = await refreshAccessToken();
    if (ok) return apiFetch<T>(path, init, true);
    useAuthStore.getState().logout();
  }
  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const body = (await res.json()) as { message?: string; error?: string };
      message = body.message ?? body.error ?? message;
    } catch {
      // keep the generic message when the body is not JSON
    }
    throw new ApiError(res.status, message);
  }
  if (res.status === 204) return undefined as T;
  return (await res.json()) as T;
}

// Blob variant of apiFetch: same Bearer + single 401-refresh retry, but
// the body is returned as a Blob (export endpoints return a file, not JSON).
export async function apiFetchBlob(
  path: string,
  retried = false,
): Promise<{ blob: Blob; filename: string }> {
  const token = useAuthStore.getState().accessToken;
  const headers = new Headers();
  if (token) headers.set("Authorization", `Bearer ${token}`);
  const res = await fetch(`${BFF}${path}`, {
    headers,
    credentials: "same-origin",
  });
  if (res.status === 401 && !retried) {
    const ok = await refreshAccessToken();
    if (ok) return apiFetchBlob(path, true);
    useAuthStore.getState().logout();
  }
  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const body = (await res.json()) as { message?: string; error?: string };
      message = body.message ?? body.error ?? message;
    } catch {
      // keep the generic message when the body is not JSON
    }
    throw new ApiError(res.status, message);
  }
  const blob = await res.blob();
  return {
    blob,
    filename: filenameFromContentDisposition(
      res.headers.get("content-disposition"),
      `resume.${path.includes("format=docx") ? "docx" : "pdf"}`,
    ),
  };
}
