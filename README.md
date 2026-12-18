# Paytm Merchant Intelligence

Paytm Merchant Intelligence is a prototype for the **“Win the Merchant's Payment Mix”** challenge. A merchant imports transactions, explores payment and settlement patterns, receives a model-assisted recommendation, chooses whether to approve it, and can compare a later ledger with the original period. The included data is synthetic. There is no Paytm production integration.

## The problem and the idea

Many small businesses accept payments through several methods and providers. Transaction totals alone do not show where a checkout fails, which provider handles a payment, whether settlement is delayed, or whether high-value customers might leave the digital checkout. A merchant may have to inspect separate ledgers to answer those questions. Paytm also needs a way to identify opportunities to retain or grow its share of a merchant's payment volume.

This project turns an uploaded ledger into a **merchant-level next best action**. It connects evidence from transactions to an ML-assisted opportunity, a proposed Paytm product fit, an optional MDR cost scenario, a merchant decision, and a later measured outcome. The merchant sees why an action was suggested and remains in control of approval.

The app can model hypothetical MDR changes and payments above ₹2,000. These are **scenario assumptions**, not a statement that a new UPI MDR policy is currently in force. No customer surcharge or bill-splitting action is part of the proposed workflow.

## What makes this prototype distinctive

- **A complete decision loop.** It goes beyond charts to connect analysis, recommendation, explicit approval, and a later before/after comparison.
- **Three separate payment dimensions.** Method (such as UPI or card), provider (Paytm or another identified provider), and flow (such as QR, POS, payment link, or gateway checkout) are analyzed independently. Unknown providers stay unknown.
- **Visible reasoning and limits.** The copilot shows supporting evidence, data quality, model reliability, and a decision trace. It can withhold share conclusions or a strong recommendation when the data is insufficient.
- **Local core ML.** Four serialized Tribuo models run in the Java backend. The core analysis does not require an external chat model, and missing model artifacts cause a clear failure.
- **Commercial and outcome views.** A loadable MDR rate card supports scenario calculations. Later transaction data supports a measured comparison, with the distinction between projected and observed impact kept visible.
- **Merchant control.** Consent gates analysis, recommendations wait for approval, and the workspace supports consent withdrawal and data erasure.

These are capabilities of this prototype. The documents in `docs/` discuss possible differentiation from Paytm's existing products, but their descriptions of Paytm production features need independent verification.

## Repository map

| Path | What it contains |
| --- | --- |
| `frontend/` | Responsive HTML, CSS, JavaScript, Chart.js, and English, Hindi, and Kannada translations. |
| `backend/src/main/java/com/example/merchantintelligence/controller/` | Spring Boot REST endpoints. |
| `backend/src/main/java/com/example/merchantintelligence/service/` | Imports, analytics, reconciliation, recommendations, compliance, and reports. |
| `backend/src/main/java/com/example/merchantintelligence/ml/` | Feature extraction, model training and loading, inference, and reliability checks. |
| `backend/src/main/resources/ml/` | Version 2.1.0 serialized model, manifest, and synthetic training data. |
| `database/` | Reference schema and migration SQL. |
| `demo-data/` | Synthetic merchant ledgers, paired before/after ledgers, and an illustrative MDR rate card. |
| `docs/` | Hackathon case study, idea summary, and differentiation notes. |

## What the app does

The main merchant journey is split into **Start analysis**, **Review insights**, and **Decide & track**. **Payment tools** holds the optional payment-mix, MDR, weekly review, and model-transparency panels. The sidebar provides direct access to each stage.

1. **Authentication and consent.** Google sign-in or a configurable synthetic demo login creates a session. The consent API records permission before data processing and supports withdrawal and workspace erasure.
2. **Transaction import.** Upload CSV or PDF to `POST /api/transactions/import`. The import service validates records and reports rejected rows. Records are scoped to the signed-in workspace.
3. **Merchant analytics.** Overview, transactions, analytics, reconciliation, payment mix, and weekly review use backend data. Payment method, payment provider, and payment flow are separate dimensions. Low provider attribution coverage prevents a strong Paytm-share claim.
4. **AI Copilot.** `POST /api/copilot/analyze` runs Java-native ML inference and compliance checks. `GET /api/copilot/growth-decision` provides a decision trace and product-fit assessment. The UI separates observed facts, possible explanations, and projected effects.
5. **Merchant decision.** A recommendation can be approved, rejected, activated, or completed. Activation records the prototype workflow. It does not provision a Paytm product.
6. **Impact comparison.** A later ledger can be uploaded against an approval baseline. Changes are observational and are not proof of causation.

The sidebar also contains Transaction Chat, Growth Desk, and Explore Demo Datasets. Growth Desk checks access on the server. The MDR simulator uses supplied assumptions and can import a reviewed rate card. The PDF report is generated locally with PDFBox.

### Feature guide

| Feature | What a user gets | Main code |
| --- | --- | --- |
| AI Copilot | Merchant health summary, data-quality checks, ML opportunity, evidence, possible explanations, action card, and decision history. | `CopilotService`, `MerchantGrowthDecisionEngine`, `CopilotController` |
| Overview and Analytics | Collection totals, success/failure patterns, time trends, channel breakdown, and smart summaries. | `AnalyticsService`, `ApiController` |
| Transactions and Reconciliation | Searchable ledger, settlement summaries, and discrepancy information. | `ApiController`, `ReconciliationService` |
| Payment Mix | Method, provider, and flow breakdown with attribution coverage and Paytm share when supportable. | `PaymentMixAnalyticsService`, `PaymentMixController` |
| Transaction Chat | Questions about the merchant's payment data answered using backend-derived numbers. Optional external language synthesis is separately gated. | `AssistantService`, `OpenAiCompatibleLlmClient` |
| MDR Simulator | Scenario calculations using entered assumptions or an imported and approved rate card. The figures are illustrative unless verified commercial data is supplied. | `MdrScenarioSimulatorService`, `MdrRateCardImportService` |
| Impact Measurement | Baseline and later-ledger comparison, including data comparability and observed Paytm-share change. | `ImpactWorkflowService`, `MerchantImpactMeasurementService` |
| Growth Desk | Merchant prioritization and engagement tracking, subject to server-side role restrictions. | `PaytmGrowthDeskService`, `PaytmGrowthDeskController` |
| Export | A locally generated action and impact PDF. | `MerchantReportService` |
| Demo Gallery | Synthetic scenarios that can be loaded into a demo workspace. | `SyntheticDemoScenarioService`, `DemoScenarioController` |

### How information moves through the system

```text
Merchant signs in
    → grants consent
    → uploads CSV/PDF or loads a synthetic scenario
    → import validates and stores transactions in the merchant workspace
    → analytics calculate observed totals, failures, settlement, and payment mix
    → feature extractor creates 16 aggregate inputs
    → Tribuo models predict segment, anomaly, opportunity, and volume trend
    → reliability and compliance checks shape the recommendation
    → merchant reviews evidence and approves or rejects
    → optional later ledger measures observed change
    → PDF report summarizes the decision and available outcome
```

The frontend calls REST endpoints in the Spring Boot backend. Spring Data JPA stores merchants, transactions, consent, and recommendation state in MySQL. The test suite uses H2. The frontend does not query the database or contain server secrets.

## ML engine

`MerchantFeatureExtractor` derives 16 aggregate transaction features. `TribuoMlModelRegistry` loads `merchant-copilot-models-v2.1.0.bin`. The Tribuo bundle contains K-means merchant segmentation, one-class SVM anomaly detection, logistic SGD opportunity classification, and linear SGD 30-day volume forecasting. `PredictionReliability` can withhold a strong conclusion for insufficient or unsupported input. A missing or corrupt model bundle causes model-dependent analysis to return HTTP 503.

The models were trained and evaluated on **synthetic merchants**. The evaluation methodology and actual measured numbers are in `backend/src/main/resources/ml/model-manifest-v2.1.0.json`. Those metrics do not demonstrate performance on real Paytm merchants. Transaction Chat obtains financial figures from backend calculations. External OpenAI-compatible LLM synthesis is optional and disabled by default unless `app.llm.privacy-design-authorized` is enabled server-side.

## Run locally

Install Java 17, Maven, Docker Compose, and Python 3. Node.js is needed for frontend tests.

From the repository root, start MySQL:

```bash
docker compose up -d mysql
```

Start the backend in a new terminal. These example secrets and database defaults are for local development only:

```bash
export AUTH_JWT_SECRET='replace-this-with-a-long-local-signing-secret'
export APP_GATEWAY_ENCRYPTION_KEY='replace-this-with-a-long-local-encryption-key'
export DEMO_LOGIN_ENABLED=true
cd backend
mvn spring-boot:run
```

Start the frontend in another terminal:

```bash
cd frontend
python3 -m http.server 5500
```

Open `http://localhost:5500`. The local frontend calls `http://localhost:8080/api`. Check `http://localhost:8080/api/health` if it cannot connect. `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` override the local MySQL defaults. `.env.example` documents further settings. Spring Boot does not read that file automatically, so export values or configure them in your IDE. Keep secrets out of the frontend and Git.

## Try a synthetic scenario

For a short panel demonstration, use **Load sample data** on **Start analysis**, then click **Analyze Business & Recommend**. This loads `demo-data/merchants/panel_demo_electronics.csv`, a reproducible 72-row electronics ledger with explicit provider attribution, high-value UPI failures, and mixed checkout flows. Grant consent first. The same file is available through **Download CSV**. Regenerate it with `python3 scripts/generate_panel_demo.py`.

Use demo login if Google sign-in is not configured, grant consent, and upload `demo-data/merchants/high_ticket_failure.csv`. Run **Analyze Business & Recommend** in AI Copilot, inspect the evidence, and approve or reject the recommendation. The `demo-data/interventions/` directory contains paired ledgers for impact comparison. **Load into Workspace** in the gallery calls the backend demo API. Its relative **Download CSV** links require serving the repository root and may fail on a frontend-only Vercel deployment.

## Selected API routes

| Area | Routes |
| --- | --- |
| Health and auth | `GET /api/health`, `GET /api/auth/config`, `POST /api/auth/google`, `POST /api/auth/demo` |
| Consent | `GET`, `POST`, `DELETE /api/consent` |
| Data and analytics | `POST /api/transactions/import`, `GET /api/transactions`, `GET /api/dashboard`, `GET /api/reconciliation` |
| Copilot | `POST /api/copilot/analyze`, `GET /api/copilot/model-info`, `GET /api/copilot/growth-decision` |
| Recommendation | `POST /api/copilot/recommendations/{id}/approve`, `/activate`, `/reject`, `/complete` |
| Impact and report | `POST /api/copilot/recommendations/{id}/impact/upload`, `GET /api/copilot/recommendations/{id}/impact`, `GET /api/copilot/report/export` |
| Payment mix and MDR | `GET /api/copilot/payment-mix`, `POST /api/copilot/mdr/simulate`, `POST /api/copilot/mdr/rate-cards/import` |
| Growth Desk | `GET /api/growth-desk/merchants`, `POST /api/growth-desk/engagements` |

Most routes require a bearer token. Data-processing routes also require consent. Refer to the controller classes for exact request and response fields.

## Tests and training

```bash
cd backend
mvn test
```

```bash
node --check frontend/config.js
node --check frontend/i18n.js
node --check frontend/app.js
node --test frontend/frontend.test.mjs
```

Backend tests use H2. To retrain the included model, run:

```bash
cd backend
mvn compile
mvn org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.example.merchantintelligence.ml.MerchantModelTrainer \
  -Dexec.args=src/main/resources/ml
```

Retraining changes the serialized artifact. Review the new manifest and evaluation output before committing it.

## Deployment and limitations

`render.yaml` defines the backend Docker service and health probe. `frontend/vercel.json` configures frontend headers. Set database credentials, authentication secret, encryption key, and allowed frontend origin on the host. `frontend/config.js` currently contains the deployed API URL and a public Google OAuth client ID. Update the API URL for another backend.

The project has no live Paytm or NPCI integration. MDR rates and projected impacts are illustrative. The ML evaluation uses synthetic data. A successful health check confirms that the server responds, but does not verify authenticated features or database-backed workflows.
