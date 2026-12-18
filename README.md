# Paytm Merchant Intelligence

[![License MIT](https://img.shields.io/badge/License-MIT-0962cc)](LICENSE)

**Which payments are failing, what can the merchant do, and did anything change afterward?** This copilot turns a payment statement into an action the merchant can review, approve or decline, then measure against a later statement.

![The synthetic electronics ledger in time order. Each bar is one UPI attempt, with height proportional to the amount. 60 succeeded and 12 failed.](docs/readme/ledger.svg)

<p align="center">
  <a href="https://paytmmerchantintelligence-frontend.vercel.app/"><strong>Open the app</strong></a> &nbsp; · &nbsp;
  <a href="demo-data/merchants/panel_demo_electronics.csv">Sample CSV</a> &nbsp; · &nbsp;
  <a href="docs/readme/example-report.pdf">Example PDF</a> &nbsp; · &nbsp;
  <a href="#run-locally">Run locally</a>
</p>

[Merchant journey](#merchant-journey) · [Demo](#try-the-demo) · [Architecture](#architecture) · [Machine learning](#machine-learning) · [API](#api-reference) · [Reproduce the results](#reproduce-the-results)

## Win the merchant’s payment mix

An electronics shop sees an **83.3% payment success rate**. That average hides a much more specific problem. In the [sample ledger](demo-data/merchants/panel_demo_electronics.csv), every failed attempt was a QR payment above ₹2,000. Eight attempts timed out at the bank. Four exceeded a UPI limit.

| Ticket size | Attempts | Successful | Failed | Failure rate | Value of failed attempts |
| --- | ---: | ---: | ---: | ---: | ---: |
| Up to ₹2,000 | 18 | 18 | 0 | 0% | ₹0 |
| Above ₹2,000 | 54 | 42 | 12 | 22.2% | ₹1,08,567 |
| **All payments** | **72** | **60** | **12** | **16.7%** | **₹1,08,567** |

**For the merchant**, this narrows the investigation to large QR checkouts. A timeout calls for a different response from a credit or payment limit. The ledger cannot tell us whether a buyer retried, paid cash or left.

**For Paytm**, the question is how much of the merchant’s business it handles and whether that share changes after an intervention. All 72 attempts used UPI, yet two providers processed them.

![Paytm accounts for 41.67% of attempts and 43.18% of successful value. Other providers account for the rest.](docs/readme/provider-mix.svg)

The [PDF report](docs/readme/example-report.pdf) shows Paytm’s share **by count** (30 of 72 attempts, rounded to 41.7%). [Payment Mix](backend/src/main/java/com/example/merchantintelligence/service/PaymentMixAnalyticsService.java) also computes share **by successful value** (₹1,50,431 of ₹3,48,374). The sample identifies every provider. With partial attribution, the value calculation uses only identified successful payments and withholds the share below 30% coverage.

> **Prototype scope**
>
> All examples and model evaluations use synthetic data. Product activation is simulated. The project has no production Paytm or NPCI connection. A failed attempt is evidence of checkout friction. It cannot establish lost revenue or a move to cash.

## Merchant journey

```mermaid
flowchart TD
    A["Sign in and grant consent"] --> B["Import a statement or load the sample"]
    B --> C["Check rows, payment mix and settlement data"]
    C --> D["Run four Tribuo models"]
    D --> E{"Enough evidence for an action?"}
    E -->|No| F["Explain the hold or request better data"]
    E -->|Yes| G["Show the action, evidence and uncertainty"]
    G --> H{"Merchant decision"}
    H -->|Decline| I["Record rejection"]
    H -->|Approve| J["Save approval and baseline"]
    J --> K["Simulate activation"]
    K --> L["Compare a later ledger with the baseline"]
    classDef start fill:#102b50,stroke:#102b50,color:#fff
    classDef review fill:#e0f3ff,stroke:#1574bb,color:#092754
    classDef hold fill:#fff0db,stroke:#b75b19,color:#773708
    classDef result fill:#d8f5ee,stroke:#14836d,color:#07493d
    class A,D start
    class E,G,H review
    class F,I hold
    class J,L result
```

### Try the demo

1. **Start with an empty workspace.** [Open the app](https://paytmmerchantintelligence-frontend.vercel.app/) and sign in with Google, or [run locally](#run-locally) and select **Continue in Synthetic Demo Mode**. Existing transactions can change the results.
2. **Start analysis.** Grant consent for ledger analysis, aggregate AI processing and recommendations. Upload the [electronics CSV](output/downloads/Paytm_Merchant_Intelligence_Panel_Demo.csv).
3. **Select Analyze Business & Recommend.** In **Review insights**, look for the 12 failed payments and ₹7,999 still pending settlement. Those two figures describe different stages of a payment.
4. **Decide & track.** In the [example run](docs/readme/example-report.pdf), the model identified high-ticket retention and suggested reviewing UPI or credit EMI with **low confidence**. Check the failure reasons before deciding. EMI alone would leave the eight bank timeouts unexplained.
5. **Download analysis PDF.** The report preserves the evidence, model version, limitations and decision status. You can export while the decision is pending.

For a **simulated comparison** in a demo workspace, approve an eligible action and simulate activation. Under **Decide & track → C**, upload the [synthetic follow-up CSV](output/downloads/Paytm_Merchant_Intelligence_Post_Intervention_Demo.csv) and select **Measure Before/After Impact**. Its first payment is on 19 December 2026 at 10:24. For later activations, regenerate it from the project root using the actual activation time, for example `python3 scripts/generate_panel_demo.py --activated-at 2026-12-20T14:30:00`. This replaces the follow-up file with 28 days of simulated payments starting the next day. Keep synthetic files out of real workspaces. For real measurements, collect actual transactions after activation.

<details>
<summary>More scenarios and what to examine</summary>

| Sample | Question to ask |
| --- | --- |
| [Unknown provider](demo-data/merchants/unknown_provider.csv) | Can the app attribute Paytm share when the statement omits provider names? |
| [Settlement delay](demo-data/merchants/settlement_delay.csv) | Which collections succeeded but still need reconciliation? |
| [High volume, low Paytm share](demo-data/merchants/high_volume_low_paytm.csv) | How much of the identified volume goes through another provider? |
| [Healthy merchant](demo-data/merchants/no_action_required.csv) | Is there enough evidence to justify a change? |
| [Deterioration before](demo-data/interventions/deterioration_before.csv) and [after](demo-data/interventions/deterioration_after.csv) | Can a later period show a worse result? |
| [Sparse follow-up](demo-data/interventions/insufficient_data_after.csv) | Does the later file support a meaningful comparison? |

The **Explore Demo Datasets** gallery loads scenarios through the backend. Some gallery downloads use repository-relative links that may be unavailable on a frontend-only deployment. The CSV links above work from the repository.

</details>

### What each screen answers

| Screen | Merchant question | Implementation |
| --- | --- | --- |
| Overview and Analytics | How much came in, and when did failures increase? | [AnalyticsService](backend/src/main/java/com/example/merchantintelligence/service/AnalyticsService.java) and Chart.js |
| Transactions and reconciliation | Which reference, fee or settlement needs checking? | [ReconciliationService](backend/src/main/java/com/example/merchantintelligence/service/ReconciliationService.java) |
| Review insights | Which observations support the recommendation? | [EvidenceTraceabilityService](backend/src/main/java/com/example/merchantintelligence/service/EvidenceTraceabilityService.java) |
| Decide & track | What was approved and what changed later? | [ImpactWorkflowService](backend/src/main/java/com/example/merchantintelligence/service/ImpactWorkflowService.java) and [PDF export](backend/src/main/java/com/example/merchantintelligence/service/MerchantReportService.java) |
| Payment tools | How do method, provider and checkout flow differ? What might a fee cost? | [Payment mix](backend/src/main/java/com/example/merchantintelligence/service/PaymentMixAnalyticsService.java), [MDR scenarios](backend/src/main/java/com/example/merchantintelligence/service/MdrScenarioSimulatorService.java) and [weekly review](backend/src/main/java/com/example/merchantintelligence/service/WeeklyIntelligenceService.java) |
| Transaction Chat | Which day had the highest collections? How many payments failed? | [AssistantService](backend/src/main/java/com/example/merchantintelligence/service/AssistantService.java) |
| Growth Desk | Which synthetic merchants warrant internal follow-up? | [Role-restricted engagement tracking](backend/src/main/java/com/example/merchantintelligence/service/PaytmGrowthDeskService.java). Internal approval is separate from merchant consent and approval. |

**MDR example.** Merchant discount rate is the fee a merchant may pay to accept a payment. The sample report models a hypothetical 0.30% charge on successful UPI payments above ₹2,000 when monthly UPI volume exceeds ₹1 lakh. On ₹3,33,523 of qualifying payments, the calculation is ₹3,33,523 × 0.003 = **₹1,000.57**. The simulator also accepts custom assumptions or a reviewed [rate card](backend/src/main/java/com/example/merchantintelligence/service/MdrRateCardImportService.java). This example makes no claim about current pricing or regulation. The workflow excludes customer surcharges and bill splitting.

## Architecture

The browser calls a Spring Boot API. The API owns the database connection, business calculations and model execution. The four models run inside the Java process, so the core recommendation works without a chat API key.

```mermaid
flowchart TB
    UI["Vercel · Merchant workspace<br/>HTML, CSS, JavaScript and Chart.js"]
    UI <-->|"HTTPS · JSON, files and bearer JWT"| API
    subgraph Backend["Render · Spring Boot 3.4.5 / Java 17"]
        API["Spring Security and REST controllers"]
        API --> Data["Consent, import and analytics"]
        API --> Copilot["CopilotService"]
        API --> Chat["Transaction Chat"]
        Copilot --> ML["Feature extraction and Tribuo 4.3.2"]
        ML --> Plan["Reliability and action selection"]
        Plan --> Record["Evidence, approval and impact"]
        Data --> Repo["Spring Data JPA"]
        Copilot --> Repo
        Record --> Repo
        Chat --> Data
    end
    Repo <-->|"JDBC"| DB[("MySQL")]
    Bundle["Versioned model bundle"] --> ML
    Chat -.->|"Optional, separately enabled"| LLM["External language model"]
    classDef primary fill:#102b50,stroke:#102b50,color:#fff
    classDef accent fill:#d8f5ee,stroke:#14836d,color:#07493d
    class UI,API,DB primary
    class ML,Plan accent
```

| Layer | How it works |
| --- | --- |
| [Frontend](frontend/) | [HTML views](frontend/index.html) use hash navigation. [app.js](frontend/app.js) handles uploads, API requests and charts. [i18n.js](frontend/i18n.js) contains English, Hindi and Kannada translations. |
| [Access](backend/src/main/java/com/example/merchantintelligence/security/) | Google sign-in or enabled demo login issues a signed JWT. The API checks the token and resolves the active merchant. [ConsentService](backend/src/main/java/com/example/merchantintelligence/service/ConsentService.java) records the three permitted purposes and supports withdrawal and erasure. |
| [Import](backend/src/main/java/com/example/merchantintelligence/service/CsvImportService.java) | Accepts CSV or supported PDF statements up to 10 MB. CSV imports allow 2,000 rows, validate fields, report rejections and check duplicates. |
| [Storage](backend/src/main/java/com/example/merchantintelligence/model/) | JPA maps users, consents, transactions, recommendations, evidence, lifecycle events, baselines and later measurements to database tables. [SQL files](database/) document the schema and migrations. |
| [Decision services](backend/src/main/java/com/example/merchantintelligence/service/) | The copilot persists an action and supporting observations. The growth decision view adds provider coverage, ranked product options, missing information and commercial assumptions. |
| [Chat](backend/src/main/java/com/example/merchantintelligence/service/OpenAiCompatibleLlmClient.java) | The backend computes financial facts. Local answers are the default. External phrasing requires a server key and `app.llm.privacy-design-authorized=true`. The external provider has no role in training or running the four models. |

### What happens when a merchant clicks Analyze?

```mermaid
sequenceDiagram
    actor M as Merchant
    participant UI as Browser
    participant API as Spring API
    participant DB as MySQL
    participant ML as Tribuo
    M->>UI: Analyze Business & Recommend
    UI->>API: POST /api/copilot/analyze
    API->>DB: Check consent and resolve workspace
    alt Model bundle missing or corrupt
        API-->>UI: HTTP 503 with reason
    else Models ready and ledger available
        API->>DB: Load merchant collections
        DB-->>API: Transaction rows
        API->>ML: Extract and scale aggregate features
        ML-->>API: Segment, anomaly, opportunity, forecast and reliability
        API->>API: Compare options and check constraints
        API->>DB: Save recommendation and evidence
        API-->>UI: Return action or reason to hold
        UI-->>M: Show evidence and uncertainty
    end
```

The [approval service](backend/src/main/java/com/example/merchantintelligence/service/RecommendationLifecycleService.java) checks ownership and allowed state changes. Approval captures a baseline for comparison. An activation records a simulation in the prototype. It cannot provision a loan or change a merchant’s payment settings.

```mermaid
stateDiagram-v2
    [*] --> PENDING_APPROVAL
    PENDING_APPROVAL --> REJECTED : Decline
    PENDING_APPROVAL --> APPROVED : Approve and save baseline
    APPROVED --> ACTIVATED : Simulate activation
    ACTIVATED --> COMPLETED : Complete review
    REJECTED --> [*]
    COMPLETED --> [*]
```

## Machine learning

[Tribuo 4.3.2](backend/pom.xml) runs four models with distinct jobs. [MerchantIntelligenceEngine](backend/src/main/java/com/example/merchantintelligence/service/MerchantIntelligenceEngine.java) combines their predictions with verified ledger totals, suitability checks and business rules. The classifier predicts an opportunity category. The decision code selects the action to show.

| Model | Question | Recorded result on synthetic data |
| --- | --- | --- |
| K-means++ with four clusters | Which merchants have similar transaction patterns? | Test silhouette **0.2408**. Seed stability **0.7179** adjusted Rand index on calibration data. The groups overlap. |
| One-class SVM with RBF kernel | Does this profile look unusual among supported merchants? | **76.47%** precision and **52%** recall. The detector missed 24 of 50 labeled anomalies. |
| Multiclass logistic regression with AdaGrad | Is the opportunity high-ticket retention, settlement review, UPI growth or stable acceptance? | **96.09%** accuracy and **0.9607** macro F1 against the generator’s labels. |
| Linear SGD regression with Huber loss | What successful digital volume might the next 30 days bring? | Mean absolute error **₹16,377.30**, root mean squared error **₹25,313.81**, R² **0.8138**. |

![Synthetic test results. Per-class F1 ranges from 0.9206 to 1.0. The anomaly detector correctly flags 26 anomalous merchants, misses 24, flags 8 normal merchants and clears 70.](docs/readme/model-results.svg)

**Read the two charts separately.** The classifier assigns a category. The anomaly detector flags unusual behavior. A high score on the first task does not guarantee the second model will catch a particular problem. The nominal 80% forecast interval contained **73.44%** of test outcomes. These numbers describe synthetic evaluation only.

### Training and inference

1. [SyntheticMerchantTrainingGenerator](backend/src/main/java/com/example/merchantintelligence/ml/SyntheticMerchantTrainingGenerator.java) uses seed `20260417` to simulate 60 days for each of **640 merchants**, 160 per opportunity category. It varies ticket sizes, UPI usage, failures, settlements and growth. The [training CSV](backend/src/main/resources/ml/synthetic_merchant_training.csv) stores one row per merchant. The 72-row demo is a separate transaction file.
2. [MerchantFeatureExtractor](backend/src/main/java/com/example/merchantintelligence/ml/MerchantFeatureExtractor.java) uses days 1–30 for the inputs. The generator totals successful payments on days 31–60 for the forecast target. At runtime the extractor uses the merchant’s available collection history.
3. [MerchantModelTrainer](backend/src/main/java/com/example/merchantintelligence/ml/MerchantModelTrainer.java) shuffles merchants within each class and checks that the **384 training**, **128 calibration** and **128 test** merchants do not overlap. Time ordering applies within each merchant. The test set does not represent a later market period.
4. [FeatureScaler](backend/src/main/java/com/example/merchantintelligence/ml/FeatureScaler.java) learns scaling parameters on training merchants only. It log-transforms selected skewed inputs and standardizes them. K-means uses eight of the 16 features. The other models use 14.
5. [TribuoMlModelRegistry](backend/src/main/java/com/example/merchantintelligence/ml/TribuoMlModelRegistry.java) loads the [v2.1.0 bundle](backend/src/main/resources/ml/merchant-copilot-models-v2.1.0.bin) at startup. The [manifest](backend/src/main/resources/ml/model-manifest-v2.1.0.json) records feature order, preprocessing, thresholds, hyperparameters and results.

<details>
<summary>All 16 features and how to interpret reliability</summary>

| Feature group | Inputs |
| --- | --- |
| Volume (3) | Total successful value, monthly digital value estimate, successful UPI value |
| Mix (3) | UPI count share, UPI value share, card and other count share |
| Ticket size (4) | Mean, median, count above ₹2,000, share above ₹2,000 |
| Friction and trend (3) | Failed share, cancelled or abandoned share, recent growth |
| Settlement (2) | Average delay in hours, pending settlement amount |
| Repeat activity (1) | Share of attempts associated with repeat customer labels |

The extractor uses salted hashes to count repeated labels. The model receives numbers. Names and raw payment identifiers are excluded from the feature vector.

| Reliability | What the merchant should expect |
| --- | --- |
| `VALID` | The profile passes support checks. A suitable action still requires review. |
| `LOW_CONFIDENCE` | Sparse history, weak class separation or a profile near the training boundary can make the suggestion advisory. |
| `INSUFFICIENT_DATA` | Fewer than five valid transactions or fewer than two observed days prevent normal inference. |
| `UNSUPPORTED_PROFILE` | Extreme features or an excessive distance from the nearest cluster can trigger a safety hold. |

The [decision thresholds](backend/src/main/java/com/example/merchantintelligence/service/DecisionThresholds.java) are prototype settings. An unsupported profile is a reason to withhold advice, and a missing model is a service error. The app treats these cases separately.

</details>

## Run locally

Install Java 17, Maven, Docker with Compose, Python 3 and OpenSSL. The frontend is static. Node.js is needed only for frontend tests.

**1. Start MySQL and the API** from the repository root. These commands use the [local MySQL 8.4 service](docker-compose.yml) and temporary development secrets.

```bash
docker compose up -d mysql
docker compose logs -f mysql
```

When MySQL is ready for connections, press Ctrl+C to leave the log view. The database keeps running.

```bash
export AUTH_JWT_SECRET="$(openssl rand -hex 32)"
export APP_GATEWAY_ENCRYPTION_KEY="$(openssl rand -hex 32)"
export DEMO_LOGIN_ENABLED=true
cd backend
mvn spring-boot:run
```

**2. Serve the frontend** from another terminal at the repository root.

```bash
python3 -m http.server 5500 --directory frontend
```

**3. Open [localhost:5500](http://localhost:5500)** and choose **Continue in Synthetic Demo Mode**. Check [API health](http://localhost:8080/api/health) if the page cannot connect.

<details>
<summary>Deployment and troubleshooting</summary>

| Setting | Where to configure it |
| --- | --- |
| Frontend | Deploy [frontend/](frontend/) on Vercel. [config.js](frontend/config.js) chooses port 8080 locally and the Render URL elsewhere. [vercel.json](frontend/vercel.json) sets response headers. |
| API | [render.yaml](render.yaml) uses the [backend Dockerfile](backend/Dockerfile). Set `FRONTEND_ORIGIN` to the browser origin, including the scheme. The health probe checks `/api/health`. |
| Database | Supply `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` for a reachable MySQL instance. The prototype uses Hibernate schema updates. |
| Identity | Configure `GOOGLE_CLIENT_ID` and the authorized frontend origin for Google sign-in. The Render blueprint disables demo login. |
| Secrets | Set stable, private `AUTH_JWT_SECRET` and `APP_GATEWAY_ENCRYPTION_KEY` values on the host. Keep them out of the frontend and Git. |
| Models | `APP_ML_MODEL_PATH` overrides the packaged bundle. If analysis returns 503, check `GET /api/copilot/model-info` for the registry status, path and version. |

[application.properties](backend/src/main/resources/application.properties) supports environment variables and optional local `.env` files in the working directory or its parent. See [.env.example](.env.example) for available settings.

A healthy API can still have a missing model or an expired login. Check the browser’s request URL, the configured origin, sign-in status and active consent before retrying an upload.

</details>

## API reference

Routes are relative to `/api`. Send `Authorization: Bearer <token>` on authenticated requests. The [controllers](backend/src/main/java/com/example/merchantintelligence/controller/) and [DTOs](backend/src/main/java/com/example/merchantintelligence/dto/) define the request and response formats.

| Purpose | Routes |
| --- | --- |
| Health and sign-in | `GET /health`, `GET /auth/config`, `POST /auth/google`, `POST /auth/demo`, `GET /auth/me` |
| Consent | `GET /consent`, `POST /consent`, `DELETE /consent` |
| Statements | `POST /transactions/import` with multipart field `file`, `GET /transactions/search` |
| Analytics | `GET /dashboard`, `GET /analytics/period`, `GET /analytics/smart`, `GET /reconciliation` |
| Analysis | `POST /copilot/analyze`, `GET /copilot/growth-decision`, `GET /copilot/model-info` |
| Evidence | `GET /copilot/recommendations/{id}/evidence`, `GET /copilot/recommendations/{id}/audit` |
| Decisions | `POST /copilot/recommendations/{id}/{action}` where action is `approve`, `reject`, `activate` or `complete` |
| Impact | `GET /copilot/recommendations/{id}/baseline`, `POST /copilot/recommendations/{id}/impact/upload`, `POST /copilot/recommendations/{id}/impact/measure` |
| Export and chat | `GET /copilot/report/export`, `POST /assistant`, `GET /assistant/summary` |
| Payment tools | `GET /copilot/payment-mix`, `POST /copilot/mdr/simulate`, `POST /copilot/mdr/rate-cards/import` |
| Demo and internal tools | `GET /demo/scenarios`, `POST /demo/scenarios/{key}/load`, `GET /growth-desk/merchants`, `POST /growth-desk/engagements` |

## Reproduce the results

Run these commands from the repository root. The [backend tests](backend/src/test/java/com/example/merchantintelligence/) use an in-memory H2 database.

```bash
node --check frontend/config.js
node --check frontend/i18n.js
node --check frontend/app.js
node --test frontend/frontend.test.mjs
(cd backend && mvn test)
```

**Rebuild the panel example.** The [ledger generator](scripts/generate_panel_demo.py) writes matching CSVs for GitHub and the app. The [chart generator](scripts/generate_readme_charts.py) reads the ledger and manifest. The [report test](backend/src/test/java/com/example/merchantintelligence/service/PanelDemoReportExportTest.java) runs the copilot and PDFBox 3.0.4 export in an isolated test workspace.

```bash
python3 scripts/generate_panel_demo.py
python3 scripts/generate_readme_charts.py
(cd backend && mvn -Dtest=PanelDemoReportExportTest,Phase6IntegrationAndDecisionTest \
  -Dpanel.demo.report.path=target/panel-report.pdf test)
```

<details>
<summary>Run the independent benchmark or retrain the model bundle</summary>

The [independent benchmark](backend/src/main/java/com/example/merchantintelligence/ml/IndependentMerchantBenchmark.java) exercises ten additional synthetic profiles, including low volume, settlement delays, high failures and unusual behavior. Its stress cases are separate from the 128 test merchants in the manifest.

```bash
cd backend
mvn compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.example.merchantintelligence.ml.IndependentMerchantBenchmark
```

To train a fresh bundle from the same directory, write it to a separate output folder first. Compare the resulting manifest with the version in [resources/ml](backend/src/main/resources/ml/) before replacing any artifacts.

```bash
mkdir -p target/experiment
mvn compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.example.merchantintelligence.ml.MerchantModelTrainer \
  -Dexec.args=target/experiment
```

</details>

## What a pilot would need to prove

The prototype can show **where payments failed**, **which response it suggests** and **what changed afterward**. A pilot would need consented merchant histories, verified commercial terms and a comparison group to estimate how much volume an action actually retained. The most useful measures would be high-ticket success rate, Paytm’s share of identified successful value, provider coverage and the rate of unsuitable recommendations.

[One-page idea](docs/ONE_PAGE_HACKATHON_IDEA.md) · [Hackathon case study](docs/FINAL_HACKATHON_CASE_STUDY.md) · [Sample datasets](demo-data/) · [Model manifest](backend/src/main/resources/ml/model-manifest-v2.1.0.json)

## License and attribution

© 2026 Ziyad Parkar. The original code and documentation are available under the [MIT License](LICENSE). You may use, modify and distribute them, including commercially, provided you retain the copyright and permission notices in copies or substantial portions.

This is an independent hackathon prototype. The MIT License grants no rights to the Paytm name or [logo](frontend/assets/README.md). Third-party libraries retain their own licenses.
