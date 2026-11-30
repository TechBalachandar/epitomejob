// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  ResumeBuilderDocument,
} from "./types";
import { normalizeBuilderDocument } from "./resume-builder-normalize";

// --- Resume list (home) ----------------------------------------------------
// The list endpoint returns full documents; the home only needs id/title/
// template/updatedAt, but it normalises the whole document so opening one
// never needs a second fetch.

export function normalizeBuilderDocuments(raw: unknown): ResumeBuilderDocument[] {
  const list = Array.isArray(raw)
    ? raw
    : Array.isArray((raw as Record<string, unknown> | null)?.documents)
      ? ((raw as Record<string, unknown>).documents as unknown[])
      : [];
  return list.map((item) => normalizeBuilderDocument(item));
}

/** Case-insensitive title search for the Recent Resumes list. */
export function filterBuilderDocuments(
  docs: ResumeBuilderDocument[],
  query: string,
): ResumeBuilderDocument[] {
  const q = query.trim().toLowerCase();
  if (!q) return docs;
  return docs.filter((d) => (d.title ?? "").toLowerCase().includes(q));
}

export type BuilderDocumentsSort = "recent" | "title";

/** Recent = updatedAt desc (nulls last); title = A–Z. */
export function sortBuilderDocuments(
  docs: ResumeBuilderDocument[],
  sort: BuilderDocumentsSort,
): ResumeBuilderDocument[] {
  const copy = [...docs];
  if (sort === "title") {
    return copy.sort((a, b) =>
      (a.title ?? "").localeCompare(b.title ?? ""),
    );
  }
  return copy.sort((a, b) => {
    const at = a.updatedAt ? new Date(a.updatedAt).getTime() : 0;
    const bt = b.updatedAt ? new Date(b.updatedAt).getTime() : 0;
    return bt - at;
  });
}
