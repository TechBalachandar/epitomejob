// One API module for the whole app. Components never hardcode a URL and
// never call fetch directly: they use these functions via TanStack Query.
// W1: calls go to the same-origin BFF proxy (/api/*), which forwards to the
// Spring Boot backend. The access token lives in Zustand memory only and is
// sent as a Bearer header; the refresh token is an httpOnly cookie the
// browser sends automatically, so the client never sees it.
import { apiFetch } from "./api-client";
import type {
  BillingPlan,
  BillingStatus,
  CheckoutResult,
  Entitlement,
} from "./types";

// --- W4: Billing (contract §1f) ------------------------------------------
// Same-origin BFF calls through apiFetch, so the 401-refresh behaviour is
// identical to every other BFF call. The plans page calls status first;
// plans are only fetched when billing is enabled (the backend 404s on
// /billing/plans while the flag is off).
export async function fetchBillingStatus(): Promise<BillingStatus> {
  return apiFetch<BillingStatus>("/billing/status");
}

export async function fetchBillingPlans(): Promise<BillingPlan[]> {
  return apiFetch<BillingPlan[]>("/billing/plans");
}

export async function createBillingCheckout(
  planCode: string,
): Promise<CheckoutResult> {
  return apiFetch<CheckoutResult>("/billing/checkout", {
    method: "POST",
    body: JSON.stringify({ planCode }),
  });
}

export async function fetchMyEntitlement(): Promise<Entitlement> {
  return apiFetch<Entitlement>("/billing/entitlement/me");
}
