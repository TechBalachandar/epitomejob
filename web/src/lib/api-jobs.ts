// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useQuery } from "@tanstack/react-query";
import { apiFetch } from "./api-client";
import { buildJobsQuery } from "./jobs";
import type { Job, JobPage, Match } from "./types";

// --- W2: Jobs --------------------------------------------------------------

export interface JobFilters {
  query?: string;
  location?: string;
  workType?: string;
  sponsorsH1b?: boolean;
  /** W6: exact source filter (LINKEDIN / INDEED / MONSTER / NAUKRI / COMPANY / SEED). */
  source?: string;
  page?: number;
  size?: number;
}

export function useJobs(filters: JobFilters = {}, options?: { enabled?: boolean }) {
  const query = buildJobsQuery(filters);
  return useQuery({
    queryKey: ["jobs", filters],
    queryFn: () => apiFetch<JobPage>(`/jobs${query}`),
    enabled: options?.enabled ?? true,
  });
}

export function useJob(id: string | null) {
  return useQuery({
    queryKey: ["jobs", id],
    queryFn: () => apiFetch<Job>(`/jobs/${id}`),
    enabled: !!id,
  });
}


// --- W2: Matches ------------------------------------------------------------
// W6: resumeId selects which resume the matches are scored against.
// No resumeId = the backend's latest READY resume (unchanged behaviour).
export async function fetchMatches(resumeId?: string | null): Promise<Match[]> {
  const suffix = resumeId ? `?resumeId=${encodeURIComponent(resumeId)}` : "";
  return apiFetch<Match[]>(`/matches/me${suffix}`);
}

export function useMatches(resumeId?: string | null) {
  return useQuery({
    queryKey: ["matches", "me", resumeId ?? "latest"],
    queryFn: () => fetchMatches(resumeId),
  });
}

export function useMatch(jobId: string | null, resumeId?: string | null) {
  const suffix = resumeId ? `?resumeId=${encodeURIComponent(resumeId)}` : "";
  return useQuery({
    queryKey: ["matches", jobId, resumeId ?? "latest"],
    queryFn: () => apiFetch<Match>(`/matches/${jobId}${suffix}`),
    enabled: !!jobId,
  });
}
