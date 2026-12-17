CREATE DATABASE IF NOT EXISTS merchant_intelligence;
USE merchant_intelligence;

CREATE TABLE IF NOT EXISTS transactions (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  merchant_id VARCHAR(64) NOT NULL DEFAULT 'DEMO_STORE',
  reference_id VARCHAR(64) NOT NULL UNIQUE,
  customer_label VARCHAR(120) NOT NULL,
  payment_method VARCHAR(40) NOT NULL,
  payment_channel VARCHAR(60) NULL,
  amount DECIMAL(12,2) NOT NULL,
  fee_amount DECIMAL(12,2) NULL,
  settled_amount DECIMAL(12,2) NULL,
  status VARCHAR(30) NOT NULL,
  failure_reason VARCHAR(120) NULL,
  settlement_status VARCHAR(40) NULL,
  settlement_batch_id VARCHAR(64) NULL,
  transaction_time DATETIME NOT NULL,
  settled_at DATETIME NULL,
  INDEX idx_transactions_merchant (merchant_id),
  INDEX idx_transactions_time (transaction_time),
  INDEX idx_transactions_status (status),
  INDEX idx_transactions_method (payment_method),
  INDEX idx_transactions_settlement (settlement_status)
);

CREATE TABLE IF NOT EXISTS merchant_users (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  google_sub VARCHAR(128) NOT NULL UNIQUE,
  email VARCHAR(180) NOT NULL UNIQUE,
  full_name VARCHAR(150) NOT NULL,
  picture_url VARCHAR(500) NULL,
  merchant_name VARCHAR(150) NOT NULL,
  active_merchant_id VARCHAR(64) NULL,
  auth_provider VARCHAR(30) NOT NULL,
  created_at DATETIME NOT NULL,
  last_login_at DATETIME NOT NULL
);

CREATE TABLE IF NOT EXISTS gateway_connections (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_sub VARCHAR(128) NOT NULL,
  provider VARCHAR(40) NOT NULL,
  merchant_id VARCHAR(64) NOT NULL,
  display_name VARCHAR(120) NOT NULL,
  masked_key_hint VARCHAR(64) NULL,
  encrypted_secret TEXT NULL,
  status VARCHAR(30) NOT NULL,
  last_synced_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  UNIQUE KEY uk_owner_merchant (owner_sub, merchant_id)
);

CREATE TABLE IF NOT EXISTS merchant_consents (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_sub VARCHAR(128) NOT NULL UNIQUE,
  consent_version VARCHAR(32) NOT NULL,
  transaction_analysis_allowed BOOLEAN NOT NULL,
  anonymized_ai_processing_allowed BOOLEAN NOT NULL,
  action_recommendations_allowed BOOLEAN NOT NULL,
  granted_at DATETIME NULL,
  revoked_at DATETIME NULL
);

CREATE TABLE IF NOT EXISTS copilot_recommendations (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  eligible_above_1l BOOLEAN NOT NULL,
  monthly_upi_volume DECIMAL(12,2) NOT NULL,
  large_upi_count BIGINT NOT NULL,
  large_upi_volume DECIMAL(12,2) NOT NULL,
  at_risk_count BIGINT NOT NULL,
  at_risk_volume DECIMAL(12,2) NOT NULL,
  projected_mdr_cost DECIMAL(12,2) NOT NULL,
  risk_level VARCHAR(16) NOT NULL,
  why_explanation TEXT NOT NULL,
  recommended_action VARCHAR(40) NOT NULL,
  action_title VARCHAR(180) NOT NULL,
  action_rationale TEXT NOT NULL,
  merchant_benefit_summary TEXT NOT NULL,
  projected_retained_monthly_inr DECIMAL(12,2) NOT NULL,
  compliance_notes VARCHAR(400) NOT NULL,
  model_used VARCHAR(80) NOT NULL,
  status VARCHAR(24) NOT NULL,
  execution_outcome TEXT NULL,
  created_at DATETIME NOT NULL,
  decided_at DATETIME NULL,
  INDEX idx_copilot_merchant_created (merchant_id, created_at)
);
