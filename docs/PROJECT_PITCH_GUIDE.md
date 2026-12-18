# Paytm Merchant Intelligence — complete project and pitch guide

*Code review date: 18 December 2026. This describes the repository, not a verified production deployment. Demo data and ML results are synthetic.*

## 1. One-minute explanation

Paytm Merchant Intelligence is a prototype that turns a merchant's payment ledger into a reviewed business decision. A merchant signs in, grants consent, uploads a CSV or PDF statement, sees payment and settlement patterns, runs a Java-native ML copilot, checks the evidence and reliability, and approves or rejects a suggested action. The merchant can upload later transactions to compare observed results and export a report. It aims to help merchants understand lost or difficult digital checkouts while giving Paytm a way to retain more of a merchant's payment mix. It does **not** connect to live Paytm infrastructure or activate real financial products.

## 2. The problem and the USP

Merchants may receive money through UPI, cards, QR, POS, payment links, and multiple providers. A basic sales total hides failed high-value checkouts, settlement delays, channel concentration, and provider attribution gaps. When a digital payment is difficult or expensive, Paytm could lose transaction share, but an uploaded digital ledger alone cannot prove the customer switched to cash. The project also models a possible MDR scenario on large UPI tickets, explicitly as a hypothetical assumption rather than a live policy.

The unique selling point is the **closed decision loop**: ledger evidence → 16 aggregate features → four ML predictions → reliability and compliance checks → one explained action → explicit merchant approval → optional observed before/after comparison. Payment method, payment provider, and payment flow are separate. Unknown providers remain unknown; low coverage suppresses strong Paytm-share claims. The core copilot fails if its model bundle cannot load, rather than silently replacing ML with a fixed rule recommendation.

## 3. What to show in a five-minute panel demo

1. Sign in with configured Google auth or enabled synthetic demo login. Explain the private merchant workspace.
2. Grant the three consent purposes: ledger analysis, anonymized AI processing, and action recommendations.
3. On **Start analysis**, use **Load sample data** or upload `demo-data/merchants/panel_demo_electronics.csv` (72 synthetic rows). Show accepted/rejected row feedback.
4. Click **Analyze Business & Recommend**. In **Review insights**, explain observed totals, high-value failures, payment mix, quality, model reliability, and the evidence trace. Do not call a modeled risk an observed cash switch.
5. In **Decide & track**, show the recommended action or the honest `NO_ACTION`/`INSUFFICIENT_DATA` safety hold. Approve or reject only after review. Activation is a simulated workflow state.
6. Optionally upload a paired later ledger from `demo-data/interventions/`, show the observational comparison, and export the app's PDF report.

For a reliable demo, rehearse the exact scenario first. Different data may rightly lead to `NO_ACTION` or an unsupported-profile warning.

## 4. Architecture: how frontend, backend, database and ML connect

```text
Browser: frontend/index.html + styles + app.js + Chart.js
  -> frontend/config.js chooses /api base URL
  -> fetch() sends JSON or multipart upload and bearer JWT
  -> Spring Security checks JWT, CORS and route access
  -> REST controller validates request and calls service
  -> service checks consent and merchant scope
  -> Spring Data JPA repository reads/writes MySQL rows
  -> analytics and feature extractor calculate ledger facts
  -> TribuoMlModelRegistry loads bundled models and predicts
  -> reliability + decision services form recommendation/evidence
  -> controller returns JSON; app.js renders panels and charts
```

The frontend is plain HTML/CSS/JavaScript with Chart.js, not a React app. Views are sections switched by hash/navigation within `frontend/index.html`. `frontend/app.js` calls the API defined by `frontend/config.js`, attaching the authenticated session. Local development uses `http://localhost:8080/api`; the committed production setting points to a Render backend. Vercel serves frontend assets; Render runs the Spring Boot Docker backend. CORS must allow the frontend origin. The browser does not connect directly to MySQL or hold the LLM API secret.

Java 17, Spring Boot 3.4.5, Spring Web, Validation, Security, OAuth2 Resource Server, Spring Data JPA, MySQL Connector/J, PDFBox 3.0.4, and Tribuo 4.3.2 are declared in `backend/pom.xml`. Backend tests use H2. `render.yaml`, `backend/Dockerfile`, `frontend/vercel.json`, and `docker-compose.yml` cover deployment/local infrastructure. Secrets and DB URLs are environment settings in `backend/src/main/resources/application.properties`.

## 5. The pages and features

| Screen/tool | Purpose | Main implementation |
| --- | --- | --- |
| Welcome and sign-in | Introduce journey; Google or configured demo session | `frontend/index.html`, `AuthController`, `AuthService` |
| Consent | Record purposes, withdraw and erase workspace | `ConsentController`, `ConsentService` |
| Start analysis | CSV/PDF upload or load sample; trigger ML | `GatewayController`, `CsvImportService`, `DemoScenarioController`, `CopilotController` |
| Review insights | Observations, data quality, model evidence and explanation | `CopilotService`, `CopilotInsightsController`, `EvidenceTraceabilityService` |
| Decide & track | Approve/reject, simulated activate/complete, impact, export | `RecommendationLifecycleService`, `ImpactWorkflowService`, `MerchantReportService` |
| Overview / Analytics | Totals, success/failure, trends, charts | `AnalyticsService`, `ApiController`, Chart.js |
| Transactions | Searchable, filtered ledger | `ApiController`, `TransactionRepository` |
| Reconciliation | Settled, pending, unmatched and discrepancy summaries | `ReconciliationService` |
| Transaction Chat | Natural-language questions with backend-derived facts | `AssistantService`, optional `OpenAiCompatibleLlmClient` |
| Payment tools | Method/provider/flow, MDR scenarios, weekly intelligence | `PaymentMixAnalyticsService`, `MdrScenarioSimulatorService`, `WeeklyIntelligenceService` |
| Growth Desk | Internal merchant prioritization and engagement history | `PaytmGrowthDeskService`, `PaytmGrowthDeskController` |
| Demo gallery | Load synthetic merchant scenarios | `SyntheticDemoScenarioService`, `DemoScenarioController` |

The application also has alert and opportunity scoring services, gateway and webhook endpoints, an illustrative MDR rate-card importer, evidence/audit records, English/Hindi/Kannada UI translations, and a PDF export. Presence of gateway endpoints does **not** mean authorized live Paytm connectivity; the primary demonstrated path is synthetic upload.

## 6. Ledger import and stored data

`POST /api/transactions/import` accepts CSV or PDF multipart files after authentication and consent. The server applies a 10 MB request/file limit. `CsvImportService` parses and validates rows, reports errors, isolates cross-user reference IDs, and deduplicates persisted records. A PDF parser handles statement PDFs; successful parsing depends on supported layouts. The transaction entity stores merchant ID, reference ID, customer label, method, channel, explicit provider/source and flow, amount, fee, settled amount, status, failure reason, settlement status/batch, transaction time and settlement time. Provider attribution must come from evidence in a row; a payment method like UPI is not automatically Paytm.

JPA entities include merchant users, consent, transactions, recommendations, evidence, lifecycle audits, baseline snapshots, interventions, later-data batches, impact measurements, MDR rate cards, gateway connections, and Growth Desk engagements. The authenticated user has an active merchant workspace. Service/repository queries scope merchant records to that workspace. In production the schema uses MySQL; tests use H2. `spring.jpa.hibernate.ddl-auto=update` is a prototype convenience, not a migration strategy for a mature production deployment.

## 7. Analytics, payment mix, reconciliation and MDR

Dashboard/analytics calculate totals and trends from stored transactions; these are observed ledger facts, not LLM-created amounts. Payment mix separates: **method** = UPI/card/etc.; **provider** = Paytm/other/unknown; **flow** = QR/POS/link/gateway. Provider coverage tells how much value can actually be attributed. The system withholds an overconfident Paytm-share conclusion when attribution is weak. Reconciliation compares transaction and settlement information to show pending, unmatched or discrepant records. It cannot settle money with a real bank.

The MDR simulator tests a fee assumption or approved imported rate card against eligible volume. A 0.30% rate, monthly INR 100,000 eligibility threshold, and tickets over INR 2,000 appear in the code as a **scenario**. Do not tell judges these are current regulated charges. Forecasted fees, product effects and Paytm upside are illustrative projections. The workflow does not recommend customer surcharge or splitting bills to evade fees.

## 8. The ML training data and preprocessing

The main dataset is `backend/src/main/resources/ml/synthetic_merchant_training.csv`, generated by `SyntheticMerchantTrainingGenerator` using seed `20260417`. The current manifest says 640 unique synthetic merchants, 160 per opportunity class. For each merchant the generator simulates 60 chronological days of transactions. Days 1–30 provide features; days 31–60 provide the next-30-day digital volume target. It generates four synthetic archetypes/labels: high-ticket retention, settlement/reconciliation, UPI growth, and stable acceptance. These labels encode generator assumptions, so high test accuracy can overstate real-world generalization.

`MerchantFeatureExtractor` creates the same 16 ordered aggregate inputs in training and inference: total successful volume; estimated monthly digital volume; UPI volume; UPI count share; UPI value share; card/other share; average ticket; median ticket; count and share of tickets over INR 2,000; failed share; canceled/abandoned share; recent growth rate; average settlement delay; pending settlement value; repeat-customer frequency. It also records diagnostics such as missing timestamps and duplicates. Customer labels are only used in salted hashes to calculate repeat frequency; raw names/VPAs are not model features.

`FeatureScaler` fits on the **training split only**, applies log1p to skewed monetary/count/delay features and standard scaling, and persists names, ordering, means, standard deviations and selected feature indices in the manifest. The trainer stratifies by opportunity label, then separates entire merchants 60% train / 20% calibration / 20% test. The manifest reports 384/128/128. This is merchant-level separation plus a chronological target within each merchant, rather than a random split of a merchant's individual future transactions.

## 9. The four Tribuo models

| Model | Input/use | Training and output | Key caveat |
| --- | --- | --- | --- |
| K-means, K=4 | Eight selected scaled features | Groups similar merchant profiles; centroid characteristics are mapped to names such as `HIGH_TICKET_AT_RISK` and `SETTLEMENT_STRAINED` | Segments describe synthetic profile patterns, not ground-truth business categories. K=4 was retained despite K=5 scoring slightly higher in a sweep. |
| One-class SVM, RBF | Scaled model features from normal training profiles | Scores behavioral unusualness; nu/gamma/threshold tuned on calibration merchants | A flagged anomaly needs review; misses are possible. Out-of-distribution is checked separately. |
| Logistic SGD, AdaGrad | Scaled model features and synthetic opportunity labels | Classifies four opportunity types and outputs class scores/probabilities | Its labels reflect the synthetic generator; probabilities are not real-merchant confidence guarantees. Temperature chosen was 1.0, so current metrics show no calibration gain. |
| Linear SGD regression, Huber loss | First-30-day scaled features | Forecasts next 30-day digital volume; conformal-style interval from calibration residuals | The observed 80% interval coverage is below 80%; use as an uncertain projection. |

The manifest identifies version 2.1.0 and the serialized artifact `merchant-copilot-models-v2.1.0.bin`. `TribuoMlModelRegistry` loads all four at startup; missing/corrupt artifacts cause model-dependent analysis to fail with HTTP 503. This is the primary way AI is structurally necessary to the copilot. The registry checks minimum data, feature support, cluster distance, outlier scores, class probability and margin. Reliability results are `VALID`, `LOW_CONFIDENCE`, `INSUFFICIENT_DATA`, and `UNSUPPORTED_PROFILE`. The decision engine can choose `NO_ACTION` or withhold financial-product advice instead of forcing an unsafe recommendation.

## 10. Measured ML results — synthetic only

These values are copied from the committed `model-manifest-v2.1.0.json`; they are **not** fresh production measurements:

| Metric on synthetic holdout | Recorded value | Interpretation |
| --- | ---: | --- |
| K-means silhouette / 10-seed ARI | 0.2408 / 0.7179 | Separation is modest; stability is imperfect. |
| One-class SVM precision / recall / F1 / FPR | 0.7647 / 0.52 / 0.619 / 0.1026 | It misses 48% of labeled anomalies in this holdout. |
| Classifier accuracy / macro F1 | 0.9609 / 0.9607 | Strong on generator-defined categories; no real-world proof. |
| Raw / calibrated ECE | 0.0177 / 0.0177 | Same values; no measured calibration improvement. |
| Forecast MAE / RMSE / R-squared | INR 16,377.30 / INR 25,313.81 / 0.8138 | Error can be material for a small merchant. |
| Forecast MAPE / nominal-80% interval coverage | 23.19% / 73.44% | The interval undercovers; do not promise 80% reliability. |

The `IndependentMerchantBenchmark` creates ten additional synthetic profiles (including grocery, electronics, restaurant, clothing, high-ticket, low-volume, settlement delay, high failures, stable, unusual behavior) with a separate seed. Run it for its current output; its small synthetic sample is a stress check, not a replacement for real merchant validation. The manifest's K sweep has calibration silhouette K=3: 0.2192, K=4: 0.2180, K=5: 0.2449, K=6: 0.2346; four clusters were kept for interpretability/stability, not because K=4 won every metric.

## 11. How a recommendation is created and controlled

`CopilotService` checks consent and whether models are ready, loads collections for the active merchant, extracts features, asks the model registry for a prediction, and assembles an evidence snapshot. `MerchantIntelligenceEngine`, `MerchantGrowthDecisionEngine`, `PaymentMixAnalyticsService`, `MerchantOpportunityScoringService`, and compliance/quality thresholds combine observed facts with model output and product fit. The decision trace explains which observation supported which suggestion and which information is missing. An approved MDR rate card is checked separately before commercial fee advice. A strong product action can be held when data is sparse, the profile is unsupported, or provider coverage is low.

The lifecycle is `PENDING_APPROVAL -> APPROVED -> ACTIVATED -> COMPLETED`, with `PENDING_APPROVAL -> REJECTED` as the other path. `RecommendationLifecycleService` checks allowed transitions and owner identity and saves an audit row. Approval records the merchant's decision. Activation is **simulated** and does not enable a Paytm product or send money. An optional later ledger is compared with the saved baseline; changes are **observed associations**, not proof the recommendation caused an uplift.

## 12. Transaction Chat and optional external LLM

`AssistantService` answers questions such as today's receipts, highest day, weekly failures and settlement discrepancies using backend-calculated facts. Its local deterministic answer path works without an external API key. `OpenAiCompatibleLlmClient` can call an OpenAI-compatible endpoint (including Gemini/Groq routing), but only if a backend key is present **and** `app.llm.privacy-design-authorized=true`. It returns a grounded narrative from verified backend context; when unavailable it falls back to the local response. The LLM should not be treated as a source of financial numbers. The core Tribuo copilot is independent of the chat provider. Keep the LLM key on the backend, never in `frontend/config.js`.

## 13. Auth, privacy, operational limits

Google or enabled demo sign-in creates a JWT. Spring Security permits health/auth and payment webhook entrypoints, then requires authentication for `/api/**`. Services enforce consent and active merchant scope. CORS uses `FRONTEND_ORIGIN`. Consent has three purposes and a withdrawal/erasure path. Gateway secrets have an encryption service. These are prototype controls, not evidence of a completed security or DPDP compliance audit. The repository's local default auth and encryption secrets must be replaced in deployment. A public Google OAuth client ID in frontend config is not itself a secret. Historical chat or environment keys should be rotated if exposed.

Operational constraints: live Paytm/NPCI integration is absent; real merchant outcomes are unvalidated; synthetic evaluation is distribution-specific; PDFs depend on supported layouts; a Render health check does not prove authenticated workflows; free-tier cold starts/DB availability can affect the demo; low provider attribution can suppress share claims; and a reasonable `NO_ACTION` is a valid safety result rather than a broken button.

## 14. Useful API route map

| Purpose | HTTP route |
| --- | --- |
| Service/auth | `GET /api/health`, `GET /api/auth/config`, `POST /api/auth/google`, `POST /api/auth/demo`, `GET /api/auth/me` |
| Consent | `GET /api/consent`, `POST /api/consent`, `DELETE /api/consent` |
| Upload/ledger | `POST /api/transactions/import`, `GET /api/transactions`, `GET /api/transactions/search` |
| Analytics | `GET /api/dashboard`, `/api/analytics/daily`, `/api/analytics/period`, `/api/analytics/smart`, `/api/reconciliation`, `/api/insights` |
| Chat | `POST /api/assistant`, `GET /api/assistant/summary` |
| ML/decision | `GET /api/copilot/status`, `/model-info`, `/opportunities`, `/recommendations`; `POST /api/copilot/analyze`; `GET /api/copilot/growth-decision` |
| Lifecycle | `POST /api/copilot/recommendations/{id}/approve`, `/reject`, `/activate`, `/complete` |
| Impact/report | `GET /api/copilot/recommendations/{id}/baseline`, `/impact`; `POST .../impact/upload`, `POST .../impact/measure`; `GET /api/copilot/report/export` |
| Tools | `GET /api/copilot/payment-mix`, `/opportunity-score`, `/alerts`, `/weekly-summary`; `POST /api/copilot/mdr/simulate` |
| Demo/internal | `GET /api/demo/scenarios`, `POST /api/demo/scenarios/{key}/load`, `GET /api/growth-desk/merchants`, `POST /api/growth-desk/engagements` |

Controllers/DTOs specify exact request bodies and responses. Do not imply every endpoint was live-tested merely because it is present.

## 15. Setup, tests and training commands

From the repository root:

```bash
docker compose up -d mysql
export AUTH_JWT_SECRET='replace-with-a-long-local-secret'
export APP_GATEWAY_ENCRYPTION_KEY='replace-with-a-long-local-key'
export DEMO_LOGIN_ENABLED=true
cd backend && mvn spring-boot:run
```

In a second terminal:

```bash
cd frontend && python3 -m http.server 5500
```

Open `http://localhost:5500`; health is `http://localhost:8080/api/health`. Use `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `FRONTEND_ORIGIN`, `GOOGLE_CLIENT_ID` and host secrets as appropriate. For deployment use Vercel for frontend and Render for backend, with a reachable MySQL instance. The existing frontend config contains a deployed API URL and needs updating if the backend host changes.

```bash
cd backend && mvn test
node --check frontend/config.js
node --check frontend/i18n.js
node --check frontend/app.js
node --test frontend/frontend.test.mjs
python3 scripts/generate_panel_demo.py
```

From `backend/`, to regenerate the synthetic training CSV, model bundle and manifest (this overwrites artifacts; review changes):

```bash
mvn compile
mvn org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=com.example.merchantintelligence.ml.MerchantModelTrainer -Dexec.args=src/main/resources/ml
mvn org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=com.example.merchantintelligence.ml.IndependentMerchantBenchmark
```

## 16. Pitch script and likely questions

**Opening (20 sec):** “Merchants see incoming money, but often cannot tell where high-value digital checkouts fail, whether settlement is slow, or how much of their payment mix Paytm handles. Our copilot converts a consented ledger into one reviewed, evidence-backed next step.”

**Demo (90 sec):** Show sign-in, consent, sample upload, Analyze, evidence/reliability, approve, later comparison and PDF. Explain that activation and MDR are simulated.

**Technical (45 sec):** “Static JavaScript on Vercel calls a secured Spring Boot REST API on Render. MySQL stores merchant-scoped transactions and audit history. Java Tribuo loads four versioned models: segmentation, anomaly, opportunity classification and volume forecasting. A reliability gate can withhold a recommendation. The optional chat LLM only phrases backend facts; it does not invent rupee amounts.”

**Value (25 sec):** “A merchant learns where payments break and which action is worth considering. Paytm gets a clearer, consented view of retention opportunities. We have not measured real revenue uplift; our next step is a supervised pilot on consented production data.”

**If asked whether AI is central:** Core analysis requires the serialized models and fails with 503 when unavailable. Dashboard analytics and Transaction Chat's local answers can still function; the claim is about the copilot journey, not every page.

**If asked about 96% accuracy:** That is held-out accuracy on generator-defined synthetic labels. The real-world performance is unknown. Anomaly recall is only 52%, and forecast 80% interval coverage is 73.44% on the recorded synthetic holdout.

**If asked whether Paytm really charges the modeled MDR:** The app models a hypothetical scenario or a reviewed uploaded rate card. It does not claim an enacted MDR rule or an actual merchant fee.

**If asked what approval does:** It saves an audited merchant decision. “Activate” updates prototype state; it does not provision EMI, credit, or faster settlement in Paytm.

**If asked whether uplift is proven:** The later-ledger comparison is observational. Attribution needs controlled testing, operational rollout and real consented data.

## 17. Terms you should be able to define

**UPI:** Unified Payments Interface, a payment method. **MDR:** merchant discount rate, a merchant-side payment acceptance fee where applicable. **Payment provider:** the company processing/handling a payment; cannot be inferred from UPI alone. **Payment flow:** how checkout occurred, e.g. QR, POS or payment link. **Payment mix:** distribution across methods, providers or flows. **Success rate:** successful transactions divided by a defined set of attempted transactions. **Settlement:** movement of collected funds to the merchant; pending/discrepancy can delay reconciliation. **Reconciliation:** matching payment records to settlement records. **High ticket:** here an amount above INR 2,000, a scenario threshold rather than universal business definition. **Feature:** numeric input derived from the ledger. **Label:** target category used in supervised training. **K-means:** unsupervised grouping. **One-class SVM:** unusual-pattern detector trained mostly on normal examples. **Logistic SGD:** multiclass classifier optimized by stochastic gradient descent. **Huber regression:** forecasting loss that reduces outlier sensitivity. **Conformal interval:** a range based on calibration errors; check actual coverage. **Out of distribution:** a profile unlike training examples. **JWT:** signed session token. **CORS:** browser origin access policy. **JPA:** Java persistence mapping to SQL tables. **DPDP consent:** permission for defined data processing purposes; legal compliance requires more than a UI checkbox.

## 18. Primary code sources

`README.md`; `frontend/index.html`; `frontend/app.js`; `frontend/config.js`; `backend/pom.xml`; `backend/src/main/resources/application.properties`; `backend/src/main/java/com/example/merchantintelligence/controller/`; `service/`; `security/`; `model/`; `ml/`; `backend/src/main/resources/ml/model-manifest-v2.1.0.json`; `demo-data/`; `render.yaml`; `frontend/vercel.json`. All paths are relative to the project root. Statements about actual model metrics are from the committed manifest; functional status beyond source-level behavior needs an end-to-end run on the deployed environment.
