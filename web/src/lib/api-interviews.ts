// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { apiFetch } from "./api-client";
import type { AnswerDto, QuestionDto, SessionDto } from "./types";

// --- W2: Mock interviews ----------------------------------------------------

export function useInterviewQuestions(jobId: string | null) {
  return useQuery({
    queryKey: ["interviews", "questions", jobId],
    queryFn: () => apiFetch<QuestionDto[]>(`/interviews/questions?jobId=${encodeURIComponent(jobId ?? "")}`),
    enabled: !!jobId,
  });
}

export async function createInterviewSession(jobId: string): Promise<SessionDto> {
  return apiFetch<SessionDto>("/interviews/sessions", {
    method: "POST",
    body: JSON.stringify({ jobId }),
  });
}

export function useCreateInterviewSession() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (jobId: string) => createInterviewSession(jobId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["interviews", "sessions"] });
    },
  });
}

export async function answerInterviewQuestion(
  sessionId: string,
  input: { questionId: string; answerText: string },
): Promise<AnswerDto> {
  return apiFetch<AnswerDto>(`/interviews/sessions/${sessionId}/answers`, {
    method: "POST",
    body: JSON.stringify(input),
  });
}

export function useAnswerInterviewQuestion(sessionId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { questionId: string; answerText: string }) =>
      answerInterviewQuestion(sessionId, input),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["interviews", "sessions", sessionId] });
      void queryClient.invalidateQueries({ queryKey: ["interviews", "sessions"] });
    },
  });
}

export function useInterviewSessions() {
  return useQuery({
    queryKey: ["interviews", "sessions"],
    queryFn: () => apiFetch<SessionDto[]>("/interviews/sessions"),
  });
}

export function useInterviewSession(id: string | null) {
  return useQuery({
    queryKey: ["interviews", "sessions", id],
    queryFn: () => apiFetch<SessionDto>(`/interviews/sessions/${id}`),
    enabled: !!id,
  });
}
