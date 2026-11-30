// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  BuilderContact,
  BuilderEducationItem,
  BuilderExperienceItem,
  CopilotOption,
  CopilotTarget,
  ResumeBuilderState,
} from "./types";

export const BUILDER_ACCEPT = ".pdf,.doc,.docx";
export const MAX_BUILDER_BYTES = 10 * 1024 * 1024;

const BUILDER_EXTENSIONS = [".pdf", ".doc", ".docx"];

/** Client-side file check; the server re-validates and its error wins. */
export function validateBuilderFile(file: File): string | null {
  const name = file.name.toLowerCase();
  const okExtension = BUILDER_EXTENSIONS.some((ext) => name.endsWith(ext));
  if (!okExtension) {
    return "Choose a .pdf, .doc or .docx file.";
  }
  if (file.size === 0) return "That file is empty. Choose a file with content.";
  if (file.size > MAX_BUILDER_BYTES) {
    return "File is larger than 10 MB. Please choose a smaller file.";
  }
  return null;
}

let nextLocalId = 1;
/** Stable-ish client id for list keys on items created in the editor. */
export function newBuilderItemId(): string {
  return `local-${Date.now()}-${nextLocalId++}`;
}

export function emptyBuilderContact(): BuilderContact {
  return {
    fullName: "",
    title: "",
    email: "",
    phone: "",
    location: "",
    linkedin: "",
  };
}

export function emptyBuilderState(): ResumeBuilderState {
  return {
    contact: emptyBuilderContact(),
    summary: "",
    experience: [],
    education: [],
    skills: [],
  };
}

export function emptyExperienceItem(): BuilderExperienceItem {
  return {
    id: newBuilderItemId(),
    title: "",
    company: "",
    startDate: "",
    endDate: "",
    bullets: [""],
  };
}

export function emptyEducationItem(): BuilderEducationItem {
  return {
    id: newBuilderItemId(),
    school: "",
    degree: "",
    startDate: "",
    endDate: "",
  };
}

/** Sample state used for the gallery thumbnails (never user data). */
export function sampleBuilderState(): ResumeBuilderState {
  return {
    contact: {
      fullName: "Alex Morgan",
      title: "Senior Software Engineer",
      email: "alex.morgan@example.com",
      phone: "(571) 555-0142",
      location: "Reston, VA",
      linkedin: "linkedin.com/in/alexmorgan",
    },
    summary:
      "Software engineer with 8 years building Java and Spring Boot services, focused on reliable APIs and measurable delivery.",
    experience: [
      {
        id: "sample-exp-1",
        title: "Senior Software Engineer",
        company: "Meridian Care Technologies",
        startDate: "2021",
        endDate: "Present",
        bullets: [
          "Led the migration of 12 services to Spring Boot 3, cutting p95 latency by 38%.",
          "Mentored 4 engineers; shipped the claims API used by 200k members a month.",
        ],
      },
    ],
    education: [
      {
        id: "sample-edu-1",
        school: "George Mason University",
        degree: "B.S. Computer Science",
        startDate: "2013",
        endDate: "2017",
      },
    ],
    skills: ["Java", "Spring Boot", "Kafka", "Azure", "PostgreSQL"],
  };
}


// --- State patches (the editor's single source of truth) -------------------

export function patchContact(
  state: ResumeBuilderState,
  patch: Partial<BuilderContact>,
): ResumeBuilderState {
  return { ...state, contact: { ...state.contact, ...patch } };
}

export function updateExperienceItem(
  state: ResumeBuilderState,
  index: number,
  patch: Partial<BuilderExperienceItem>,
): ResumeBuilderState {
  return {
    ...state,
    experience: state.experience.map((item, i) =>
      i === index ? { ...item, ...patch } : item,
    ),
  };
}

export function addExperienceItem(state: ResumeBuilderState): ResumeBuilderState {
  return { ...state, experience: [...state.experience, emptyExperienceItem()] };
}

export function removeExperienceItem(
  state: ResumeBuilderState,
  index: number,
): ResumeBuilderState {
  return {
    ...state,
    experience: state.experience.filter((_, i) => i !== index),
  };
}

export function updateEducationItem(
  state: ResumeBuilderState,
  index: number,
  patch: Partial<BuilderEducationItem>,
): ResumeBuilderState {
  return {
    ...state,
    education: state.education.map((item, i) =>
      i === index ? { ...item, ...patch } : item,
    ),
  };
}

export function addEducationItem(state: ResumeBuilderState): ResumeBuilderState {
  return { ...state, education: [...state.education, emptyEducationItem()] };
}

export function removeEducationItem(
  state: ResumeBuilderState,
  index: number,
): ResumeBuilderState {
  return {
    ...state,
    education: state.education.filter((_, i) => i !== index),
  };
}

/** The current block text sent as user_context for a Co-Pilot call. */
export function copilotContextFor(
  state: ResumeBuilderState,
  target: CopilotTarget,
): string {
  switch (target.section) {
    case "contact":
      return [state.contact.title, state.contact.fullName]
        .filter(Boolean)
        .join(" — ");
    case "summary":
      return state.summary;
    case "experience": {
      const item = state.experience[target.index ?? 0];
      if (!item) return "";
      return [item.title, item.company, ...item.bullets]
        .filter(Boolean)
        .join("\n");
    }
    case "education": {
      const item = state.education[target.index ?? 0];
      if (!item) return "";
      return [item.degree, item.school].filter(Boolean).join(" — ");
    }
    case "skills":
      return state.skills.join(", ");
  }
}

/**
 * Apply one Co-Pilot option to its block. Summary/contact take the bullets
 * as prose; an experience item takes them as its bullets; education takes
 * them as the degree line; skills replaces the list with the option's
 * bullets + ATS keywords, de-duplicated.
 */
export function applyCopilotOption(
  state: ResumeBuilderState,
  target: CopilotTarget,
  option: CopilotOption,
): ResumeBuilderState {
  switch (target.section) {
    case "contact":
      return patchContact(state, {
        title: option.bullets[0] ?? state.contact.title,
      });
    case "summary":
      return { ...state, summary: option.bullets.join(" ") };
    case "experience": {
      const index = target.index ?? 0;
      if (!state.experience[index]) return state;
      return updateExperienceItem(state, index, { bullets: option.bullets });
    }
    case "education": {
      const index = target.index ?? 0;
      if (!state.education[index]) return state;
      return updateEducationItem(state, index, {
        degree: option.bullets.join(" "),
      });
    }
    case "skills": {
      const merged = [...option.bullets, ...option.atsKeywords]
        .map((s) => s.trim())
        .filter(Boolean);
      return { ...state, skills: [...new Set(merged)] };
    }
  }
}

/** Section label for the Co-Pilot panel heading. */
export function copilotTargetLabel(target: CopilotTarget): string {
  if (target.section === "experience") return `Experience ${(target.index ?? 0) + 1}`;
  if (target.section === "education") return `Education ${(target.index ?? 0) + 1}`;
  return target.section[0].toUpperCase() + target.section.slice(1);
}
