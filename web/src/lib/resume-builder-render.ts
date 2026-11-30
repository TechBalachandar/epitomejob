// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  BuilderSection,
  BuilderTemplate,
  ResumeBuilderState,
} from "./types";
import { applyDesignOverrides, builtinTemplateById } from "./resume-builder-design";
import type { DesignSettings, SkillsLayout } from "./resume-builder-design";
import { emptyBuilderContact } from "./resume-builder-state";
import { escapeHtml } from "./resume-builder-utils";

// --- Rendering -------------------------------------------------------------


function renderExperience(state: ResumeBuilderState, dateSep = " – "): string {
  if (state.experience.length === 0) return "<p></p>";
  return state.experience
    .map((item) => {
      const dates = [item.startDate, item.endDate].filter(Boolean).join(dateSep);
      const bullets = item.bullets.filter((b) => b.trim() !== "");
      const list =
        bullets.length > 0
          ? `<ul>${bullets.map((b) => `<li>${escapeHtml(b)}</li>`).join("")}</ul>`
          : "";
      return `<div class="job"><div class="job-head"><span>${escapeHtml(item.title)}${item.title && item.company ? " — " : ""}${escapeHtml(item.company)}</span><span class="job-dates">${escapeHtml(dates)}</span></div>${list}</div>`;
    })
    .join("");
}

function renderEducation(state: ResumeBuilderState, dateSep = " – "): string {
  if (state.education.length === 0) return "<p></p>";
  return state.education
    .map((item) => {
      const dates = [item.startDate, item.endDate].filter(Boolean).join(dateSep);
      return `<div class="job"><div class="job-head"><span>${escapeHtml(item.degree)}${item.degree && item.school ? " — " : ""}${escapeHtml(item.school)}</span><span class="job-dates">${escapeHtml(dates)}</span></div></div>`;
    })
    .join("");
}

/**
 * Skills block for the chosen layout. Each skill name is escaped; only
 * the wrapping markup is HTML, so the token is substituted raw (like
 * experience / education). "comma" is the historical rendering.
 */
export function renderSkills(
  state: ResumeBuilderState,
  layout: SkillsLayout = "comma",
): string {
  const names = state.skills.filter((s) => s.trim() !== "");
  if (names.length === 0) return "";
  if (layout === "list") {
    return `<ul class="skills-list">${names.map((s) => `<li>${escapeHtml(s)}</li>`).join("")}</ul>`;
  }
  if (layout === "columns") {
    return `<div class="skills-cols">${names.map((s) => `<span>${escapeHtml(s)}</span>`).join("")}</div>`;
  }
  return names.map((s) => escapeHtml(s)).join(", ");
}

/** Amber highlight for [placeholder] text, e.g. [X%] or [company name]. */
export function highlightPlaceholders(html: string): string {
  return html.replace(
    /\[([^\]\[]+)\]/g,
    '<mark style="background:#fde68a;color:#92400e;padding:0 2px;border-radius:2px;">[$1]</mark>',
  );
}

const TOKEN_VALUES = (
  state: ResumeBuilderState,
  dateSep = " – ",
  skillsLayout: SkillsLayout = "comma",
): Record<string, string> => ({
  fullName: state.contact.fullName,
  title: state.contact.title,
  email: state.contact.email,
  phone: state.contact.phone,
  location: state.contact.location,
  linkedin: state.contact.linkedin,
  summary: state.summary,
  experience: renderExperience(state, dateSep),
  education: renderEducation(state, dateSep),
  skills: renderSkills(state, skillsLayout),
  // Backend template tokens (resume-builder-service templates use the
  // *Html suffix; the web preview must substitute them too, or the
  // sections render empty — the cleanup regex below strips any token
  // that is not substituted).
  experienceHtml: renderExperience(state, dateSep),
  educationHtml: renderEducation(state, dateSep),
  skillsHtml: renderSkills(state, skillsLayout),
});

/**
 * Options for the live preview: a Designer design (font, line-height,
 * accent, alignment, margins — applied as one override <style>) and
 * sections hidden from the preview only (the document state is untouched).
 */
export interface RenderTemplateOptions {
  design?: DesignSettings;
  hideSections?: BuilderSection[];
}

function applyHiddenSections(
  state: ResumeBuilderState,
  hideSections: BuilderSection[],
): ResumeBuilderState {
  if (hideSections.length === 0) return state;
  const hide = new Set(hideSections);
  return {
    contact: hide.has("contact") ? emptyBuilderContact() : state.contact,
    summary: hide.has("summary") ? "" : state.summary,
    experience: hide.has("experience") ? [] : state.experience,
    education: hide.has("education") ? [] : state.education,
    skills: hide.has("skills") ? [] : state.skills,
  };
}

/**
 * Render the document through a template's HTML. The gallery thumbnails
 * and the editor preview both call this, so the preview shows the design
 * and hidden sections as the user set them. A template without {{tokens}}
 * falls back to the built-in layout for its id (default Modern). A design,
 * when given, overrides font / line-height / accent / alignment / margins
 * in the preview only — exports are rendered by the backend from the
 * stored document and do NOT apply the preview's design or hidden
 * sections (the backend has no design/visibility fields yet). So the
 * preview is not what the export is built from: hidden sections and
 * Designer choices are preview-only until the backend honours them.
 * Known limitation: the heading-strip below requires the <h2> label to
 * match exactly ("Summary"/"Experience"/"Education"/"Skills"). A future
 * template with "Work Experience", nested markup inside the <h2>, or
 * static text inside the section wrapper would leave an orphan heading
 * or text — no shipped template hits this (all 6 use the exact labels).
 */
export function renderTemplateHtml(
  template: BuilderTemplate,
  state: ResumeBuilderState,
  options?: RenderTemplateOptions,
): string {
  const displayState = applyHiddenSections(state, options?.hideSections ?? []);
  const design = options?.design;
  const raw = template.html.includes("{{")
    ? template.html
    : builtinTemplateById(template.id).html;
  const values = TOKEN_VALUES(
    displayState,
    design?.dateSeparator ?? " – ",
    design?.skillsLayout ?? "comma",
  );
  let html = raw;
  for (const [token, value] of Object.entries(values)) {
    const replacement =
      token === "experience" ||
      token === "education" ||
      token === "skills" ||
      token === "experienceHtml" ||
      token === "educationHtml" ||
      token === "skillsHtml"
        ? value
        : escapeHtml(value);
    html = html.split(`{{${token}}}`).join(replacement);
  }
  // A hidden section must vanish entirely — heading included. Every
  // template (built-in and backend) renders <h2>Label</h2> followed by
  // the section token, so after substitution a hidden section is a
  // heading followed by an empty block (or nothing). Drop the heading
  // with it, or the preview shows an orphan heading for a section the
  // user excluded. The match is case-insensitive on the label and the
  // empty block may be a bare empty element or a wrapper holding only
  // an empty <p></p> (renderExperience renders an empty section as
  // "<p></p>"), so a template that wraps the token in a <div> or
  // <section> is handled too.
  const SECTION_HEADINGS: Record<string, string> = {
    summary: "Summary",
    experience: "Experience",
    education: "Education",
    skills: "Skills",
  };
  for (const section of options?.hideSections ?? []) {
    const label = SECTION_HEADINGS[section];
    if (!label) continue;
    html = html.replace(
      new RegExp(
        `<h2[^>]*>\\s*${label}\\s*<\\/h2>\\s*(?:<([a-z][a-z0-9]*)[^>]*>(?:\\s|<p>\\s*<\\/p>)*<\\/\\1>)?`,
        "gi",
      ),
      "",
    );
  }
  // Contact has no <h2>, so the heading-strip above cannot hide it.
  // Hiding contact empties every contact field, which leaves a
  // separator-only line (" ·  ·  · " built-in, " |  |  | " backend)
  // plus an empty <h1> and title. Strip the whole header block: the
  // contact element whose text is only separators/whitespace, any
  // separator-only paragraph (the backend header's plain <p>), the
  // empty <h1> and title div, and the header wrapper once emptied.
  if ((options?.hideSections ?? []).includes("contact")) {
    html = html.replace(
      /<(div|p)[^>]*class="[^"]*\bcontact\b[^"]*"[^>]*>[\s·|,]*<\/\1>/gi,
      "",
    );
    html = html.replace(/<p[^>]*>[\s·|,]*<\/p>/gi, "");
    html = html.replace(/<h1[^>]*>\s*<\/h1>/gi, "");
    html = html.replace(
      /<div[^>]*class="[^"]*\btitle\b[^"]*"[^>]*>\s*<\/div>/gi,
      "",
    );
    html = html.replace(
      /<div[^>]*class="[^"]*\bheader\b[^"]*"[^>]*>\s*<\/div>/gi,
      "",
    );
  }
  // Any token the template did not use is dropped, never shown literally.
  html = html.replace(/\{\{[a-zA-Z]+\}\}/g, "");
  const withPlaceholders = highlightPlaceholders(html);
  const withDesign = design ? applyDesignOverrides(withPlaceholders, design) : withPlaceholders;
  if (/<html/i.test(withDesign)) return withDesign;
  return `<!doctype html><html><head><meta charset="utf-8"></head><body>${withDesign}</body></html>`;
}

/** True when the rendered document still has [placeholder] text to fill in. */
export function hasPlaceholders(state: ResumeBuilderState): boolean {
  const haystack = [
    state.contact.fullName,
    state.contact.title,
    state.summary,
    ...state.experience.flatMap((e) => [e.title, e.company, ...e.bullets]),
    ...state.education.flatMap((e) => [e.school, e.degree]),
    ...state.skills,
  ].join("\n");
  return /\[[^\]\[]+\]/.test(haystack);
}

// --- Placeholder splitting (AI option cards, React side) -------------------

export interface PlaceholderPart {
  text: string;
  isPlaceholder: boolean;
}

/** Split "[X%] growth" into [{text:"[X%]",isPlaceholder:true}, ...]. */
export function splitPlaceholders(text: string): PlaceholderPart[] {
  const parts: PlaceholderPart[] = [];
  const re = /(\[[^\]\[]+\])/g;
  let last = 0;
  for (const match of text.matchAll(re)) {
    const idx = match.index ?? 0;
    if (idx > last) parts.push({ text: text.slice(last, idx), isPlaceholder: false });
    parts.push({ text: match[0], isPlaceholder: true });
    last = idx + match[0].length;
  }
  if (last < text.length) parts.push({ text: text.slice(last), isPlaceholder: false });
  if (parts.length === 0) parts.push({ text, isPlaceholder: false });
  return parts;
}
