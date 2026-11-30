// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { useQuery } from "@tanstack/react-query";
import { apiFetch, apiFetchBlob } from "./api-client";
import {
  BUILTIN_TEMPLATES,
  normalizeBuilderDocument,
  normalizeBuilderDocuments,
  normalizeBuilderTemplates,
  normalizeCopilotResponse,
  normalizeSaveToProfile,
} from "./resume-builder";
import type {
  BuilderTemplate,
  CopilotRequest,
  CopilotResponse,
  ResumeBuilderDocument,
  ResumeBuilderState,
  SaveToProfileResult,
} from "./types";

// --- Resume Builder --------------------------------------------------------
// Same-origin BFF calls through apiFetch, so the 401-refresh behaviour is
// identical to every other BFF call. The BFF proxies 1:1 to the backend
// /resume-builder/* paths (see src/app/api/resume-builder/**).

/**
 * GET /resume-builder/templates. Falls back to the built-in Modern /
 * Classic / Minimal templates when the backend list is unavailable, so
 * the gallery always renders — the fallback is content, not user data,
 * and a failed list must not block building a resume.
 */
export async function fetchBuilderTemplates(): Promise<BuilderTemplate[]> {
  try {
    const raw = await apiFetch<unknown>("/resume-builder/templates");
    const templates = normalizeBuilderTemplates(raw);
    return templates.length > 0 ? templates : BUILTIN_TEMPLATES;
  } catch {
    return BUILTIN_TEMPLATES;
  }
}

export function useBuilderTemplates() {
  return useQuery({
    queryKey: ["resume-builder", "templates"],
    queryFn: () => fetchBuilderTemplates(),
  });
}

/** POST multipart /resume-builder/parse — returns the parsed document. */
export async function parseBuilderResume(
  file: File,
): Promise<ResumeBuilderDocument> {
  const form = new FormData();
  form.append("file", file);
  const raw = await apiFetch<unknown>("/resume-builder/parse", {
    method: "POST",
    body: form,
  });
  return normalizeBuilderDocument(raw);
}

/** GET /resume-builder/documents — the user's documents, newest first. */
export async function fetchBuilderDocuments(): Promise<ResumeBuilderDocument[]> {
  const raw = await apiFetch<unknown>("/resume-builder/documents");
  return normalizeBuilderDocuments(raw);
}

export function useBuilderDocuments(options?: { enabled?: boolean }) {
  return useQuery({
    queryKey: ["resume-builder", "documents"],
    queryFn: () => fetchBuilderDocuments(),
    enabled: options?.enabled ?? true,
  });
}

/** POST /resume-builder/documents — create a document from state. */
export async function createBuilderDocument(input: {
  state: ResumeBuilderState;
  templateId: string;
  title?: string;
}): Promise<ResumeBuilderDocument> {
  const raw = await apiFetch<unknown>("/resume-builder/documents", {
    method: "POST",
    body: JSON.stringify(input),
  });
  return normalizeBuilderDocument(raw);
}

/** GET /resume-builder/documents/{id} — load a document (?documentId=). */
export async function fetchBuilderDocument(
  id: string,
): Promise<ResumeBuilderDocument> {
  const raw = await apiFetch<unknown>(
    `/resume-builder/documents/${encodeURIComponent(id)}`,
  );
  return normalizeBuilderDocument(raw);
}

/** PUT /resume-builder/documents/{id} — save state / template / title. */
export async function updateBuilderDocument(
  id: string,
  patch: {
    state?: ResumeBuilderState;
    templateId?: string;
    title?: string;
  },
): Promise<ResumeBuilderDocument> {
  const raw = await apiFetch<unknown>(
    `/resume-builder/documents/${encodeURIComponent(id)}`,
    { method: "PUT", body: JSON.stringify(patch) },
  );
  return normalizeBuilderDocument(raw);
}

/** POST /resume-builder/documents/{id}/copilot — 3–5 rewrite options. */
export async function requestCopilot(
  id: string,
  input: CopilotRequest,
): Promise<CopilotResponse> {
  const raw = await apiFetch<unknown>(
    `/resume-builder/documents/${encodeURIComponent(id)}/copilot`,
    { method: "POST", body: JSON.stringify(input) },
  );
  return normalizeCopilotResponse(raw);
}



/**
 * GET /resume-builder/documents/{id}/export?format=pdf|docx — the file
 * plus its server filename. The caller triggers the browser download.
 */
export async function exportBuilderDocument(
  id: string,
  format: "pdf" | "docx",
): Promise<{ blob: Blob; filename: string }> {
  return apiFetchBlob(
    `/resume-builder/documents/${encodeURIComponent(id)}/export?format=${format}`,
  );
}

/** POST .../save-to-profile {label} — returns the saved resume id. */
export async function saveBuilderDocumentToProfile(
  id: string,
  label: string,
): Promise<SaveToProfileResult> {
  const raw = await apiFetch<unknown>(
    `/resume-builder/documents/${encodeURIComponent(id)}/save-to-profile`,
    { method: "POST", body: JSON.stringify({ label }) },
  );
  return normalizeSaveToProfile(raw);
}
