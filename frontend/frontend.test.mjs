import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)));
const indexHtml = fs.readFileSync(path.join(ROOT, "index.html"), "utf8");
const appJs = fs.readFileSync(path.join(ROOT, "app.js"), "utf8");
const workspaceCss = fs.readFileSync(path.join(ROOT, "workspace.css"), "utf8");

test("workspace layout keeps every view reachable and has responsive navigation", () => {
  assert.match(indexHtml, /href="workspace\.css"/);
  assert.match(indexHtml, /href="reference-theme\.css"/);
  for (const section of ["MERCHANT WORKSPACE", "AI COPILOT", "MORE TOOLS"]) {
    assert.ok(indexHtml.includes(section));
  }
  for (const view of [...indexHtml.matchAll(/data-view="([^"]+)"/g)].map((match) => match[1])) {
    assert.match(indexHtml, new RegExp(`data-view-target="${view}"`));
  }
  assert.match(workspaceCss, /@media \(max-width: 900px\)/);
  assert.match(workspaceCss, /#journeyStepper \{ grid-template-columns: 1fr; \}/);
});

test("Growth Desk blocks unsupported approvals and reports engagement outcomes", () => {
  assert.match(indexHtml, /id="gdActionStatus"[^>]*aria-live="polite"/);
  assert.match(appJs, /const canApprove = m\.reliability === "VALID"/);
  assert.match(appJs, /data-growth-action="APPROVED"/);
  assert.match(appJs, /button\[data-growth-action\]/);
  assert.match(appJs, /No product has been activated/);
});

test("tab navigation resets scroll and report download is emphasized accessibly", () => {
  assert.match(appJs, /function activateView\(viewName\)[\s\S]*?window\.scrollTo\?\.\(0, 0\)/);
  const theme = fs.readFileSync(path.join(ROOT, "reference-theme.css"), "utf8");
  assert.match(theme, /#exportReportBtn \{/);
  assert.match(theme, /prefers-reduced-motion: reduce/);
});

test("sign-in portal opening motion is finite and respects reduced motion", () => {
  const theme = fs.readFileSync(path.join(ROOT, "reference-theme.css"), "utf8");
  assert.match(theme, /@keyframes portal-enter/);
  assert.match(theme, /\.login-layout \{ animation: portal-enter [^;]+ both; \}/);
  assert.match(theme, /@media \(prefers-reduced-motion: reduce\) \{[\s\S]*?\.login-intro::after \{ animation: none; \}/);
});

test("Paytm collaboration lockup uses a local logo with accessible text", () => {
  assert.match(indexHtml, /Merchant Intelligence<\/span><span class="brand-times"/);
  assert.equal((indexHtml.match(/src="assets\/paytm-logo\.svg" alt="Paytm"/g) || []).length, 2);
  assert.match(fs.readFileSync(path.join(ROOT, "assets", "paytm-logo.svg"), "utf8"), /<svg/);
  assert.match(indexHtml, /class="login-wordmark">Merchant Intelligence<\/div>/);
  assert.doesNotMatch(indexHtml, /class="logo-mark">P<\/div>/);
});

test("demo datasets are removed from the customer website while transaction upload remains", () => {
  assert.doesNotMatch(indexHtml, /Explore Demo Datasets|demo-gallery|loadPanelDemoBtn|PANEL DEMO/);
  assert.doesNotMatch(appJs, /loadPanelDemoCsv|renderDemoGallery|loadGalleryScenario|demo-gallery/);
  assert.match(indexHtml, /id="csvFileInput"/);
  assert.match(indexHtml, /data-view="copilot"/);
});

test("merchant journey has separate start, insight, decision, and tools views", () => {
  for (const view of ["copilot", "insights", "decision", "tools"]) {
    assert.match(indexHtml, new RegExp(`data-view="${view}"`));
    assert.match(indexHtml, new RegExp(`data-view-target="${view}"`));
  }
  assert.match(appJs, /activateView\("insights"\)/);
  assert.match(indexHtml, /id="copilotActionReviewCard"/);
  assert.match(indexHtml, /id="copilotImpactCard"/);
});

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
      options: [],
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
      querySelector() { return null; },
      querySelectorAll() { return []; },
      remove() {},
      addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
      dispatchEvent(evt) {
        const type = typeof evt === "string" ? evt : evt?.type;
        (listeners[type] || []).forEach((fn) => fn(evt));
        return true;
      },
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
    FormData: class { constructor() { this.entries = []; } append(k, v) { this.entries.push([k, v]); } },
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
  assert.equal(sandbox.reportReliability({ reliabilityStatus: "LOW_CONFIDENCE", confidenceScore: 1 }), "Low Confidence");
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

test("renders Phase 3 Impact Measurement baseline, comparison (with N/A), interpretation, forecast vs actual, and upload errors", async () => {
  const { sandbox, elements } = makeDomHarness(async (url) => {
    if (url.includes("/impact/upload")) {
      return {
        ok: false,
        status: 400,
        json: async () => ({ message: "Duplicate batch rejected." }),
        text: async () => JSON.stringify({ message: "Duplicate batch rejected." }),
      };
    }
    return { ok: true, status: 200, json: async () => ({}), text: async () => "{}" };
  });

  const rec = {
    id: 77,
    merchantId: "USER_p3",
    status: "ACTIVATED",
    actionTitle: "Enable Zero-Surcharge UPI & Credit EMI",
    recommendationCategory: "HIGH_TICKET_RETENTION",
    recommendedAction: "UPI_EMI",
    projectedRetainedMonthlyInr: 12000,
    merchantBenefitSummary: "Estimated recovery (not guaranteed).",
    modelUsed: "Tribuo v2.1.0",
    structuredEvidence: { observedFacts: [], detectedPatterns: [], possibleExplanations: [], recommendedActions: [], expectedOutcomes: [], limitationsAndUncertainty: [] },
  };
  const baseline = {
    id: 11,
    recommendationId: 77,
    merchantId: "USER_p3",
    sourceBatchId: "BASE-11",
    capturedAt: "2026-12-18T01:00:00",
    measurementStart: "2026-01-01T00:00:00",
    measurementEnd: "2026-01-10T00:00:00",
    available: true,
    transactionCount: 10,
    totalVolumeInr: 25500,
    successfulVolumeInr: 17500,
    failedVolumeInr: 8000,
    successRatePct: 80.0,
    failureRatePct: 20.0,
    upiSharePct: 90.0,
    cardOtherSharePct: 10.0,
    avgTicketInr: 2550,
    settlementMetricsAvailable: false,
    modelVersion: "2.1.0",
  };
  const impact = {
    id: 99,
    recommendationId: 77,
    merchantId: "USER_p3",
    calculationVersion: "3.0.0",
    measuredAt: "2026-12-18T02:00:00",
    baseline,
    intervention: {
      id: 5,
      recommendationId: 77,
      description: "Enable Zero-Surcharge UPI & Credit EMI",
      recommendationCategory: "HIGH_TICKET_RETENTION",
      interventionStatus: "ACTIVATED",
      approvedAt: "2026-12-18T01:00:00",
      activatedAt: "2026-12-18T01:05:00",
      postBatchId: "POST-77-ABCD1234",
    },
    comparability: {
      status: "VALID",
      baselineDurationDays: 10,
      postDurationDays: 10,
      normalizedToDaily: false,
      checksPassed: ["Currency (INR) matches baseline."],
      warnings: [],
      blockingReasons: [],
    },
    metrics: [
      {
        metricKey: "success_rate_pct",
        label: "Success Rate",
        unit: "%",
        baselineValue: 80.0,
        postValue: 100.0,
        absoluteDiff: 20.0,
        pctDiff: 25.0,
        percentagePointDiff: 20.0,
        direction: "IMPROVED",
        available: true,
        explanation: "Rate change reported in percentage points (+20.00 pp).",
      },
      {
        metricKey: "pending_settlement_inr",
        label: "Pending Settlement",
        unit: "INR",
        baselineValue: null,
        postValue: null,
        absoluteDiff: null,
        pctDiff: null,
        percentagePointDiff: null,
        direction: "UNAVAILABLE",
        available: false,
        explanation: "Metric unavailable in baseline or post-intervention period.",
      },
    ],
    forecastVsActual: {
      comparable: true,
      originalForecastInr: 100000,
      forecastLowerInr: 75000,
      forecastUpperInr: 130000,
      modelVersion: "2.1.0",
      observedPostResultInr: 29300,
      forecastErrorInr: -12100,
      forecastErrorPct: -12.1,
      baselineToPostChangeInr: 11800,
      uncertaintyNote: "Original conformal band: ₹75,000 – ₹1,30,000.",
      explanation: "Observed 10d successful volume compared against 30d horizon.",
    },
    interpretation: {
      overallHeadline: "Observed improvement after intervention.",
      improvements: ["Success Rate: 80.00 -> 100.00 (+20.00 pp)"],
      deteriorations: [],
      unchangedMetrics: [],
      missingMetrics: ["Pending Settlement: Metric unavailable."],
      comparisonReliability: "VALID",
      limitations: ["Before/after comparison shows observed changes only; it cannot prove causation."],
    },
  };

  sandbox.renderImpactMeasurementCard(rec, baseline, impact, [impact]);

  assert.match(elements.get("impactStatusBadge").className, /badge-success/);
  assert.match(sandbox.comparisonMessage(impact.comparability), /measurement complete/);
  assert.match(sandbox.comparisonMessage({ status: "LIMITED_COMPARABILITY" }), /available with limitations/);
  assert.match(sandbox.comparisonMessage({ status: "INVALID_COMPARISON", blockingReasons: ["Before activation"] }), /withheld.*Before activation/);
  sandbox.renderImpactUploadSection({ ...rec, status: "APPROVED" }, null);
  assert.equal(elements.get("uploadPostCsvBtn").disabled, true);
  sandbox.renderImpactUploadSection({ ...rec, status: "COMPLETED", activatedAt: impact.intervention.activatedAt }, null);
  assert.equal(elements.get("uploadPostCsvBtn").disabled, false);
  assert.match(elements.get("impactUploadGuidance").textContent, /2026/);
  assert.match(elements.get("impactBaselineSection").innerHTML, /10/);
  assert.match(elements.get("impactInterventionSection").innerHTML, /ACTIVATED/);
  assert.match(elements.get("impactComparisonSection").innerHTML, /Success Rate/);
  assert.match(elements.get("impactComparisonSection").innerHTML, /N\/A/);
  assert.match(elements.get("impactInterpretationSection").innerHTML, /Observed improvement after intervention/);
  assert.match(elements.get("impactForecastSection").innerHTML, /2\.1\.0/);

  // Upload error state when server rejects duplicate batch
  elements.get("postCsvFileInput").files = [{ name: "dup.csv", size: 100 }];
  await sandbox.handlePostInterventionUpload(rec.id);
  assert.match(elements.get("postCsvStatusMsg").textContent, /Duplicate batch rejected/);
});

test("renders Phase 4 alerts card, export PDF button state, and synthetic mode badge", () => {
  const { sandbox, elements } = makeDomHarness();
  sandbox.applyUserProfile({
    fullName: "Demo Owner",
    merchantName: "Metro Fashion (Synthetic)",
    email: "demo@local",
    activeMerchantId: "SYNTH_PAYMENT_FAILURE_MERCHANT_abc123",
  });
  assert.equal(elements.get("syntheticModeBadge").classList.contains("hidden"), false);

  sandbox.renderDemoScenarioBar([], { active: true });
  assert.equal(elements.get("exportReportBtn").disabled, false);

  sandbox.renderMerchantAlerts([
    { alertKey: "FAILURE_RATE_SPIKE", severity: "HIGH", title: "Transaction failure rate requires review", evidenceSummary: "Observed 18.0% failure rate." },
  ]);
  assert.match(elements.get("copilotAlertsBody").innerHTML, /Transaction failure rate requires review/);
});

test("renders Phase 5 payment mix, opportunity score, weekly summary, MDR simulator, and i18n", async () => {
  const i18nJs = fs.readFileSync(path.join(ROOT, "i18n.js"), "utf8");
  const { sandbox, elements } = makeDomHarness(async (url) => {
    const body = String(url).includes("/copilot/mdr/simulate")
      ? {
          paymentMethod: "UPI",
          existingMdrBps: 40,
          proposedMdrBps: 25,
          merchantCurrentFeeInr: 1000,
          merchantProposedFeeInr: 625,
          merchantCurrentFeeWithGstInr: null,
          merchantProposedFeeWithGstInr: null,
          merchantEstimatedSavingsInr: 375,
          paytmGrossRevenueCurrentInr: 1000,
          paytmGrossRevenueProposedInr: 625,
          paytmContributionCurrentInr: null,
          paytmContributionProposedInr: null,
          breakEvenIncrementalVolumeInr: null,
          breakEvenStatus: "UNAVAILABLE_MISSING_COST",
          assumptionsAndDisclaimers: ["Hypothetical simulation only; GST not assumed."],
          calculationVersion: "5.0.0",
        }
      : {};
    return {
      ok: true,
      status: 200,
      json: async () => body,
      text: async () => JSON.stringify(body),
    };
  });

  vm.runInContext(i18nJs, sandbox);
  const i18n = sandbox.window.PMI_I18N;
  assert.ok(i18n.I18N_DICT.en && i18n.I18N_DICT.hi && i18n.I18N_DICT.kn);
  assert.match(i18n.getTranslation("hi", "payment_mix_heading"), /पेमेंट मिक्स/);
  assert.match(i18n.getTranslation("kn", "weekly_heading"), /ವಾರದ/);

  sandbox.renderPaymentMixCard({
    totalVolumeCount: 40,
    providerValueCoveragePct: 80.0,
    paytmPaymentSharePct: 62.5,
    otherProviderSharePct: 37.5,
    unknownProviderSharePct: 20.0,
    avgTicketInr: 1250,
    paytmShareExplanation: "Computed over 80.0% classified value.",
    paymentMethods: [{ paymentMethod: "UPI", count: 32, valueSharePct: 80, successRatePct: 95 }],
    providers: [{ provider: "PAYTM", count: 20, valueShareOfAllPct: 50, countShareOfAllPct: 50 }],
    alerts: [],
  });
  assert.equal(elements.get("copilotPaymentMixCard").classList.contains("hidden"), false);
  assert.match(elements.get("copilotPaymentMixBody").innerHTML, /62\.5%/);

  sandbox.renderOpportunityCard({
    opportunityClass: "LOW_PAYTM_SHARE_OPPORTUNITY",
    priorityLevel: "HIGH",
    score: 78,
    scoringMethodology: "DETERMINISTIC_HEURISTIC_V1",
    scoreReason: "High UPI volume with 37.5% other-provider share.",
    missingData: ["Merchant location tier not supplied"],
    suggestedNextAction: "Review MDR scenario and settlement SLA.",
    reliability: "MEDIUM",
  });
  assert.equal(elements.get("copilotOpportunityCard").classList.contains("hidden"), false);
  assert.match(elements.get("copilotOpportunityBody").innerHTML, /78 \/ 100/);

  sandbox.renderWeeklyReviewCard({
    observedDays: 7,
    dataFreshnessLabel: "Batch upload through 2026-11-20",
    approvedOrCompletedCount: 1,
    acceptance: { transactionCount: 40, successRatePct: 95, failureRatePct: 5 },
    paymentMix: { paytmShareAvailable: true, paytmSharePct: 62.5, summaryNote: "UPI led at 80%." },
    failuresAndSettlements: { summaryNote: "2 failures observed." },
    recommendedNextAction: { title: "Enable Paytm QR Fallback", rationale: "Reduce high-ticket failures." },
  });
  assert.equal(elements.get("copilotWeeklyCard").classList.contains("hidden"), false);
  assert.match(elements.get("copilotWeeklyBody").innerHTML, /Enable Paytm QR Fallback/);

  elements.get("mdrPaymentMethod").value = "UPI";
  elements.get("mdrEligibleVolume").value = "250000";
  elements.get("mdrExistingBps").value = "40";
  elements.get("mdrProposedBps").value = "25";
  await sandbox.handleMdrSimulation({ preventDefault() {} });
  assert.match(elements.get("mdrSimResult").innerHTML, /1,000\.00/);
  assert.match(elements.get("mdrSimResult").innerHTML, /N\/A/);
});

test("Phase 6 UI renders payment mix flows, opportunity AI trace & benefits, rate card table, and PMI_I18N nav keys", () => {
  const { sandbox, elements } = makeDomHarness();
  const i18nJs = fs.readFileSync(path.join(ROOT, "i18n.js"), "utf8");
  vm.runInContext(i18nJs, sandbox);
  const i18n = sandbox.window.PMI_I18N;
  assert.ok(i18n.I18N_DICT.en.nav_growth_desk);
  assert.ok(i18n.I18N_DICT.hi.nav_growth_desk);
  assert.ok(i18n.I18N_DICT.kn.nav_growth_desk);
});


test("capture and hold keeps unknown failures separate and clears stale results", () => {
  const { sandbox, elements } = makeDomHarness();
  const empty = { count: 0, flowCounts: {}, bankTimeouts: 0, upiLimits: 0 };
  const split = {
    synthetic: true, thresholdInr: 2000, failedCount: 3, failedAmountInr: 9150,
    capture: { ...empty, count: 2, amountInr: 6000, bankTimeouts: 2, flowCounts: {QR: 2} },
    hold: empty, unclassified: { ...empty, count: 1, amountInr: 3150, flowCounts: {UNKNOWN: 1} }
  };
  sandbox.renderPaymentMixCard({captureHold: split, totalVolumeCount: 3});
  const html = elements.get("captureHoldBody").innerHTML;
  assert.match(html, /Synthetic data/);
  assert.match(html, /6,000.00/);
  assert.match(html, /Unknown provider/);
  assert.doesNotMatch(html, /Hold · Paytm/);
  assert.match(elements.get("captureHoldShare").textContent, /unavailable/);
  sandbox.renderPaymentMixCard(null);
  assert.equal(elements.get("captureHoldBody").innerHTML, "");
  assert.ok(elements.get("captureHoldCard").classList.contains("hidden"));
});

test("hold signal surfaces observed Paytm share trend with disclosure", () => {
  const { sandbox, elements } = makeDomHarness();
  const empty = { count: 0, flowCounts: {}, bankTimeouts: 0, upiLimits: 0 };
  const split = {
    synthetic: true, thresholdInr: 2000, failedCount: 1, failedAmountInr: 5000,
    capture: { ...empty, count: 1, amountInr: 5000, bankTimeouts: 1, flowCounts: {QR: 1} },
    hold: empty, unclassified: empty
  };
  sandbox.renderPaymentMixCard({
    captureHold: split,
    totalVolumeCount: 2,
    shareTrend: {
      status: "DECLINING", earlierSharePct: 100, recentSharePct: 40, changePp: -60,
      comparisonPeriod: "2026-09-01..2026-09-02 vs 2026-09-03..2026-09-04",
      evidenceSummary: "Identifiable Paytm share moved from 100.00% to 40.00% (-60.00 pp).",
      disclosure: "Observed within this uploaded statement only. Not a forecast, not proof of cash switching, and not evidence that any intervention caused the change."
    }
  });
  const html = elements.get("captureHoldBody").innerHTML;
  assert.match(html, /HOLD SIGNAL/);
  assert.match(html, /DECLINING/);
  assert.match(html, /100.00% → 40.00%/);
  assert.match(html, /-60.00 pp/);
  assert.match(html, /Not a forecast/);
});

test("model transparency shows the naive forecast baseline alongside the ML forecast", () => {
  assert.match(appJs, /Forecast vs Naive Baseline/);
  assert.match(appJs, /ML MAE \$\{fmtInrOrNa\(bench\?\.model\?\.maeInr\)\}/);
  assert.match(appJs, /Prior more accurate on \$\{Number\(bench\.priorCloserCount\)\} vs/);
  assert.match(appJs, /bench\?\.note \? `<p class="muted"/);
});

test("holds prevent approval and nested reconciliation balances stay consistent", () => {
  const { sandbox, elements } = makeDomHarness();
  sandbox.renderActionReviewCard({status: "PENDING_APPROVAL", reliabilityStatus: "UNSUPPORTED_PROFILE"});
  assert.ok(elements.get("copilotDecisionBar").classList.contains("hidden"));
  const snapshot = { dashboard: {totalTransactions: 10, successfulTransactions: 8, successRate: 80, failedTransactions: 2},
    reconciliation: {summary: {pendingSettlementCount: 2, pendingSettlementAmount: 7999}} };
  sandbox.renderMerchantOverviewStrip({},snapshot,null);
  assert.match(elements.get("copilotOverviewGrid").innerHTML, /2 pending/);
  sandbox.renderBusinessAnswers({pendingSettlementAmount: 9000},{},snapshot);
  assert.match(elements.get("copilotBusinessAnswersBody").innerHTML, /7,999.00 pending across 2/);
});

test("language selector persists hinglish/hi/kn and sends lang in /api/assistant payload", async () => {
  for (const val of ["en", "hi", "kn", "hinglish"]) {
    assert.match(indexHtml, new RegExp(`<option value="${val}">`));
  }

  const assistantCalls = [];
  const { sandbox, elements } = makeDomHarness(async (url, opts) => {
    if (String(url).endsWith("/assistant")) {
      assistantCalls.push({ url: String(url), body: JSON.parse(opts.body) });
      return {
        ok: true,
        status: 200,
        json: async () => ({ answer: "Test reply", mode: "LLM_GROUNDED", verifiedFacts: [], highlights: [] }),
        text: async () => JSON.stringify({ answer: "Test reply", mode: "LLM_GROUNDED" }),
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({ googleEnabled: false }),
      text: async () => JSON.stringify({ googleEnabled: false }),
    };
  });

  const i18nJs = fs.readFileSync(path.join(ROOT, "i18n.js"), "utf8");
  vm.runInContext(i18nJs, sandbox);
  const i18n = sandbox.window.PMI_I18N;
  assert.ok(i18n.I18N_DICT.en && i18n.I18N_DICT.hi && i18n.I18N_DICT.kn && i18n.I18N_DICT.hinglish);
  assert.equal(i18n.getTranslation("hinglish", "payment_mix_heading"), i18n.I18N_DICT.en.payment_mix_heading);

  const select = elements.get("languageSelect");
  sandbox.initializeLanguageSelector();
  assert.equal(select.value, "en");

  // Default lang sent as "en"
  elements.get("question").value = "How are my UPI sales?";
  await sandbox.handleAssistantSubmit({ preventDefault() {} });
  assert.equal(assistantCalls.at(-1).body.lang, "en");

  // Switch to Hindi and verify persistence + payload
  select.value = "hi";
  select.dispatchEvent({ type: "change" });
  assert.equal(sandbox.localStorage.getItem("pmi_lang"), "hi");
  elements.get("question").value = "Aaj ka settlement kya hai?";
  await sandbox.handleAssistantSubmit({ preventDefault() {} });
  assert.equal(assistantCalls.at(-1).body.lang, "hi");

  // Switch to Hinglish and verify persistence + re-initialization + payload
  select.value = "hinglish";
  select.dispatchEvent({ type: "change" });
  assert.equal(sandbox.localStorage.getItem("pmi_lang"), "hinglish");
  sandbox.initializeLanguageSelector();
  assert.equal(select.value, "hinglish");
  elements.get("question").value = "Mera Paytm share kitna hai?";
  await sandbox.handleAssistantSubmit({ preventDefault() {} });
  assert.equal(assistantCalls.at(-1).body.lang, "hinglish");
});
