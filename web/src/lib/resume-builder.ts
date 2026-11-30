// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
// The template HTML uses {{token}} placeholders; renderTemplateHtml
// substitutes the escaped document state, renders experience / education /
// skills blocks, and highlights [placeholder] text with an amber <mark>
// so the user sees what still needs a real value.
//
// Split 2026-11-29 (Gate 3b): the former 1,357-line resume-builder.ts is
// now one module per domain below; this file only re-exports them, so
// every existing import from "@/lib/resume-builder" keeps working unchanged.
export * from "./resume-builder-state";
export * from "./resume-builder-design";
export * from "./resume-builder-analysis";
export * from "./resume-builder-documents";
export * from "./resume-builder-render";
export * from "./resume-builder-normalize";
export * from "./resume-builder-utils";
export type { BuilderSection } from "./types";
