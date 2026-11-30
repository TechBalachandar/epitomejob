// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useAuthStore } from "./auth-store";
import { apiFetch } from "./api-client";
import type { ResumeItem } from "./types";

// --- Resumes ---------------------------------------------------------------

export function useResumes(enabled = true) {
  // The key carries the user id (P0 #16): a cached resume list for one
  // user must never be served to another user after an account switch.
  // The ["resumes", "me"] invalidations in the upload/rename mutations
  // still match this key (prefix match), so they keep working. The query
  // is disabled when signed out, so a logout (userId -> null) does not
  // trigger a refetch for the logged-out user.
  const userId = useAuthStore((s) => s.userId);
  return useQuery({
    queryKey: ["resumes", "me", userId],
    queryFn: () => apiFetch<ResumeItem[]>("/resumes/me"),
    enabled: enabled && userId !== null,
  });
}

export function useUploadResume() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: File | { file: File; label?: string }) => {
      const file = input instanceof File ? input : input.file;
      const label = input instanceof File ? undefined : input.label?.trim();
      const form = new FormData();
      form.append("file", file);
      // W6: optional multipart label; empty = omitted (backend: null).
      if (label) form.append("label", label);
      return apiFetch<ResumeItem>("/resumes", { method: "POST", body: form });
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["resumes", "me"] });
    },
  });
}

/** W6: rename a resume's label — PUT /resumes/{id} {label} (1–80 chars). */
export async function renameResume(id: string, label: string): Promise<ResumeItem> {
  return apiFetch<ResumeItem>(`/resumes/${encodeURIComponent(id)}`, {
    method: "PUT",
    body: JSON.stringify({ label }),
  });
}

export function useRenameResume() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { id: string; label: string }) =>
      renameResume(input.id, input.label),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["resumes", "me"] });
    },
  });
}
