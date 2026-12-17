-- =============================================================================
-- Phase 3 migration (MySQL 8) — Before/After Impact Measurement
-- Idempotent: safe to re-run against existing Phase 1 / Phase 2 schemas.
-- =============================================================================

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'transactions' AND COLUMN_NAME = 'import_batch_id') = 0,
  'ALTER TABLE transactions ADD COLUMN import_batch_id VARCHAR(64) NULL, ADD INDEX idx_transactions_import_batch (import_batch_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS recommendation_baseline_snapshots (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recommendation_id BIGINT NOT NULL UNIQUE,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  source_batch_id VARCHAR(64) NULL,
  captured_at DATETIME NOT NULL,
  measurement_start DATETIME NULL,
  measurement_end DATETIME NULL,
  available BOOLEAN NOT NULL,
  unavailable_reason VARCHAR(500) NULL,
  transaction_count BIGINT NOT NULL,
  total_volume_inr DECIMAL(12,2) NULL,
  successful_volume_inr DECIMAL(12,2) NULL,
  failed_volume_inr DECIMAL(12,2) NULL,
  success_rate_pct DOUBLE NULL,
  failure_rate_pct DOUBLE NULL,
  upi_share_pct DOUBLE NULL,
  card_other_share_pct DOUBLE NULL,
  avg_ticket_inr DECIMAL(12,2) NULL,
  high_ticket_count BIGINT NOT NULL,
  high_ticket_failure_rate_pct DOUBLE NULL,
  pending_settlement_inr DECIMAL(12,2) NULL,
  avg_settlement_delay_hours DOUBLE NULL,
  settlement_metrics_available BOOLEAN NOT NULL,
  model_version VARCHAR(32) NULL,
  recommendation_category VARCHAR(64) NULL,
  reliability_status VARCHAR(32) NULL,
  data_quality_status VARCHAR(32) NULL,
  INDEX idx_baseline_merchant_owner (merchant_id, owner_sub),
  CONSTRAINT fk_baseline_recommendation FOREIGN KEY (recommendation_id) REFERENCES copilot_recommendations(id)
);

CREATE TABLE IF NOT EXISTS recommendation_interventions (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recommendation_id BIGINT NOT NULL UNIQUE,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  description VARCHAR(300) NOT NULL,
  recommendation_category VARCHAR(64) NULL,
  intervention_status VARCHAR(24) NOT NULL,
  approved_at DATETIME NULL,
  activated_at DATETIME NULL,
  completed_at DATETIME NULL,
  measurement_start DATETIME NULL,
  measurement_end DATETIME NULL,
  baseline_snapshot_id BIGINT NULL,
  post_batch_id VARCHAR(64) NULL,
  notes TEXT NULL,
  INDEX idx_intervention_merchant_owner (merchant_id, owner_sub),
  CONSTRAINT fk_intervention_recommendation FOREIGN KEY (recommendation_id) REFERENCES copilot_recommendations(id)
);

CREATE TABLE IF NOT EXISTS post_intervention_batches (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  batch_id VARCHAR(64) NOT NULL UNIQUE,
  recommendation_id BIGINT NOT NULL,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  content_sha256 VARCHAR(64) NOT NULL,
  original_filename VARCHAR(255) NULL,
  uploaded_at DATETIME NOT NULL,
  measurement_start DATETIME NULL,
  measurement_end DATETIME NULL,
  valid_row_count INT NOT NULL,
  inserted_count INT NOT NULL,
  duplicate_skipped_count INT NOT NULL,
  rejected_count INT NOT NULL,
  currency VARCHAR(16) NOT NULL,
  schema_signature VARCHAR(120) NULL,
  UNIQUE KEY uk_post_batch_reco_hash (recommendation_id, content_sha256),
  INDEX idx_post_batch_reco_owner (recommendation_id, owner_sub),
  CONSTRAINT fk_post_batch_recommendation FOREIGN KEY (recommendation_id) REFERENCES copilot_recommendations(id)
);

CREATE TABLE IF NOT EXISTS recommendation_impact_measurements (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recommendation_id BIGINT NOT NULL,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  baseline_snapshot_id BIGINT NULL,
  post_batch_id VARCHAR(64) NULL,
  calculation_version VARCHAR(32) NOT NULL,
  comparability_status VARCHAR(32) NOT NULL,
  measured_at DATETIME NOT NULL,
  payload_json TEXT NOT NULL,
  INDEX idx_impact_reco_owner_time (recommendation_id, owner_sub, measured_at),
  INDEX idx_impact_merchant_owner_time (merchant_id, owner_sub, measured_at),
  CONSTRAINT fk_impact_recommendation FOREIGN KEY (recommendation_id) REFERENCES copilot_recommendations(id)
);
