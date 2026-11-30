// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, apiFetch } from "./api-client";
import type { Approval, ResumeItem, TrackerDto, TrackerStatus } from "./types";

// --- W2: Tracker ------------------------------------------------------------

export function useTracker() {
  return useQuery({
    queryKey: ["tracker", "me"],
    queryFn: () => apiFetch<TrackerDto[]>("/tracker"),
  });
}

export async function fetchTracker(): Promise<TrackerDto[]> {
  return apiFetch<TrackerDto[]>("/tracker");
}

/** Save a job to the tracker (SAVED). A 409 means an entry already exists — return it. */
export async function saveJob(jobId: string, resumeId?: string | null): Promise<TrackerDto> {
  try {
    return await apiFetch<TrackerDto>("/tracker", {
      method: "POST",
      body: JSON.stringify(resumeId ? { jobId, resumeId } : { jobId }),
    });
  } catch (err) {
    if (err instanceof ApiError && err.status === 409) {
      const existing = (await fetchTracker()).find((t) => t.jobId === jobId);
      if (existing) return existing;
    }
    throw err;
  }
}

export function useSaveJob() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { jobId: string; resumeId?: string | null }) =>
      saveJob(input.jobId, input.resumeId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["tracker", "me"] });
    },
  });
}

export async function updateTrackerEntry(
  id: string,
  patch: { status?: TrackerStatus; notes?: string },
): Promise<TrackerDto> {
  return apiFetch<TrackerDto>(`/tracker/${id}`, {
    method: "PUT",
    body: JSON.stringify(patch),
  });
}

export function useUpdateTracker() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { id: string; patch: { status?: TrackerStatus; notes?: string } }) =>
      updateTrackerEntry(input.id, input.patch),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["tracker", "me"] });
    },
  });
}

export async function deleteTrackerEntry(id: string): Promise<void> {
  await apiFetch<void>(`/tracker/${id}`, { method: "DELETE" });
}

export function useDeleteTracker() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => deleteTrackerEntry(id),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["tracker", "me"] });
    },
  });
}


// --- W2: Apply flow (contract §6) ------------------------------------------
// 1. Ensure a tracker entry (SAVED) for the job, using the user's first
//    READY resume id when one exists. 2. Propose a MARK_AS_APPLIED approval
//    whose payload carries {jobId, resumeId, trackerId}. Nothing is sent
//    until the user approves it in the Approvals inbox; on approval the
//    approvals page flips the tracker entry to APPLIED.
export async function applyForJob(jobId: string, resumeId?: string | null): Promise<Approval> {
  // W6: an explicitly selected resume wins; otherwise the first READY one.
  let selectedResumeId = resumeId ?? null;
  if (!selectedResumeId) {
    const resumes = await apiFetch<ResumeItem[]>("/resumes/me");
    selectedResumeId = resumes.find((r) => r.status === "READY")?.id ?? null;
  }
  const entry = await saveJob(jobId, selectedResumeId);
  return apiFetch<Approval>("/approvals", {
    method: "POST",
    body: JSON.stringify({
      action: "MARK_AS_APPLIED",
      payload: JSON.stringify({ jobId, resumeId: selectedResumeId, trackerId: entry.id }),
    }),
  });
}

export function useApplyJob() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: string | { jobId: string; resumeId?: string | null }) =>
      typeof input === "string"
        ? applyForJob(input)
        : applyForJob(input.jobId, input.resumeId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["tracker", "me"] });
      void queryClient.invalidateQueries({ queryKey: ["approvals", "pending"] });
    },
  });
}
