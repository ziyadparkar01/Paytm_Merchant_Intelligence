# Hackathon Requirement Mapping — Paytm Merchant Growth Copilot

This document maps the implemented **Paytm Merchant Growth Copilot** honestly against Paytm's three hackathon challenge themes, distinguishing verified capabilities from missing external integrations and out-of-scope consumer features.

---

## Challenge 1 — Win the Merchant's Payment Mix *(Primary Product Focus)*

**Challenge Question:** *Which merchant segments and parts of their payment flow can Paytm capture and retain, and what commercial strategy makes that possible?*

### Implemented Capabilities
- **Provider-Aware Payment Mix Intelligence (`PaymentMixAnalyticsService`, `PaymentProvider`, `ProviderSource`):**
  - Separates **Payment Method** (`UPI`, `CARD`, `NETBANKING`, `WALLET`) from **Payment Provider** (`PAYTM`, `OTHER_UPI_PROVIDER`, `BANK_APPLICATION`, `OTHER_PROCESSOR`, `UNKNOWN`).
  - Never infers Paytm attribution from `UPI` alone or from free-text descriptions; unclassified rows remain `UNKNOWN` and **provider attribution coverage %** is always surfaced.
  - Computes value share vs. count share, method/provider success & failure rates (with minimum sample thresholds), and period-over-period mix-shift alerts.
- **Merchant Segmentation & Opportunity Prioritisation (`TribuoMlModelRegistry`, `MerchantOpportunityScoringService`):**
  - Local Java-native **Oracle Tribuo 4.3.2** ensemble (`K-Means`, `One-Class SVM`, `Logistic Regression`, `Linear Trend`) extracts 16 privacy-safe features without external LLM calls.
  - Deterministic, transparent heuristic opportunity scoring (`HIGH_PAYTM_SHARE_RETENTION`, `LOW_PAYTM_SHARE_OPPORTUNITY`, `HIGH_UPI_VOLUME`, `HIGH_CARD_OPPORTUNITY`, `HIGH_TICKET_ACCEPTANCE_OPPORTUNITY`, `PAYMENT_FAILURE_OPPORTUNITY`, `INSUFFICIENT_PROVIDER_DATA`, `HEALTHY_PAYMENT_MIX`) with explicit missing-data disclosures.
- **Commercial MDR Scenario Simulator (`MdrScenarioSimulatorService`):**
  - Uses `BigDecimal` arithmetic to compare current vs. proposed MDR (bps), eligible volume, merchant fee/savings, Paytm gross revenue, contribution (when processing cost is supplied), and break-even incremental volume.
  - Requires explicit user-entered assumptions, returns `N/A` for missing cost/tax inputs, and never commits real pricing changes.
- **Before/After Payment-Share Impact Measurement (`MerchantImpactMeasurementService`, `ImpactWorkflowService`):**
  - Captures immutable baseline snapshots including Paytm share %, other-provider share %, unknown share %, and attribution coverage %, and measures post-intervention changes in percentage points (`pp`), volume, and value under `VALID` / `LIMITED_COMPARABILITY` / `INSUFFICIENT_DATA` / `INVALID_COMPARISON` gates without claiming causation.

### Known Limitations & Missing Integrations
- No live connection to Paytm Merchant Dashboard APIs, NPCI switch telemetry, or competitor PSP feeds; provider attribution relies on uploaded merchant CSV/PDF statements or isolated synthetic demo scenarios (`SYNTH_`).
- No real Paytm pricing/settlement contract engine; MDR simulations are hypothetical decision-support calculations.

---

## Challenge 2 — The Next 100 Million Indians Online *(Merchant Accessibility Scope Only)*

This application is a **B2B merchant intelligence platform**, **not** a consumer onboarding or first-time digital payments product. It does **not** claim to solve consumer digital adoption.

### Implemented Merchant Accessibility Improvements
- **Vernacular Merchant Support (`frontend/i18n.js`):** Controlled local dictionary for **English (`en`)**, **Hindi (`hi`)**, and **Kannada (`kn`)** without external LLM translation calls, keeping English technical terms alongside local explanations.
- **Plain-Language Explanations & INR Formatting:** Step-by-step plain-language answers, clear UPI/QR/settlement terminology, and Indian Rupee (`₹`) formatting.
- **Mobile-First & Low-Bandwidth Layout:** Clean white SaaS theme (`#FFFFFF` / `#F6F7F9`), responsive off-canvas drawer, minimal assets, no heavy animations.
- **Explicit Trust & Consent (`ConsentService`, DPDP UI):** Unchecked-by-default granular consent, workspace data isolation, and one-click consent withdrawal & data erasure.

### What Remains Missing for a Consumer-First Product
- Consumer voice/assisted onboarding, vernacular UPI payment flows, offline/USSD/feature-phone UX, Aadhaar/KYC onboarding, and consumer literacy tooling are outside the scope of this merchant dashboard.

---

## Challenge 3 — A Reason to Open Paytm Every Week *(Merchant Weekly Review Scope Only)*

This application addresses **merchant retention** via a periodic business review, **not** consumer multi-product engagement across credit, insurance, and investments.

### Implemented Merchant Retention Experience
- **Weekly Merchant Intelligence Review (`WeeklyIntelligenceService`, `#copilotWeeklyCard`):**
  - Summarizes reporting period, batch upload freshness, acceptance performance, payment-mix changes, Paytm share (when coverage supports), high-impact failures, settlement delays, approved actions, and one recommended next action from persisted data.
  - Explicitly states data freshness from batch uploads rather than fabricating real-time push notifications.
- **Local Privacy-First PDF Report (`MerchantReportService`):**
  - 10-section (A–J) Apache PDFBox report generated 100% locally in Java with zero external API/LLM calls and zero raw transaction rows or customer PII.

### What Remains Missing for Consumer Weekly Engagement
- Consumer credit, insurance, mutual funds/gold/investments, bill-pay streaks, and live consumer push notifications require separate consumer-product backends and authorised financial-product integrations not present in this repository.
