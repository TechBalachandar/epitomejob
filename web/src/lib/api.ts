// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
//
// Split 2026-11-29 (Gate 3b): the former 805-line api.ts is now one module
// per domain below; this file only re-exports them, so every existing
// import from "@/lib/api" keeps working unchanged.
export * from "./api-client";
export * from "./api-auth";
export * from "./api-profile";
export * from "./api-coach";
export * from "./api-billing";
export * from "./api-resumes";
export * from "./api-approvals";
export * from "./api-notifications";
export * from "./api-jobs";
export * from "./api-tracker";
export * from "./api-interviews";
export * from "./api-resume-builder";
