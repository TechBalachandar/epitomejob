package com.epitomejob.common.constants

/**
 * Billing (M14, W4 contract §1) constants: plans, providers, sessions, entitlements.
 *
 * One of the feature-owned groups split out of [AppConstants] (Gate 3).
 * The values live here; [AppConstants.Billing] re-exports them one-for-one
 * so every existing `AppConstants.Billing.*` reference — including uses in
 * annotations such as `@ConditionalOnProperty` and `@RequestHeader` — keeps
 * compiling unchanged. The `List` constant is `@JvmField` so Java callers
 * keep reading it as a static field.
 */
object BillingConstants {
  /** Property names for the features.billing block (application.yml). */
  const val FEATURE_PROVIDER = "features.billing.provider"
  const val FEATURE_ENABLED = "features.billing.enabled"

  /** Provider names, as selected by features.billing.provider. */
  const val PROVIDER_STRIPE = "stripe"
  const val PROVIDER_FAKE = "fake"

  /** Plan codes, in seed order (V5__billing.sql). Do not invent others. */
  const val PLAN_SPRINT_PASS = "SPRINT_PASS"
  const val PLAN_LIFETIME = "LIFETIME"
  const val PLAN_HUMAN_REVIEWED = "HUMAN_REVIEWED"

  /** Display order for GET /billing/plans (seed order, not alphabetical). */
  @JvmField
  val SEED_ORDER: List<String> =
    listOf(
      PLAN_SPRINT_PASS,
      PLAN_LIFETIME,
      PLAN_HUMAN_REVIEWED,
    )

  /** Checkout session statuses (billing.checkout_sessions). */
  const val SESSION_STATUS_CREATED = "CREATED"
  const val SESSION_STATUS_PAID = "PAID"
  const val SESSION_STATUS_EXPIRED = "EXPIRED"
  const val SESSION_STATUS_CANCELLED = "CANCELLED"

  /** Entitlement statuses (billing.entitlements). */
  const val ENTITLEMENT_STATUS_ACTIVE = "ACTIVE"
  const val ENTITLEMENT_STATUS_EXPIRED = "EXPIRED"
  const val ENTITLEMENT_STATUS_PENDING_MANUAL = "PENDING_MANUAL"

  /** Returned by GET /billing/entitlement/me when the user has no entitlement. */
  const val ENTITLEMENT_STATUS_NONE = "NONE"

  /** Webhook event type on the wire (both providers normalise to this). */
  const val WEBHOOK_EVENT_CHECKOUT_COMPLETED = "CHECKOUT_COMPLETED"

  /** Stripe event type that maps to CHECKOUT_COMPLETED. */
  const val STRIPE_EVENT_CHECKOUT_SESSION_COMPLETED = "checkout.session.completed"

  /** Stripe webhook signature header. */
  const val STRIPE_SIGNATURE_HEADER = "Stripe-Signature"

  /** Fake provider session ids look like fake_<uuid>. */
  const val FAKE_SESSION_PREFIX = "fake_"

  /** Stripe Checkout redirect targets (appended to app.public-url). */
  const val SUCCESS_URL_SUFFIX =
    "/plans?checkout=success&session_id={CHECKOUT_SESSION_ID}"
  const val CANCEL_URL_SUFFIX = "/plans?checkout=cancelled"

  /** JSON field names of the fake provider's webhook payload. */
  const val WEBHOOK_FIELD_TYPE = "type"
  const val WEBHOOK_FIELD_PROVIDER_SESSION_ID = "providerSessionId"

  /** JSON path to the session id in a Stripe event payload: data.object.id. */
  const val WEBHOOK_PAYLOAD_DATA = "data"
  const val WEBHOOK_PAYLOAD_OBJECT = "object"
  const val WEBHOOK_PAYLOAD_ID = "id"
}
