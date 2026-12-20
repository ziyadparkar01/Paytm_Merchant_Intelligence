const API_BASE = window.APP_CONFIG?.API_BASE_URL || "http://localhost:8080/api";
const SESSION_STORAGE_KEY = "pmi_session";

const MIX_COLORS = {
  UPI: "#0969d8",
  CARD: "#17a86d",
  WALLET: "#f2683b",
  NETBANKING: "#969ba4",
};

const state = {
  granularity: "daily",
  page: 0,
  size: 12,
  totalPages: 0,
  authConfig: null,
  session: null,
  copilot: {
    recommendations: [],
    latest: null,
    lastImportResult: null,
    validation: null,
    status: null,
    consent: null,
    baseline: null,
    impact: null,
    impactHistory: [],
    postUploadResult: null,
  },
};

const PANEL_IDS = ["copilotValidationCard", "copilotBusinessAnswersCard", "copilotEvidenceCard", "copilotActionReviewCard", "copilotComparisonCard"];

let salesChart;
let mixChart;
let searchTimer;
let latestReconciliation = null;
let latestWorkspaceSnapshot = null;
let livePollTimer = null;
let autoSwitchedFromDemo = false;
let aiChatHistory = [];
const renderedTablesRegistry = new Map();
let tableCounter = 0;

function loadStoredSession() {
  try {
    const raw = sessionStorage.getItem(SESSION_STORAGE_KEY);
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

function saveSession(authResponse) {
  state.session = authResponse;
  sessionStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify(authResponse));
}

function clearSession() {
  state.session = null;
  sessionStorage.removeItem(SESSION_STORAGE_KEY);
}

function showAuthError(message) {
  const statusEl = document.getElementById("authStatus");
  statusEl.textContent = message;
  statusEl.classList.remove("hidden", "info");
}

function showAuthInfo(message) {
  const statusEl = document.getElementById("authStatus");
  statusEl.textContent = message;
  statusEl.classList.remove("hidden");
  statusEl.classList.add("info");
}

function clearAuthError() {
  const statusEl = document.getElementById("authStatus");
  statusEl.textContent = "";
  statusEl.classList.add("hidden");
  statusEl.classList.remove("info");
}

function setWarmupStatus(message, isReady = false) {
  const el = document.getElementById("backendWarmupStatus");
  if (!el) return;
  el.textContent = message;
  el.classList.toggle("ready", isReady);
}

function initialsFor(name) {
  const parts = String(name || "MS").trim().split(/\s+/);
  return parts
    .slice(0, 2)
    .map((p) => p[0]?.toUpperCase() || "")
    .join("") || "MS";
}

function maskKeyText(value) {
  return String(value ?? "").replace(/\brzp_(?:test|live)_[A-Za-z0-9]+/gi, "••••••••");
}

function applyUserProfile(user) {
  const nameEl = document.getElementById("userName");
  const emailEl = document.getElementById("userEmail");
  const avatarEl = document.getElementById("userAvatar");
  const initialsEl = document.getElementById("userInitials");
  const activeMerchant = user.activeMerchantId || "PERSONAL";

  nameEl.textContent = user.fullName || user.merchantName || "Workspace";
  emailEl.textContent = user.email || "";
  emailEl.title = user.email || "";
  initialsEl.textContent = initialsFor(user.fullName || user.merchantName);

  const badgeEl = document.getElementById("activeMerchantBadge");
  if (badgeEl) {
    const safeWorkspaceLabel = activeMerchant.startsWith("rzp_") ? "RAZORPAY" : activeMerchant;
    badgeEl.textContent = `WORKSPACE: ${safeWorkspaceLabel}`;
  }
  const synthBadge = document.getElementById("syntheticModeBadge");
  if (synthBadge) {
    synthBadge.classList.toggle("hidden", !activeMerchant.startsWith("SYNTH_"));
  }
  const welcomeNameEl = document.getElementById("welcomeMerchantName");
  if (welcomeNameEl) {
    welcomeNameEl.textContent = maskKeyText(user.merchantName || user.fullName || "there");
  }

  if (user.pictureUrl) {
    avatarEl.src = user.pictureUrl;
    avatarEl.classList.remove("hidden");
    initialsEl.classList.add("hidden");
  } else {
    avatarEl.classList.add("hidden");
    initialsEl.classList.remove("hidden");
  }
}

function closeLiveStream() {
  if (livePollTimer) {
    clearInterval(livePollTimer);
    livePollTimer = null;
  }
  const badge = document.getElementById("liveStreamBadge");
  if (badge) {
    badge.textContent = "LIVE SYNC: OFF";
    badge.className = "badge badge-neutral";
  }
}

function prependLiveFeedItem(tx) {
  const log = document.getElementById("liveFeedLog");
  if (!log) return;
  if (log.querySelector("span.muted")) {
    log.innerHTML = "";
  }
  const item = document.createElement("div");
  item.className = "live-feed-item";
  item.innerHTML = `
    <span><strong>${escapeHtml(tx.referenceId)}</strong> &middot; ${escapeHtml(tx.paymentChannel || tx.paymentMethod)} &middot; ${escapeHtml(tx.customerLabel)}</span>
    <span>${formatCurrency(tx.amount)} <span class="badge ${statusBadgeClass(tx.status)}">${escapeHtml(tx.status)}</span></span>
  `;
  log.prepend(item);
  while (log.children.length > 8) {
    log.removeChild(log.lastChild);
  }
}

function startLiveStream() {
  closeLiveStream();
  if (!state.session?.token) {
    return;
  }
  // Poll using authenticated Authorization headers rather than query-string JWTs.
  livePollTimer = setInterval(() => {
    if (state.session?.token && document.visibilityState === "visible") {
      loadCopilotJourney();
    }
  }, 30000);
}

function showLoginGate() {
  document.getElementById("appShell").classList.add("hidden");
  document.getElementById("loginGate").classList.remove("hidden");
}

function showWorkspace(user) {
  applyUserProfile(user);
  document.getElementById("loginGate").classList.add("hidden");
  document.getElementById("appShell").classList.remove("hidden");
  startLiveStream();
}

async function handleGoogleCredentialResponse(response) {
  showAuthInfo("Signing in with Google and connecting to backend...");
  try {
    const auth = await apiRequest("/auth/google", {
      method: "POST",
      body: JSON.stringify({ idToken: response.credential }),
      skipAuthHeader: true,
      retries: 1,
    });
    initializeLanguageSelector();
  document.getElementById("mdrSimForm")?.addEventListener("submit", handleMdrSimulation);
  document.getElementById("importRateCardBtn")?.addEventListener("click", handleRateCardImport);
  document.getElementById("gdRefreshBtn")?.addEventListener("click", loadGrowthDesk);
  document.getElementById("gdCategoryFilter")?.addEventListener("change", loadGrowthDesk);
  document.getElementById("gdOppFilter")?.addEventListener("change", loadGrowthDesk);
  clearAuthError();
    saveSession(auth);
    showWorkspace(auth.user);
    await loadDashboard();
  } catch (err) {
    showAuthError(`Google sign-in failed: ${err.message}`);
  }
}

let googleButtonRenderedFor = "";

function renderGoogleSignInButton(clientId, retries = 20) {
  if (!clientId || googleButtonRenderedFor === clientId) {
    return;
  }
  const container = document.getElementById("googleBtnContainer");
  if (window.google?.accounts?.id) {
    googleButtonRenderedFor = clientId;
    container.innerHTML = "";
    window.google.accounts.id.initialize({
      client_id: clientId,
      callback: handleGoogleCredentialResponse,
    });
    window.google.accounts.id.renderButton(container, {
      theme: "outline",
      size: "large",
      shape: "pill",
      width: 320,
      text: "signin_with",
    });
    return;
  }

  if (retries > 0) {
    setTimeout(() => renderGoogleSignInButton(clientId, retries - 1), 250);
  } else {
    showAuthError(
      "Google Sign-In script was blocked or failed to load. If using Brave or an ad blocker, allow Google scripts for this site and refresh."
    );
  }
}

function handleLogout() {
  closeLiveStream();
  clearSession();
  if (window.google?.accounts?.id) {
    window.google.accounts.id.disableAutoSelect();
  }
  showLoginGate();
}

function formatCurrency(value, maximumFractionDigits = 0) {
  return new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    maximumFractionDigits,
  }).format(Number(value || 0));
}

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (char) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[char]));
}

async function apiRequest(path, options = {}) {
  const { skipAuthHeader = false, retries = 0, timeoutMs = 45000, ...fetchOptions } = options;
  const isFormData = fetchOptions.body instanceof FormData;
  const headers = {
    ...(isFormData ? {} : { "Content-Type": "application/json" }),
    ...(fetchOptions.headers || {}),
  };

  if (!skipAuthHeader && state.session?.token) {
    headers.Authorization = `Bearer ${state.session.token}`;
  }

  let lastError;
  for (let attempt = 0; attempt <= retries; attempt += 1) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const response = await fetch(API_BASE + path, {
        ...fetchOptions,
        headers,
        signal: controller.signal,
      });
      clearTimeout(timer);

      if (response.status === 401 && !skipAuthHeader) {
        clearSession();
        showLoginGate();
        showAuthError("Your session expired. Please sign in again.");
        throw new Error("Unauthorized");
      }

      if ([502, 503, 504].includes(response.status) && attempt < retries) {
        await new Promise((r) => setTimeout(r, 2000));
        continue;
      }

      if (!response.ok) {
        const rawBody = await response.text();
        let errorMessage = rawBody || `Request failed (${response.status})`;
        try {
          const parsed = JSON.parse(rawBody);
          if (parsed && parsed.message) {
            errorMessage = parsed.message;
          }
        } catch {
          // Keep rawBody fallback when response is not JSON
        }
        const err = new Error(errorMessage);
        err.status = response.status;
        throw err;
      }

      return response.json();
    } catch (err) {
      clearTimeout(timer);
      lastError = err.name === "AbortError"
        ? new Error("Backend is still waking up (request timed out). Please try again.")
        : err;
      if (attempt < retries && lastError.message !== "Unauthorized") {
        await new Promise((r) => setTimeout(r, 2000));
        continue;
      }
      throw lastError;
    }
  }
  throw lastError;
}

function renderSalesChart(periodMetrics) {
  if (salesChart) {
    salesChart.destroy();
  }

  const canvas = document.getElementById("salesChart");
  salesChart = new Chart(canvas, {
    type: state.granularity === "daily" ? "line" : "bar",
    data: {
      labels: periodMetrics.map((point) => point.label),
      datasets: [
        {
          label: "Successful Volume",
          data: periodMetrics.map((point) => Number(point.totalAmount)),
          borderColor: "#0969d8",
          backgroundColor:
            state.granularity === "daily"
              ? "rgba(9, 105, 216, 0.10)"
              : "rgba(9, 105, 216, 0.85)",
          borderRadius: 6,
          fill: state.granularity === "daily",
          tension: 0.3,
        },
      ],
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      plugins: {
        legend: { display: false },
        tooltip: {
          callbacks: {
            afterLabel(context) {
              const point = periodMetrics[context.dataIndex];
              return `${point.transactionCount} txns · ${point.successRate}% success`;
            },
          },
        },
      },
      scales: {
        x: {
          grid: { display: false },
          ticks: { color: "#687c8f" },
        },
        y: {
          beginAtZero: true,
          grid: { color: "#e9eef2" },
          ticks: { color: "#687c8f" },
        },
      },
    },
  });
}

function renderPaymentMixChart(methodTotals) {
  if (mixChart) {
    mixChart.destroy();
  }

  const entries = Object.entries(methodTotals || {});
  const totalAmount = entries.reduce((sum, [, val]) => sum + Number(val || 0), 0);
  const labels = entries.map(([method]) => method);
  const values = entries.map(([, val]) => Number(val));
  const colors = labels.map((label) => MIX_COLORS[label] || "#969ba4");

  mixChart = new Chart(document.getElementById("mixChart"), {
    type: "doughnut",
    data: {
      labels,
      datasets: [
        {
          data: values,
          backgroundColor: colors,
          borderWidth: 2,
          borderColor: "#ffffff",
        },
      ],
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      cutout: "66%",
      plugins: {
        legend: { display: false },
      },
    },
  });

  const legendEl = document.getElementById("mixLegend");
  legendEl.innerHTML = entries
    .map(([method, value]) => {
      const share = totalAmount > 0 ? ((Number(value) / totalAmount) * 100).toFixed(1) : "0.0";
      const color = MIX_COLORS[method] || "#687386";
      return `
        <div class="mix-row">
          <span class="mix-label">
            <span class="mix-dot" style="background:${color}"></span>
            ${escapeHtml(method)}
          </span>
          <span>${formatCurrency(value)} (${share}%)</span>
        </div>`;
    })
    .join("");
}

function statusBadgeClass(status) {
  if (status === "SUCCESS") return "badge-success";
  if (status === "FAILED") return "badge-failed";
  if (status === "PENDING") return "badge-pending";
  return "badge-neutral";
}

function formatRowDetail(tx) {
  if (tx.status === "FAILED" && tx.failureReason) {
    return `<span class="badge badge-failed">${escapeHtml(tx.failureReason)}</span>`;
  }
  if (tx.settlementStatus === "DISCREPANCY" || tx.settlementStatus === "UNMATCHED") {
    return `<span class="badge badge-pending">${escapeHtml(tx.settlementStatus)}</span>`;
  }
  if (tx.settlementStatus && tx.settlementStatus !== "NOT_APPLICABLE") {
    return `<span class="badge badge-neutral">${escapeHtml(tx.settlementStatus)}</span>`;
  }
  return '<span class="muted">&mdash;</span>';
}

function buildTransactionParams() {
  const params = new URLSearchParams();
  params.set("page", String(state.page));
  params.set("size", String(state.size));

  const search = document.getElementById("searchInput").value.trim();
  const status = document.getElementById("statusFilter").value;
  const method = document.getElementById("methodFilter").value;
  const from = document.getElementById("fromDate").value;
  const to = document.getElementById("toDate").value;

  if (search) params.set("search", search);
  if (status) params.set("status", status);
  if (method) params.set("paymentMethod", method);
  if (from) params.set("from", from);
  if (to) params.set("to", to);

  return params.toString();
}

async function loadTransactions() {
  try {
    const query = buildTransactionParams();
    const paged = await apiRequest(`/transactions/search?${query}`);
    state.totalPages = paged.totalPages;

    const rowsHtml = paged.items
      .map((tx) => {
        const channelText = tx.paymentChannel && tx.paymentChannel !== tx.paymentMethod
          ? `<span class="channel-sub">${escapeHtml(tx.paymentChannel)}</span>`
          : "";
        return `
          <tr>
            <td><strong>${escapeHtml(tx.referenceId)}</strong></td>
            <td>${escapeHtml(tx.customerLabel)}</td>
            <td>${escapeHtml(tx.paymentMethod)}${channelText}</td>
            <td>${new Date(tx.transactionTime).toLocaleString("en-IN")}</td>
            <td>${formatCurrency(tx.amount)}</td>
            <td><span class="badge ${statusBadgeClass(tx.status)}">${escapeHtml(tx.status)}</span></td>
            <td>${formatRowDetail(tx)}</td>
          </tr>`;
      })
      .join("");

    document.getElementById("rows").innerHTML =
      rowsHtml || '<tr><td colspan="7">No transactions match the selected filters.</td></tr>';

    document.getElementById("filteredSummary").textContent =
      `${paged.totalElements} matching · Successful total: ${formatCurrency(paged.filteredSuccessAmount)}`;

    const displayPage = paged.totalPages === 0 ? 0 : paged.page + 1;
    document.getElementById("pageInfo").textContent =
      `Page ${displayPage} of ${paged.totalPages} (${paged.totalElements} records)`;

    document.getElementById("prevPage").disabled = paged.page <= 0;
    document.getElementById("nextPage").disabled = paged.page + 1 >= paged.totalPages;
  } catch (err) {
    document.getElementById("rows").innerHTML =
      `<tr><td colspan="7">Could not load transactions: ${escapeHtml(err.message)}</td></tr>`;
  }
}

async function loadPeriodChart() {
  const periodMetrics = await apiRequest(
    `/analytics/period?granularity=${encodeURIComponent(state.granularity)}`
  );
  renderSalesChart(periodMetrics);
}

function renderSmartAnalytics(smart) {
  document.getElementById("businessSummary").textContent = smart.businessSummary;

  const comparisons = [smart.weeklyComparison, smart.monthlyComparison];
  document.getElementById("periodComparisons").innerHTML = comparisons
    .map((item) => {
      const up = item.volumeChangePct >= 0;
      const badgeClass = up ? "badge-success" : "badge-failed";
      const sign = up ? "+" : "";
      const rateSign = item.successRateDelta >= 0 ? "+" : "";
      return `
        <div class="compare-card">
          <div class="compare-head">
            <strong>${escapeHtml(item.label)}</strong>
            <span class="badge ${badgeClass}">${sign}${item.volumeChangePct}% vol</span>
          </div>
          <div class="compare-values">
            <span class="compare-main">${formatCurrency(item.currentVolume)}</span>
            <span class="compare-sub">Prev: ${formatCurrency(item.previousVolume)}</span>
          </div>
          <div class="compare-sub" style="margin-top:6px;">
            Success rate: ${item.currentSuccessRate}% (${rateSign}${item.successRateDelta} pts vs ${item.previousSuccessRate}%)
          </div>
        </div>`;
    })
    .join("");

  document.getElementById("channelReliabilityRows").innerHTML =
    (smart.channelReliability || [])
      .map((ch) => {
        const rateClass = ch.failureRatePct >= 15 ? "badge-failed" : "badge-neutral";
        return `
        <tr>
          <td><strong>${escapeHtml(ch.paymentChannel)}</strong></td>
          <td>${ch.totalCount}</td>
          <td><span class="badge ${rateClass}">${ch.failureRatePct}%</span></td>
          <td>${formatCurrency(ch.feePaid, 2)}</td>
          <td>${escapeHtml(ch.topFailureReason)}</td>
        </tr>`;
      })
      .join("") || '<tr><td colspan="5">No channel activity recorded in this workspace yet.</td></tr>';

  const reasonsHtml = (smart.topFailureReasons || [])
    .map(
      (r) => `
      <div class="reason-row">
        <span><strong>${escapeHtml(r.reason)}</strong> &middot; ${r.count} failed</span>
        <span>${formatCurrency(r.lostVolume)} at risk</span>
      </div>`
    )
    .join("");
  document.getElementById("failureReasonsList").innerHTML =
    reasonsHtml || '<p class="muted">No failed transactions recorded.</p>';

  const anomaliesHtml = (smart.anomalies || [])
    .map((a) => {
      const sevClass = a.severity === "WARN" ? "badge-pending" : "badge-neutral";
      return `
        <div class="anomaly-item">
          <div class="compare-head" style="margin-bottom:4px;">
            <strong>${escapeHtml(a.title)}</strong>
            <span class="badge ${sevClass}">${escapeHtml(a.severity)}</span>
          </div>
          <p>${escapeHtml(a.description)}</p>
        </div>`;
    })
    .join("");
  document.getElementById("anomalyList").innerHTML =
    anomaliesHtml || '<p class="muted">No unusual anomalies detected.</p>';

  const peak = smart.peakActivity;
  const econ = smart.paymentMixEconomics;
  document.getElementById("growthKpis").innerHTML = `
    <article>
      <small>Peak activity window</small>
      <strong>${escapeHtml(peak.peakHourWindow)}</strong>
      <small>${peak.peakHourTransactions} txns · Peak day: ${escapeHtml(peak.peakDayOfWeek)}</small>
    </article>
    <article>
      <small>Highest revenue day</small>
      <strong>${formatCurrency(peak.highestDayVolume)}</strong>
      <small>Recorded on ${escapeHtml(peak.highestDayDate)}</small>
    </article>
    <article>
      <small>Paytm channel share</small>
      <strong>${econ.paytmChannelSharePct == null ? "Unavailable" : Number(econ.paytmChannelSharePct) + "%"}</strong>
      <small>Overall UPI share: ${econ.upiVolumeSharePct}%</small>
    </article>
    <article>
      <small>Est. monthly MDR savings</small>
      <strong>${formatCurrency(econ.estimatedMonthlyFeeSavingsIfShift)}</strong>
      <small>Recorded fees: ${formatCurrency(econ.totalFeesPaid)}</small>
    </article>
  `;

  document.getElementById("recommendationsGrid").innerHTML =
    (smart.recommendations || [])
      .map((rec) => {
        const pClass = rec.priority === "HIGH" ? "badge-failed" : "badge-pending";
        return `
        <div class="rec-card">
          <div class="rec-top">
            <span class="badge ${pClass}">${escapeHtml(rec.priority)} PRIORITY</span>
          </div>
          <h4>${escapeHtml(rec.title)}</h4>
          <div class="rec-impact">${escapeHtml(rec.impact)}</div>
          <p>${escapeHtml(rec.rationale)}</p>
        </div>`;
      })
      .join("") || '<p class="muted">Recommendations appear automatically once transactions are fetched.</p>';
}

function renderReconciliationExceptions() {
  if (!latestReconciliation) {
    return;
  }

  const filter = document.getElementById("reconFilter").value;
  const items = (latestReconciliation.exceptions || []).filter(
    (ex) => !filter || ex.settlementStatus === filter
  );

  const html = items
    .map((ex) => {
      const badgeClass =
        ex.settlementStatus === "DISCREPANCY" || ex.settlementStatus === "UNMATCHED"
          ? "badge-failed"
          : "badge-pending";
      return `
        <tr>
          <td><strong>${escapeHtml(ex.referenceId)}</strong><span class="channel-sub">${escapeHtml(ex.customerLabel)}</span></td>
          <td>${escapeHtml(ex.paymentChannel)}</td>
          <td><span class="badge ${badgeClass}">${escapeHtml(ex.settlementStatus)}</span></td>
          <td>${formatCurrency(ex.expectedNetAmount, 2)}</td>
          <td>${formatCurrency(ex.actualSettledAmount, 2)}</td>
          <td><strong>${formatCurrency(ex.varianceAmount, 2)}</strong></td>
        </tr>`;
    })
    .join("");

  document.getElementById("reconExceptionRows").innerHTML =
    html || '<tr><td colspan="6">No reconciliation exceptions match this filter.</td></tr>';
}

function renderReconciliation(recon) {
  latestReconciliation = recon;
  const s = recon.summary;

  document.getElementById("reconKpis").innerHTML = `
    <article>
      <small>Expected net settlement</small>
      <strong>${formatCurrency(s.expectedNetAmount, 2)}</strong>
      <small>Gross ${formatCurrency(s.grossSuccessfulAmount)} &minus; fees ${formatCurrency(s.totalFeesDeducted, 2)}</small>
    </article>
    <article>
      <small>Actual settled</small>
      <strong>${pendingBalance(s) == null ? "N/A" : fmtInrOrNa(s.actualSettledAmount)}</strong>
      <small>${s.settledCount} of ${s.totalSuccessfulCount} settled (${s.reconciledRatePct}%)</small>
    </article>
    <article>
      <small>Pending &amp; unmatched</small>
      <strong>${pendingBalance(s) == null ? "N/A" : formatCurrency(Number(s.pendingSettlementAmount) + Number(s.unmatchedAmount), 2)}</strong>
      <small>${s.pendingSettlementCount} pending · ${s.unmatchedCount} unmatched</small>
    </article>
    <article>
      <small>Discrepancy shortfall</small>
      <strong>${formatCurrency(s.totalDiscrepancyGap, 2)}</strong>
      <small>${s.discrepancyCount} records need review</small>
    </article>
  `;

  renderReconciliationExceptions();

  document.getElementById("reconBatchRows").innerHTML = (recon.batches || [])
    .map((b) => {
      const flagBadge =
        b.discrepancyCount > 0
          ? `<span class="badge badge-failed">${b.discrepancyCount} issue</span>`
          : '<span class="badge badge-success">Clean</span>';
      return `
        <tr>
          <td><strong>${escapeHtml(b.batchId)}</strong></td>
          <td>${b.transactionCount}</td>
          <td>${formatCurrency(b.grossAmount)}</td>
          <td>${formatCurrency(b.settledAmount, 2)}</td>
          <td>${flagBadge}</td>
        </tr>`;
    })
    .join("") || '<tr><td colspan="5">No settlement batches available.</td></tr>';
}

async function apiRequestOptional(path, options = {}) {
  try {
    return await apiRequest(path, options);
  } catch (err) {
    if (err && err.status === 404) {
      return null;
    }
    throw err;
  }
}

async function loadCopilotJourney() {
  const msgEl = document.getElementById("copilotStatusMsg");
  const [consentRes, statusRes, recsRes, modelRes, historyRes, scenariosRes, alertsRes, mixRes, oppRes, weeklyRes, decisionRes, rateCardsRes] = await Promise.allSettled([
    apiRequest("/consent"),
    apiRequest("/copilot/status"),
    apiRequest("/copilot/recommendations"),
    apiRequest("/copilot/model-info"),
    apiRequestOptional("/copilot/impact/history"),
    apiRequestOptional("/demo/scenarios"),
    apiRequestOptional("/copilot/alerts"),
    apiRequestOptional("/copilot/payment-mix"),
    apiRequestOptional("/copilot/opportunity-score"),
    apiRequestOptional("/copilot/weekly-summary"),
    apiRequestOptional("/copilot/growth-decision"),
    apiRequestOptional("/copilot/mdr/rate-cards"),
  ]);

  const consent = consentRes.status === "fulfilled" ? consentRes.value : null;
  const copilotStatus = statusRes.status === "fulfilled" ? statusRes.value : null;
  const recommendations = recsRes.status === "fulfilled" ? recsRes.value : [];
  const modelInfo = modelRes.status === "fulfilled" ? modelRes.value : null;
  const impactHistory = historyRes.status === "fulfilled" && Array.isArray(historyRes.value)
    ? historyRes.value
    : [];

  state.copilot.consent = consent || null;
  state.copilot.status = copilotStatus;
  state.copilot.recommendations = Array.isArray(recommendations) ? recommendations : [];
  state.copilot.latest = state.copilot.recommendations[0] || null;
  state.copilot.impactHistory = impactHistory;

  const latestRecId = state.copilot.latest?.id;
  if (latestRecId) {
    const [baselineRes, impactRes] = await Promise.allSettled([
      apiRequestOptional(`/copilot/recommendations/${latestRecId}/baseline`),
      apiRequestOptional(`/copilot/recommendations/${latestRecId}/impact`),
    ]);
    state.copilot.baseline = baselineRes.status === "fulfilled" ? baselineRes.value : null;
    state.copilot.impact = impactRes.status === "fulfilled" ? impactRes.value : null;
  } else {
    state.copilot.baseline = null;
    state.copilot.impact = null;
  }

  if (consent) {
    renderConsentCard(consent);
  }
  renderDemoScenarioBar(
    scenariosRes.status === "fulfilled" ? scenariosRes.value : [],
    consent
  );
  renderMerchantAlerts(alertsRes.status === "fulfilled" ? alertsRes.value : []);
  renderPaymentMixCard(mixRes.status === "fulfilled" ? mixRes.value : null);
  renderOpportunityCard(
    oppRes.status === "fulfilled" ? oppRes.value : null,
    decisionRes.status === "fulfilled" ? decisionRes.value : null
  );
  renderWeeklyReviewCard(weeklyRes.status === "fulfilled" ? weeklyRes.value : null);
  renderRateCardList(rateCardsRes.status === "fulfilled" ? rateCardsRes.value : []);
  renderCopilotStatus(consent, copilotStatus, recommendations);
  renderTransparencyPanel(modelInfo, recommendations?.[0] || null);
  renderCopilotRecommendations(recommendations, copilotStatus, consent);

  const errors = [];
  if (consentRes.status === "rejected") errors.push(`Consent: ${consentRes.reason?.message}`);
  if (statusRes.status === "rejected") errors.push(`Status: ${statusRes.reason?.message}`);
  if (recsRes.status === "rejected") errors.push(`Recommendations: ${recsRes.reason?.message}`);
  if (msgEl) {
    msgEl.textContent = errors.length ? `Could not load full Copilot state (${errors.join(" | ")})` : "";
  }
}

function pendingBalance(summary) {
  if (summary.totalSuccessfulCount != null &&
      !(summary.settledCount || summary.pendingSettlementCount || summary.unmatchedCount || summary.discrepancyCount)) return null;
  return summary.pendingSettlementAmount;
}

function renderMerchantOverviewStrip(copilotStatus, snapshot, latestRec) {
  const card = document.getElementById("copilotMerchantOverview");
  const grid = document.getElementById("copilotOverviewGrid");
  const healthBadge = document.getElementById("overviewHealthBadge");
  const historyBanner = document.getElementById("copilotSelfHistoryBanner");
  if (!card || !grid) return;

  const totalTx = Number(copilotStatus?.merchantCollectionCount || snapshot?.dashboard?.totalTransactions || 0);
  if (totalTx === 0 || !snapshot?.dashboard) {
    card.classList.add("hidden");
    historyBanner?.classList.add("hidden");
    return;
  }

  card.classList.remove("hidden");
  const dash = snapshot.dashboard;
  const insights = snapshot.insights;
  const recon = snapshot.reconciliation;
  const totalValue = Number(dash.totalTransactionValue || 0);
  const successTx = Math.max(1, Number(dash.successfulTransactions || totalTx));
  const avgTicket = totalValue / successTx;
  const upiVal = Number(insights?.paymentMethodTotals?.UPI || 0);
  const upiSharePct = totalValue > 0 ? ((upiVal / totalValue) * 100).toFixed(1) : "0.0";
  const failRatePct = dash.totalTransactions && (dash.successfulTransactions || dash.failedTransactions)
    ? (100 * dash.failedTransactions / dash.totalTransactions).toFixed(1) : null;
  const reconSummary = recon?.summary || recon || {};
  const pendingAmt = pendingBalance(reconSummary);
  const hist = latestRec?.historicalComparison || copilotStatus?.historicalComparison || null;

  if (healthBadge) {
    healthBadge.textContent = Number(failRatePct) > 8 ? "NEEDS ACCEPTANCE REVIEW" : "ACTIVE WORKSPACE";
    healthBadge.className = Number(failRatePct) > 8 ? "badge badge-pending" : "badge badge-success";
  }

  const htText = hist
    ? `>₹2,000 fail: ${hist.highTicketFailRatePct}% vs ≤₹2,000 fail: ${hist.lowTicketFailRatePct}%`
    : `Top rail: ${escapeHtml(insights?.topPaymentMethod || "UPI")}`;

  grid.innerHTML = `
    <div class="copilot-kpi">
      <small>Successful Digital Volume</small>
      <strong>${formatCurrency(totalValue)}</strong>
      <small>${totalTx} receipt txns &middot; UPI ${upiSharePct}%</small>
    </div>
    <div class="copilot-kpi">
      <small>High-Ticket vs Small Orders</small>
      <strong>${formatCurrency(avgTicket)} avg</strong>
      <small>${escapeHtml(htText)}</small>
    </div>
    <div class="copilot-kpi">
      <small>Payment Failure Rate</small>
      <strong>${failRatePct == null ? "N/A" : failRatePct + "%"}</strong>
      <small>${dash.failedTransactions} failed across workspace</small>
    </div>
    <div class="copilot-kpi">
      <small>Pending Settlement</small>
      <strong>${fmtInrOrNa(pendingAmt)}</strong>
      <small>${reconSummary.pendingSettlementCount ?? reconSummary.pendingCount ?? "—"} pending &middot; ${reconSummary.discrepancyCount ?? "—"} flagged</small>
    </div>
  `;

  if (historyBanner && hist) {
    historyBanner.classList.remove("hidden");
    historyBanner.innerHTML = hist.baselineAvailable
      ? `<strong>Self-Historical Trend (${escapeHtml(hist.periodLabel)}):</strong> Volume ${hist.volumeChangePct >= 0 ? "+" : ""}${hist.volumeChangePct}% (${hist.priorTxCount} earlier vs ${hist.recentTxCount} recent txns) &middot; Success rate ${hist.recentSuccessRatePct}% (${hist.successRateDeltaPp >= 0 ? "+" : ""}${hist.successRateDeltaPp} pp vs prior) &middot; <span class="muted">${escapeHtml(hist.comparisonBasisNote)}</span>`
      : `<strong>Self-Historical Baseline:</strong> ${escapeHtml(hist.comparisonBasisNote)}`;
  } else if (historyBanner) {
    historyBanner.classList.add("hidden");
  }
}

function qualityBadgeClass(status) {
  if (status === "GOOD" || status === "VALID") return "badge-success";
  if (status === "NEEDS_ATTENTION" || status === "LOW_CONFIDENCE") return "badge-pending";
  return "badge-failed";
}

function friendlyReliabilityLabel(status) {
  switch (status) {
    case "VALID": return "Valid";
    case "LOW_CONFIDENCE": return "Low Confidence";
    case "INSUFFICIENT_DATA": return "Insufficient Data";
    case "UNSUPPORTED_PROFILE": return "Unsupported Profile";
    default: return status || "Pending";
  }
}

function friendlyQualityLabel(status) {
  switch (status) {
    case "GOOD": return "Good";
    case "NEEDS_ATTENTION": return "Needs Attention";
    case "INSUFFICIENT": return "Insufficient";
    default: return status || "Pending";
  }
}

function renderDataQualityPanel(copilotStatus, latestRec) {
  const dqBadge = document.getElementById("dataQualityBadge");
  const relBadge = document.getElementById("modelReliabilityBadge");
  const body = document.getElementById("copilotDataQualityBody");
  if (!body) return;

  const dq = latestRec?.dataQuality || copilotStatus?.dataQuality || null;
  if (!dq) {
    if (dqBadge) {
      dqBadge.textContent = "DATA QUALITY: PENDING";
      dqBadge.className = "badge badge-neutral";
    }
    if (relBadge) {
      relBadge.textContent = "RELIABILITY: AWAITING DATA";
      relBadge.className = "badge badge-neutral";
    }
    body.innerHTML = `<div class="muted">Upload merchant transactions to inspect missing timestamps, duplicate rows, settlement gaps, and prediction reliability.</div>`;
    return;
  }

  if (dqBadge) {
    dqBadge.textContent = `DATA QUALITY: ${friendlyQualityLabel(dq.dataQualityStatus).toUpperCase()}`;
    dqBadge.className = `badge ${qualityBadgeClass(dq.dataQualityStatus)}`;
  }
  if (relBadge) {
    relBadge.textContent = `RELIABILITY: ${friendlyReliabilityLabel(dq.modelReliability).toUpperCase()}`;
    relBadge.className = `badge ${qualityBadgeClass(dq.modelReliability)}`;
  }

  const issuesHtml = (dq.issues && dq.issues.length)
    ? `<div class="dq-issue-list">${dq.issues.map((iss) => `
        <div class="dq-issue-item sev-${escapeHtml(iss.severity)}">
          <div>
            <strong>${escapeHtml(iss.label)}</strong> (${escapeHtml(String(iss.affectedCount))})
            <div class="muted" style="margin-top:2px;">${escapeHtml(iss.impact)}</div>
          </div>
          <span class="badge ${iss.severity === "HIGH" ? "badge-failed" : (iss.severity === "MEDIUM" ? "badge-pending" : "badge-neutral")}">${escapeHtml(iss.severity)}</span>
        </div>`).join("")}</div>`
    : `<div class="dq-issue-item" style="border-left-color:#16845B;background:#ECF7F2;">
        <div><strong>No ledger quality defects detected</strong> &mdash; timestamps, amounts, settlement info, and volume span look complete.</div>
        <span class="badge badge-success">GOOD</span>
      </div>`;

  const impactHtml = (dq.impactSummary && dq.impactSummary.length)
    ? `<small class="muted" style="display:block;margin-top:6px;"><strong>How this affects recommendations:</strong> ${escapeHtml(dq.impactSummary.join(" "))}</small>`
    : "";

  body.innerHTML = `${issuesHtml}${impactHtml}`;
}

function renderTransparencyPanel(modelInfo, latestRec) {
  const cardBadge = document.getElementById("modelTransparencyBadge");
  const body = document.getElementById("copilotTransparencyBody");
  if (!body) return;

  if (!modelInfo) {
    if (cardBadge) {
      cardBadge.textContent = "UNAVAILABLE";
      cardBadge.className = "badge badge-failed";
    }
    body.innerHTML = `<div class="muted">Could not fetch ML model provenance metadata.</div>`;
    return;
  }

  const ready = Boolean(modelInfo.ready);
  const manifest = modelInfo.manifest;
  if (cardBadge) {
    cardBadge.textContent = ready
      ? `MODEL READY · v${manifest?.modelVersion || "1.0.0"}`
      : `MODEL ${modelInfo.status || "MISSING"}`;
    cardBadge.className = ready ? "badge badge-success" : "badge badge-failed";
  }

  if (!ready || !manifest) {
    body.innerHTML = `
      <div class="copilot-placeholder" style="border-color:#F2C9C9;color:#C34444;background:#FDF0F0;">
        <strong>Central Java ML Artifact Unavailable (${escapeHtml(modelInfo.status)})</strong><br>
        ${escapeHtml(modelInfo.error || "Missing or corrupt Tribuo bundle.")} Core opportunity detection fails explicitly with HTTP 503.
      </div>`;
    return;
  }

  const ev = manifest.evaluation || {};
  const cfg = manifest.trainingConfig || {};
  const bench = modelInfo.forecastBenchmark || null;
  const topDriverHtml = latestRec?.topFeatures && Object.keys(latestRec.topFeatures).length
    ? Object.entries(latestRec.topFeatures)
        .map(([k, v]) => `<span class="badge badge-neutral" style="margin-right:6px;">${escapeHtml(k)}: z=${v >= 0 ? "+" : ""}${v}</span>`)
        .join("")
    : `<span class="muted">Run business analysis above to inspect workspace-specific z-score feature drivers.</span>`;

  body.innerHTML = `
    <div class="transparency-grid">
      <div class="copilot-kpi">
        <small>Model Bundle</small>
        <strong style="font-size:14px;">${escapeHtml(manifest.modelName)}</strong>
        <small>v${escapeHtml(manifest.modelVersion)} &middot; Tribuo 4.3.2</small>
      </div>
      <div class="copilot-kpi">
        <small>Synthetic 60/20/20 Split</small>
        <strong style="font-size:14px;">${manifest.trainSampleCount} / ${cfg.calibrationSampleCount || 128} / ${manifest.testSampleCount}</strong>
        <small>${escapeHtml(manifest.datasetOrigin)} (${manifest.totalSyntheticSamples} total)</small>
      </div>
      <div class="copilot-kpi">
        <small>Synthetic test results</small>
        <strong style="font-size:14px;">${(Number(ev.classifierAccuracy || 0) * 100).toFixed(1)}% Acc &middot; ${(Number(ev.anomalyF1 || 0) * 100).toFixed(1)}% SVM F1</strong>
        <small>Sil ${ev.kmeansSilhouette} &middot; ARI ${ev.kmeansSeedStabilityAri || "—"} &middot; Cov ${(Number(ev.trendInterval80Coverage || 0) * 100).toFixed(1)}%</small>
      </div>
      <div class="copilot-kpi">
        <small>Forecast vs Naive Baseline</small>
        <strong style="font-size:13px;">ML MAE ${fmtInrOrNa(bench?.model?.maeInr)} &middot; Prior MAE ${fmtInrOrNa(bench?.priorVolume?.maeInr)}</strong>
        <small>${bench?.priorCloserCount != null && bench?.modelCloserCount != null
          ? `Prior more accurate on ${Number(bench.priorCloserCount)} vs ${Number(bench.modelCloserCount)} held-out merchants`
          : "Baseline comparison unavailable"}</small>
      </div>
      <div class="copilot-kpi">
        <small>Workspace ML Telemetry</small>
        <strong style="font-size:14px;">${latestRec ? escapeHtml(latestRec.mlSegment || "CLASSIFIED") : "Not run yet"}</strong>
        <small>${latestRec ? `${escapeHtml(reportReliability(latestRec))}${isMissingNumber(latestRec.anomalyScore) || ["UNSUPPORTED_PROFILE", "INSUFFICIENT_DATA"].includes(latestRec.reliabilityStatus || latestRec.dataQuality?.modelReliability) ? "" : " · SVM " + Number(latestRec.anomalyScore).toFixed(3)}` : "Awaiting run"}</small>
      </div>
    </div>
    <div style="margin-bottom:8px;">
      <small class="muted" style="display:block;margin-bottom:4px;">Top Feature Drivers (Standardized Z-Scores)</small>
      ${topDriverHtml}
    </div>
    <small class="muted">${escapeHtml(manifest.evaluationDisclaimer || "")}</small>
    ${bench?.note ? `<p class="muted" style="margin:8px 0 0;">${escapeHtml(bench.note)}</p>` : ""}
  `;
}

function updateJourneyStepper(consent, copilotStatus, recommendations) {
  const stepper = document.getElementById("journeyStepper");
  if (!stepper) return;

  const hasConsent = Boolean(consent?.active);
  const hasTxns = Number(copilotStatus?.merchantCollectionCount || 0) > 0;
  const hasImport = Boolean(state.copilot.lastImportResult);
  const latest = recommendations?.[0] || null;
  const hasRec = Boolean(latest);
  const hasDecision = hasRec && latest.status !== "PENDING_APPROVAL";
  const hasAlt = hasRec && hasAlternatives(latest);

  const stepStates = {
    1: !hasConsent ? "" : (hasTxns ? "done" : "active"),
    2: !hasImport ? (hasTxns ? "active" : "") : "done",
    3: !hasTxns ? "" : (hasRec ? "done" : "active"),
    4: !hasRec ? "" : (hasDecision ? "done" : "active"),
    5: !hasRec ? "" : (hasDecision ? "done" : "active"),
    6: !hasRec ? "" : (hasDecision ? "done" : "active"),
    7: !hasAlt ? "" : (hasDecision ? "done" : "active"),
    8: hasRec ? (hasDecision ? "done" : "active") : "",
    9: hasDecision ? "done" : "",
  };

  stepper.querySelectorAll(".step-pill").forEach((pill) => {
    const stepNum = pill.dataset.step;
    pill.classList.remove("active", "done");
    if (stepStates[stepNum]) {
      pill.classList.add(stepStates[stepNum]);
    }
  });

  const stageMap = { 1: [1, 2, 3], 2: [4, 5, 6, 7], 3: [8, 9] };
  stepper.querySelectorAll(".workflow-stage").forEach((stageEl) => {
    const steps = stageMap[stageEl.dataset.stage] || [];
    const allDone = steps.length > 0 && steps.every((s) => stepStates[s] === "done");
    const hasActiveOrDone = steps.some((s) => stepStates[s] === "active" || stepStates[s] === "done");
    stageEl.classList.remove("is-done", "is-active", "is-upcoming");
    if (allDone) stageEl.classList.add("is-done");
    else if (hasActiveOrDone) stageEl.classList.add("is-active");
    else stageEl.classList.add("is-upcoming");
  });
}

function renderConsentCard(consent) {
  const noticeEl = document.getElementById("dpdpPrivacyNotice");
  const badgeEl = document.getElementById("consentStatusBadge");
  const headerBadge = document.getElementById("dpdpHeaderBadge");
  const formWrap = document.getElementById("consentFormWrap");
  const grantedBox = document.getElementById("consentGrantedBox");
  const grantedMeta = document.getElementById("consentGrantedMeta");
  const uploadBtn = document.getElementById("uploadCsvBtn");

  if (noticeEl && consent?.dataPrivacyNotice) {
    noticeEl.textContent = consent.dataPrivacyNotice;
  }

  const active = Boolean(consent?.active);
  if (badgeEl) {
    badgeEl.textContent = active ? "GRANTED" : "REQUIRED";
    badgeEl.className = active ? "badge badge-success" : "badge badge-pending";
  }
  if (headerBadge) {
    headerBadge.textContent = active ? "DPDP CONSENT: ACTIVE" : "DPDP CONSENT: PENDING";
    headerBadge.className = active ? "badge badge-success" : "badge badge-pending";
  }
  formWrap?.classList.toggle("hidden", active);
  grantedBox?.classList.toggle("hidden", !active);
  if (active && grantedMeta) {
    const when = consent.grantedAt ? new Date(consent.grantedAt).toLocaleString() : "Active";
    grantedMeta.textContent = `Version ${consent.consentVersion} · Granted ${when}`;
  }
  if (uploadBtn) {
    uploadBtn.disabled = !active;
  }
  document.getElementById("uploadConsentGateNote")?.classList.toggle("hidden", active);
  document.getElementById("csvDropzone")?.classList.toggle("is-locked", !active);
}

function renderCopilotStatus(consent, status, recommendations) {
  const uploadBadge = document.getElementById("uploadCountBadge");
  const aiHeaderBadge = document.getElementById("aiCoreHeaderBadge");
  const aiCardBadge = document.getElementById("copilotAiBadge");
  const runBtn = document.getElementById("runCopilotBtn");

  const rowsCount = Number(status?.merchantCollectionCount || 0);
  if (uploadBadge) {
    uploadBadge.textContent = `${rowsCount} txns`;
    uploadBadge.className = rowsCount > 0 ? "badge badge-success" : "badge badge-neutral";
  }

  const aiReady = Boolean(status?.aiCoreConfigured);
  const modelName = status?.aiModel || "NONE";
  if (aiHeaderBadge) {
    aiHeaderBadge.textContent = aiReady ? `AI CORE: ${modelName}` : "AI CORE: OFFLINE";
    aiHeaderBadge.className = aiReady ? "badge badge-success" : "badge badge-failed";
  }
  if (aiCardBadge) {
    aiCardBadge.textContent = aiReady ? `AI MODEL: ${modelName}` : "AI MODEL: UNCONFIGURED";
    aiCardBadge.className = aiReady ? "badge badge-success" : "badge badge-failed";
  }
  if (runBtn) {
    runBtn.disabled = !consent?.active || rowsCount === 0;
  }
}

function actionDisplayName(code) {
  switch (code) {
    case "HIGH_TICKET_REVIEW":
      return "Review high-value payment failures";
    case "UPI_EMI":
      return "UPI / Credit EMI (>₹2,000)";
    case "WORKING_CAPITAL_CREDIT":
      return "Working Capital & UPI QR Push";
    case "INSTANT_SETTLEMENT":
      return "Same-Day Instant Settlement";
    case "NO_ACTION":
      return "No Action (Safety Hold)";
    case "INSUFFICIENT_DATA":
      return "Insufficient Data";
    case "NO_ACTION_EXEMPT":
      return "Monitor Only — Healthy Acceptance";
    default:
      return code || "Recommended Action";
  }
}

function categoryFriendlyLabel(cat) {
  switch (cat) {
    case "HIGH_TICKET_RETENTION": return "Protect Large >₹2,000 Sales";
    case "SETTLEMENT_RECONCILIATION_OPT": return "Speed Up Pending Settlements";
    case "UPI_GROWTH_ENGAGEMENT": return "Expand Zero-MDR UPI Share";
    case "STABLE_HEALTHY_ACCEPTANCE": return "Healthy — Keep Current Setup";
    case "NO_ACTION": return "No Action Recommended";
    case "INSUFFICIENT_DATA": return "More Transaction Data Needed";
    default: return cat || "Business Assessment";
  }
}

function reportReliability(rec) {
  return friendlyReliabilityLabel(rec.reliabilityStatus || rec.dataQuality?.modelReliability);
}

function decisionBadge(status) {
  switch (status) {
    case "PENDING_APPROVAL": return { label: "Awaiting your decision", cls: "badge-pending" };
    case "APPROVED": return { label: "Approved", cls: "badge-success" };
    case "ACTIVATED": return { label: "Activated (simulation)", cls: "badge-pending" };
    case "COMPLETED": return { label: "Completed", cls: "badge-success" };
    case "REJECTED": return { label: "Declined", cls: "badge-failed" };
    case "FAILED": return { label: "Failed", cls: "badge-failed" };
    default: return { label: status || "Pending", cls: "badge-neutral" };
  }
}

function hasAlternatives(rec) {
  return Boolean(rec?.comparison?.alternatives?.length);
}

function plainLimitations(rec) {
  const list = rec?.structuredEvidence?.limitationsAndUncertainty;
  if (Array.isArray(list) && list.length) return list;
  return rec?.simulationNotice ? [rec.simulationNotice] : [];
}

function hidePanels() {
  PANEL_IDS.forEach((id) => document.getElementById(id)?.classList.add("hidden"));
  document.getElementById("decisionRecordedBanner")?.classList.add("hidden");
  document.getElementById("copilotImpactCard")?.classList.add("hidden");
}

function renderEvidenceList(items, fallback) {
  if (!items || items.length === 0) {
    return `<p class="muted">${escapeHtml(fallback)}</p>`;
  }
  return `<ul>${items.map((x) => `<li>${escapeHtml(x)}</li>`).join("")}</ul>`;
}

function renderValidationCard(importResult, status) {
  const card = document.getElementById("copilotValidationCard");
  const badge = document.getElementById("validationStatusBadge");
  const body = document.getElementById("copilotValidationBody");
  if (!card || !body) return;

  const txnCount = Number(status?.merchantCollectionCount || 0);
  state.copilot.validation = importResult || null;
  if (!importResult && txnCount === 0) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");

  if (!importResult) {
    if (badge) {
      badge.textContent = "AWAITING UPLOAD";
      badge.className = "badge badge-neutral";
    }
    body.innerHTML = `<p class="muted">${txnCount} transaction(s) are available in this workspace. Upload validation details were not captured for this ledger.</p>`;
    return;
  }

  const fetched = Number(importResult.fetchedCount || 0);
  const inserted = Number(importResult.insertedCount || 0);
  const skipped = Number(importResult.skippedDuplicates || 0);
  const rejected = Number(importResult.rejectedCount || 0);

  if (badge) {
    badge.textContent = rejected === 0 ? "All rows read" : "Needs attention";
    badge.className = `badge ${rejected === 0 ? "badge-success" : "badge-pending"}`;
  }

  const rowErrors = Array.isArray(importResult.rowErrors) ? importResult.rowErrors : [];
  const shown = rowErrors.slice(0, 6);
  const more = rowErrors.length > shown.length
    ? `<p class="muted">...and ${rowErrors.length - shown.length} more.</p>`
    : "";
  const errorHtml = shown.length
    ? `<ul>${shown.map((e) => `<li>${escapeHtml(e)}</li>`).join("")}</ul>${more}`
    : "";

  body.innerHTML = `
    <p>We read ${fetched} rows, added ${inserted}, skipped ${skipped} duplicates, and could not read ${rejected} rows.</p>
    ${errorHtml}
    <p class="muted">Rows we could not read are excluded from all insights below.</p>
  `;
}

function renderBusinessAnswers(rec, status, snapshot) {
  const card = document.getElementById("copilotBusinessAnswersCard");
  const badge = document.getElementById("businessAnswersBadge");
  const body = document.getElementById("copilotBusinessAnswersBody");
  if (!card || !body) return;
  if (!rec) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");

  if (badge) {
    badge.textContent = "PLAIN-LANGUAGE ANSWERS";
    badge.className = "badge badge-success";
  }

  const dash = snapshot?.dashboard || {};
  const reconResponse = snapshot?.reconciliation || {};
  const recon = reconResponse.summary || reconResponse;
  const insights = snapshot?.insights || {};
  const hist = rec.historicalComparison || status?.historicalComparison || {};

  const successRate = Number(dash.successRate || 0);
  const failed = Number(dash.failedTransactions || 0);
  const topMethod = insights.topPaymentMethod;
  const acceptanceTone = successRate >= 90 ? "good" : (successRate >= 75 ? "info" : "warn");
  const acceptance = {
    tone: acceptanceTone,
    headline: successRate >= 90 ? "Most payments are going through" : "Some payments need attention",
    text: `About ${successRate}% of your payments succeed, and ${failed} did not go through in this workspace.`,
    detail: topMethod ? `${topMethod} is your most-used payment method.` : "",
  };

  let highTicket;
  if (hist.highTicketFailRatePct !== undefined && hist.lowTicketFailRatePct !== undefined) {
    const htRate = Number(hist.highTicketFailRatePct || 0);
    const ltRate = Number(hist.lowTicketFailRatePct || 0);
    const worse = htRate > ltRate;
    highTicket = {
      tone: worse ? "warn" : "info",
      headline: worse ? "Large orders fail more often than small ones" : "Large and small orders behave similarly",
      text: `Orders above ₹2,000 failed ${htRate}% of the time, compared with ${ltRate}% for smaller orders.`,
      detail: worse
        ? "Protecting high-value sales is where these insights can help most."
        : "No clear size-based pattern was found in your data.",
    };
  } else {
    highTicket = {
      tone: "info",
      headline: "A closer look at larger orders",
      text: `${rec.atRiskCount ?? "Unknown"} failed high-value UPI attempts in the latest 30 days, totalling ${fmtInrOrNa(rec.atRiskVolume)}.`,
      detail: "More transaction history would sharpen this view.",
    };
  }

  const pendingAmt = pendingBalance(recon);
  const discrepancies = Number(recon.discrepancyCount ?? 0);
  const unmatched = Number(recon.unmatchedCount ?? 0);
  const settlement = {
    tone: discrepancies > 0 ? "warn" : (pendingAmt > 0 ? "info" : "good"),
    headline: discrepancies > 0
      ? "Some settlements need a second look"
      : (pendingAmt > 0 ? "Money is still on its way" : "Settlements look clean"),
    text: `${fmtInrOrNa(pendingAmt)} pending across ${recon.pendingSettlementCount ?? recon.pendingCount ?? "unknown"} payments; ${unmatched} record(s) are unmatched and ${discrepancies} have a settlement discrepancy.`,
    detail: discrepancies > 0
      ? "Checking these can shorten the time money takes to reach you."
      : (unmatched > 0 ? "Unmatched records need reconciliation." : "No unmatched records or settlement discrepancies were flagged."),
  };

  const opportunity = {
    tone: "info",
    headline: `Opportunity: ${categoryFriendlyLabel(rec.recommendationCategory)}`,
    text: rec.merchantBenefitSummary || "No specific benefit estimate was produced for this assessment.",
    detail: rec.actionTitle ? `Suggested step: ${rec.actionTitle}` : "",
  };

  const blocks = [
    snapshot?.dashboard && (dash.successfulTransactions || failed) ? acceptance : { tone: "info", headline: "Acceptance unavailable", text: "Use a ledger with payment outcomes to measure acceptance." },
    highTicket,
    pendingAmt != null ? settlement : { tone: "info", headline: "Settlement unavailable", text: "Settlement data is missing." },
    opportunity,
  ];
  body.innerHTML = `<div class="business-answer-grid">${blocks.map((b) => `
    <div class="business-answer tone-${b.tone}">
      <div class="answer-headline">${escapeHtml(b.headline)}</div>
      <div class="answer-text">${escapeHtml(b.text)}</div>
      ${b.detail ? `<div class="answer-detail">${escapeHtml(b.detail)}</div>` : ""}
    </div>`).join("")}</div>`;
}

function renderEvidenceCard(rec) {
  const card = document.getElementById("copilotEvidenceCard");
  const badge = document.getElementById("evidenceConfidenceBadge");
  const body = document.getElementById("copilotEvidenceBody");
  if (!card || !body) return;
  if (!rec) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");

  if (badge) {
    badge.textContent = reportReliability(rec);
    badge.className = "badge badge-neutral";
  }

  const ev = rec.structuredEvidence || {};
  const emptyText = "Nothing was found in your data for this item.";
  const parts = [
    { label: "1. What we actually saw", items: ev.observedFacts || [] },
    { label: "2. The pattern we detected", items: ev.detectedPatterns || [] },
    { label: "3. A possible reason", items: ev.possibleExplanations || [] },
    { label: "4. What we suggest", items: (Array.isArray(ev.recommendedActions) && ev.recommendedActions.length)
        ? ev.recommendedActions : (rec.actionTitle ? [rec.actionTitle] : []) },
    { label: "5. What we expect", items: (Array.isArray(ev.expectedOutcomes) && ev.expectedOutcomes.length)
        ? ev.expectedOutcomes : (rec.merchantBenefitSummary ? [rec.merchantBenefitSummary] : []) },
    { label: "6. What we are unsure about", items: plainLimitations(rec) },
  ];

  body.innerHTML = parts.map((p) => `
    <div class="evidence-part">
      <div class="evidence-part-label">${escapeHtml(p.label)}</div>
      <div class="copilot-explain-box">${renderEvidenceList(p.items, emptyText)}</div>
    </div>`).join("");
}

function renderActionReviewCard(rec) {
  const card = document.getElementById("copilotActionReviewCard");
  const badge = document.getElementById("actionReviewBadge");
  const body = document.getElementById("copilotActionReviewBody");
  const decisionBar = document.getElementById("copilotDecisionBar");
  const lifecycleBar = document.getElementById("copilotLifecycleBar");
  if (!card || !body) return;
  if (!rec) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");

  const statusBadge = decisionBadge(rec.status);
  if (badge) {
    badge.textContent = statusBadge.label;
    badge.className = `badge ${statusBadge.cls}`;
  }

  const limitations = plainLimitations(rec);
  body.innerHTML = `
    <h4>${escapeHtml(rec.actionTitle || actionDisplayName(rec.recommendedAction))}</h4>
    <p>${escapeHtml(rec.actionRationale || "")}</p>
    <p><strong>What to expect:</strong> ${escapeHtml(rec.merchantBenefitSummary || "No estimate was produced for this action.")}</p>
    ${limitations.length ? `<p class="muted"><strong>What we are unsure about:</strong> ${escapeHtml(limitations.join(" "))}</p>` : ""}
    ${rec.complianceNotes ? `<p class="muted"><strong>Compliance note:</strong> ${escapeHtml(rec.complianceNotes)}</p>` : ""}
  `;

  decisionBar?.classList.add("hidden");
  if (lifecycleBar) {
    lifecycleBar.innerHTML = "";
    lifecycleBar.classList.add("hidden");
  }

  const blocked = ["UNSUPPORTED_PROFILE", "INSUFFICIENT_DATA"].includes(rec.reliabilityStatus || rec.dataQuality?.modelReliability)
    || ["NO_ACTION", "INSUFFICIENT_DATA", "NO_ACTION_EXEMPT"].includes(rec.recommendedAction);
  if (blocked && ["PENDING_APPROVAL", "APPROVED"].includes(rec.status)) {
    body.insertAdjacentHTML("beforeend", '<p class="muted">Action withheld. Review the ledger and run analysis again.</p>');
    return;
  }
  if (rec.status === "PENDING_APPROVAL") {
    decisionBar?.classList.remove("hidden");
    const hint = document.getElementById("decisionHint");
    if (hint) hint.textContent = "Nothing is sent to Paytm. This only records your choice in this prototype.";
    const approveBtn = document.getElementById("approveCopilotBtn");
    const rejectBtn = document.getElementById("rejectCopilotBtn");
    if (approveBtn) {
      approveBtn.textContent = "Approve simulation";
      approveBtn.onclick = () => handleCopilotDecision(rec.id, "approve");
    }
    if (rejectBtn) rejectBtn.onclick = () => handleCopilotDecision(rec.id, "reject");
  } else if (rec.status === "APPROVED") {
    if (lifecycleBar) {
      lifecycleBar.innerHTML = '<button id="activateCopilotBtn" class="btn-primary-sm" type="button">Simulate activation / measure impact</button>';
      lifecycleBar.classList.remove("hidden");
      const activateBtn = document.getElementById("activateCopilotBtn");
      if (activateBtn) activateBtn.onclick = () => handleCopilotDecision(rec.id, "activate");
    }
  } else if (rec.status === "ACTIVATED") {
    if (lifecycleBar) {
      lifecycleBar.innerHTML = '<button id="completeCopilotBtn" class="btn-primary-sm" type="button">Record the outcome</button>';
      lifecycleBar.classList.remove("hidden");
      const completeBtn = document.getElementById("completeCopilotBtn");
      if (completeBtn) completeBtn.onclick = () => handleCopilotDecision(rec.id, "complete");
    }
  } else {
    body.insertAdjacentHTML("beforeend", `<p class="muted">This action is ${escapeHtml(statusBadge.label.toLowerCase())}. No further step is needed.</p>`);
  }
}

function renderComparisonCard(rec) {
  const card = document.getElementById("copilotComparisonCard");
  const badge = document.getElementById("comparisonPreferredBadge");
  const body = document.getElementById("copilotComparisonBody");
  if (!card || !body) return;
  if (!hasAlternatives(rec)) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");

  const comparison = rec.comparison || {};
  if (badge) {
    badge.textContent = categoryFriendlyLabel(comparison.preferredCategory);
    badge.className = "badge badge-success";
  }

  const rationale = comparison.preferredRationale || "";
  const rows = (comparison.alternatives || []).map((alt) => {
    const why = alt.recommended
      ? `This is our pick — ${rationale}`
      : `Considered, but ${alt.risks || alt.possibleTradeOffs || "it did not fit your situation"}`;
    return `
      <tr class="${alt.recommended ? "comparison-row-preferred" : ""}">
        <td>
          <strong>${escapeHtml(categoryFriendlyLabel(alt.recommendationCategory))}</strong>
          ${alt.recommended ? ' <span class="badge badge-success">PREFERRED</span>' : ""}
          <span class="channel-sub">${escapeHtml(alt.title || "")}</span>
        </td>
        <td><span class="badge ${alt.eligible ? "badge-success" : "badge-neutral"}">${alt.eligible ? "Eligible" : "Not triggered"}</span></td>
        <td>${escapeHtml(alt.supportingEvidence || "—")}</td>
        <td>${escapeHtml(alt.expectedBenefit || "—")}</td>
        <td>${escapeHtml(alt.possibleTradeOffs || "—")}<span class="channel-sub">Effort: ${escapeHtml(alt.operationalComplexity || "—")}</span></td>
        <td>${escapeHtml(alt.risks || "—")}</td>
        <td>${escapeHtml(alt.dataConfidence || "—")}</td>
        <td class="${alt.recommended ? "cmp-why-preferred" : ""}">${escapeHtml(why)}</td>
      </tr>`;
  }).join("");

  body.innerHTML = `
    ${rationale ? `<p class="muted">${escapeHtml(rationale)}</p>` : ""}
    <div class="scroll">
      <table class="compact-table">
        <thead>
          <tr>
            <th>Option</th>
            <th>Eligible?</th>
            <th>Supporting evidence</th>
            <th>Expected benefit</th>
            <th>Trade-offs &amp; effort</th>
            <th>Risks</th>
            <th>Confidence</th>
            <th>Why preferred</th>
          </tr>
        </thead>
        <tbody>${rows}</tbody>
      </table>
    </div>`;
}

function renderDecisionRecordedCard(rec, allRecs) {
  const outcomeCard = document.getElementById("copilotOutcomeCard");
  const outcomeBody = document.getElementById("copilotOutcomeBody");
  const outcomeBadge = document.getElementById("copilotOutcomeBadge");
  renderDecisionAuditCard(allRecs || [], rec, outcomeCard, outcomeBody, outcomeBadge);

  // renderDecisionAuditCard replaces outcomeBody.innerHTML, so re-create the banner if needed.
  let banner = document.getElementById("decisionRecordedBanner");
  if (!banner && outcomeBody) {
    banner = document.createElement("div");
    banner.id = "decisionRecordedBanner";
    banner.className = "decision-confirmation hidden";
    outcomeBody.prepend(banner);
  }
  if (!banner) return;
  if (!rec || rec.status === "PENDING_APPROVAL") {
    banner.classList.add("hidden");
    return;
  }
  const verb = (rec.status === "REJECTED" || rec.status === "FAILED") ? "declined" : "approved";
  const rawTs = rec.decidedAt || rec.approvedAt || rec.rejectedAt;
  const when = rawTs ? new Date(rawTs).toLocaleString() : "an earlier point";
  banner.textContent = `Decision recorded — you ${verb} this action on ${when}.`
    + (rec.lastActionBy ? ` Recorded by ${rec.lastActionBy}.` : "");
  banner.classList.remove("hidden");
}

function renderDataQualityImpact(dq) {
  // renderDataQualityPanel replaces copilotDataQualityBody.innerHTML, so re-create the note if needed.
  let el = document.getElementById("copilotDataQualityImpact");
  if (!el) {
    const parent = document.getElementById("copilotDataQualityBody");
    if (!parent) return;
    el = document.createElement("div");
    el.id = "copilotDataQualityImpact";
    el.className = "reliability-note hidden";
    parent.appendChild(el);
  }
  const summary = Array.isArray(dq?.impactSummary) ? dq.impactSummary.filter(Boolean).join(" ") : "";
  const issues = Array.isArray(dq?.issues) ? dq.issues : [];
  const issueImpacts = issues.map((i) => i?.impact).filter(Boolean).join(" ");
  const reason = summary || issueImpacts;
  if (!reason) {
    el.classList.add("hidden");
    el.innerHTML = "";
    return;
  }
  el.classList.remove("hidden");
  el.innerHTML = `<div class="muted"><strong>Data quality impact:</strong> Because ${escapeHtml(reason)}, some insights rely on fewer records than usual; treat the below as a guide, not a guarantee.</div>`;
}

function renderCopilotRecommendations(recommendations, status, consent) {
  const resultEl = document.getElementById("copilotResultBody");
  if (!resultEl) return;

  const rec = recommendations?.[0] || null;
  state.copilot.recommendations = Array.isArray(recommendations) ? recommendations : [];
  state.copilot.latest = rec;
  state.copilot.status = status || null;
  if (consent !== undefined) state.copilot.consent = consent || null;

  if (!rec) {
    hidePanels();
    document.getElementById("copilotOutcomeCard")?.classList.add("hidden");
    document.getElementById("copilotImpactCard")?.classList.add("hidden");
    const offlineBanner = !status?.aiCoreConfigured
      ? `<div class="copilot-placeholder" style="border-color:#F2C9C9;color:#C34444;background:#FDF0F0;">
          <strong>Central Java ML Models Unavailable (${escapeHtml(status?.modelStatus || "OFFLINE")})</strong><br>
          ${escapeHtml(status?.modelError || "Serialized Tribuo model bundle is missing or corrupt.")} AI inference fails explicitly with HTTP 503 and refuses hardcoded fallback rules.
        </div>`
      : `<div class="copilot-placeholder">
          Grant DPDP consent, upload merchant transactions, and click <strong>Analyze Business &amp; Recommend</strong> to inspect business insights, supporting evidence, alternative options, and compliant next steps.
        </div>`;
    resultEl.innerHTML = offlineBanner;
    updateJourneyStepper(consent ?? state.copilot.consent, status, recommendations);
    return;
  }

  resultEl.innerHTML = `<div class="summary-banner">Analysis complete. Review the plain-language answers, evidence, and options below.</div>`;

  renderValidationCard(state.copilot.lastImportResult, status);
  renderMerchantOverviewStrip(status, latestWorkspaceSnapshot, rec);
  renderDataQualityPanel(status, rec);
  renderDataQualityImpact(rec.dataQuality || status?.dataQuality);
  renderBusinessAnswers(rec, status, latestWorkspaceSnapshot);
  renderEvidenceCard(rec);
  renderActionReviewCard(rec);
  renderComparisonCard(rec);
  renderDecisionRecordedCard(rec, recommendations);
  renderImpactMeasurementCard(
    rec,
    state.copilot.baseline,
    state.copilot.impact,
    state.copilot.impactHistory
  );
  updateJourneyStepper(consent ?? state.copilot.consent, status, recommendations);
}

function renderDecisionAuditCard(recommendations, rec, outcomeCard, outcomeBody, outcomeBadge) {
  if (!outcomeCard || !outcomeBody) return;
  outcomeCard.classList.remove("hidden");
  if (outcomeBadge) {
    outcomeBadge.textContent = rec.status;
    outcomeBadge.className = rec.status === "REJECTED" || rec.status === "FAILED"
      ? "badge badge-failed"
      : (rec.status === "PENDING_APPROVAL" ? "badge badge-pending" : "badge badge-success");
  }

  const actualImpactHtml = rec.actualMeasuredImpactInr !== null && rec.actualMeasuredImpactInr !== undefined
    ? `<strong>${formatCurrency(rec.actualMeasuredImpactInr)}</strong><small>Measured on post-approval successful transactions</small>`
    : `<strong style="color:#687386;font-size:15px;">Pending post-approval batch</strong><small>Upload a newer CSV after approval to measure real impact.</small>`;

  const transitions = (rec.transitionHistory && rec.transitionHistory.length)
    ? `<ul class="timeline-list">${rec.transitionHistory.map((tr) => `
        <li class="timeline-item">
          <div>
            <strong>${escapeHtml(tr.fromStatus ? `${tr.fromStatus} → ${tr.toStatus}` : tr.toStatus)}</strong>
            <span class="channel-sub">${escapeHtml(tr.note || "")} &middot; Actor: ${escapeHtml(tr.actor || "merchant")}</span>
          </div>
          <small class="muted">${tr.timestamp ? escapeHtml(new Date(tr.timestamp).toLocaleString()) : ""}</small>
        </li>`).join("")}</ul>`
    : `<p class="muted" style="margin-top:6px;">Created ${rec.createdAt ? escapeHtml(new Date(rec.createdAt).toLocaleString()) : ""}</p>`;

  const priorRuns = recommendations.length > 1
    ? `<div style="margin-top:12px;">
        <small class="muted" style="display:block;margin-bottom:4px;">Preserved Recommendation History (${recommendations.length - 1} earlier run(s))</small>
        <ul class="timeline-list">${recommendations.slice(1, 5).map((old) => `
          <li class="timeline-item">
            <div>
              <strong>#${old.id} &middot; ${escapeHtml(categoryFriendlyLabel(old.recommendationCategory || old.opportunityType))}</strong>
              <span class="channel-sub">${escapeHtml(old.actionTitle)} &middot; Model ${escapeHtml(old.modelVersion || "2.1.0")}</span>
            </div>
            <span class="badge badge-neutral">${escapeHtml(old.status)}</span>
          </li>`).join("")}
        </ul>
      </div>`
    : "";

  outcomeBody.innerHTML = `
    <div class="impact-split">
      <div class="copilot-kpi">
        <small>Illustrative monthly scenario · Assumptions only</small>
        <strong>${formatCurrency(rec.projectedRetainedMonthlyInr)}/mo</strong>
        <small>${escapeHtml(rec.merchantBenefitSummary)}</small>
      </div>
      <div class="copilot-kpi">
        <small>Observed change after approval</small>
        ${actualImpactHtml}
      </div>
    </div>
    <div class="copilot-explain-box" style="margin-top:12px;margin-bottom:0;border-left-color:${rec.status === "REJECTED" ? "#C34444" : "#16845B"};">
      <h4>#${rec.id} &middot; ${escapeHtml(actionDisplayName(rec.recommendedAction))} &mdash; ${escapeHtml(rec.status)}</h4>
      ${rec.executionOutcome ? `<p style="margin-bottom:6px;">${escapeHtml(rec.executionOutcome)}</p>` : ""}
      <small class="muted">Model: ${escapeHtml(rec.modelUsed)} &middot; Last updated by: ${escapeHtml(rec.lastActionBy || rec.merchantId)}</small>
      ${transitions}
    </div>
    ${priorRuns}`;
}

function isMissingNumber(val) {
  return val === null || val === undefined || val === "" || Number.isNaN(Number(val));
}

function formatOptionalCurrency(val, digits = 0) {
  return isMissingNumber(val) ? "N/A" : formatCurrency(val, digits);
}

function formatOptionalPct(val, digits = 2) {
  return isMissingNumber(val) ? "N/A" : `${Number(val).toFixed(digits)}%`;
}

function formatOptionalNumber(val) {
  return isMissingNumber(val) ? "N/A" : new Intl.NumberFormat("en-IN").format(Number(val));
}

function formatOptionalDateTime(val) {
  if (!val) return "N/A";
  const d = new Date(val);
  return Number.isNaN(d.getTime()) ? String(val) : d.toLocaleString();
}

function formatDateRange(start, end) {
  if (!start && !end) return "N/A";
  return `${formatOptionalDateTime(start)} — ${formatOptionalDateTime(end)}`;
}

function formatMetricValue(val, unit, signed = false) {
  if (isMissingNumber(val)) return "N/A";
  const num = Number(val);
  const sign = signed && num > 0 ? "+" : "";
  const upperUnit = String(unit || "").toUpperCase();
  if (upperUnit === "INR" || upperUnit === "CURRENCY") {
    return `${sign}${formatCurrency(num, 2)}`;
  }
  if (upperUnit === "PCT" || upperUnit === "%" || upperUnit === "PERCENT") {
    return `${sign}${num.toFixed(2)}%`;
  }
  if (upperUnit === "PP" || upperUnit === "PERCENTAGE_POINTS") {
    return `${sign}${num.toFixed(2)} pp`;
  }
  if (upperUnit === "HOURS" || upperUnit === "HRS") {
    return `${sign}${num.toFixed(2)} hrs`;
  }
  return `${sign}${new Intl.NumberFormat("en-IN", { maximumFractionDigits: 2 }).format(num)}`;
}

function directionBadgeClass(direction) {
  const d = String(direction || "").toUpperCase();
  if (d === "IMPROVED" || d === "POSITIVE" || d === "UP") return "badge-success";
  if (d === "DETERIORATED" || d === "DECLINED" || d === "WORSE" || d === "NEGATIVE") return "badge-failed";
  if (d === "UNAVAILABLE" || d === "INSUFFICIENT_DATA") return "badge-pending";
  return "badge-neutral";
}

function renderImpactBaseline(baseline) {
  const el = document.getElementById("impactBaselineSection");
  if (!el) return;

  if (!baseline) {
    el.innerHTML = `
      <h4>A. Pre-Intervention Baseline Snapshot</h4>
      <p class="muted">No baseline snapshot captured yet. Approve the recommendation to capture an immutable baseline.</p>`;
    return;
  }

  if (!baseline.available) {
    el.innerHTML = `
      <h4>A. Pre-Intervention Baseline Snapshot</h4>
      <div class="reliability-note">
        <strong>Baseline unavailable:</strong> ${escapeHtml(baseline.unavailableReason || "No eligible baseline transactions were found.")}
      </div>
      <p class="muted" style="margin-top:8px;">
        Category: ${escapeHtml(baseline.recommendationCategory || "N/A")} &middot;
        Model: ${escapeHtml(baseline.modelVersion || "N/A")} &middot;
        Data Quality: ${escapeHtml(baseline.dataQualityStatus || "N/A")}
      </p>`;
    return;
  }

  const settlementHtml = baseline.settlementMetricsAvailable
    ? `
      <div class="impact-kv"><small>Pending Settlement</small><strong>${escapeHtml(formatOptionalCurrency(baseline.pendingSettlementInr, 2))}</strong></div>
      <div class="impact-kv"><small>Avg Settlement Delay</small><strong>${isMissingNumber(baseline.avgSettlementDelayHours) ? "N/A" : `${Number(baseline.avgSettlementDelayHours).toFixed(2)} hrs`}</strong></div>`
    : `<div class="impact-kv" style="grid-column:span 2;"><small>Settlement Metrics</small><strong>Unavailable for this baseline snapshot</strong></div>`;

  el.innerHTML = `
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px;">
      <h4 style="margin:0;">A. Pre-Intervention Baseline Snapshot</h4>
      <span class="badge badge-neutral">${escapeHtml(baseline.reliabilityStatus || "N/A")} &middot; ${escapeHtml(baseline.dataQualityStatus || "N/A")}</span>
    </div>
    <p class="muted" style="margin-bottom:10px;">
      Measurement Period: ${escapeHtml(formatDateRange(baseline.measurementStart, baseline.measurementEnd))}
      &middot; Captured: ${escapeHtml(formatOptionalDateTime(baseline.capturedAt))}
      &middot; Batch: ${escapeHtml(baseline.sourceBatchId || "N/A")}
    </p>
    <div class="impact-kv-grid">
      <div class="impact-kv"><small>Transactions</small><strong>${escapeHtml(formatOptionalNumber(baseline.transactionCount))}</strong></div>
      <div class="impact-kv"><small>Total Volume</small><strong>${escapeHtml(formatOptionalCurrency(baseline.totalVolumeInr, 2))}</strong></div>
      <div class="impact-kv"><small>Success Rate</small><strong>${escapeHtml(formatOptionalPct(baseline.successRatePct))}</strong></div>
      <div class="impact-kv"><small>Failure Rate</small><strong>${escapeHtml(formatOptionalPct(baseline.failureRatePct))}</strong></div>
      <div class="impact-kv"><small>Avg Ticket</small><strong>${escapeHtml(formatOptionalCurrency(baseline.avgTicketInr, 2))}</strong></div>
      <div class="impact-kv"><small>UPI Share</small><strong>${escapeHtml(formatOptionalPct(baseline.upiSharePct))}</strong></div>
      <div class="impact-kv"><small>Card / Other Share</small><strong>${escapeHtml(formatOptionalPct(baseline.cardOtherSharePct))}</strong></div>
      <div class="impact-kv"><small>High-Ticket Fail Rate (${escapeHtml(formatOptionalNumber(baseline.highTicketCount))} txns)</small><strong>${escapeHtml(formatOptionalPct(baseline.highTicketFailureRatePct))}</strong></div>
      ${settlementHtml}
    </div>`;
}

function renderImpactIntervention(rec, intervention) {
  const el = document.getElementById("impactInterventionSection");
  if (!el) return;

  const title = intervention?.description || rec?.actionTitle || "N/A";
  const category = intervention?.recommendationCategory || rec?.recommendationCategory || "N/A";
  const status = intervention?.interventionStatus || rec?.status || "N/A";
  const approvedAt = intervention?.approvedAt || rec?.approvedAt;
  const activatedAt = intervention?.activatedAt || rec?.activatedAt;
  const completedAt = intervention?.completedAt || rec?.completedAt;
  const period = formatDateRange(intervention?.measurementStart, intervention?.measurementEnd);

  el.innerHTML = `
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px;">
      <h4 style="margin:0;">B. Intervention Tracking</h4>
      <span class="badge ${statusBadgeClass(status)}">${escapeHtml(status)}</span>
    </div>
    <p style="margin:0 0 10px;font-size:13px;"><strong>${escapeHtml(title)}</strong> <span class="muted">(${escapeHtml(category)})</span></p>
    <div class="impact-kv-grid">
      <div class="impact-kv"><small>Approved At</small><strong>${escapeHtml(formatOptionalDateTime(approvedAt))}</strong></div>
      <div class="impact-kv"><small>Activated At</small><strong>${escapeHtml(formatOptionalDateTime(activatedAt))}</strong></div>
      <div class="impact-kv"><small>Completed At</small><strong>${escapeHtml(formatOptionalDateTime(completedAt))}</strong></div>
      <div class="impact-kv"><small>Post Measurement Period</small><strong>${escapeHtml(period)}</strong></div>
    </div>`;
}

function renderImpactUploadSection(rec, uploadResult) {
  const guidanceEl = document.getElementById("impactUploadGuidance");
  const fileInput = document.getElementById("postCsvFileInput");
  const uploadBtn = document.getElementById("uploadPostCsvBtn");
  const measureBtn = document.getElementById("measureImpactBtn");
  const summaryEl = document.getElementById("postCsvUploadSummary");

  const allowedStatuses = new Set(["ACTIVATED", "COMPLETED"]);
  const isAllowed = Boolean(rec && allowedStatuses.has(String(rec.status || "").toUpperCase()));

  if (fileInput) fileInput.disabled = !isAllowed;
  if (uploadBtn) uploadBtn.disabled = !isAllowed;
  if (measureBtn) measureBtn.disabled = !isAllowed;

  if (guidanceEl) {
    const cutoff = rec?.activatedAt ? formatOptionalDateTime(rec.activatedAt) : "activation";
    guidanceEl.textContent = isAllowed
      ? `Use transactions after ${cutoff}. Upload the follow-up CSV, then measure the change.`
      : "Approve and activate the recommendation before uploading a follow-up CSV.";
  }

  if (summaryEl) {
    if (!uploadResult) {
      summaryEl.innerHTML = "";
    } else {
      summaryEl.innerHTML = `
        <div class="impact-kv-grid" style="margin-top:10px;">
          <div class="impact-kv"><small>Batch ID</small><strong>${escapeHtml(uploadResult.batchId || "N/A")}</strong></div>
          <div class="impact-kv"><small>Post Period</small><strong>${escapeHtml(formatDateRange(uploadResult.measurementStart, uploadResult.measurementEnd))}</strong></div>
          <div class="impact-kv"><small>Valid / Inserted</small><strong>${escapeHtml(formatOptionalNumber(uploadResult.validRowCount))} / ${escapeHtml(formatOptionalNumber(uploadResult.insertedCount))}</strong></div>
          <div class="impact-kv"><small>Skipped / Rejected</small><strong>${escapeHtml(formatOptionalNumber(uploadResult.duplicateSkippedCount))} / ${escapeHtml(formatOptionalNumber(uploadResult.rejectedCount))}</strong></div>
        </div>`;
    }
  }
}

function comparisonBadge(status) {
  if (status === "VALID") return "badge-success";
  if (status === "INVALID_COMPARISON") return "badge-failed";
  return "badge-pending";
}

function comparisonMessage(comparison) {
  switch (comparison?.status) {
    case "VALID": return "Impact measurement complete. Both periods passed the comparison checks.";
    case "LIMITED_COMPARABILITY": return "Comparison available with limitations. Review the warnings below.";
    case "INVALID_COMPARISON":
    case "INSUFFICIENT_DATA":
      return "Comparison withheld. " + (comparison.blockingReasons?.[0] || "Review the checks below.");
    default: return "Comparison status unavailable. No impact confirmed.";
  }
}

function renderImpactComparability(comparability) {
  const el = document.getElementById("impactComparabilityBanner");
  if (!el) return;
  if (!comparability) {
    el.classList.add("hidden");
    el.innerHTML = "";
    return;
  }

  el.classList.remove("hidden");
  const status = String(comparability.status || "UNKNOWN").toUpperCase();
  const badgeClass = comparisonBadge(status);

  const warningsHtml = Array.isArray(comparability.warnings) && comparability.warnings.length
    ? `<div><strong>Warnings:</strong>${renderEvidenceList(comparability.warnings, "")}</div>`
    : "";
  const blockingHtml = Array.isArray(comparability.blockingReasons) && comparability.blockingReasons.length
    ? `<div style="color:#C34444;"><strong>Blocking Reasons:</strong>${renderEvidenceList(comparability.blockingReasons, "")}</div>`
    : "";
  const passedHtml = Array.isArray(comparability.checksPassed) && comparability.checksPassed.length
    ? `<div><strong>Checks Passed:</strong>${renderEvidenceList(comparability.checksPassed, "")}</div>`
    : "";

  el.innerHTML = `
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px;">
      <h4 style="margin:0;">Comparability Check</h4>
      <span class="badge ${badgeClass}">${escapeHtml(comparability.status || "N/A")}</span>
    </div>
    <p class="muted" style="margin-bottom:8px;">
      Baseline Days: ${escapeHtml(formatOptionalNumber(comparability.baselineDurationDays))} &middot;
      Post Days: ${escapeHtml(formatOptionalNumber(comparability.postDurationDays))} &middot;
      Normalized to Daily: ${comparability.normalizedToDaily ? "Yes" : "No"}
    </p>
    ${blockingHtml}
    ${warningsHtml}
    ${passedHtml}`;
}

function renderImpactComparisonTable(impact) {
  const el = document.getElementById("impactComparisonSection");
  if (!el) return;

  const metrics = Array.isArray(impact?.metrics) ? impact.metrics : [];
  if (!impact || metrics.length === 0) {
    el.innerHTML = `
      <h4>D. Before / After Metric Comparison</h4>
      <p class="muted">No before/after comparison available yet. Upload a post-intervention CSV and run Measure Before/After Impact.</p>`;
    return;
  }

  const rowsHtml = metrics.map((m) => {
    const baseStr = m.available ? formatMetricValue(m.baselineValue, m.unit) : "N/A";
    const postStr = m.available ? formatMetricValue(m.postValue, m.unit) : "N/A";
    const absStr = m.available ? formatMetricValue(m.absoluteDiff, m.unit, true) : "N/A";
    let changeStr = "N/A";
    if (m.available) {
      if (!isMissingNumber(m.percentagePointDiff)) {
        const pp = Number(m.percentagePointDiff);
        changeStr = `${pp > 0 ? "+" : ""}${pp.toFixed(2)} pp`;
      } else if (!isMissingNumber(m.pctDiff)) {
        const pct = Number(m.pctDiff);
        changeStr = `${pct > 0 ? "+" : ""}${pct.toFixed(2)}%`;
      }
    }
    const dir = m.direction || (m.available ? "UNCHANGED" : "UNAVAILABLE");
    const note = m.explanation || (m.available ? "Measured" : "Metric unavailable");

    return `
      <tr>
        <td><strong>${escapeHtml(m.label || m.metricKey || "Metric")}</strong></td>
        <td>${escapeHtml(baseStr)}</td>
        <td>${escapeHtml(postStr)}</td>
        <td>${escapeHtml(absStr)}</td>
        <td>${escapeHtml(changeStr)}</td>
        <td><span class="badge ${directionBadgeClass(dir)}">${escapeHtml(dir)}</span></td>
        <td>${escapeHtml(note)}</td>
      </tr>`;
  }).join("");

  el.innerHTML = `
    <h4>D. Before / After Metric Comparison</h4>
    <div class="table-wrap" style="margin-top:8px;">
      <table>
        <thead>
          <tr>
            <th>Metric</th>
            <th>Baseline</th>
            <th>Post-Intervention</th>
            <th>Absolute Diff</th>
            <th>% / pp Change</th>
            <th>Direction</th>
            <th>Availability / Explanation</th>
          </tr>
        </thead>
        <tbody>${rowsHtml}</tbody>
      </table>
    </div>`;
}

function renderImpactInterpretation(interpretation) {
  const el = document.getElementById("impactInterpretationSection");
  if (!el) return;

  if (!interpretation) {
    el.innerHTML = `
      <h4>E. Honest Impact Interpretation</h4>
      <p class="muted">No impact interpretation available yet.</p>`;
    return;
  }

  const reliability = interpretation.comparisonReliability || "N/A";
  el.innerHTML = `
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px;">
      <h4 style="margin:0;">E. Honest Impact Interpretation</h4>
      <span class="badge badge-neutral">Reliability: ${escapeHtml(reliability)}</span>
    </div>
    <p style="margin:0 0 8px;font-size:13.5px;font-weight:600;">${escapeHtml(interpretation.overallHeadline || "No headline available.")}</p>
    <div class="impact-interpretation-grid">
      <div class="impact-interpretation-box">
        <strong>Improvements</strong>
        ${renderEvidenceList(interpretation.improvements, "None observed")}
      </div>
      <div class="impact-interpretation-box">
        <strong>Deteriorations</strong>
        ${renderEvidenceList(interpretation.deteriorations, "None observed")}
      </div>
      <div class="impact-interpretation-box">
        <strong>Unchanged Metrics</strong>
        ${renderEvidenceList(interpretation.unchangedMetrics, "None")}
      </div>
      <div class="impact-interpretation-box">
        <strong>Missing / Unavailable Metrics</strong>
        ${renderEvidenceList(interpretation.missingMetrics, "None")}
      </div>
    </div>
    <div class="reliability-note" style="margin-top:10px;">
      <strong>Limitations &amp; Non-Causal Caveats:</strong>
      ${renderEvidenceList(interpretation.limitations, "No additional limitations reported.")}
    </div>`;
}

function renderImpactForecastVsActual(forecastVsActual) {
  const el = document.getElementById("impactForecastSection");
  if (!el) return;

  if (!forecastVsActual) {
    el.innerHTML = `
      <h4>F. Forecast vs Actual</h4>
      <p class="muted">No forecast-vs-actual comparison available yet.</p>`;
    return;
  }

  const rangeStr = (!isMissingNumber(forecastVsActual.forecastLowerInr) || !isMissingNumber(forecastVsActual.forecastUpperInr))
    ? `${formatOptionalCurrency(forecastVsActual.forecastLowerInr, 2)} – ${formatOptionalCurrency(forecastVsActual.forecastUpperInr, 2)}`
    : "N/A";
  const errPctStr = isMissingNumber(forecastVsActual.forecastErrorPct)
    ? ""
    : ` (${Number(forecastVsActual.forecastErrorPct) > 0 ? "+" : ""}${Number(forecastVsActual.forecastErrorPct).toFixed(2)}%)`;

  el.innerHTML = `
    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:8px;">
      <h4 style="margin:0;">F. Forecast vs Actual</h4>
      <span class="badge ${forecastVsActual.comparable ? "badge-success" : "badge-pending"}">${forecastVsActual.comparable ? "COMPARABLE" : "NOT COMPARABLE"}</span>
    </div>
    <div class="impact-kv-grid">
      <div class="impact-kv"><small>Original Forecast</small><strong>${escapeHtml(formatOptionalCurrency(forecastVsActual.originalForecastInr, 2))}</strong></div>
      <div class="impact-kv"><small>Uncertainty Range</small><strong>${escapeHtml(rangeStr)}</strong></div>
      <div class="impact-kv"><small>Follow-up volume (uploaded period)</small><strong>${escapeHtml(formatOptionalCurrency(forecastVsActual.observedPostResultInr, 2))}</strong></div>
      <div class="impact-kv"><small>30-day equivalent minus forecast</small><strong>${escapeHtml(formatOptionalCurrency(forecastVsActual.forecastErrorInr, 2))}${escapeHtml(errPctStr)}</strong></div>
      <div class="impact-kv"><small>Baseline-to-Post Change</small><strong>${escapeHtml(formatOptionalCurrency(forecastVsActual.baselineToPostChangeInr, 2))}</strong></div>
      <div class="impact-kv"><small>Model Version</small><strong>${escapeHtml(forecastVsActual.modelVersion || "N/A")}</strong></div>
      <div class="impact-kv"><small>Horizon</small><strong>${isMissingNumber(forecastVsActual.forecastHorizonDays) ? "N/A" : `${forecastVsActual.forecastHorizonDays} days`}</strong></div>
      <div class="impact-kv"><small>Prediction Timestamp</small><strong>${escapeHtml(formatOptionalDateTime(forecastVsActual.predictionTimestamp))}</strong></div>
    </div>
    ${forecastVsActual.explanation ? `<p style="margin:10px 0 4px;font-size:12.5px;">${escapeHtml(forecastVsActual.explanation)}</p>` : ""}
    ${forecastVsActual.uncertaintyNote ? `<p class="muted" style="margin:0;font-size:12px;">${escapeHtml(forecastVsActual.uncertaintyNote)}</p>` : ""}`;
}

function renderImpactHistory(history) {
  const el = document.getElementById("impactHistorySection");
  if (!el) return;

  const list = Array.isArray(history) ? history : [];
  if (list.length === 0) {
    el.innerHTML = `
      <h4>Impact Measurement History</h4>
      <p class="muted">No prior impact measurements recorded yet.</p>`;
    return;
  }

  el.innerHTML = `
    <h4>Impact Measurement History (${list.length})</h4>
    <ul class="timeline-list">
      ${list.map((item) => `
        <li class="timeline-item">
          <div>
            <strong>Recommendation #${escapeHtml(item.recommendationId ?? "N/A")} &middot; ${escapeHtml(item.interpretation?.overallHeadline || "Impact measurement recorded")}</strong>
            <span class="channel-sub">Measured: ${escapeHtml(formatOptionalDateTime(item.measuredAt))} &middot; Version: ${escapeHtml(item.calculationVersion || "N/A")}</span>
          </div>
          <span class="badge badge-neutral">${escapeHtml(item.interpretation?.comparisonReliability || item.comparability?.status || "RECORDED")}</span>
        </li>`).join("")}
    </ul>`;
}

function renderImpactMeasurementCard(rec, baseline, impact, history) {
  const card = document.getElementById("copilotImpactCard");
  const badge = document.getElementById("impactStatusBadge");
  if (!card) return;

  if (!rec) {
    card.classList.add("hidden");
    return;
  }

  card.classList.remove("hidden");
  const effectiveBaseline = baseline || impact?.baseline || null;
  if (badge) {
    if (impact?.comparability?.status) {
      badge.textContent = impact.comparability.status;
      badge.className = `badge ${comparisonBadge(impact.comparability.status)}`;
    } else if (effectiveBaseline?.available) {
      badge.textContent = "BASELINE CAPTURED";
      badge.className = "badge badge-neutral";
    } else {
      badge.textContent = "PENDING";
      badge.className = "badge badge-neutral";
    }
  }

  renderImpactBaseline(effectiveBaseline);
  renderImpactIntervention(rec, impact?.intervention || null);
  const upload = state.copilot.postUploadResult;
  renderImpactUploadSection(rec, upload?.recommendationId === rec.id ? upload : null);
  renderImpactComparability(impact?.comparability || null);
  renderImpactComparisonTable(impact);
  renderImpactInterpretation(impact?.interpretation || null);
  renderImpactForecastVsActual(impact?.forecastVsActual || null);
  renderImpactHistory(history);
}

async function handlePostInterventionUpload(recId) {
  const targetRecId = recId || state.copilot.latest?.id;
  const fileInput = document.getElementById("postCsvFileInput");
  const statusEl = document.getElementById("postCsvStatusMsg");
  const errorListEl = document.getElementById("postCsvErrorList");

  if (errorListEl) {
    errorListEl.classList.add("hidden");
    errorListEl.innerHTML = "";
  }
  if (!targetRecId) {
    if (statusEl) statusEl.textContent = "No active recommendation selected.";
    return;
  }
  if (!fileInput?.files || fileInput.files.length === 0) {
    if (statusEl) statusEl.textContent = "Please choose a post-intervention .csv file first.";
    return;
  }

  const formData = new FormData();
  formData.append("file", fileInput.files[0]);
  if (statusEl) statusEl.textContent = "Uploading post-intervention CSV...";

  try {
    const result = await apiRequest(`/copilot/recommendations/${targetRecId}/impact/upload`, {
      method: "POST",
      body: formData,
    });
    state.copilot.postUploadResult = result;
    if (statusEl) statusEl.textContent = result.message || "Post-intervention CSV uploaded.";
    if (errorListEl && result.rejectedCount > 0 && Array.isArray(result.rowErrors) && result.rowErrors.length) {
      errorListEl.classList.remove("hidden");
      errorListEl.innerHTML = `<strong>Rejected ${result.rejectedCount} row(s):</strong><ul style="margin:4px 0 0;padding-left:18px;">`
        + result.rowErrors.map((err) => `<li>${escapeHtml(err)}</li>`).join("")
        + `</ul>`;
    }
    state.copilot.impact = null;
    renderImpactMeasurementCard(state.copilot.latest, state.copilot.baseline, null, state.copilot.impactHistory);
    fileInput.value = "";
  } catch (err) {
    if (statusEl) statusEl.textContent = `Post-intervention upload failed: ${err.message}`;
  }
}

async function handleMeasureImpact(recId) {
  const targetRecId = recId || state.copilot.latest?.id;
  const statusEl = document.getElementById("postCsvStatusMsg");
  if (!targetRecId) {
    if (statusEl) statusEl.textContent = "No active recommendation selected.";
    return;
  }
  if (statusEl) statusEl.textContent = "Measuring before/after impact...";
  try {
    const upload = state.copilot.postUploadResult;
    const query = upload?.recommendationId === targetRecId && upload.batchId
      ? `?batchId=${encodeURIComponent(upload.batchId)}` : "";
    const impact = await apiRequest(`/copilot/recommendations/${targetRecId}/impact/measure${query}`, {
      method: "POST",
    });
    state.copilot.impact = impact;
    if (impact?.baseline) {
      state.copilot.baseline = impact.baseline;
    }
    try {
      const history = await apiRequestOptional("/copilot/impact/history");
      if (Array.isArray(history)) {
        state.copilot.impactHistory = history;
      }
    } catch {
      // Keep existing history if refresh fails
    }
    if (statusEl) statusEl.textContent = comparisonMessage(impact?.comparability);
    renderImpactMeasurementCard(
      state.copilot.latest,
      state.copilot.baseline,
      state.copilot.impact,
      state.copilot.impactHistory
    );
  } catch (err) {
    if (statusEl) statusEl.textContent = `Impact measurement failed: ${err.message}`;
  }
}

async function handleGrantConsent() {
  const statusEl = document.getElementById("consentStatusMsg");
  const analysis = Boolean(document.getElementById("consentAnalysis")?.checked);
  const aiAnon = Boolean(document.getElementById("consentAiAnon")?.checked);
  const actions = Boolean(document.getElementById("consentActions")?.checked);

  if (!analysis || !aiAnon || !actions) {
    statusEl.textContent = "Please accept all three DPDP consent items to proceed.";
    return;
  }

  statusEl.textContent = "Recording DPDP consent...";
  try {
    await apiRequest("/consent", {
      method: "POST",
      body: JSON.stringify({
        transactionAnalysisAllowed: analysis,
        anonymizedAiProcessingAllowed: aiAnon,
        actionRecommendationsAllowed: actions,
      }),
    });
    statusEl.textContent = "";
    await loadCopilotJourney();
  } catch (err) {
    statusEl.textContent = err.message;
  }
}

async function handleWithdrawConsent() {
  const statusEl = document.getElementById("consentStatusMsg");
  try {
    const res = await apiRequest("/consent", { method: "DELETE" });
    statusEl.textContent = res.message || "Consent withdrawn & data erased.";
    await loadDashboard();
  } catch (err) {
    statusEl.textContent = err.message;
  }
}

async function handleRunCopilot() {
  const statusEl = document.getElementById("copilotStatusMsg");
  const runBtn = document.getElementById("runCopilotBtn");
  if (runBtn) runBtn.disabled = true;
  statusEl.textContent = "Analyzing your transaction data...";
  try {
    await apiRequest("/copilot/analyze", { method: "POST", timeoutMs: 35000 });
    await loadCopilotJourney();
    activateView("insights");
    if (!statusEl.textContent) {
      statusEl.textContent = "Analysis complete.";
    }
  } catch (err) {
    statusEl.textContent = `AI Copilot halted: ${err.message}`;
  } finally {
    if (runBtn) runBtn.disabled = false;
  }
}

async function handleCopilotDecision(recId, action) {
  const statusEl = document.getElementById("copilotStatusMsg");
  statusEl.textContent = action === "approve"
    ? "Recording approval..."
    : (action === "activate" ? "Simulating activation..." : (action === "complete" ? "Completing lifecycle..." : "Recording decision..."));
  try {
    await apiRequest(`/copilot/recommendations/${recId}/${action}`, { method: "POST" });
    statusEl.textContent = "";
    await loadCopilotJourney();
  } catch (err) {
    statusEl.textContent = `Decision failed: ${err.message}`;
  }
}

async function handleCsvUpload() {
  const fileInput = document.getElementById("csvFileInput");
  const statusEl = document.getElementById("csvStatusMsg");
  const errorListEl = document.getElementById("csvErrorList");
  if (errorListEl) {
    errorListEl.classList.add("hidden");
    errorListEl.innerHTML = "";
  }
  if (!fileInput.files || fileInput.files.length === 0) {
    statusEl.textContent = "Please choose a .csv or .pdf statement first.";
    return;
  }

  const formData = new FormData();
  formData.append("file", fileInput.files[0]);
  statusEl.textContent = "Uploading and validating transactions...";

  try {
    const result = await apiRequest("/transactions/import", {
      method: "POST",
      body: formData,
    });
    state.copilot.lastImportResult = result;
    renderValidationCard(result, state.copilot.status || null);
    const sourceTag = result.normalizedSource ? ` [${result.normalizedSource}]` : "";
    statusEl.textContent = `${result.message}${sourceTag}`;
    if (errorListEl && result.rejectedCount > 0 && Array.isArray(result.rowErrors) && result.rowErrors.length) {
      errorListEl.classList.remove("hidden");
      errorListEl.innerHTML = `<strong>Skipped ${result.rejectedCount} invalid row(s):</strong><ul style="margin:4px 0 0;padding-left:18px;">`
        + result.rowErrors.map((err) => `<li>${escapeHtml(err)}</li>`).join("")
        + `</ul>`;
    }
    fileInput.value = "";
    const fileLabel = document.getElementById("csvFileLabel");
    if (fileLabel) {
      fileLabel.textContent = "No file selected · .csv or .pdf (up to 2,000 rows, max 10 MB)";
    }
    await loadDashboard();
  } catch (err) {
    statusEl.textContent = `Upload failed: ${err.message}`;
  }
}

async function loadDashboard() {
  try {
    const [dashboard, insights, periodMetrics, smartAnalytics, reconciliation] = await Promise.all([
      apiRequest("/dashboard"),
      apiRequest("/insights"),
      apiRequest(`/analytics/period?granularity=${encodeURIComponent(state.granularity)}`),
      apiRequest("/analytics/smart"),
      apiRequest("/reconciliation"),
    ]);
    latestWorkspaceSnapshot = { dashboard, insights, reconciliation };

    document.getElementById("totalValue").textContent = formatCurrency(dashboard.totalTransactionValue);
    document.getElementById("totalCount").textContent = dashboard.totalTransactions;
    document.getElementById("successRate").textContent = dashboard.successfulTransactions || dashboard.failedTransactions
      ? `${dashboard.successRate}%` : "N/A";
    document.getElementById("failedCount").textContent = dashboard.failedTransactions;

    const emptyBanner = document.getElementById("emptyWorkspaceBanner");
    if (emptyBanner) {
      emptyBanner.classList.toggle("hidden", Number(dashboard.totalTransactions || 0) > 0);
    }

    const aiDatasetBadge = document.getElementById("aiDatasetBadge");
    if (aiDatasetBadge) {
      const count = Number(dashboard.totalTransactions || 0);
      aiDatasetBadge.textContent = `${count} txns loaded`;
      aiDatasetBadge.className = count > 0 ? "badge badge-success" : "badge badge-neutral";
    }

    document.getElementById("topMethod").textContent = `Leading method: ${insights.topPaymentMethod}`;
    document.getElementById("insightText").textContent = insights.message;

    renderSalesChart(periodMetrics);
    renderPaymentMixChart(insights.paymentMethodTotals);
    renderSmartAnalytics(smartAnalytics);
    renderReconciliation(reconciliation);
  } catch (err) {
    const summaryEl = document.getElementById("aiSummaryAnswer");
    if (summaryEl) {
      summaryEl.textContent = `Could not load backend data: ${err.message}`;
    }
  }
  await Promise.allSettled([
    loadCopilotJourney(),
    loadTransactions(),
    loadAiSummary(),
  ]);
}

const VIEW_META = {
  copilot: { eyebrow: "MERCHANT JOURNEY", title: "Start analysis" },
  insights: { eyebrow: "MERCHANT JOURNEY", title: "Review insights" },
  decision: { eyebrow: "MERCHANT JOURNEY", title: "Decide & track" },
  tools: { eyebrow: "OPTIONAL TOOLS", title: "Payment tools" },
  overview: { eyebrow: "MERCHANT WORKSPACE", title: "Overview" },
  analytics: { eyebrow: "INTELLIGENCE", title: "Analytics & Reconciliation" },
  transactions: { eyebrow: "EXPLORER", title: "Transactions" },
  "ai-studio": { eyebrow: "FINANCIAL INSIGHTS", title: "Transaction Chat" },
  "growth-desk": { eyebrow: "PAYTM GROWTH DESK", title: "Merchant Opportunity & Engagement Desk" },
};

function activateView(viewName) {
  const targetView = VIEW_META[viewName] ? viewName : "overview";
  document.querySelectorAll(".view-section").forEach((sec) => {
    sec.classList.toggle("active-view", sec.dataset.view === targetView);
  });
  document.querySelectorAll("#sidebarNav a[data-view-target]").forEach((link) => {
    link.classList.toggle("active", link.dataset.viewTarget === targetView);
  });

  const meta = VIEW_META[targetView];
  const eyebrowEl = document.getElementById("pageViewEyebrow");
  const titleEl = document.getElementById("pageViewTitle");
  if (eyebrowEl) eyebrowEl.textContent = meta.eyebrow;
  if (titleEl) titleEl.textContent = meta.title;

  if (window.location.hash !== `#${targetView}`) {
    history.replaceState(null, "", `#${targetView}`);
  }
  if (targetView === "overview") {
    salesChart?.resize();
    mixChart?.resize();
  }
  if (targetView === "growth-desk" && state.session?.token) {
    loadGrowthDesk();
  }
  closeMobileNav();
  window.scrollTo?.(0, 0);
}

function setMobileNavOpen(open) {
  const sidebar = document.querySelector?.(".sidebar");
  const backdrop = document.getElementById("sidebarBackdrop");
  const toggle = document.getElementById("mobileNavToggle");
  if (!sidebar) return;
  sidebar.classList.toggle("is-open", open);
  backdrop?.classList.toggle("hidden", !open);
  toggle?.setAttribute?.("aria-expanded", open ? "true" : "false");
}

function closeMobileNav() {
  setMobileNavOpen(false);
}

function escapeRegex(str) {
  return String(str).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function highlightTermsHtml(rawText, terms) {
  let html = escapeHtml(rawText || "");
  const cleanTerms = [...new Set((terms || []).map((t) => String(t || "").trim()).filter((t) => t.length >= 2))]
    .sort((a, b) => b.length - a.length);
  if (cleanTerms.length === 0) {
    return html;
  }
  const pattern = new RegExp(`(${cleanTerms.map((t) => escapeRegex(escapeHtml(t))).join("|")})`, "gi");
  return html.replace(pattern, '<mark class="ai-mark">$1</mark>');
}

function exportChatTableCsv(tableId) {
  const table = renderedTablesRegistry.get(String(tableId));
  if (!table || !Array.isArray(table.columns) || !Array.isArray(table.rows)) return;
  const csvEscape = (v) => `"${String(v ?? "").replace(/"/g, '""')}"`;
  const lines = [
    table.columns.map(csvEscape).join(","),
    ...table.rows.map((r) => r.map(csvEscape).join(",")),
  ];
  const blob = new Blob([lines.join("\n")], { type: "text/csv;charset=utf-8;" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  const slug = String(table.title || "transactions")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-|-$/g, "");
  a.href = url;
  a.download = `${slug || "export"}.csv`;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

function renderAssistantTableHtml(table, highlights) {
  if (!table || !Array.isArray(table.columns) || !Array.isArray(table.rows) || table.rows.length === 0) {
    return "";
  }
  const tableId = ++tableCounter;
  renderedTablesRegistry.set(String(tableId), table);

  const headHtml = table.columns.map((c) => `<th>${escapeHtml(c)}</th>`).join("");
  const rowsHtml = table.rows
    .map((row) => {
      const cells = row
        .map((cell) => `<td>${highlightTermsHtml(cell, highlights)}</td>`)
        .join("");
      return `<tr>${cells}</tr>`;
    })
    .join("");

  return `
    <div class="ai-table-wrap">
      <div class="ai-table-head">
        <span class="ai-table-title">${escapeHtml(table.title || "Breakdown")}</span>
        <button type="button" class="ai-export-csv-btn" data-table-id="${tableId}">Export CSV</button>
      </div>
      <div class="scroll">
        <table class="ai-data-table">
          <thead><tr>${headHtml}</tr></thead>
          <tbody>${rowsHtml}</tbody>
        </table>
      </div>
    </div>`;
}

function wireTableAndCopyButtons(containerEl, answerText) {
  containerEl.querySelectorAll(".ai-export-csv-btn").forEach((btn) => {
    btn.addEventListener("click", () => exportChatTableCsv(btn.dataset.tableId));
  });
  const copyBtn = containerEl.querySelector(".ai-copy-btn");
  if (copyBtn && answerText) {
    copyBtn.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(answerText);
        copyBtn.textContent = "Copied";
        setTimeout(() => { copyBtn.textContent = "Copy"; }, 1200);
      } catch {
        // Clipboard permission unavailable
      }
    });
  }
}

async function loadAiSummary() {
  const answerEl = document.getElementById("aiSummaryAnswer");
  const factsEl = document.getElementById("aiSummaryFacts");
  const tableWrap = document.getElementById("aiSummaryTableWrap");
  if (!answerEl) return;

  try {
    const summary = await apiRequest("/assistant/summary");
    answerEl.innerHTML = highlightTermsHtml(summary.answer, summary.highlights);
    factsEl.innerHTML = (summary.verifiedFacts || [])
      .map((fact) => `<span class="fact-pill">${escapeHtml(fact)}</span>`)
      .join("");
    tableWrap.innerHTML = renderAssistantTableHtml(summary.table, summary.highlights);
    wireTableAndCopyButtons(tableWrap, summary.answer);
  } catch (err) {
    answerEl.textContent = `Could not load summary: ${err.message}`;
  }
}

async function handleAssistantSubmit(event) {
  event.preventDefault();
  const threadEl = document.getElementById("aiChatThread");
  const modeEl = document.getElementById("assistantMode");
  const inputEl = document.getElementById("question");
  const question = inputEl.value.trim();
  if (!question) return;

  document.getElementById("aiEmptyState")?.remove();
  inputEl.value = "";
  const userBubble = document.createElement("div");
  userBubble.className = "ai-msg-user";
  userBubble.textContent = question;
  threadEl.appendChild(userBubble);

  const botBubble = document.createElement("div");
  botBubble.className = "ai-msg-bot";
  botBubble.innerHTML = `
    <div class="ai-msg-meta"><strong>Assistant</strong><span>Searching...</span></div>
    <div class="typing-dots"><span></span><span></span><span></span></div>`;
  threadEl.appendChild(botBubble);
  threadEl.scrollTop = threadEl.scrollHeight;

  try {
    const lang = localStorage.getItem("pmi_lang") || "en";
    const result = await apiRequest("/assistant", {
      method: "POST",
      body: JSON.stringify({ question, history: aiChatHistory.slice(-6), lang }),
    });
    aiChatHistory.push(
      { role: "user", content: question },
      { role: "assistant", content: result.answer || "" }
    );
    if (aiChatHistory.length > 10) {
      aiChatHistory = aiChatHistory.slice(-10);
    }
    const modeLabel = result.mode === "LLM_GROUNDED" ? "LLM + Workspace Data" : "Live Workspace";
    modeEl.textContent = modeLabel;
    modeEl.className =
      result.mode === "LLM_GROUNDED" ? "badge badge-success" : "badge badge-neutral";

    const factsHtml = (result.verifiedFacts || [])
      .map((fact) => `<span class="fact-pill">${escapeHtml(fact)}</span>`)
      .join("");
    const tableHtml = renderAssistantTableHtml(result.table, result.highlights);

    botBubble.innerHTML = `
      <div class="ai-msg-meta">
        <strong>Assistant</strong>
        <div class="ai-msg-actions">
          <span>${escapeHtml(modeLabel)}</span>
          <button type="button" class="ai-copy-btn">Copy</button>
        </div>
      </div>
      <div class="ai-msg-text">${highlightTermsHtml(result.answer, result.highlights)}</div>
      <div class="facts-strip">${factsHtml}</div>
      ${tableHtml}`;

    wireTableAndCopyButtons(botBubble, result.answer);
    threadEl.scrollTop = threadEl.scrollHeight;
    inputEl.focus();
  } catch (err) {
    modeEl.textContent = "ERROR";
    modeEl.className = "badge badge-failed";
    botBubble.innerHTML = `
      <div class="ai-msg-meta"><strong>Assistant</strong><span>ERROR</span></div>
      <div class="ai-msg-text">Could not answer right now: ${escapeHtml(err.message)}</div>`;
  }
}

function resetAllFilters() {
  document.getElementById("searchInput").value = "";
  document.getElementById("statusFilter").value = "";
  document.getElementById("methodFilter").value = "";
  document.getElementById("fromDate").value = "";
  document.getElementById("toDate").value = "";
  state.page = 0;
  loadTransactions();
}

document.getElementById("logoutBtn").addEventListener("click", handleLogout);

document.getElementById("refresh").addEventListener("click", loadDashboard);
document.getElementById("refreshAiSummaryBtn").addEventListener("click", loadAiSummary);
document.getElementById("clearAiChatBtn").addEventListener("click", () => {
  aiChatHistory = [];
  document.getElementById("aiChatThread").innerHTML = `
    <div id="aiEmptyState" class="ai-empty-state">
      <div class="ai-empty-icon">&#10024;</div>
      <strong>Ask anything about your transactions</strong>
      <span>Type below to explore cash flow, categories, counterparties, or date ranges.</span>
    </div>`;
  document.getElementById("question")?.focus();
});

document.querySelectorAll("[data-view-target]").forEach((el) => {
  el.addEventListener("click", (e) => {
    e.preventDefault();
    activateView(el.dataset.viewTarget);
  });
});

window.addEventListener("hashchange", () => {
  const hash = window.location.hash.replace(/^#/, "");
  if (VIEW_META[hash]) {
    activateView(hash);
  }
});

const initialHash = window.location.hash.replace(/^#/, "");
activateView(VIEW_META[initialHash] ? initialHash : "copilot");

document.getElementById("grantConsentBtn")?.addEventListener("click", handleGrantConsent);
document.getElementById("withdrawConsentBtn")?.addEventListener("click", handleWithdrawConsent);
document.getElementById("runCopilotBtn")?.addEventListener("click", handleRunCopilot);
document.getElementById("uploadCsvBtn")?.addEventListener("click", handleCsvUpload);
document.getElementById("uploadPostCsvBtn")?.addEventListener("click", () => handlePostInterventionUpload());
document.getElementById("measureImpactBtn")?.addEventListener("click", () => handleMeasureImpact());

const csvInputEl = document.getElementById("csvFileInput");
const csvDropzoneEl = document.getElementById("csvDropzone");
const csvFileLabelEl = document.getElementById("csvFileLabel");

function updateSelectedCsvLabel(file) {
  if (!csvFileLabelEl) return;
  if (!file) {
    csvFileLabelEl.textContent = "No file selected · .csv or .pdf (up to 2,000 rows, max 10 MB)";
    return;
  }
  const kb = Math.max(1, Math.round(file.size / 1024));
  csvFileLabelEl.textContent = `Selected: ${file.name} (${kb} KB)`;
}

csvInputEl.addEventListener("change", () => {
  updateSelectedCsvLabel(csvInputEl.files?.[0]);
});

if (csvDropzoneEl) {
  csvDropzoneEl.addEventListener("dragover", (e) => {
    e.preventDefault();
    csvDropzoneEl.classList.add("drag-over");
  });
  csvDropzoneEl.addEventListener("dragleave", () => {
    csvDropzoneEl.classList.remove("drag-over");
  });
  csvDropzoneEl.addEventListener("drop", (e) => {
    e.preventDefault();
    csvDropzoneEl.classList.remove("drag-over");
    const file = e.dataTransfer?.files?.[0];
    if (file) {
      const dt = new DataTransfer();
      dt.items.add(file);
      csvInputEl.files = dt.files;
      updateSelectedCsvLabel(file);
    }
  });
}
document.getElementById("reconFilter").addEventListener("change", renderReconciliationExceptions);

document.querySelectorAll(".seg-btn").forEach((btn) => {
  btn.addEventListener("click", async () => {
    document.querySelectorAll(".seg-btn").forEach((b) => b.classList.remove("active"));
    btn.classList.add("active");
    state.granularity = btn.dataset.granularity;
    await loadPeriodChart();
  });
});

document.getElementById("searchInput").addEventListener("input", () => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    state.page = 0;
    loadTransactions();
  }, 250);
});

["statusFilter", "methodFilter", "fromDate", "toDate"].forEach((id) => {
  document.getElementById(id).addEventListener("change", () => {
    state.page = 0;
    loadTransactions();
  });
});

document.getElementById("resetFilters").addEventListener("click", resetAllFilters);

document.getElementById("prevPage").addEventListener("click", () => {
  if (state.page > 0) {
    state.page -= 1;
    loadTransactions();
  }
});

document.getElementById("nextPage").addEventListener("click", () => {
  if (state.page + 1 < state.totalPages) {
    state.page += 1;
    loadTransactions();
  }
});

document.getElementById("askForm").addEventListener("submit", handleAssistantSubmit);
document.getElementById("mobileNavToggle")?.addEventListener("click", () => {
  const sidebar = document.querySelector?.(".sidebar");
  setMobileNavOpen(!sidebar?.classList.contains("is-open"));
});
document.getElementById("sidebarBackdrop")?.addEventListener("click", closeMobileNav);
window.addEventListener("keydown", (e) => {
  if (e.key === "Escape") closeMobileNav();
});
document.getElementById("demoLoginBtn")?.addEventListener("click", handleDemoLogin);
document.getElementById("loadDemoScenarioBtn")?.addEventListener("click", handleLoadDemoScenario);
document.getElementById("downloadPostDemoCsvBtn")?.addEventListener("click", handleDownloadDemoPostCsv);
document.getElementById("exportReportBtn")?.addEventListener("click", handleExportPdfReport);
document.getElementById("demoScenarioSelect")?.addEventListener("change", updateDemoPostCsvButton);

function renderDemoScenarioBar(scenarios, consent) {
  const select = document.getElementById("demoScenarioSelect");
  const loadBtn = document.getElementById("loadDemoScenarioBtn");
  const exportBtn = document.getElementById("exportReportBtn");
  if (exportBtn) {
    exportBtn.disabled = !consent?.active;
  }
  if (!select) return;

  const list = Array.isArray(scenarios) ? scenarios : [];
  state.copilot.demoScenarios = list;
  const prevVal = select.value;
  if (list.length > 0 && select.options.length <= 1) {
    select.innerHTML = `<option value="">Select a synthetic merchant scenario...</option>`
      + list.map((s) => `<option value="${escapeHtml(s.key)}">${escapeHtml(s.merchantName)} — ${escapeHtml(s.profileType)}</option>`).join("");
    if (prevVal) select.value = prevVal;
  }
  if (loadBtn) {
    loadBtn.disabled = !consent?.active;
  }
  if (exportBtn) {
    exportBtn.disabled = !consent?.active;
  }
  updateDemoPostCsvButton();
}

function updateDemoPostCsvButton() {
  const select = document.getElementById("demoScenarioSelect");
  const dlBtn = document.getElementById("downloadPostDemoCsvBtn");
  const nameEl = document.getElementById("demoSelectedMerchantName");
  const catEl = document.getElementById("demoScenarioCategory");
  const descEl = document.getElementById("demoScenarioDesc");
  if (!select || !dlBtn) return;
  const chosen = (state.copilot.demoScenarios || []).find((s) => s.key === select.value);
  dlBtn.classList.toggle("hidden", !chosen?.hasPostInterventionCsv);
  if (nameEl) nameEl.textContent = chosen ? chosen.merchantName : "No scenario selected";
  if (catEl) catEl.textContent = chosen ? (chosen.profileType || "Synthetic Profile") : "Synthetic Profile";
  if (descEl) {
    descEl.textContent = chosen?.description
      || "Select a synthetic merchant profile to load reproducible ledger data and test Copilot insights.";
  }
}

function renderMerchantAlerts(alerts) {
  const card = document.getElementById("copilotAlertsCard");
  const badge = document.getElementById("alertsCountBadge");
  const body = document.getElementById("copilotAlertsBody");
  if (!card || !body) return;
  const list = Array.isArray(alerts) ? alerts : [];
  if (list.length === 0) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");
  if (badge) {
    badge.textContent = `${list.length} SIGNAL${list.length === 1 ? "" : "S"}`;
    const hasHigh = list.some((a) => a.severity === "HIGH");
    badge.className = `badge ${hasHigh ? "badge-failed" : "badge-neutral"}`;
  }
  body.innerHTML = `<div class="dq-issue-list">${list.map((a) => `
    <div class="dq-issue-item sev-${escapeHtml(a.severity)}">
      <div>
        <strong>${escapeHtml(a.title)}</strong>
        <div class="muted" style="margin-top:2px;">${escapeHtml(a.evidenceSummary)}</div>
      </div>
      <span class="badge ${a.severity === "HIGH" ? "badge-failed" : (a.severity === "MEDIUM" ? "badge-pending" : "badge-success")}">${escapeHtml(a.severity)}</span>
    </div>`).join("")}</div>`;
}

async function handleDemoLogin() {
  initializeLanguageSelector();
  document.getElementById("mdrSimForm")?.addEventListener("submit", handleMdrSimulation);
  document.getElementById("importRateCardBtn")?.addEventListener("click", handleRateCardImport);
  document.getElementById("gdRefreshBtn")?.addEventListener("click", loadGrowthDesk);
  document.getElementById("gdCategoryFilter")?.addEventListener("change", loadGrowthDesk);
  document.getElementById("gdOppFilter")?.addEventListener("change", loadGrowthDesk);
  clearAuthError();
  try {
    const auth = await apiRequest("/auth/demo", { method: "POST", skipAuthHeader: true });
    saveSession(auth);
    showWorkspace(auth.user);
    applyUserProfile(auth.user);
    await loadDashboard();
  } catch (err) {
    showAuthError(`Demo login failed: ${err.message}`);
  }
}

async function handleLoadDemoScenario() {
  const select = document.getElementById("demoScenarioSelect");
  const statusEl = document.getElementById("demoScenarioStatus");
  const key = select?.value;
  if (!key) {
    if (statusEl) {
      statusEl.className = "muted status-error";
      statusEl.textContent = "Please choose a synthetic merchant scenario first.";
    }
    return;
  }
  if (statusEl) {
    statusEl.className = "muted status-loading";
    statusEl.textContent = "Loading deterministic synthetic ledger...";
  }
  try {
    const res = await apiRequest(`/demo/scenarios/${encodeURIComponent(key)}/load`, { method: "POST" });
    if (state.session?.user) {
      state.session.user.activeMerchantId = res.merchantId;
      state.session.user.merchantName = res.merchantName;
      saveSession(state.session);
      applyUserProfile(state.session.user);
    }
    if (statusEl) {
      statusEl.className = "muted status-success";
      statusEl.textContent = `${res.message} [${res.dataLabel}]`;
    }
    await loadDashboard();
  } catch (err) {
    if (statusEl) {
      statusEl.className = "muted status-error";
      statusEl.textContent = `Could not load scenario: ${err.message}`;
    }
  }
}

async function handleDownloadDemoPostCsv() {
  const key = document.getElementById("demoScenarioSelect")?.value;
  const statusEl = document.getElementById("demoScenarioStatus");
  if (!key) return;
  try {
    const headers = state.session?.token ? { Authorization: `Bearer ${state.session.token}` } : {};
    const resp = await fetch(`${API_BASE}/demo/scenarios/${encodeURIComponent(key)}/post-csv`, { headers });
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `demo-post-${key.toLowerCase()}.csv`;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 60000);
    if (statusEl) statusEl.textContent = "Downloaded paired post-intervention CSV for upload in Step C below.";
  } catch (err) {
    if (statusEl) statusEl.textContent = `Download failed: ${err.message}`;
  }
}

async function handleExportPdfReport() {
  const statusEl = document.getElementById("reportExportStatus");
  const button = document.getElementById("exportReportBtn");
  if (button) button.disabled = true;
  if (statusEl) statusEl.textContent = "Preparing PDF...";
  try {
    const headers = state.session?.token ? { Authorization: `Bearer ${state.session.token}` } : {};
    const resp = await fetch(`${API_BASE}/copilot/report/export`, { headers });
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = "merchant-copilot-report.pdf";
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 60000);
    if (statusEl) statusEl.textContent = "Analysis PDF downloaded.";
  } catch (err) {
    if (statusEl) statusEl.textContent = `Report export failed: ${err.message}`;
  } finally {
    if (button) button.disabled = false;
  }
}

async function initializeApp() {
  initializeLanguageSelector();
  document.getElementById("mdrSimForm")?.addEventListener("submit", handleMdrSimulation);
  document.getElementById("importRateCardBtn")?.addEventListener("click", handleRateCardImport);
  document.getElementById("gdRefreshBtn")?.addEventListener("click", loadGrowthDesk);
  document.getElementById("gdCategoryFilter")?.addEventListener("change", loadGrowthDesk);
  document.getElementById("gdOppFilter")?.addEventListener("change", loadGrowthDesk);
  clearAuthError();
  showLoginGate();

  // Render Google Sign-In immediately if Client ID is known locally/from config.js
  // so the login screen never appears blank while a sleeping backend wakes up.
  const preconfiguredClientId = window.APP_CONFIG?.GOOGLE_CLIENT_ID || "";
  if (preconfiguredClientId) {
    document.getElementById("googleSetupHint").classList.add("hidden");
    renderGoogleSignInButton(preconfiguredClientId);
  }

  const stored = loadStoredSession();
  if (stored?.token && stored?.user) {
    state.session = stored;
    showWorkspace(stored.user);
    setWarmupStatus("Verifying session...", false);
    try {
      const profile = await apiRequest("/auth/me", { retries: 1 });
      saveSession({ token: stored.token, user: profile });
      applyUserProfile(profile);
      await loadDashboard();
      return;
    } catch {
      clearSession();
      showLoginGate();
    }
  }

  setWarmupStatus("Waking up backend server (free tier may take ~45–60s)...");
  try {
    const config = await apiRequest("/auth/config", {
      skipAuthHeader: true,
      retries: 1,
      timeoutMs: 45000,
    });
    state.authConfig = config;
    setWarmupStatus("Backend server connected", true);

    const clientId = config.googleClientId || preconfiguredClientId;
    const setupHint = document.getElementById("googleSetupHint");

    if (config.googleEnabled && clientId) {
      setupHint.classList.add("hidden");
      renderGoogleSignInButton(clientId);
    } else if (!preconfiguredClientId) {
      setupHint.classList.remove("hidden");
    }
    const demoBtn = document.getElementById("demoLoginBtn");
    if (demoBtn) {
      demoBtn.classList.toggle("hidden", !config.demoLoginEnabled);
    }
  } catch (err) {
    setWarmupStatus("Backend server unreachable — click Retry or wait a moment.");
    showAuthError(
      `Could not reach backend server yet (${err.message}). If Render was sleeping, wait 20s and refresh the page.`
    );
  }
}

function initializeLanguageSelector() {
  const select = document.getElementById("languageSelect");
  const i18n = window.PMI_I18N;
  if (!select || !i18n) return;
  const isSupported = (val) => Boolean(val && (i18n.I18N_DICT[val] || val === "hinglish"));
  const saved = localStorage.getItem("pmi_lang") || "en";
  select.value = isSupported(saved) ? saved : "en";
  i18n.applyTranslations(document, select.value);
  if (!select.dataset.bound) {
    select.dataset.bound = "1";
    select.addEventListener("change", () => {
      const chosen = isSupported(select.value) ? select.value : "en";
      localStorage.setItem("pmi_lang", chosen);
      i18n.applyTranslations(document, chosen);
    });
  }
}

function fmtInrOrNa(val) {
  if (val === null || val === undefined || val === "") return "N/A";
  const num = Number(val);
  return Number.isFinite(num) ? `₹${num.toLocaleString("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}` : "N/A";
}

function fmtBpsOrNa(val) {
  if (val === null || val === undefined || val === "") return "N/A";
  const num = Number(val);
  return Number.isFinite(num) ? `${num.toFixed(2)} bps` : "N/A";
}

function renderCaptureHold(report) {
  const card = document.getElementById("captureHoldCard");
  const body = document.getElementById("captureHoldBody");
  const data = report?.captureHold;
  card.classList.toggle("hidden", !data || !report.totalVolumeCount);
  body.innerHTML = "";
  if (!data || !report.totalVolumeCount) return;
  const share = report.paytmPaymentSharePct;
  document.getElementById("captureHoldShare").textContent = share == null
    ? "Paytm share unavailable" : `Paytm · ${Number(share).toFixed(2)}% of identified successful value`;
  const threshold = formatCurrency(data.thresholdInr);
  const origin = data.synthetic ? "Synthetic data · " : "";
  if (!data.failedCount) {
    body.textContent = `${origin}No failed attempts above ${threshold} recorded in the receipt ledger.`;
    return;
  }

  const group = (bucket, title, theme) => {
    const flows = Object.entries(bucket.flowCounts).map(([key, count]) =>
      `${escapeHtml(key.replaceAll("_", " "))} × ${Number(count)}`).join(" · ");
    const other = bucket.count - bucket.bankTimeouts - bucket.upiLimits;
    const causes = [[bucket.bankTimeouts, "Bank timeouts"], [bucket.upiLimits, "UPI limits"], [other, "Other / unspecified"]]
      .filter(([count]) => count > 0)
      .map(([count, label]) => `<span>${label} <b>${Number(count)}</b></span>`).join("");
    return `<article class="mix-review ${theme}">
      <h4>${title}</h4>
      <strong>${fmtInrOrNa(bucket.amountInr)}</strong>
      <div>${Number(bucket.count)} failed · ${flows}</div>
      <div class="mix-causes">${causes}</div></article>`;
  };
  const decline = report.alerts?.find(a => a.alertKey === "DECLINING_PAYTM_SHARE");
  const trend = report.shareTrend;
  const trendClass = trend?.status === "DECLINING" ? "badge-failed"
    : trend?.status === "IMPROVING" ? "badge-success" : "badge-neutral";
  const trendHtml = !trend ? ""
    : trend.status === "INSUFFICIENT_DATA"
      ? `<p class="muted">Hold signal withheld: ${escapeHtml(trend.evidenceSummary)}</p>`
      : `<div class="copilot-metrics" style="margin-top:10px;">
           <div><small>HOLD SIGNAL · OBSERVED SHARE TREND</small><strong class="badge ${trendClass}">${escapeHtml(trend.status)}</strong></div>
           <div><small>Earlier → Recent</small><strong>${Number(trend.earlierSharePct).toFixed(2)}% → ${Number(trend.recentSharePct).toFixed(2)}%</strong></div>
           <div><small>Change</small><strong>${Number(trend.changePp) >= 0 ? "+" : ""}${Number(trend.changePp).toFixed(2)} pp</strong></div>
         </div>
         <p>${escapeHtml(trend.evidenceSummary)}</p>
         <small>${escapeHtml(trend.disclosure)}</small>`;
  const split = [
    data.capture.count && group(data.capture, "Capture · Other providers", "capture"),
    data.hold.count && group(data.hold, "Hold · Paytm", "hold"),
    data.unclassified.count && group(data.unclassified, "Unknown provider", "unclassified")
  ].filter(Boolean).join("");
  body.innerHTML = `
    <p>${origin}<b>${Number(data.failedCount)} failed attempts</b> above ${threshold} totalling <b>${fmtInrOrNa(data.failedAmountInr)}</b> across all receipt methods.</p>
    <div class="mix-review-grid">${split}</div>
    ${decline ? `<p>${escapeHtml(decline.evidenceSummary)}</p>` : ""}
    ${trendHtml}
    <small>Failed attempts can include retries. They do not establish lost sales, cash switching or recoverable revenue.</small>`;
}

function renderPaymentMixCard(report) {
  renderCaptureHold(report);
  const card = document.getElementById("copilotPaymentMixCard");
  const badge = document.getElementById("paymentMixCoverageBadge");
  const body = document.getElementById("copilotPaymentMixBody");
  if (!card || !body) return;
  if (!report || !report.totalVolumeCount) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");
  const cov = Number(report.providerValueCoveragePct || 0);
  if (badge) {
    badge.textContent = `COVERAGE: ${cov.toFixed(1)}%`;
    badge.className = `badge ${cov >= 50 ? "badge-success" : "badge-pending"}`;
  }
  const paytmShareTxt = report.paytmPaymentSharePct != null
    ? `${Number(report.paytmPaymentSharePct).toFixed(1)}%`
    : "Unavailable";
  const methodsHtml = (report.paymentMethods || []).map((m) => `
    <div class="mix-row">
      <span>${escapeHtml(m.paymentMethod)} (${m.count} txns)</span>
      <strong>${Number(m.valueSharePct).toFixed(1)}% · ${Number(m.successRatePct).toFixed(1)}% OK</strong>
    </div>`).join("") || `<div class="muted">No method breakdown yet.</div>`;
  const providersHtml = (report.providers || []).map((p) => `
    <div class="mix-row">
      <span>${escapeHtml(p.provider)} (${p.count} txns)</span>
      <strong>${Number(p.valueShareOfAllPct).toFixed(1)}% val · ${Number(p.countShareOfAllPct).toFixed(1)}% cnt</strong>
    </div>`).join("") || `<div class="muted">No provider breakdown yet.</div>`;
  const alertsHtml = (report.alerts || []).length > 0
    ? `<div class="dq-issue-list" style="margin-top:10px;">${report.alerts.map((a) => `
        <div class="dq-issue-item sev-${escapeHtml(a.severity)}">
          <div><strong>${escapeHtml(a.title)}</strong><div class="muted">${escapeHtml(a.evidenceSummary)}</div></div>
          <span class="badge ${a.severity === "HIGH" ? "badge-failed" : "badge-pending"}">${escapeHtml(a.severity)}</span>
        </div>`).join("")}</div>`
    : "";

  const flowsHtml = (report.paymentFlows || []).map((fl) => `
    <div class="mix-row">
      <span>${escapeHtml(fl.paymentFlow)} (${fl.count} txns)</span>
      <strong>${Number(fl.valueSharePct).toFixed(1)}% val${fl.successRatePct != null ? ` · ${Number(fl.successRatePct).toFixed(1)}% OK` : ""}</strong>
    </div>`).join("") || `<div class="muted">No explicit payment flow data yet.</div>`;

  body.innerHTML = `
    <div class="copilot-metrics" style="margin-bottom:10px;">
      <div><small>Paytm share of classified value</small><strong>${escapeHtml(paytmShareTxt)}</strong></div>
      <div><small>Other-Provider Share</small><strong>${report.otherProviderSharePct != null ? `${Number(report.otherProviderSharePct).toFixed(1)}%` : "N/A"}</strong></div>
      <div><small>Unknown Provider</small><strong>${Number(report.unknownProviderSharePct || 0).toFixed(1)}%</strong></div>
      <div><small>Avg Ticket Size</small><strong>${fmtInrOrNa(report.avgTicketInr)}</strong></div>
    </div>
    <div class="muted" style="margin-bottom:8px;">${escapeHtml(report.paytmShareExplanation || "")}</div>
    <div class="mix-split-grid">
      <div class="mix-subcard"><h4>By Payment Method</h4>${methodsHtml}</div>
      <div class="mix-subcard"><h4>By Payment Provider</h4>${providersHtml}</div>
      <div class="mix-subcard"><h4>By Payment Flow (QR / POS / Link / PG)</h4>${flowsHtml}</div>
    </div>
    ${alertsHtml}`;
}

function renderOpportunityCard(opp, decision) {
  const card = document.getElementById("copilotOpportunityCard");
  const badge = document.getElementById("opportunityPriorityBadge");
  const body = document.getElementById("copilotOpportunityBody");
  if (!card || !body) return;
  if (!opp || !opp.opportunityClass) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");
  if (badge) {
    badge.textContent = `PRIORITY: ${opp.priorityLevel || "—"}`;
    badge.className = `badge ${opp.priorityLevel === "HIGH" ? "badge-pending" : (opp.priorityLevel === "LOW" ? "badge-success" : "badge-neutral")}`;
  }
  const missingHtml = (opp.missingData || []).length > 0
    ? `<div class="muted" style="margin-top:8px;"><strong>Missing data:</strong> ${escapeHtml(opp.missingData.join("; "))}</div>`
    : "";
  const aiBlock = decision
    ? `<div class="mix-split-grid" style="margin-top:10px;">
         <div class="mix-subcard">
           <h4>AI Decision Engine (Tribuo ${escapeHtml(decision.modelVersion || "2.1.0")})</h4>
           <div class="muted"><strong>Segment:</strong> ${escapeHtml(decision.merchantSegment)} · <strong>Reliability:</strong> ${escapeHtml(friendlyReliabilityLabel(decision.predictionReliability))}</div>
           <div class="muted" style="margin-top:4px;"><strong>Product Fit:</strong> ${escapeHtml(decision.productFit || "—")}</div>
           <div class="muted" style="margin-top:4px;"><strong>Merchant Benefit:</strong> ${escapeHtml(decision.merchantBenefit || "")}</div>
           <div class="muted" style="margin-top:4px;"><strong>Paytm Benefit:</strong> ${escapeHtml(decision.paytmBenefit || "")}</div>
         </div>
         <div class="mix-subcard">
           <h4>AI Decision Trace &amp; Limitations</h4>
           <ul class="muted" style="margin:0;padding-left:16px;font-size:12px;">
             ${(decision.decisionTrace || []).map((t) => `<li>${escapeHtml(t)}</li>`).join("")}
           </ul>
         </div>
       </div>`
    : "";
  body.innerHTML = `
    <div class="opportunity-score-row">
      <span class="opportunity-score-pill">Heuristic Score: ${Number(opp.score || 0)} / 100</span>
      <span class="badge badge-info">${escapeHtml(decision?.selectedOpportunity || opp.opportunityClass)}</span>
      <span class="badge badge-neutral">Reliability: ${escapeHtml(decision?.predictionReliability || opp.reliability || "—")}</span>
    </div>
    <p style="margin:6px 0;"><strong>Why:</strong> ${escapeHtml(opp.scoreReason || "")}</p>
    <p style="margin:6px 0;"><strong>Suggested next action:</strong> ${escapeHtml(decision?.suggestedNextAction || opp.suggestedNextAction || "")}</p>
    ${aiBlock}
    ${missingHtml}
    <div class="muted" style="margin-top:6px;font-size:12px;">Methodology: ${escapeHtml(opp.scoringMethodology || "DETERMINISTIC_HEURISTIC_V1")} (rule-based priority, separate from model reliability).</div>`;
}

async function handleMdrSimulation(e) {
  e.preventDefault();
  const statusEl = document.getElementById("mdrSimStatus");
  const resultEl = document.getElementById("mdrSimResult");
  const numOrNull = (id) => {
    const raw = document.getElementById(id)?.value;
    return raw === "" || raw === undefined ? null : Number(raw);
  };
  const payload = {
    paymentMethod: document.getElementById("mdrPaymentMethod")?.value || "UPI",
    eligibleVolumeInr: numOrNull("mdrEligibleVolume"),
    existingMdrBps: numOrNull("mdrExistingBps"),
    proposedMdrBps: numOrNull("mdrProposedBps"),
    expectedAdditionalPaytmVolumeInr: numOrNull("mdrAdditionalVolume"),
    processingCostBps: numOrNull("mdrProcessingCostBps"),
    merchantIncentiveInr: numOrNull("mdrIncentiveInr"),
    gstRatePct: numOrNull("mdrGstRatePct"),
  };
  if (statusEl) {
    statusEl.className = "muted status-loading";
    statusEl.textContent = "Calculating BigDecimal MDR scenario...";
  }
  try {
    const res = await apiRequest("/copilot/mdr/simulate", {
      method: "POST",
      body: JSON.stringify(payload),
    });
    if (statusEl) {
      statusEl.className = "muted status-success";
      statusEl.textContent = `Simulated (${res.paymentMethod}) · Calc v${res.calculationVersion}`;
    }
    if (resultEl) {
      const disclaimers = (res.assumptionsAndDisclaimers || []).map((d) => `<li>${escapeHtml(d)}</li>`).join("");
      resultEl.innerHTML = `
        <div class="comparison-table-wrap">
          <table class="comparison-table">
            <thead><tr><th>Metric</th><th>Current</th><th>Proposed (Hypothetical)</th></tr></thead>
            <tbody>
              <tr><td>Merchant MDR</td><td>${fmtBpsOrNa(res.existingMdrBps)}</td><td>${fmtBpsOrNa(res.proposedMdrBps)}</td></tr>
              <tr><td>Merchant Fee (ex-GST)</td><td>${fmtInrOrNa(res.merchantCurrentFeeInr)}</td><td>${fmtInrOrNa(res.merchantProposedFeeInr)}</td></tr>
              <tr><td>Merchant Fee (incl. GST)</td><td>${fmtInrOrNa(res.merchantCurrentFeeWithGstInr)}</td><td>${fmtInrOrNa(res.merchantProposedFeeWithGstInr)}</td></tr>
              <tr><td>Merchant Est. Savings</td><td>—</td><td><strong>${fmtInrOrNa(res.merchantEstimatedSavingsInr)}</strong></td></tr>
              <tr><td>Paytm Gross Fee Revenue</td><td>${fmtInrOrNa(res.paytmGrossRevenueCurrentInr)}</td><td>${fmtInrOrNa(res.paytmGrossRevenueProposedInr)}</td></tr>
              <tr><td>Paytm Contribution</td><td>${fmtInrOrNa(res.paytmContributionCurrentInr)}</td><td>${fmtInrOrNa(res.paytmContributionProposedInr)}</td></tr>
              <tr><td>Break-Even Added Volume</td><td>—</td><td>${fmtInrOrNa(res.breakEvenIncrementalVolumeInr)} (${escapeHtml(res.breakEvenStatus || "—")})</td></tr>
            </tbody>
          </table>
        </div>
        ${disclaimers ? `<ul class="muted" style="margin:8px 0 0 18px;font-size:12px;">${disclaimers}</ul>` : ""}`;
    }
  } catch (err) {
    if (statusEl) {
      statusEl.className = "muted status-error";
      statusEl.textContent = `Simulation failed: ${err.message}`;
    }
  }
}

function renderWeeklyReviewCard(weekly) {
  const card = document.getElementById("copilotWeeklyCard");
  const badge = document.getElementById("weeklyFreshnessBadge");
  const body = document.getElementById("copilotWeeklyBody");
  if (!card || !body) return;
  if (!weekly || !weekly.acceptance) {
    card.classList.add("hidden");
    return;
  }
  card.classList.remove("hidden");
  if (badge) {
    badge.textContent = weekly.dataFreshnessLabel || "BATCH REVIEW";
    badge.className = "badge badge-info";
  }
  const acc = weekly.acceptance;
  const mix = weekly.paymentMix || {};
  const next = weekly.recommendedNextAction || {};
  body.innerHTML = `
    <div class="copilot-metrics" style="margin-bottom:10px;">
      <div><small>Observed Window</small><strong>${weekly.observedDays || 0} days (${acc.transactionCount || 0} txns)</strong></div>
      <div><small>Success / Failure</small><strong>${Number(acc.successRatePct || 0).toFixed(1)}% / ${Number(acc.failureRatePct || 0).toFixed(1)}%</strong></div>
      <div><small>Paytm share of classified value</small><strong>${mix.paytmShareAvailable && mix.paytmSharePct != null ? `${Number(mix.paytmSharePct).toFixed(1)}%` : "Unavailable"}</strong></div>
      <div><small>Approved Actions</small><strong>${weekly.approvedOrCompletedCount || 0}</strong></div>
    </div>
    <div class="weekly-summary-grid">
      <div class="mix-subcard">
        <h4>Payment Mix &amp; Failures</h4>
        <div class="muted">${escapeHtml(mix.summaryNote || "")}</div>
        <div class="muted" style="margin-top:6px;">${escapeHtml(weekly.failuresAndSettlements?.summaryNote || "")}</div>
      </div>
      <div class="mix-subcard">
        <h4>Recommended Next Action</h4>
        <div><strong>${escapeHtml(next.title || "No pending action")}</strong></div>
        <div class="muted" style="margin-top:4px;">${escapeHtml(next.rationale || "")}</div>
      </div>
    </div>`;
}

function renderRateCardList(cards) {
  const el = document.getElementById("rateCardListBody");
  if (!el) return;
  const list = Array.isArray(cards) ? cards : [];
  if (list.length === 0) {
    el.innerHTML = `<div class="muted" style="font-size:12px;">No rate cards imported yet. Upload <code>demo-data/commercial/mdr_illustrative_rate_card.csv</code> to test rate-card approval.</div>`;
    return;
  }
  el.innerHTML = `
    <div class="comparison-table-wrap">
      <table class="comparison-table">
        <thead><tr><th>ID / Ver</th><th>Category &middot; Method &middot; Flow</th><th>MDR</th><th>Status</th><th>Action</th></tr></thead>
        <tbody>
          ${list.map((c) => `
            <tr>
              <td>${escapeHtml(c.rateCardId)} v${escapeHtml(c.version)}</td>
              <td>${escapeHtml(c.merchantCategory)} &middot; ${escapeHtml(c.paymentMethod)} &middot; ${escapeHtml(c.paymentFlow)}</td>
              <td>${Number(c.mdrBps).toFixed(2)} bps</td>
              <td><span class="badge ${c.approvalStatus === "APPROVED" ? "badge-success" : "badge-pending"}">${escapeHtml(c.approvalStatus)}</span></td>
              <td>
                ${c.approvalStatus !== "APPROVED" ? `<button class="btn-secondary" type="button" onclick="transitionRateCardStatus(${c.id}, 'APPROVED')">Approve</button>` : ""}
                ${c.approvalStatus !== "REJECTED" ? `<button class="btn-secondary" type="button" onclick="transitionRateCardStatus(${c.id}, 'REJECTED')">Reject</button>` : ""}
              </td>
            </tr>`).join("")}
        </tbody>
      </table>
    </div>`;
}

async function handleRateCardImport() {
  const input = document.getElementById("rateCardFileInput");
  const msg = document.getElementById("rateCardStatusMsg");
  const file = input?.files?.[0];
  if (!file) {
    if (msg) {
      msg.className = "muted status-error";
      msg.textContent = "Choose a rate-card .csv file first.";
    }
    return;
  }
  const fd = new FormData();
  fd.append("file", file);
  if (msg) {
    msg.className = "muted status-loading";
    msg.textContent = "Validating and importing MDR rate card...";
  }
  try {
    const res = await apiRequest("/copilot/mdr/rate-cards/import", { method: "POST", body: fd, isMultipart: true });
    if (msg) {
      msg.className = "muted status-success";
      msg.textContent = `Imported ${res.importedCount} rate card(s), rejected ${res.rejectedCount}. [${res.provenanceLabel}]`;
    }
    const list = await apiRequestOptional("/copilot/mdr/rate-cards");
    renderRateCardList(list || []);
  } catch (err) {
    if (msg) {
      msg.className = "muted status-error";
      msg.textContent = `Rate-card import failed: ${err.message}`;
    }
  }
}

async function transitionRateCardStatus(id, status) {
  const msg = document.getElementById("rateCardStatusMsg");
  try {
    await apiRequest(`/copilot/mdr/rate-cards/${id}/status`, {
      method: "POST",
      body: JSON.stringify({ status }),
    });
    if (msg) {
      msg.className = "muted status-success";
      msg.textContent = `Rate card #${id} updated to ${status}.`;
    }
    const list = await apiRequestOptional("/copilot/mdr/rate-cards");
    renderRateCardList(list || []);
  } catch (err) {
    if (msg) {
      msg.className = "muted status-error";
      msg.textContent = `Update failed: ${err.message}`;
    }
  }
}

async function loadGrowthDesk() {
  const cat = document.getElementById("gdCategoryFilter")?.value || "";
  const opp = document.getElementById("gdOppFilter")?.value || "ALL";
  const badge = document.getElementById("growthDeskScopeBadge");
  const notice = document.getElementById("gdScopeNotice");
  const summary = document.getElementById("gdSummaryGrid");
  const tbody = document.getElementById("gdTableBody");
  if (!tbody) return;
  try {
    const qs = new URLSearchParams();
    if (cat.trim()) qs.set("category", cat.trim());
    if (opp && opp !== "ALL") qs.set("opportunity", opp);
    const data = await apiRequest(`/growth-desk/merchants?${qs.toString()}`);
    if (badge) {
      badge.textContent = data.internalRoleAuthorized ? "INTERNAL GROWTH ROLE" : "SYNTHETIC SCOPE ONLY";
      badge.className = `badge ${data.internalRoleAuthorized ? "badge-success" : "badge-pending"}`;
    }
    if (notice) notice.textContent = data.scopeNotice || "";
    if (summary) {
      summary.innerHTML = `
        <div><small>Visible Merchants</small><strong>${data.totalMerchants || 0}</strong></div>
        <div><small>High Priority</small><strong>${data.highPriorityCount || 0}</strong></div>`;
    }
    const rows = data.merchants || [];
    tbody.innerHTML = rows.length === 0
      ? `<tr><td colspan="8" class="muted">No matching merchants in your authorized scope. Load a demo dataset or upload a ledger first.</td></tr>`
      : rows.map((m) => {
        const canApprove = m.reliability === "VALID" && !["INSUFFICIENT_DATA", "NO_ACTION_REQUIRED"].includes(m.opportunityClass);
        return `
          <tr>
            <td><strong>${escapeHtml(m.merchantId)}</strong></td>
            <td>${escapeHtml(m.merchantCategory)}</td>
            <td>${escapeHtml(m.volumeBand)}</td>
            <td>${m.paytmSharePct != null ? `${Number(m.paytmSharePct).toFixed(1)}%` : "N/A"} (${Number(m.providerCoveragePct).toFixed(0)}% cov)</td>
            <td>${escapeHtml(m.merchantSegment)}<div class="muted">${escapeHtml(friendlyReliabilityLabel(m.reliability))}</div></td>
            <td><strong>${escapeHtml(m.opportunityClass)}</strong><div class="muted" style="font-size:11.5px;">${escapeHtml(m.productFit)}</div>${!canApprove ? '<div class="muted">Review data before approval</div>' : ''}</td>
            <td><span class="badge badge-neutral">${escapeHtml(m.engagementStatus)}</span></td>
            <td>
              <button class="btn-secondary" type="button" data-growth-action="ENGAGEMENT_PLANNED" data-merchant-id="${escapeHtml(m.merchantId)}" data-opportunity="${escapeHtml(m.opportunityClass)}" data-product-fit="${escapeHtml(m.productFit)}">Plan</button>
              <button class="btn-secondary" type="button" data-growth-action="APPROVED" data-merchant-id="${escapeHtml(m.merchantId)}" data-opportunity="${escapeHtml(m.opportunityClass)}" data-product-fit="${escapeHtml(m.productFit)}" ${canApprove ? '' : 'disabled title="A reliable product action is required"'}>Approve</button>
            </td>
          </tr>`;
      }).join("");
  } catch (err) {
    tbody.innerHTML = `<tr><td colspan="8" class="muted">Growth Desk unavailable: ${escapeHtml(err.message)}</td></tr>`;
  }
}

async function updateGrowthEngagement(merchantId, opportunityClass, productFit, engagementStatus) {
  const statusEl = document.getElementById("gdActionStatus");
  if (statusEl) statusEl.textContent = "Saving engagement...";
  try {
    await apiRequest("/growth-desk/engagements", {
      method: "POST",
      body: JSON.stringify({ merchantId, opportunityClass, productFit, engagementStatus }),
    });
    await loadGrowthDesk();
    if (statusEl) statusEl.textContent = engagementStatus === "APPROVED"
      ? `Internal plan approved for ${merchantId}. Merchant approval and activation remain separate steps.`
      : `Engagement planned for ${merchantId}. No product has been activated.`;
  } catch (err) {
    if (statusEl) statusEl.textContent = `Could not update engagement: ${err.message}`;
  }
}

document.getElementById("gdTableBody")?.addEventListener("click", (event) => {
  const button = event.target.closest?.("button[data-growth-action]");
  if (!button || button.disabled) return;
  button.disabled = true;
  updateGrowthEngagement(button.dataset.merchantId, button.dataset.opportunity,
      button.dataset.productFit, button.dataset.growthAction).finally(() => { button.disabled = false; });
});

initializeApp();
