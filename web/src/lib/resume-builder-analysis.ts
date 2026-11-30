// Resume Builder — pure helpers (no React / Next imports), so Vitest can
// cover the rendering, validation and state-patch rules without a DOM.
import type {
  ResumeBuilderState,
} from "./types";

// --- Analyzer (deterministic, derived from the document only) ---------------
// No invented scores: every check counts something actually in the
// document (or, for keywords, in the pasted target job description).
// The score is the share of applicable checks that pass.

export type ResumeCheckCategory = "Structure" | "Measurable results" | "Keyword usage";

export interface ResumeCheck {
  id: string;
  category: ResumeCheckCategory;
  label: string;
  passed: boolean;
  /** Countable detail, e.g. "3 of 5 bullets include a number". */
  detail: string;
  count: number;
  total: number;
}

export interface ResumeAnalysis {
  /** 0–100: the share of applicable checks that pass. */
  score: number;
  checks: ResumeCheck[];
  /** First failing check, for the tip card; null when everything passes. */
  weakest: ResumeCheck | null;
}

const MEASURABLE_RE = /(\d|%|\$|€|£)/;
const KEYWORD_STOPWORDS = new Set([
  "with", "that", "this", "have", "will", "your", "from", "about", "into",
  "over", "under", "more", "most", "such", "than", "then", "when", "what",
  "where", "which", "while", "years", "year", "experience", "work", "team",
  "teams", "role", "roles", "candidate", "candidates", "looking", "join",
  "help", "also", "their", "them", "they", "our", "you", "the", "and",
  "for", "are", "but", "not", "all", "any", "can", "had", "her", "was",
  "one", "out", "day", "days", "get", "has", "him", "his", "how", "man",
  "new", "now", "old", "see", "two", "way", "who", "did", "does", "its",
  "let", "put", "say", "she", "too", "use", "able", "per", "jobs",
]);

/** Top keywords of a job description, by frequency. Words under 4 chars
 * are dropped unless they are known tech terms (aws, sql, api, git, c#,
 * go) — otherwise a JD asking for AWS/SQL/API/Git yields no keywords at
 * all. TECH_TERMS / TECH_WORDS (Job Matcher section below) are the
 * allowlists; they are only read at call time, after the module loads. */
export function keywordsFromJobDescription(jd: string, limit = 20): string[] {
  const counts = new Map<string, number>();
  for (const raw of jd.toLowerCase().split(/[^a-z0-9+#./]+/)) {
    // Strip leading #/. (hashtags, ".net") and trailing ./ ("C#.", "ci/cd/")
    // — but keep a trailing # so "c#" survives as a keyword.
    const word = raw.replace(/^[#./]+|[./]+$/g, "");
    if (word.length === 0 || KEYWORD_STOPWORDS.has(word)) continue;
    // A slash compound is only a keyword when it is a known term (ci/cd);
    // otherwise "and/or" or "site/remote" would pollute the keywords.
    if (word.includes("/") && !TECH_TERMS.has(word)) continue;
    if (word.length < 4 && !TECH_TERMS.has(word) && !TECH_WORDS.has(word)) continue;
    counts.set(word, (counts.get(word) ?? 0) + 1);
  }
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .slice(0, limit)
    .map(([word]) => word);
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

/**
 * Whole-token match, not substring: "java" must not match "JavaScript",
 * "react" must not match "reaction", "rust" must not match "trust".
 * A keyword counts only when it is not immediately preceded or followed
 * by a word character. Lookarounds (not \b) are used so keywords ending
 * in a non-word character (c#, c++) still match: after "#" a space is
 * not a word boundary, so \b would fail there. Plurals are tolerated in
 * both directions ("api" matches "APIs", and a JD keyword "apis" matches
 * a resume "API") via an optional trailing "s" — a single "s", not an
 * open-ended suffix, so "test" still does not match "testing".
 *
 * The plural forms are generated, never guessed from a substring:
 * - "-es" plurals are added for any stem ending in s/x/z/ch/sh/o
 *   ("class" → "classes", "box" → "boxes", "tomato" → "tomatoes") —
 *   no length gate, because adding "es" only ever matches a longer,
 *   specific word. The "o" stem is gated to words longer than 2 chars
 *   so the Go language ("go") does not gain the verb form "goes".
 * - The singular fallback (stripping "s") is gated: only for words
 *   longer than 3 chars, and never off a word ending in "ss"/"us"
 *   ("class", "status", "boss", "pass" are singular, not plurals —
 *   stripping gives nonsense stems like "statu"/"clas"/"bos" that can
 *   match real text). An "-es" plural strips "es" ("classes" → "class",
 *   "tomatoes" → "tomato"), never a single "s" ("classe"/"tomatoe" is
 *   nonsense) — except that a stem ending in "o" or "ss"/"us" is tried
 *   both ways, because it may be a truncated e-word ("shoes" → "shoe",
 *   "canoes" → "canoe", "houses" → "house", "reuses" → "reuse") rather
 *   than a true -es plural. That generates the harmless nonsense forms
 *   "tomatoe"/"heroe"/"echoe"/"classe"/"statuse" and the surnames "cano"
 *   and "hous" as residual false positives; all are accepted because
 *   the nonsense forms never occur in real text and the surnames only
 *   fire on JD keywords like "canoes"/"houses", which are practically
 *   impossible, while dropping either form would break a real match.
 *   Only the verbs "do" and "go" push nothing ("does" must not become
 *   "doe", "goes" must not become "goe"). And an "s" stem is only a
 *   true -es plural when it ends in "ss"/"us" ("class", "bus");
 *   otherwise it is a truncated e-word ("doses" → "dose", "cases" →
 *   "case"), so the single-"s" strip is used.
 */
/** Compound terms that imply a base keyword: a resume saying "MySQL"
 * is a resume that knows SQL, so keyword "sql" also matches the SQL
 * family (MySQL, PostgreSQL, NoSQL, SQLite, MSSQL). The reverse does
 * not hold — a JD asking for "MySQL" specifically wants MySQL, so a
 * generic "sql" resume does not match it. Unlike java/JavaScript
 * (different languages, correctly false), MySQL *is* SQL, so this is a
 * genuine under-match without the map. */
const KEYWORD_COMPOUNDS: Record<string, string[]> = {
  sql: ["mysql", "postgresql", "nosql", "sqlite", "mssql", "sqlserver"],
};

/** Single-letter keywords need a stricter right boundary: "+" and "#"
 * are non-word characters, so (?!\w) passes after the "C" in "C++" /
 * "C#", and "&" passes after the "R" in "R&D" — but those are compound
 * terms, not the standalone letter. ("Objective-C" still matches "c":
 * it is a strict superset of C, so that match is defensible.) */
const SINGLE_LETTER_GUARD: Record<string, string> = {
  c: "(?![+#])",
  r: "(?![&])",
};

export function containsKeyword(haystack: string, keyword: string): boolean {
  if (!keyword) return false;
  const base = keyword.toLowerCase();
  const forms = [base];
  // SQL-family compounds (see KEYWORD_COMPOUNDS above).
  forms.push(...(KEYWORD_COMPOUNDS[base] ?? []));
  // "-es" plurals (both directions) — no length gate.
  if (base.endsWith("s")) {
    // Singular words ending in "s" (class, status, bus) take -es.
    forms.push(`${base}es`);
  } else if (/(?:x|z|ch|sh)$/.test(base) || (base.length > 2 && /o$/.test(base))) {
    // Stems ending in x/z/ch/sh/o take -es ("box" → "boxes",
    // "tomato" → "tomatoes"). The "o" stem is gated to words longer
    // than 2 chars so the Go language ("go") does not gain "goes".
    forms.push(`${base}es`);
  }
  // Singular fallback — gated (see the comment above).
  if (base.length > 3) {
    if (base.endsWith("es")) {
      const stem = base.slice(0, -2);
      if (/(?:x|z|ch|sh)$/.test(stem)) {
        // "-es" plural → singular ("boxes" → "box"). No length gate:
        // 3-char x-stems ("box", "tax") are real singulars.
        forms.push(stem);
      } else if (/(?:ss|us)$/.test(stem)) {
        // "-es" plural of a word ending in "ss"/"us" ("classes" →
        // "class", "buses" → "bus"). The single-"s" strip is also
        // tried: the stem may be a truncated e-word ("houses" →
        // "house", "reuses" → "reuse") rather than a true -es plural.
        // The strip is a real word for e-words and nonsense
        // ("classe", "statuse") for true -es plurals — harmless,
        // since the nonsense forms never occur in real text. The
        // stem itself ("hous") is a residual in the same class as
        // "cano": it only fires on a JD keyword like "houses".
        forms.push(stem);
        forms.push(base.slice(0, -1));
      } else if (/o$/.test(stem)) {
        // Stem ends in "o": either a true -es plural ("tomatoes" →
        // "tomato") or a regular plural of a word ending in "e"
        // ("shoes" → "shoe", "canoes" → "canoe"). Only the verbs
        // "do" and "go" push nothing ("does" must not become "doe",
        // "goes" must not become "goe"). A 2-3 char stem ("to",
        // "fo", "wo", "sho", "obo") is a truncated e-word, so only
        // the single-"s" strip is real. A longer stem is tried both
        // ways ("cano" is a surname, but "canoes" must still match
        // "canoe").
        if (stem === "do" || stem === "go") {
          // Verb, not a noun — push nothing.
        } else if (stem.length > 3) {
          forms.push(stem);
          forms.push(base.slice(0, -1));
        } else {
          forms.push(base.slice(0, -1));
        }
      } else {
        // Regular plural that happens to end in "es" ("services" →
        // "service", "doses" → "dose", "cases" → "case").
        forms.push(base.slice(0, -1));
      }
    } else if (base.endsWith("s")) {
      if (!/(?:ss|us)$/.test(base)) forms.push(base.slice(0, -1));
    }
  }
  return forms.some((form) => {
    const guard = SINGLE_LETTER_GUARD[form] ?? "";
    // Single-character forms take no plural: "c" + "s?" would match the
    // token "CS" (Computer Science), a real false positive on most
    // resumes ("B.S. in CS" has no C).
    const plural = form.length > 1 ? "s?" : "";
    return new RegExp(
      `(?<!\\w)${escapeRegExp(form)}${guard}${plural}(?!\\w)`,
      "i",
    ).test(haystack);
  });
}

/** The lowercased text the matchers search: title, summary, experience,
 * education, skills — one string, built once, shared by analyzeResume
 * and matchJobDescription so the two never drift. */
export function resumeHaystack(state: ResumeBuilderState): string {
  return [
    state.contact.title,
    state.summary,
    ...state.experience.flatMap((e) => [e.title, e.company, ...e.bullets]),
    ...state.education.flatMap((e) => [e.school, e.degree]),
    ...state.skills,
  ]
    .join(" ")
    .toLowerCase();
}

export function analyzeResume(
  state: ResumeBuilderState,
  targetJd?: string,
): ResumeAnalysis {
  const checks: ResumeCheck[] = [];
  const contactOk = Boolean(state.contact.fullName.trim()) && Boolean(state.contact.email.trim());
  checks.push({
    id: "contact",
    category: "Structure",
    label: "Contact details complete",
    passed: contactOk,
    detail: contactOk ? "Name and email present" : "Add your name and email",
    count: contactOk ? 1 : 0,
    total: 1,
  });
  const summaryLen = state.summary.trim().length;
  checks.push({
    id: "summary",
    category: "Structure",
    label: "Summary present",
    passed: summaryLen >= 40,
    detail:
      summaryLen === 0
        ? "No summary yet — add 2–3 sentences"
        : `Summary is ${summaryLen} characters`,
    count: summaryLen >= 40 ? 1 : 0,
    total: 1,
  });
  checks.push({
    id: "experience",
    category: "Structure",
    label: "Experience listed",
    passed: state.experience.length >= 1,
    detail:
      state.experience.length === 0
        ? "No roles yet — add your first role"
        : `${state.experience.length} role${state.experience.length === 1 ? "" : "s"}`,
    count: state.experience.length >= 1 ? 1 : 0,
    total: 1,
  });
  checks.push({
    id: "education",
    category: "Structure",
    label: "Education listed",
    passed: state.education.length >= 1,
    detail:
      state.education.length === 0
        ? "No education yet — add your first entry"
        : `${state.education.length} entr${state.education.length === 1 ? "y" : "ies"}`,
    count: state.education.length >= 1 ? 1 : 0,
    total: 1,
  });
  checks.push({
    id: "skills",
    category: "Structure",
    label: "Skills listed",
    passed: state.skills.length >= 3,
    detail: `${state.skills.length} skill${state.skills.length === 1 ? "" : "s"} listed (aim for 3+)`,
    count: state.skills.length >= 3 ? 1 : 0,
    total: 1,
  });
  const bullets = state.experience.flatMap((e) => e.bullets).filter((b) => b.trim() !== "");
  const measurable = bullets.filter((b) => MEASURABLE_RE.test(b)).length;
  checks.push({
    id: "measurable",
    category: "Measurable results",
    label: "Bullets show measurable results",
    passed: bullets.length > 0 && measurable >= Math.ceil(bullets.length / 2),
    detail:
      bullets.length === 0
        ? "No experience bullets yet — add numbers, %, or $ to your impact"
        : `${measurable} of ${bullets.length} bullets include a number or metric`,
    count: measurable,
    total: bullets.length,
  });
  const jd = (targetJd ?? "").trim();
  if (jd.length > 0) {
    const keywords = keywordsFromJobDescription(jd);
    const haystack = resumeHaystack(state);
    // Each keyword is evaluated once, not once per filter.
    const matched = new Map(keywords.map((k) => [k, containsKeyword(haystack, k)]));
    const hits = keywords.filter((k) => matched.get(k));
    const missing = keywords.filter((k) => !matched.get(k));
    checks.push({
      id: "keywords",
      category: "Keyword usage",
      label: "Job keywords covered",
      passed: keywords.length > 0 && hits.length / keywords.length >= 0.5,
      detail:
        keywords.length === 0
          ? "No keywords found in the job description"
          : missing.length === 0
            ? `${hits.length} of ${keywords.length} job keywords appear in your resume`
            : `${hits.length} of ${keywords.length} job keywords appear — missing: ${missing.slice(0, 5).join(", ")}`,
      count: hits.length,
      total: keywords.length,
    });
  }
  const passed = checks.filter((c) => c.passed).length;
  const score = checks.length === 0 ? 0 : Math.round((100 * passed) / checks.length);
  return { score, checks, weakest: checks.find((c) => !c.passed) ?? null };
}

// --- Job Matcher (deterministic, derived from the document + JD only) -------
// The match score is the share of the job description's keywords that
// appear in the resume — counted, never guessed. The skills table lists
// those keywords with a Hard/Soft classification and a matched/missing
// status. The classification is a heuristic (documented): a keyword is a
// Hard Skill when the resume claims it in its skills list or it matches a
// known technical term; everything else is a Soft Skill.

export type SkillMatchStatus = "matched" | "missing";
export type SkillMatchType = "Hard Skill" | "Soft Skill";

export interface SkillMatchRow {
  keyword: string;
  type: SkillMatchType;
  status: SkillMatchStatus;
}

export interface JobMatch {
  /** 0–100 keyword coverage, or null when the JD has no keywords to match. */
  score: number | null;
  totalKeywords: number;
  matchedKeywords: number;
  missingKeywords: string[];
  skills: SkillMatchRow[];
}

const TECH_TERMS = new Set([
  "java", "kotlin", "python", "javascript", "typescript", "react", "angular",
  "vue", "node", "nodejs", "node.js", "spring", "spring boot", "springboot", "kafka",
  "kubernetes", "docker", "aws", "azure", "gcp", "google cloud", "sql",
  "postgres", "postgresql", "mysql", "mongodb", "redis", "graphql", "rest",
  "restful", "api", "microservices", "ci/cd", "cicd", "jenkins", "terraform",
  "linux", "git", "github", "html", "css", "android", "ios", "swift", "go",
  "golang", "rust", "ruby", "rails", "php", "c++", "c#", "c", "r", ".net", "net", "dotnet",
  "machine learning", "ml", "ai", "artificial intelligence", "devops",
  "agile", "scrum", "jira", "figma", "hadoop", "spark", "airflow", "flask",
  "django", "express", "next.js", "nextjs", "nest", "grpc", "oauth", "jwt",
  "selenium", "cypress", "jest", "vitest", "playwright", "maven", "gradle",
  "bash", "shell", "powershell", "nginx", "apache", "tomcat", "elasticsearch",
  "dynamodb", "snowflake", "databricks", "tableau", "power bi", "excel",
  "scala", "perl", "ansible", "prometheus", "grafana", "helm",
]);

/** Every individual word inside TECH_TERMS ("spring boot" → spring, boot;
 * "machine learning" → machine, learning). Keywords are single tokens,
 * so a multi-word term can never match one directly — its words can. */
const TECH_WORDS = new Set(
  [...TECH_TERMS].flatMap((term) => term.split(/[\s/]+/)),
);

function skillTypeOf(keyword: string, resumeSkills: Set<string>): SkillMatchType {
  if (resumeSkills.has(keyword)) return "Hard Skill";
  if (TECH_TERMS.has(keyword) || TECH_WORDS.has(keyword)) return "Hard Skill";
  return "Soft Skill";
}

export function matchJobDescription(
  state: ResumeBuilderState,
  jd: string,
  limit = 12,
): JobMatch {
  const keywords = keywordsFromJobDescription(jd, 20);
  const haystack = resumeHaystack(state);
  const resumeSkills = new Set(state.skills.map((s) => s.toLowerCase().trim()));
  // Each keyword is evaluated once, not once per filter/map (3× before).
  const matched = new Map(keywords.map((k) => [k, containsKeyword(haystack, k)]));
  const hits = keywords.filter((k) => matched.get(k));
  const missing = keywords.filter((k) => !matched.get(k));
  const skills: SkillMatchRow[] = keywords.slice(0, limit).map((keyword) => ({
    keyword,
    type: skillTypeOf(keyword, resumeSkills),
    status: matched.get(keyword) ? "matched" : "missing",
  }));
  // Matched first, then alphabetical — the table reads best that way.
  skills.sort(
    (a, b) =>
      (a.status === b.status ? 0 : a.status === "matched" ? -1 : 1) ||
      a.keyword.localeCompare(b.keyword),
  );
  return {
    score: keywords.length === 0 ? null : Math.round((100 * hits.length) / keywords.length),
    totalKeywords: keywords.length,
    matchedKeywords: hits.length,
    missingKeywords: missing,
    skills,
  };
}
