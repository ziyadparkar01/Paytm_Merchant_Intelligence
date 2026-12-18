-- Phase 5: Payment Mix & Commercial Intelligence schema migration
-- Compatible with MySQL 8 / TiDB Cloud and H2 (via JPA).

ALTER TABLE transactions
  ADD COLUMN IF NOT EXISTS payment_provider VARCHAR(40) NULL,
  ADD COLUMN IF NOT EXISTS provider_source VARCHAR(32) NULL,
  ADD COLUMN IF NOT EXISTS provider_classification_confidence VARCHAR(16) NULL,
  ADD COLUMN IF NOT EXISTS merchant_category VARCHAR(64) NULL,
  ADD COLUMN IF NOT EXISTS merchant_location_tier VARCHAR(32) NULL;

CREATE INDEX IF NOT EXISTS idx_transactions_provider ON transactions (payment_provider);

ALTER TABLE recommendation_baseline_snapshots
  ADD COLUMN IF NOT EXISTS paytm_share_pct DOUBLE NULL,
  ADD COLUMN IF NOT EXISTS other_provider_share_pct DOUBLE NULL,
  ADD COLUMN IF NOT EXISTS unknown_provider_share_pct DOUBLE NULL,
  ADD COLUMN IF NOT EXISTS provider_attribution_coverage_pct DOUBLE NULL,
  ADD COLUMN IF NOT EXISTS paytm_attributed_count BIGINT NULL,
  ADD COLUMN IF NOT EXISTS paytm_attributed_value_inr DECIMAL(12,2) NULL;
