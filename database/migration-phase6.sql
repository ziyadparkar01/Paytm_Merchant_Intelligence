-- Phase 6: Payment Flow, Loadable MDR Rate Cards, and Paytm Growth Desk Engagements
-- Compatible with MySQL 8 / TiDB Cloud and H2 (via JPA).

ALTER TABLE transactions
  ADD COLUMN IF NOT EXISTS payment_flow VARCHAR(32) NULL;

CREATE TABLE IF NOT EXISTS mdr_rate_cards (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_sub VARCHAR(128) NOT NULL,
  rate_card_id VARCHAR(64) NOT NULL,
  version VARCHAR(32) NOT NULL,
  merchant_category VARCHAR(64) NOT NULL,
  payment_method VARCHAR(32) NOT NULL,
  payment_flow VARCHAR(32) NOT NULL,
  mdr_bps DECIMAL(10,4) NOT NULL,
  fixed_fee_inr DECIMAL(12,2) NULL,
  gst_rate_pct DECIMAL(6,2) NULL,
  effective_from DATE NOT NULL,
  effective_to DATE NULL,
  rate_source VARCHAR(120) NOT NULL,
  approval_status VARCHAR(32) NOT NULL,
  synthetic_illustrative BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME NOT NULL,
  reviewed_at DATETIME NULL,
  reviewed_by VARCHAR(128) NULL,
  UNIQUE KEY uk_rate_card_id_version (rate_card_id, version),
  INDEX idx_rate_card_owner_status (owner_sub, approval_status),
  INDEX idx_rate_card_lookup (merchant_category, payment_method, payment_flow)
);

CREATE TABLE IF NOT EXISTS growth_engagements (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  merchant_id VARCHAR(64) NOT NULL,
  owner_sub VARCHAR(128) NOT NULL,
  opportunity_class VARCHAR(64) NOT NULL,
  product_fit VARCHAR(64) NOT NULL,
  engagement_status VARCHAR(32) NOT NULL,
  action_plan TEXT NULL,
  notes TEXT NULL,
  updated_by VARCHAR(128) NOT NULL,
  updated_at DATETIME NOT NULL,
  UNIQUE KEY uk_growth_merchant_owner (merchant_id, owner_sub),
  INDEX idx_growth_status (engagement_status)
);
