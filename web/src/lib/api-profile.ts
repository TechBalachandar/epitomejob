// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useAuthStore } from "./auth-store";
import { apiFetch } from "./api-client";
import type { Profile, ProfileUpdate } from "./types";

// --- Profile ---------------------------------------------------------------

export function useProfile() {
  // The key carries the user id (P0 #16): a cached profile for one user
  // must never be served to another user after an account switch. The
  // query is disabled when signed out, so a logout (userId -> null) does
  // not trigger a refetch for the logged-out user.
  const userId = useAuthStore((s) => s.userId);
  return useQuery({
    queryKey: ["profile", "me", userId],
    queryFn: () => apiFetch<Profile>("/profiles/me"),
    enabled: userId !== null,
  });
}

export function useUpdateProfile() {
  const queryClient = useQueryClient();
  const userId = useAuthStore((s) => s.userId);
  return useMutation({
    mutationFn: (patch: ProfileUpdate) => updateProfile(patch),
    onSuccess: (profile) => {
      queryClient.setQueryData(["profile", "me", userId], profile);
    },
  });
}

/** Plain PUT /profiles/me (used by the approvals page for UPDATE_PROFILE). */
export async function updateProfile(patch: ProfileUpdate): Promise<Profile> {
  return apiFetch<Profile>("/profiles/me", {
    method: "PUT",
    body: JSON.stringify(patch),
  });
}
