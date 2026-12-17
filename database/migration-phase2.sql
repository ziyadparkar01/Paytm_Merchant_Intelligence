-- =============================================================================
-- Phase 2 migration (MySQL 8)
-- Run with the target schema selected first, e.g. USE merchant_intelligence;
--
-- Idempotent: MySQL 8 does not support ADD COLUMN IF NOT EXISTS, so every DDL
-- statement is guarded by an information_schema lookup and executed dynamically.
-- Re-running this script is safe; existing columns, tables and indexes are kept.
-- =============================================================================

-- copilot_recommendations: nullable columns with safe defaults (legacy rows stay valid)

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'supporting_evidence') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN supporting_evidence TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'ml_segment') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN ml_segment VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'opportunity_type') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN opportunity_type VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'anomaly_detected') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN anomaly_detected BOOLEAN NULL DEFAULT FALSE', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'anomaly_score') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN anomaly_score DOUBLE NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'confidence_score') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN confidence_score DOUBLE NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'projected_30d_volume_inr') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN projected_30d_volume_inr DECIMAL(12,2) NULL DEFAULT 0.00', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'forecast_lower_inr') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN forecast_lower_inr DECIMAL(12,2) NULL DEFAULT 0.00', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'forecast_upper_inr') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN forecast_upper_inr DECIMAL(12,2) NULL DEFAULT 0.00', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'actual_measured_impact_inr') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN actual_measured_impact_inr DECIMAL(12,2) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'observed_facts_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN observed_facts_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'possible_explanations_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN possible_explanations_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'top_features_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN top_features_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'model_version') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN model_version VARCHAR(32) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'analyzed_at') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN analyzed_at DATETIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'recommendation_category') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN recommendation_category VARCHAR(64) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'reliability_status') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN reliability_status VARCHAR(32) NULL DEFAULT ''VALID''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'data_quality_status') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN data_quality_status VARCHAR(32) NULL DEFAULT ''GOOD''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'eligibility_requirements') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN eligibility_requirements TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'possible_trade_offs') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN possible_trade_offs TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'structured_evidence_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN structured_evidence_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'comparison_alternatives_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN comparison_alternatives_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'approved_at') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN approved_at DATETIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'rejected_at') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN rejected_at DATETIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'activated_at') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN activated_at DATETIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'completed_at') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN completed_at DATETIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'last_action_by') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN last_action_by VARCHAR(128) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'transition_history_json') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN transition_history_json TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND COLUMN_NAME = 'large_upi_exposure_inr') = 0,
  'ALTER TABLE copilot_recommendations ADD COLUMN large_upi_exposure_inr DECIMAL(12,2) NULL DEFAULT 0.00', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- New index on (owner_sub, created_at); MySQL 8 has no CREATE INDEX IF NOT EXISTS.

SET @sql = IF((SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'copilot_recommendations' AND INDEX_NAME = 'idx_copilot_owner_created') = 0,
  'CREATE INDEX idx_copilot_owner_created ON copilot_recommendations (owner_sub, created_at)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- Immutable evidence and lifecycle audit tables (CREATE TABLE IF NOT EXISTS is idempotent).

CREATE TABLE IF NOT EXISTS recommendation_evidence (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recommendation_id BIGINT NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  merchant_id VARCHAR(64) NULL,
  model_version VARCHAR(32) NULL,
  reliability_status VARCHAR(32) NULL,
  data_quality_status VARCHAR(32) NULL,
  trace_json TEXT NULL,
  snapshot_json TEXT NULL,
  captured_at DATETIME NULL,
  INDEX idx_recommendation_evidence_reco_owner (recommendation_id, owner_sub)
);

CREATE TABLE IF NOT EXISTS recommendation_lifecycle_audit (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recommendation_id BIGINT NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  from_status VARCHAR(32) NULL,
  to_status VARCHAR(32) NOT NULL,
  occurred_at DATETIME NOT NULL,
  actor VARCHAR(128) NULL,
  note TEXT NULL,
  model_version VARCHAR(32) NULL,
  INDEX idx_lifecycle_audit_reco_owner_time (recommendation_id, owner_sub, occurred_at)
);
