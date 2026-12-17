# Paytm Merchant Growth Copilot

Java-native Machine Learning & DPDP-compliant Merchant Growth Copilot (`Payments — Win acceptance and engagement`). Analyzes uploaded merchant CSV/PDF transaction ledgers using **16 PII-free behavioral features** and an ensemble of **Oracle Tribuo 4.3.2** models trained in Java, separates **observed facts** from **possible explanations**, enforces **RBI/NPCI zero-surcharge & non-splitting guardrails**, and requires explicit **human-in-the-loop approval**.

> **Zero external LLM dependency for core intelligence:** Opportunity classification, clustering, anomaly detection, and 30-day trend forecasting run 100% on the serialized Java ML bundle (`merchant-copilot-models-v1.0.0.bin`). If the model bundle is missing or corrupt, analysis halts with HTTP `503 Service Unavailable` and zero hardcoded fallback rules.

---

## Architecture & ML Engine

1. **DPDP Consent (`GET / POST / DELETE /api/consent`):** Explicit opt-in before CSV/PDF upload or ML inference, plus 1-click consent revocation and full workspace erasure.
2. **CSV / PDF Statement Ingestion (`POST /api/transactions/import`):** Validates file size (`<= 10 MB`), format, and columns (`<= 2,000` rows per upload), reports per-row validation errors (`rejectedCount`, `rowErrors`, `normalizedSource`), and deduplicates within each user's isolated workspace.
3. **16-Feature PII-Free Vectorizer (`MerchantFeatureExtractor`):** Computes numerical metrics (`total_volume_inr`, `monthly_digital_volume_inr`, `upi_volume_inr`, `upi_count_share`, `upi_value_share`, `card_other_share`, `avg_ticket_inr`, `median_ticket_inr`, `high_ticket_over_2k_count`, `high_ticket_over_2k_share`, `failed_share`, `cancelled_abandoned_share`, `recent_growth_rate`, `avg_settlement_delay_hours`, `pending_settlement_inr`, `repeat_customer_frequency` via per-call salted SHA-256). No raw customer names, phones, emails, or VPAs enter ML models or responses.
4. **Java ML Models (`Oracle Tribuo 4.3.2`, `MerchantModelTrainer`):**
   - **Merchant Segmentation:** `KMeansTrainer` (`K = 4`, Euclidean, K-Means++ initialization) -> Test Silhouette `0.2847`
   - **Anomaly Detection:** `LibSVMAnomalyTrainer` (One-Class SVM, RBF kernel trained strictly on expected profiles) -> Test F1 `0.8602` (`Precision 0.8333`, `Recall 0.8889`, `FPR 0.1569`)
   - **Opportunity Classification:** `LinearSGDTrainer` (`LogMulticlass` + `AdaGrad`) -> Test Accuracy `0.9792`, Macro-F1 `0.9791`
   - **30-Day Trend Forecast:** `LinearSGDTrainer` (`SquaredLoss` + `AdaGrad`) -> Test RMSE `₹8,667.29`, MAE `₹6,859.57`, R² `0.9604` (reported with ±80% uncertainty band)
   - *Dataset Disclaimer:* Trained and evaluated on an 80/20 held-out split (`384` train / `96` test) of `SYNTHETIC_GENERATOR_V1` (`backend/src/main/resources/ml/synthetic_merchant_training.csv`, `480` total synthetic anonymized merchant feature rows). Not evaluated on live Paytm production data.
5. **Human-in-the-Loop & Compliance (`ComplianceGuardrail`, `CopilotController`):** Programmatically blocks surcharge or bill-splitting text; separates *Observed Facts* vs *Possible Explanations*, and separates *Projected Impact (model estimate)* vs *Actual Measured Impact* across `PENDING_APPROVAL` → `APPROVED` → `ACTIVATED` → `COMPLETED` / `REJECTED`.

---

## Synthetic Demo Datasets

Regenerate clearly labeled synthetic merchant CSVs under `demo-data/`:
```bash
python3 scripts/generate_merchant_demo_csvs.py
```
- `demo-data/paytm_electronics_at_risk.csv` — 48 synthetic rows, high-ticket electronics profile (`HIGH_TICKET_RETENTION` / `UPI_EMI`, >₹1L/mo UPI, elevated >₹2k failures/cancellations).
- `demo-data/paytm_kirana_exempt.csv` — 144 synthetic rows, low-ticket neighborhood kirana profile (`STABLE_HEALTHY_ACCEPTANCE` / `NO_ACTION_EXEMPT`, <₹1L/mo UPI).

---

## Retrain ML Models (Optional — Bundle Included)

```bash
cd backend && mvn -q compile && mvn -q org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
  -Dexec.mainClass=com.example.merchantintelligence.ml.MerchantModelTrainer \
  -Dexec.args="src/main/resources/ml"
```

---

## Run Locally & Verify

### 1. Run Backend (No `LLM_API_KEY` Required)
```bash
export AUTH_JWT_SECRET=change-this-32-byte-jwt-signing-secret
export APP_GATEWAY_ENCRYPTION_KEY=change-this-32-byte-gateway-aes-key
export DEMO_LOGIN_ENABLED=true
cd backend && mvn spring-boot:run
```

### 2. Run Frontend
```bash
cd frontend && python3 -m http.server 5500
```
Open `http://localhost:5500`.

### 3. Run Automated Tests & Checks
```bash
node --check frontend/config.js && node --check frontend/app.js
cd backend && mvn test
```
All `41` JUnit & Spring Boot MockMvc tests run against an isolated H2 database (`test` profile).
