# Synthetic Demo Dataset Pack (`SYNTHETIC_DEMONSTRATION_DATA`)

All datasets in this folder are **100% synthetic, deterministic, PII-free** CSV files generated with fixed seeds for demonstrating **Paytm Merchant Growth Intelligence**.

For the panel demo, use `merchants/panel_demo_electronics.csv`. It has 72 synthetic transactions over 28 days, explicit provider and flow fields, and high-value UPI failures. Regenerate it with `python3 scripts/generate_panel_demo.py` from the repository root. The script also writes a matching copy to `frontend/demo/` for the app's one-click loader.

- **Merchants (`merchants/`):**
  - `healthy_high_paytm.csv` — 45 txns, high Paytm share & healthy acceptance.
  - `high_volume_low_paytm.csv` — 50 txns, high UPI/Card volume with low Paytm share.
  - `unknown_provider.csv` — 40 txns, 25% provider attribution coverage (demonstrates coverage gating & `UNKNOWN` handling).
  - `card_opportunity.csv` — 44 txns, high card & POS counter volume.
  - `high_ticket_failure.csv` — 48 txns, >₹2,000 checkout failures on PG/Payment Links.
  - `settlement_delay.csv` — 42 txns, elevated settlement delays & pending holds.
  - `no_action_required.csv` — 40 txns, 100% healthy acceptance (`NO_ACTION_REQUIRED`).
- **Interventions (`interventions/`):**
  - `improvement_before.csv` & `improvement_after.csv` — Positive observed pre/post shift.
  - `deterioration_before.csv` & `deterioration_after.csv` — Negative observed pre/post shift.
  - `insufficient_data_after.csv` — 3 rows (`INSUFFICIENT_DATA` gate).
- **Commercial (`commercial/`):**
  - `mdr_illustrative_rate_card.csv` — `ILLUSTRATIVE SYNTHETIC COMMERCIAL ASSUMPTIONS` rate card for `POST /api/copilot/mdr/rate-cards/import`.
