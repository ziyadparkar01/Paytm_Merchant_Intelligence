# Judge Demo CSVs (`SYNTHETIC_DEMONSTRATION_DATA`)

Only the files needed for the live judge demo are kept here and in `output/downloads/`:

1. **Before (Hero Electronics Merchant):**
   - `output/downloads/Paytm_Merchant_Intelligence_Panel_Demo.csv` (identical copy at `demo-data/merchants/panel_demo_electronics.csv`)
   - 72 synthetic transactions over 28 days with 12 high-ticket QR failures above ₹2,000 (8 `BANK_TIMEOUT`, 4 `UPI_LIMIT_EXCEEDED`), 100% provider & flow coverage, and Capture vs. Hold split.
2. **After (Post-Intervention Follow-Up Batch):**
   - `output/downloads/Paytm_Merchant_Intelligence_Post_Intervention_Demo.csv`
   - 72 follow-up transactions after activation for the Before/After Impact comparison workflow.
3. **Healthy Zero-MDR Kirana Contrast (Optional):**
   - `demo-data/paytm_kirana_exempt.csv`
   - 144 low-ticket QR/Soundbox transactions demonstrating that both Copilot and Growth Desk return `NO_ACTION_REQUIRED` instead of pitching unnecessary commercial products.
