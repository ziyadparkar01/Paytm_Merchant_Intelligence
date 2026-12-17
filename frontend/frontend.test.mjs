import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)));
const indexHtml = fs.readFileSync(path.join(ROOT, "index.html"), "utf8");
const appJs = fs.readFileSync(path.join(ROOT, "app.js"), "utf8");

function makeDomHarness(fetchImpl) {
  const elements = new Map();

  function makeClassList(initial = "") {
    const set = new Set(initial.split(/\s+/).filter(Boolean));
    return {
      add(...cls) { cls.forEach((c) => set.add(c)); },
      remove(...cls) { cls.forEach((c) => set.delete(c)); },
      toggle(c, force) {
        if (force === undefined) {
          if (set.has(c)) set.delete(c);
          else set.add(c);
        } else if (force) set.add(c);
        else set.delete(c);
      },
      contains(c) { return set.has(c); },
      toString() { return [...set].join(" "); },
    };
  }

  function createEl(id, tag = "div", classAttr = "") {
    const listeners = {};
    const el = {
      id,
      tagName: tag.toUpperCase(),
      classList: makeClassList(classAttr),
      set className(v) { el._className = v; el.classList = makeClassList(v); },
      get className() { return el._className ?? el.classList.toString(); },
      dataset: {},
      style: {},
      children: [],
      files: [],
      value: "",
      checked: false,
      disabled: false,
      textContent: "",
      _innerHTML: "",
      set innerHTML(val) {
        el._innerHTML = String(val);
        const idMatches = [...el._innerHTML.matchAll(/id="([^"]+)"/g)];
        for (const m of idMatches) {
          if (!elements.has(m[1])) createEl(m[1]);
        }
      },
      get innerHTML() { return el._innerHTML; },
      insertAdjacentHTML(_pos, html) { el.innerHTML = el._innerHTML + html; },
      prepend(child) { el.children.unshift(child); },
      appendChild(child) { el.children.push(child); return child; },
      querySelectorAll() { return []; },
      addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
      click() {
        if (typeof el.onclick === "function") el.onclick();
        (listeners.click || []).forEach((fn) => fn());
      },
    };
    if (id) elements.set(id, el);
    return el;
  }

  for (const match of indexHtml.matchAll(/id="([^"]+)"/g)) {
    const tagStart = indexHtml.lastIndexOf("<", match.index);
    const tagSlice = indexHtml.slice(tagStart, match.index + 80);
    const classMatch = tagSlice.match(/class="([^"]*)"/);
    createEl(match[1], "div", classMatch ? classMatch[1] : "");
  }

  const stepPills = [1, 2, 3, 4, 5, 6, 7, 8, 9].map((n) => {
    const pill = createEl(null, "div", "step-pill");
    pill.dataset.step = String(n);
    return pill;
  });
  const stepper = elements.get("journeyStepper");
  stepper.querySelectorAll = (sel) => (sel === ".step-pill" ? stepPills : []);

  const sandbox = {
    window: {
      APP_CONFIG: { API_BASE_URL: "http://localhost:8080/api", GOOGLE_CLIENT_ID: "" },
      location: { hash: "#copilot" },
      addEventListener() {},
    },
    document: {
      getElementById(id) { return elements.get(id) || createEl(id); },
      querySelectorAll() { return []; },
      createElement(tag) { return createEl(null, tag); },
    },
    localStorage: {
      _store: new Map(),
      getItem(k) { return this._store.get(k) ?? null; },
      setItem(k, v) { this._store.set(k, String(v)); },
      removeItem(k) { this._store.delete(k); },
    },
    fetch: fetchImpl || (async () => ({
      ok: true,
      status: 200,
      json: async () => ({ googleEnabled: false }),
      text: async () => JSON.stringify({ googleEnabled: false }),
    })),
    AbortController,
    FormData: class {},
    DataTransfer: class { constructor() { this.items = { add() {} }; this.files = []; } },
    EventSource: class { addEventListener() {} close() {} },
    Chart: class { destroy() {} },
    URL: { createObjectURL() { return ""; }, revokeObjectURL() {} },
    Blob: class {},
    setTimeout,
    clearTimeout,
    console,
  };
  sandbox.window.document = sandbox.document;
  vm.createContext(sandbox);
  vm.runInContext(appJs, sandbox, { filename: "frontend/app.js" });
  return { sandbox, elements, stepPills };
}

test("index.html includes all 9 merchant workflow steps and dedicated Phase 2 cards", () => {
  const requiredIds = [
    "journeyStepper",
    "dpdpConsentCard",
    "copilotUploadCard",
    "copilotValidationCard",
    "copilotDataQualityCard",
    "copilotMerchantOverview",
    "copilotBusinessAnswersCard",
    "copilotEvidenceCard",
    "copilotActionReviewCard",
    "copilotComparisonCard",
    "copilotOutcomeCard",
    "copilotTransparencyCard",
    "approveCopilotBtn",
    "rejectCopilotBtn",
  ];
  for (const id of requiredIds) {
    assert.ok(indexHtml.includes(`id="${id}"`), `Missing DOM element id="${id}"`);
  }
});

test("renders data quality panel, 6-part evidence, comparison table, and decision lifecycle interactions", async () => {
  const calls = [];
  const sampleRec = {
    id: 42,
    merchantId: "USER_shop_1",
    eligibleAbove1L: true,
    monthlyUpiVolume: 145000,
    largeUpiCount: 12,
    largeUpiVolume: 54000,
    atRiskCount: 3,
    atRiskVolume: 13500,
    projectedMdrCost: 162,
    riskLevel: "HIGH",
    recommendedAction: "UPI_EMI",
    actionTitle: "Enable Zero-Surcharge UPI & Credit EMI on >₹2,000 Orders",
    actionRationale: "High-ticket failures occurred more often than small-ticket failures.",
    merchantBenefitSummary: "Estimated ₹8,775/mo preserved (model estimate, not guaranteed).",
    projectedRetainedMonthlyInr: 8775,
    complianceNotes: "RBI/NPCI zero surcharge compliant",
    modelUsed: "PaytmMerchantGrowthCopilot-TribuoEnsemble v2.1.0",
    modelVersion: "2.1.0",
    status: "PENDING_APPROVAL",
    createdAt: "2026-12-18T01:00:00",
    lastActionBy: "shop@example.com",
    recommendationCategory: "HIGH_TICKET_RETENTION",
    reliabilityStatus: "VALID",
    dataQualityStatus: "NEEDS_ATTENTION",
    confidenceScore: 0.91,
    projected30dVolumeInr: 160000,
    forecastLowerInr: 125000,
    forecastUpperInr: 195000,
    dataQuality: {
      dataQualityStatus: "NEEDS_ATTENTION",
      modelReliability: "LOW_CONFIDENCE",
      cashEvidencePresent: false,
      issues: [{
        code: "MISSING_TIMESTAMPS",
        severity: "MEDIUM",
        label: "Missing transaction timestamps",
        affectedCount: 2,
        impact: "2 rows lacked timestamps.",
      }],
      impactSummary: ["Treat trend estimates cautiously because timestamps were missing."],
    },
    historicalComparison: {
      baselineAvailable: true,
      periodLabel: "Second half vs first half",
      priorTxCount: 10,
      recentTxCount: 10,
      volumeChangePct: 12.5,
      priorSuccessRatePct: 90.0,
      recentSuccessRatePct: 80.0,
      successRateDeltaPp: -10.0,
      highTicketFailRatePct: 25.0,
      lowTicketFailRatePct: 5.0,
      comparisonBasisNote: "Measured strictly against your earlier period.",
    },
    structuredEvidence: {
      observedFacts: ["Orders >₹2,000 failed 25.0% vs 5.0% on <=₹2,000."],
      detectedPatterns: ["High-ticket failure rate exceeds small-order failure rate."],
      possibleExplanations: ["Hypothesis: issuer limit drops may be contributing."],
      recommendedActions: ["Enable Zero-Surcharge UPI & Credit EMI."],
      expectedOutcomes: ["Estimated ₹8,775/mo preserved (not guaranteed)."],
      limitationsAndUncertainty: ["Offline cash payments were not present in your ledger."],
    },
    comparison: {
      preferredCategory: "HIGH_TICKET_RETENTION",
      preferredRationale: "Highest priority score among eligible options.",
      alternatives: [
        {
          recommendationCategory: "HIGH_TICKET_RETENTION",
          actionCode: "UPI_EMI",
          title: "Enable Zero-Surcharge UPI & Credit EMI",
          eligible: true,
          supportingEvidence: "25% fail rate >₹2,000",
          expectedBenefit: "₹8,775/mo preserved",
          possibleTradeOffs: "Zero buyer surcharge permitted.",
          operationalComplexity: "Low",
          risks: "Issuer uptake dependent",
          dataConfidence: "LOW_CONFIDENCE",
          recommended: true,
        },
        {
          recommendationCategory: "STABLE_HEALTHY_ACCEPTANCE",
          actionCode: "NO_ACTION_EXEMPT",
          title: "Maintain current acceptance",
          eligible: true,
          supportingEvidence: "Baseline option",
          expectedBenefit: "₹0 added fees",
          possibleTradeOffs: "Leaves high-ticket drops unaddressed.",
          operationalComplexity: "Zero",
          risks: "Missed recovery",
          dataConfidence: "LOW_CONFIDENCE",
          recommended: false,
        },
      ],
    },
    transitionHistory: [{
      fromStatus: null,
      toStatus: "PENDING_APPROVAL",
      timestamp: "2026-12-18T01:00:00",
      actor: "shop@example.com",
      note: "Initial recommendation generated.",
    }],
  };

  const statusPayload = {
    consentGranted: true,
    aiCoreConfigured: true,
    aiModel: "PaytmMerchantGrowthCopilot-TribuoEnsemble v2.1.0",
    merchantCollectionCount: 20,
    dataQuality: sampleRec.dataQuality,
    historicalComparison: sampleRec.historicalComparison,
  };

  const snapshot = {
    dashboard: { totalTransactions: 20, totalTransactionValue: 145000, successfulTransactions: 17, successRate: 85, failedTransactions: 3 },
    insights: { topPaymentMethod: "UPI", paymentMethodTotals: { UPI: 130000 } },
    reconciliation: { pendingSettlementAmount: 5000, pendingCount: 1, discrepancyCount: 0 },
  };

  const { sandbox, elements } = makeDomHarness(async (url, opts = {}) => {
    calls.push({ url, method: opts.method || "GET" });
    return {
      ok: true,
      status: 200,
      json: async () => ({}),
      text: async () => JSON.stringify({}),
    };
  });

  sandbox.latestWorkspaceSnapshot = snapshot;
  sandbox.renderCopilotRecommendations([sampleRec], statusPayload, { active: true });

  // Data quality panel & plain language impact note
  assert.match(elements.get("dataQualityBadge").textContent, /NEEDS ATTENTION/);
  assert.match(elements.get("copilotDataQualityBody").innerHTML, /Missing transaction timestamps/);
  assert.match(elements.get("copilotDataQualityImpact").innerHTML, /2 rows lacked timestamps|timestamps were missing/);

  // 6-part evidence, plain-language business answers & zero ML jargon in main merchant cards
  const merchantText =
    elements.get("copilotBusinessAnswersBody").innerHTML +
    elements.get("copilotEvidenceBody").innerHTML +
    elements.get("copilotActionReviewBody").innerHTML +
    elements.get("copilotComparisonBody").innerHTML;
  assert.match(elements.get("copilotBusinessAnswersBody").innerHTML, /Orders above ₹2,000 failed 25%/);
  assert.match(elements.get("copilotEvidenceBody").innerHTML, /Offline cash payments were not present/);
  assert.match(elements.get("copilotComparisonBody").innerHTML, /PREFERRED/);
  for (const jargon of ["One-Class SVM", "K-Means", "Huber", "AdaGrad"]) {
    assert.ok(!merchantText.includes(jargon), `Unexpected ML jargon "${jargon}" in merchant cards`);
  }

  // PENDING_APPROVAL approve button click triggers POST /approve
  elements.get("approveCopilotBtn").click();
  await new Promise((r) => setTimeout(r, 20));
  assert.ok(calls.some((c) => c.url.endsWith("/copilot/recommendations/42/approve") && c.method === "POST"));

  // APPROVED state reveals Activate button & calls /activate
  const approvedRec = {
    ...sampleRec,
    status: "APPROVED",
    decidedAt: "2026-12-18T01:05:00",
    approvedAt: "2026-12-18T01:05:00",
    transitionHistory: [
      ...sampleRec.transitionHistory,
      { fromStatus: "PENDING_APPROVAL", toStatus: "APPROVED", timestamp: "2026-12-18T01:05:00", actor: "shop@example.com", note: "Approved" },
    ],
  };
  sandbox.renderCopilotRecommendations([approvedRec], statusPayload, { active: true });
  assert.match(elements.get("decisionRecordedBanner").textContent, /Decision recorded/);
  elements.get("activateCopilotBtn").click();
  await new Promise((r) => setTimeout(r, 20));
  assert.ok(calls.some((c) => c.url.endsWith("/copilot/recommendations/42/activate") && c.method === "POST"));

  // ACTIVATED state reveals Complete button & calls /complete
  const activatedRec = { ...approvedRec, status: "ACTIVATED", activatedAt: "2026-12-18T01:06:00" };
  sandbox.renderCopilotRecommendations([activatedRec], statusPayload, { active: true });
  elements.get("completeCopilotBtn").click();
  await new Promise((r) => setTimeout(r, 20));
  assert.ok(calls.some((c) => c.url.endsWith("/copilot/recommendations/42/complete") && c.method === "POST"));
});
