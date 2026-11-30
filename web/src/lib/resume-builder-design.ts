// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  BuilderTemplate,
} from "./types";

// --- Template HTML ---------------------------------------------------------

function builtinTemplateCss(accent: string, font: string): string {
  return `<style>
    * { box-sizing: border-box; margin: 0; padding: 0; }
    body { font-family: ${font}; color: #0f172a; background: #fff; padding: 32px 36px; font-size: 14px; line-height: 1.5; }
    h1 { font-size: 26px; line-height: 1.2; }
    .title { font-size: 15px; color: ${accent}; font-weight: 600; margin-top: 2px; }
    .contact { font-size: 12px; color: #64748b; margin-top: 6px; }
    h2 { font-size: 13px; letter-spacing: .08em; text-transform: uppercase; color: ${accent}; border-bottom: 2px solid ${accent}; padding-bottom: 4px; margin: 18px 0 8px; }
    .job-head { display: flex; justify-content: space-between; gap: 12px; font-weight: 700; }
    .job-dates { font-weight: 400; color: #64748b; white-space: nowrap; }
    .job { margin-bottom: 10px; }
    ul { padding-left: 18px; margin-top: 2px; }
    li { margin-bottom: 2px; }
    .skills { color: #334155; }
    .skills-list { list-style: disc; padding-left: 18px; margin-top: 2px; }
    .skills-list li { margin-bottom: 2px; }
    .skills-cols { column-count: 3; column-gap: 16px; }
    .skills-cols span { display: block; margin-bottom: 2px; }
  </style>`;
}

function templateBody(): string {
  return `<h1>{{fullName}}</h1>
    <div class="title">{{title}}</div>
    <div class="contact">{{email}} · {{phone}} · {{location}} · {{linkedin}}</div>
    <h2>Summary</h2>
    <p>{{summary}}</p>
    <h2>Experience</h2>
    {{experience}}
    <h2>Education</h2>
    {{education}}
    <h2>Skills</h2>
    <div class="skills">{{skills}}</div>`;
}

function builtinTemplateHtml(accent: string, font: string): string {
  return `<!doctype html><html><head><meta charset="utf-8">${builtinTemplateCss(accent, font)}</head><body>${templateBody()}</body></html>`;
}

/**
 * Built-in Modern / Classic / Minimal templates. The gallery uses these
 * when GET /resume-builder/templates is unavailable, so the builder works
 * before the backend ships the endpoint — and the live thumbnails always
 * render from the same HTML the editor preview uses.
 */
export const BUILTIN_TEMPLATES: BuilderTemplate[] = [
  {
    id: "modern",
    name: "Modern",
    description: "Clean indigo accents, bold name, clear section rules.",
    html: builtinTemplateHtml("#4f46e5", "ui-sans-serif, system-ui, sans-serif"),
  },
  {
    id: "classic",
    name: "Classic",
    description: "Serif type and restrained rules — the traditional look.",
    html: builtinTemplateHtml("#334155", "Georgia, 'Times New Roman', serif"),
  },
  {
    id: "minimal",
    name: "Minimal",
    description: "Lots of whitespace, small-caps headings, no decoration.",
    html: builtinTemplateHtml("#0f172a", "ui-sans-serif, system-ui, sans-serif"),
  },
];

export function builtinTemplateById(id: string | null): BuilderTemplate {
  return (
    BUILTIN_TEMPLATES.find((t) => t.id === id) ?? BUILTIN_TEMPLATES[0]
  );
}

// --- Design settings (Designer mode) --------------------------------------
// Every Designer control maps to a real, testable value in this object.
// The preview applies it by injecting one override <style> block into the
// rendered template HTML (see designToCss / applyDesignOverrides), so the
// same settings drive the gallery thumbnails and the editor preview.

export type HeaderAlign = "left" | "center" | "right";
/**
 * Job-head secondary alignment (Teal's "Location Alignment"): where the
 * job's date range sits — grouped with the title/company on the left, or
 * right-aligned opposite it. Our job entries carry no location field, so
 * the date range is the job head's right-side element; the control is
 * named the Teal way and drives the same layout.
 */
export type LocationAlign = "left" | "right";
/** How the skills block renders: comma-joined, a bulleted list, or columns. */
export type SkillsLayout = "comma" | "list" | "columns";

export interface DesignMargins {
  top: number;
  right: number;
  bottom: number;
  left: number;
}

export interface DesignSettings {
  /** Key into FONT_OPTIONS. */
  font: string;
  /** Body line-height multiplier, 1.0 – 2.0. */
  lineHeight: number;
  /** Accent colour (hex) used for the name title, section rules, headings. */
  accent: string;
  /** How a start–end date range is joined in the rendered document. */
  dateSeparator: string;
  /** Alignment of the name / title / contact header block. */
  headerAlign: HeaderAlign;
  /** Job-head layout: dates grouped left with the title/company, or right-aligned. */
  locationAlign: LocationAlign;
  /** How the skills block renders (comma / list / columns). */
  skillsLayout: SkillsLayout;
  /** Page padding (px) — the "margins" of the Letter page. */
  margins: DesignMargins;
}

export const FONT_OPTIONS: { id: string; label: string; stack: string }[] = [
  { id: "sans", label: "Sans (System)", stack: "ui-sans-serif, system-ui, sans-serif" },
  { id: "serif", label: "Serif (Georgia)", stack: "Georgia, 'Times New Roman', serif" },
  { id: "mono", label: "Mono", stack: "ui-monospace, SFMono-Regular, Menlo, monospace" },
  { id: "rounded", label: "Rounded", stack: "'Segoe UI', ui-sans-serif, system-ui, sans-serif" },
];

export const ACCENT_OPTIONS: { id: string; label: string; value: string }[] = [
  { id: "indigo", label: "Indigo", value: "#4f46e5" },
  { id: "teal", label: "Teal", value: "#0f766e" },
  { id: "slate", label: "Slate", value: "#334155" },
  { id: "emerald", label: "Emerald", value: "#047857" },
  { id: "amber", label: "Amber", value: "#b45309" },
  { id: "rose", label: "Rose", value: "#be123c" },
  { id: "sky", label: "Sky", value: "#0369a1" },
  { id: "violet", label: "Violet", value: "#6d28d9" },
];

export const DATE_SEPARATOR_OPTIONS: { id: string; label: string; value: string }[] = [
  { id: "en-dash", label: "2021 – Present (en dash)", value: " – " },
  { id: "em-dash", label: "2021 — Present (em dash)", value: " — " },
  { id: "hyphen", label: "2021 - Present (hyphen)", value: " - " },
  { id: "to", label: "2021 to Present", value: " to " },
];

export const SKILLS_LAYOUT_OPTIONS: { id: SkillsLayout; label: string }[] = [
  { id: "comma", label: "Comma separated" },
  { id: "list", label: "Comma separated list" },
  { id: "columns", label: "Columns" },
];

export const DEFAULT_DESIGN: DesignSettings = {
  font: "sans",
  lineHeight: 1.5,
  accent: "#4f46e5",
  dateSeparator: " – ",
  headerAlign: "left",
  locationAlign: "right",
  skillsLayout: "comma",
  margins: { top: 32, right: 36, bottom: 32, left: 36 },
};

export function fontStackFor(fontId: string): string {
  return FONT_OPTIONS.find((f) => f.id === fontId)?.stack ?? FONT_OPTIONS[0].stack;
}

/**
 * The override CSS for a design. Injected after the template's own
 * <style> so it wins (with !important where the template sets the same
 * property). Pure — the Designer panel and the tests both use it.
 */
export function designToCss(design: DesignSettings): string {
  const { top, right, bottom, left } = design.margins;
  const dateCss =
    design.locationAlign === "right"
      ? `.job-head { display: flex !important; justify-content: space-between !important; gap: 12px; } .job-dates { white-space: nowrap; }`
      : `.job-head { display: block !important; } .job-dates { display: inline !important; margin-left: 8px; }`;
  const skillsCss =
    design.skillsLayout === "list"
      ? `.skills-list { list-style: disc !important; padding-left: 18px !important; margin-top: 2px !important; } .skills-list li { margin-bottom: 2px !important; }`
      : design.skillsLayout === "columns"
        ? `.skills-cols { column-count: 3 !important; column-gap: 16px !important; } .skills-cols span { display: block !important; margin-bottom: 2px !important; }`
        : "";
  return [
    `body { font-family: ${fontStackFor(design.font)} !important; line-height: ${design.lineHeight} !important; padding: ${top}px ${right}px ${bottom}px ${left}px !important; }`,
    `h1, .title, .contact { text-align: ${design.headerAlign}; }`,
    `h2 { color: ${design.accent} !important; border-bottom-color: ${design.accent} !important; }`,
    `.title { color: ${design.accent} !important; }`,
    dateCss,
    skillsCss,
  ].filter(Boolean).join("\n");
}

/** Inject the design override <style> into rendered template HTML. */
export function applyDesignOverrides(html: string, design: DesignSettings): string {
  const style = `<style data-design>\n${designToCss(design)}\n</style>`;
  if (/<\/head>/i.test(html)) return html.replace(/<\/head>/i, `${style}</head>`);
  if (/<body/i.test(html)) return html.replace(/<body[^>]*>/i, (m) => `${m}${style}`);
  return `${style}${html}`;
}


export function templateStyleOf(template: BuilderTemplate): string {
  const haystack = `${template.id} ${template.name}`.toLowerCase();
  for (const style of ["modern", "classic", "minimal", "creative", "professional"]) {
    if (haystack.includes(style)) return style[0].toUpperCase() + style.slice(1);
  }
  return "Other";
}

/**
 * Layout label for the Template Library filter, derived from the template
 * HTML. Two-column layouts declare a grid with two columns or a sidebar;
 * everything else is a single column.
 */
export function templateLayoutOf(template: BuilderTemplate): string {
  const html = template.html.toLowerCase();
  if (
    /grid-template-columns\s*:\s*[^;]*\s[^;]+/.test(html) ||
    /sidebar/.test(html) ||
    /columns\s*:\s*2/.test(html)
  ) {
    return "Two column";
  }
  return "Single column";
}
