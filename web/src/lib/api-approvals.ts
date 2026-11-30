// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { apiFetch } from "./api-client";
import type { Approval } from "./types";

// --- Approvals -------------------------------------------------------------

export function usePendingApprovals(enabled = true) {
  return useQuery({
    queryKey: ["approvals", "pending"],
    queryFn: () => apiFetch<Approval[]>("/approvals/pending"),
    // Polling fallback: the SSE stream sends the pending list once and
    // completes, so the inbox re-reads every 5s to stay fresh.
    refetchInterval: 5_000,
    enabled,
  });
}

export function useProposeApproval() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { action: string; payload: string }) =>
      apiFetch<Approval>("/approvals", {
        method: "POST",
        body: JSON.stringify(input),
      }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["approvals", "pending"] });
    },
  });
}

export function useDecideApproval() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { id: string; decision: "approve" | "reject" }) =>
      apiFetch<Approval>(`/approvals/${input.id}/${input.decision}`, {
        method: "POST",
      }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["approvals", "pending"] });
    },
  });
}
