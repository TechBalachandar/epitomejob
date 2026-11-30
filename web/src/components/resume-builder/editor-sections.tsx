// Resume Builder editor — Content-mode section forms (Contact, Summary,
// Experience, Education, Skills) plus the shared SectionCard shell.
// Extracted from app/resume-builder/page.tsx 2026-11-29 (Gate 3b); the page
// keeps its state/handlers and renders these with sectionAccordionProps.
"use client";

import { useState } from "react";
import type { ReactNode } from "react";
import { ChevronDown, Plus, Sparkles, Trash2 } from "lucide-react";
import {
  addEducationItem,
  addExperienceItem,
  patchContact,
  removeEducationItem,
  removeExperienceItem,
  updateEducationItem,
  updateExperienceItem,
} from "@/lib/resume-builder";
import type {
  CopilotTarget,
  ResumeBuilderState,
} from "@/lib/types";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import { cn } from "@/lib/utils";


function ImproveButton({
  label,
  onClick,
}: {
  label: string;
  onClick: () => void;
}) {
  return (
    <Button variant="outline" size="sm" aria-label={label} onClick={onClick}>
      <Sparkles className="h-3.5 w-3.5" aria-hidden />
      Improve with AI
    </Button>
  );
}

/**
 * One Content-mode section, Teal-style: a row with an include checkbox
 * (excluded sections are muted and hidden from the preview), a count,
 * an expand/collapse chevron, and a + to add an entry where that applies
 * (experience / education). The form only renders when expanded.
 */
function SectionCard({
  title,
  count,
  included,
  onToggleInclude,
  expanded,
  onToggleExpand,
  onAdd,
  addLabel,
  onImprove,
  improveLabel,
  copilotPanel,
  children,
}: {
  title: string;
  count?: string;
  included: boolean;
  onToggleInclude: () => void;
  expanded: boolean;
  onToggleExpand: () => void;
  onAdd?: () => void;
  addLabel?: string;
  onImprove?: () => void;
  improveLabel?: string;
  copilotPanel?: ReactNode;
  children: ReactNode;
}) {
  return (
    <Card className={cn("rounded-2xl shadow-sm", !included && "opacity-60")}>
      <CardHeader>
        <div className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={included}
            onChange={onToggleInclude}
            aria-label={`Include ${title} section`}
            className="h-4 w-4 shrink-0 accent-indigo-600"
          />
          <button
            type="button"
            onClick={onToggleExpand}
            aria-expanded={expanded}
            className="flex min-w-0 flex-1 items-center gap-2 text-left"
          >
            <CardTitle className="truncate">{title}</CardTitle>
            {count && (
              <span className="shrink-0 text-xs font-normal text-slate-500">{count}</span>
            )}
            <ChevronDown
              className={cn(
                "ml-auto h-4 w-4 shrink-0 text-slate-500 transition-transform",
                expanded && "rotate-180",
              )}
              aria-hidden
            />
          </button>
          {onAdd && addLabel && (
            <Button
              variant="ghost"
              size="sm"
              aria-label={addLabel}
              onClick={onAdd}
            >
              <Plus className="h-3.5 w-3.5" aria-hidden />
            </Button>
          )}
          {onImprove && improveLabel && (
            <ImproveButton label={improveLabel} onClick={onImprove} />
          )}
        </div>
      </CardHeader>
      {expanded && (
        <CardContent className="flex flex-col gap-3">
          {children}
          {copilotPanel}
        </CardContent>
      )}
    </Card>
  );
}

export type SectionAccordionProps = {
  included: boolean;
  onToggleInclude: () => void;
  expanded: boolean;
  onToggleExpand: () => void;
};

export function ContactSection({
  state,
  onChange,
  onImprove,
  copilotPanel,
  ...accordion
}: {
  state: ResumeBuilderState;
  onChange: (next: ResumeBuilderState) => void;
  onImprove: (target: CopilotTarget) => void;
  copilotPanel?: ReactNode;
} & SectionAccordionProps) {
  const c = state.contact;
  const set = (patch: Partial<typeof c>) => onChange(patchContact(state, patch));
  return (
    <SectionCard
      title="Contact"
      count={c.fullName || undefined}
      onImprove={() => onImprove({ section: "contact", label: "Contact" })}
      improveLabel="Improve contact with AI"
      copilotPanel={copilotPanel}
      {...accordion}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor="builder-full-name">Full name</Label>
        <Input
          id="builder-full-name"
          value={c.fullName}
          onChange={(e) => set({ fullName: e.target.value })}
        />
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor="builder-title">Professional title</Label>
        <Input
          id="builder-title"
          placeholder="Senior Software Engineer"
          value={c.title}
          onChange={(e) => set({ title: e.target.value })}
        />
      </div>
      <div className="grid gap-3 sm:grid-cols-2">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="builder-email">Email</Label>
          <Input
            id="builder-email"
            type="email"
            value={c.email}
            onChange={(e) => set({ email: e.target.value })}
          />
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="builder-phone">Phone</Label>
          <Input
            id="builder-phone"
            value={c.phone}
            onChange={(e) => set({ phone: e.target.value })}
          />
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="builder-location">Location</Label>
          <Input
            id="builder-location"
            placeholder="Reston, VA"
            value={c.location}
            onChange={(e) => set({ location: e.target.value })}
          />
        </div>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="builder-linkedin">LinkedIn</Label>
          <Input
            id="builder-linkedin"
            placeholder="linkedin.com/in/you"
            value={c.linkedin}
            onChange={(e) => set({ linkedin: e.target.value })}
          />
        </div>
      </div>
    </SectionCard>
  );
}

export function SummarySection({
  state,
  onChange,
  onImprove,
  copilotPanel,
  ...accordion
}: {
  state: ResumeBuilderState;
  onChange: (next: ResumeBuilderState) => void;
  onImprove: (target: CopilotTarget) => void;
  copilotPanel?: ReactNode;
} & SectionAccordionProps) {
  return (
    <SectionCard
      title="Summary"
      count={state.summary.trim() ? `${state.summary.trim().length} chars` : undefined}
      onImprove={() => onImprove({ section: "summary", label: "Summary" })}
      improveLabel="Improve summary with AI"
      copilotPanel={copilotPanel}
      {...accordion}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor="builder-summary">Summary</Label>
        <Textarea
          id="builder-summary"
          rows={4}
          value={state.summary}
          onChange={(e) => onChange({ ...state, summary: e.target.value })}
        />
      </div>
    </SectionCard>
  );
}

export function ExperienceSection({
  state,
  onChange,
  onImprove,
  copilotPanel,
  activeIndex,
  ...accordion
}: {
  state: ResumeBuilderState;
  onChange: (next: ResumeBuilderState) => void;
  onImprove: (target: CopilotTarget) => void;
  copilotPanel?: ReactNode;
  activeIndex?: number;
} & SectionAccordionProps) {
  return (
    <SectionCard
      title="Experience"
      count={
        state.experience.length > 0
          ? `${state.experience.length} role${state.experience.length === 1 ? "" : "s"}`
          : undefined
      }
      onAdd={() => {
        onChange(addExperienceItem(state));
        // The new item's form lives inside the section, so open it.
        if (!accordion.expanded) accordion.onToggleExpand();
      }}
      addLabel="Add experience"
      {...accordion}
    >
      {state.experience.length === 0 && (
        <p className="text-sm text-slate-500">No experience yet — add your first role.</p>
      )}
      {state.experience.map((item, i) => (
        <div key={item.id} className="flex flex-col gap-3 rounded-xl border border-slate-200 p-3">
          <div className="flex items-center justify-between gap-2">
            <span className="text-sm font-medium text-slate-900">Experience {i + 1}</span>
            <span className="flex items-center gap-2">
              <ImproveButton
                label={`Improve experience ${i + 1} with AI`}
                onClick={() =>
                  onImprove({ section: "experience", index: i, label: `Experience ${i + 1}` })
                }
              />
              <Button
                variant="ghost"
                size="sm"
                aria-label={`Remove experience ${i + 1}`}
                onClick={() => onChange(removeExperienceItem(state, i))}
              >
                <Trash2 className="h-3.5 w-3.5" aria-hidden />
                Remove
              </Button>
            </span>
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-exp-${i}-title`}>Job title</Label>
              <Input
                id={`builder-exp-${i}-title`}
                value={item.title}
                onChange={(e) =>
                  onChange(updateExperienceItem(state, i, { title: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-exp-${i}-company`}>Company</Label>
              <Input
                id={`builder-exp-${i}-company`}
                value={item.company}
                onChange={(e) =>
                  onChange(updateExperienceItem(state, i, { company: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-exp-${i}-start`}>Start date</Label>
              <Input
                id={`builder-exp-${i}-start`}
                placeholder="2021"
                value={item.startDate}
                onChange={(e) =>
                  onChange(updateExperienceItem(state, i, { startDate: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-exp-${i}-end`}>End date</Label>
              <Input
                id={`builder-exp-${i}-end`}
                placeholder="Present"
                value={item.endDate}
                onChange={(e) =>
                  onChange(updateExperienceItem(state, i, { endDate: e.target.value }))
                }
              />
            </div>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor={`builder-exp-${i}-bullets`}>Bullets — one per line</Label>
            <Textarea
              id={`builder-exp-${i}-bullets`}
              rows={4}
              value={item.bullets.join("\n")}
              onChange={(e) =>
                onChange(
                  updateExperienceItem(state, i, { bullets: e.target.value.split("\n") }),
                )
              }
            />
          </div>
          {copilotPanel && activeIndex === i && copilotPanel}
        </div>
      ))}
    </SectionCard>
  );
}

export function EducationSection({
  state,
  onChange,
  onImprove,
  copilotPanel,
  activeIndex,
  ...accordion
}: {
  state: ResumeBuilderState;
  onChange: (next: ResumeBuilderState) => void;
  onImprove: (target: CopilotTarget) => void;
  copilotPanel?: ReactNode;
  activeIndex?: number;
} & SectionAccordionProps) {
  return (
    <SectionCard
      title="Education"
      count={
        state.education.length > 0
          ? `${state.education.length} entr${state.education.length === 1 ? "y" : "ies"}`
          : undefined
      }
      onAdd={() => {
        onChange(addEducationItem(state));
        // The new item's form lives inside the section, so open it.
        if (!accordion.expanded) accordion.onToggleExpand();
      }}
      addLabel="Add education"
      {...accordion}
    >
      {state.education.length === 0 && (
        <p className="text-sm text-slate-500">No education yet — add your first entry.</p>
      )}
      {state.education.map((item, i) => (
        <div key={item.id} className="flex flex-col gap-3 rounded-xl border border-slate-200 p-3">
          <div className="flex items-center justify-between gap-2">
            <span className="text-sm font-medium text-slate-900">Education {i + 1}</span>
            <span className="flex items-center gap-2">
              <ImproveButton
                label={`Improve education ${i + 1} with AI`}
                onClick={() =>
                  onImprove({ section: "education", index: i, label: `Education ${i + 1}` })
                }
              />
              <Button
                variant="ghost"
                size="sm"
                aria-label={`Remove education ${i + 1}`}
                onClick={() => onChange(removeEducationItem(state, i))}
              >
                <Trash2 className="h-3.5 w-3.5" aria-hidden />
                Remove
              </Button>
            </span>
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-edu-${i}-school`}>School</Label>
              <Input
                id={`builder-edu-${i}-school`}
                value={item.school}
                onChange={(e) =>
                  onChange(updateEducationItem(state, i, { school: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-edu-${i}-degree`}>Degree</Label>
              <Input
                id={`builder-edu-${i}-degree`}
                value={item.degree}
                onChange={(e) =>
                  onChange(updateEducationItem(state, i, { degree: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-edu-${i}-start`}>Start date</Label>
              <Input
                id={`builder-edu-${i}-start`}
                placeholder="2013"
                value={item.startDate}
                onChange={(e) =>
                  onChange(updateEducationItem(state, i, { startDate: e.target.value }))
                }
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor={`builder-edu-${i}-end`}>End date</Label>
              <Input
                id={`builder-edu-${i}-end`}
                placeholder="2017"
                value={item.endDate}
                onChange={(e) =>
                  onChange(updateEducationItem(state, i, { endDate: e.target.value }))
                }
              />
            </div>
          </div>
          {copilotPanel && activeIndex === i && copilotPanel}
        </div>
      ))}
    </SectionCard>
  );
}

export function SkillsSection({
  state,
  onChange,
  onImprove,
  copilotPanel,
  ...accordion
}: {
  state: ResumeBuilderState;
  onChange: (next: ResumeBuilderState) => void;
  onImprove: (target: CopilotTarget) => void;
  copilotPanel?: ReactNode;
} & SectionAccordionProps) {
  // Draft text so a trailing comma survives while typing: the input
  // value is derived from the parsed skills, so typing "Java," would
  // otherwise erase the comma the moment it is typed (split + filter).
  // The draft resets on blur, when the parsed list is shown again.
  const [draft, setDraft] = useState<string | null>(null);
  const inputValue = draft ?? state.skills.join(", ");
  return (
    <SectionCard
      title="Skills"
      count={
        state.skills.length > 0
          ? `${state.skills.length} skill${state.skills.length === 1 ? "" : "s"}`
          : undefined
      }
      onImprove={() => onImprove({ section: "skills", label: "Skills" })}
      improveLabel="Improve skills with AI"
      copilotPanel={copilotPanel}
      {...accordion}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor="builder-skills">Skills (comma separated)</Label>
        <Input
          id="builder-skills"
          placeholder="Java, Spring Boot, Kafka"
          value={inputValue}
          onChange={(e) => {
            setDraft(e.target.value);
            onChange({
              ...state,
              skills: e.target.value
                .split(",")
                .map((s) => s.trim())
                .filter(Boolean),
            });
          }}
          onBlur={() => setDraft(null)}
        />
      </div>
    </SectionCard>
  );
}
