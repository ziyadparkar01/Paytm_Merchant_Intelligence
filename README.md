# Paytm Merchant Intelligence Copilot

AI-first retention copilot helping Paytm merchants collecting **> ₹1,00,000/month** on UPI spot when large payments (**> ₹2,000**) are at risk of moving to cash, understand why, and approve one RBI/NPCI & DPDP-compliant retention action (**UPI EMI**, **Working Capital Credit**, or **Instant Settlement**).

> Hackathon prototype — never suggests customer surcharges or bill splitting, requires explicit DPDP consent, and requires an active LLM (`LLM_API_KEY`) as the core reasoning engine.

---

## Core Journey

1. **DPDP Consent Screen (`GET / POST / DELETE /api/consent`):** Explicit opt-in before ledger analysis, anonymized AI telemetry, and action recommendations, plus 1-click consent withdrawal & data erasure.
2. **Upload Merchant Ledger (`POST /api/transactions/import`):** Upload synthetic or merchant `.csv` / `.pdf` statement exports (gated behind DPDP consent; `demo-data/` includes two reproducible sample CSVs).
3. **Mandatory AI Risk Detection & Explanation (`POST /api/copilot/analyze`):** Computes anonymized metrics (never sends raw customer names/VPAs externally) and calls Gemini/Groq/OpenAI (`LLM_API_KEY`). If the AI core is absent or returns invalid JSON, the copilot stops (`503 Service Unavailable`) with zero fake rule fallbacks.
4. **Compliance Guardrail (`ComplianceGuardrail`):** Programmatically blocks any recommendation mentioning customer surcharges, convenience fees on buyers, or bill splitting below ₹2,000.
5. **Human-in-the-Loop Approval (`POST /api/copilot/recommendations/{id}/approve|reject`):** Merchant explicitly approves or declines before any action outcome is activated.

---

## Synthetic Demo Datasets

Generate or regenerate PII-free merchant CSV datasets under `demo-data/`:
```bash
python3 scripts/generate_merchant_demo_csvs.py
```
- `demo-data/paytm_electronics_at_risk.csv` — 160 rows, >₹3.2L total UPI, >₹2.2L in >₹2,000 tickets, near-threshold clustering & high-ticket failure friction.
- `demo-data/paytm_kirana_exempt.csv` — 75 rows, <₹20k total UPI, exempt from >₹1L threshold.

---

## Run Locally & Verify

### 1. Start Backend (Java 17+ & Maven)
```bash
export LLM_API_KEY=your_gemini_groq_or_openai_key
export GOOGLE_CLIENT_ID=your-client-id.apps.googleusercontent.com
export AUTH_JWT_SECRET=change-this-32-byte-secret-key
cd backend && mvn spring-boot:run
```

### 2. Start Frontend
```bash
cd frontend && python3 -m http.server 5500
```
Open `http://localhost:5500`.

### 3. Run Automated Tests
```bash
node --check frontend/config.js frontend/app.js
cd backend && mvn test
```
All `34` JUnit & MockMvc integration tests run against an isolated H2 database (`test` profile).
