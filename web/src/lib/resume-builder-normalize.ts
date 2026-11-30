// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  BuilderTemplate,
  CopilotResponse,
  ResumeBuilderDocument,
  ResumeBuilderState,
  SaveToProfileResult,
} from "./types";
import { builtinTemplateById } from "./resume-builder-design";
import { newBuilderItemId } from "./resume-builder-state";

// --- Normalisers (backend shape tolerance) ---------------------------------

function asString(value: unknown): string {
  return typeof value === "string" ? value : "";
}

function asStringArray(value: unknown): string[] {
  if (Array.isArray(value)) return value.filter((v): v is string => typeof v === "string");
  if (typeof value === "string" && value.trim() !== "") return [value];
  return [];
}

/** Bullets may arrive as an array or one newline-separated string. */
function asBullets(value: unknown): string[] {
  if (Array.isArray(value)) return asStringArray(value);
  if (typeof value === "string") {
    return value
      .split(/\n+/)
      .map((line) => line.replace(/^[-•\s]+/, "").trim())
      .filter(Boolean);
  }
  return [];
}

function normalizeState(raw: unknown): ResumeBuilderState {
  const r = (raw ?? {}) as Record<string, unknown>;
  const contact = (r.contact ?? {}) as Record<string, unknown>;
  const experience = Array.isArray(r.experience) ? r.experience : [];
  const education = Array.isArray(r.education) ? r.education : [];
  return {
    contact: {
      fullName: asString(contact.fullName ?? contact.full_name),
      title: asString(contact.title),
      email: asString(contact.email),
      phone: asString(contact.phone),
      location: asString(contact.location),
      linkedin: asString(contact.linkedin),
    },
    summary: asString(r.summary),
    experience: experience.map((item) => {
      const it = (item ?? {}) as Record<string, unknown>;
      return {
        id: asString(it.id) || newBuilderItemId(),
        title: asString(it.title),
        company: asString(it.company),
        startDate: asString(it.startDate ?? it.start_date),
        endDate: asString(it.endDate ?? it.end_date),
        bullets: asBullets(it.bullets),
      };
    }),
    education: education.map((item) => {
      const it = (item ?? {}) as Record<string, unknown>;
      return {
        id: asString(it.id) || newBuilderItemId(),
        school: asString(it.school),
        degree: asString(it.degree),
        startDate: asString(it.startDate ?? it.start_date),
        endDate: asString(it.endDate ?? it.end_date),
      };
    }),
    skills: asStringArray(r.skills),
  };
}

export function normalizeBuilderState(raw: unknown): ResumeBuilderState {
  return normalizeState(raw);
}

/** Accepts {id, templateId, title, state} and the snake_case / documentId aliases. */
export function normalizeBuilderDocument(raw: unknown): ResumeBuilderDocument {
  const r = (raw ?? {}) as Record<string, unknown>;
  const stateRaw = r.state ?? r.resume_state ?? r;
  const id = r.id ?? r.documentId ?? r.document_id ?? null;
  return {
    id: typeof id === "string" && id !== "" ? id : null,
    templateId:
      typeof (r.templateId ?? r.template_id) === "string"
        ? (r.templateId ?? r.template_id) as string
        : null,
    title: typeof r.title === "string" ? r.title : null,
    state: normalizeState(stateRaw),
    createdAt: typeof r.createdAt === "string" ? r.createdAt : null,
    updatedAt: typeof r.updatedAt === "string" ? r.updatedAt : null,
  };
}

export function normalizeBuilderTemplates(raw: unknown): BuilderTemplate[] {
  const list = Array.isArray(raw)
    ? raw
    : Array.isArray((raw as Record<string, unknown> | null)?.templates)
      ? ((raw as Record<string, unknown>).templates as unknown[])
      : [];
  return list.map((item) => {
    const t = (item ?? {}) as Record<string, unknown>;
    const id = asString(t.id) || "modern";
    return {
      id,
      name: asString(t.name) || id,
      description: asString(t.description),
      html: typeof t.html === "string" ? t.html : builtinTemplateById(id).html,
    };
  });
}

/** Accepts {options:[...]} or {suggestions:[...]}; snake_case keywords too. */
export function normalizeCopilotResponse(raw: unknown): CopilotResponse {
  const r = (raw ?? {}) as Record<string, unknown>;
  const list = Array.isArray(r.options)
    ? r.options
    : Array.isArray(r.suggestions)
      ? r.suggestions
      : [];
  return {
    options: list.map((item, i) => {
      const o = (item ?? {}) as Record<string, unknown>;
      return {
        id: typeof o.id === "string" ? o.id : `option-${i}`,
        angle: asString(o.angle) || "Suggested rewrite",
        bullets: asBullets(o.bullets ?? o.text),
        atsKeywords: asStringArray(o.atsKeywords ?? o.ats_keywords ?? o.keywords),
      };
    }),
  };
}

/** Accepts {resumeId} or a plain ResumeItem {id, label}. */
export function normalizeSaveToProfile(raw: unknown): SaveToProfileResult {
  const r = (raw ?? {}) as Record<string, unknown>;
  const resumeId = r.resumeId ?? r.resume_id ?? r.id;
  return {
    resumeId: typeof resumeId === "string" ? resumeId : "",
    label: typeof r.label === "string" ? r.label : null,
  };
}
