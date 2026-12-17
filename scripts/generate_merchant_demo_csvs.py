#!/usr/bin/env python3
"""
Generates two synthetic, PII-free Paytm merchant CSV datasets for the hackathon demo:
  1. demo-data/paytm_electronics_at_risk.csv -> High-ticket electronics merchant >₹1L/mo UPI
     with substantial >₹2,000 UPI volume, near-threshold ₹1,850-₹1,999 clustering, and >₹2k failures.
  2. demo-data/paytm_kirana_exempt.csv -> Small neighborhood kirana shop <₹1L/mo UPI, <₹500 tickets.
"""

import csv
import os
import random
from datetime import datetime, timedelta


def write_csv(path, rows):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    fieldnames = [
        "reference_id",
        "customer_label",
        "payment_method",
        "payment_channel",
        "amount",
        "status",
        "failure_reason",
        "settlement_status",
        "fee_amount",
        "transaction_time",
    ]
    with open(path, "w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=fieldnames)
        writer.writeheader()
        writer.writerows(rows)


def generate_at_risk_electronics(rng, anchor_date):
    rows = []
    idx = 1

    # 34 large UPI receipts (> ₹2,000) in latest 30 days (~₹1.9L+)
    for i in range(34):
        days_ago = rng.randint(0, 29)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.choice([11, 13, 15, 18, 19, 20]), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(2450, 14800), 2)
        failed = i < 5  # 5 failed high-ticket UPI attempts showing cash-flight friction
        status = "FAILED" if failed else "SUCCESS"
        failure_reason = rng.choice(["BANK_TIMEOUT", "UPI_LIMIT_EXCEEDED", "ISSUER_DECLINED"]) if failed else ""
        settlement = "NOT_APPLICABLE" if failed else ("PENDING_SETTLEMENT" if days_ago <= 2 or i % 4 == 0 else "SETTLED")
        rows.append({
            "reference_id": f"PTM-EL-{idx:04d}",
            "customer_label": f"Buyer-{100 + (i % 22)}",
            "payment_method": "UPI",
            "payment_channel": rng.choice(["PAYTM_UPI_QR", "PAYTM_SOUNDBOX_UPI"]),
            "amount": f"{amount:.2f}",
            "status": status,
            "failure_reason": failure_reason,
            "settlement_status": settlement,
            "fee_amount": "0.00",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    # 8 near-threshold UPI receipts (₹1,850 - ₹1,995) showing threshold hesitation
    for i in range(8):
        days_ago = rng.randint(0, 25)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(12, 20), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(1850, 1995), 2)
        rows.append({
            "reference_id": f"PTM-EL-{idx:04d}",
            "customer_label": f"Buyer-{200 + i}",
            "payment_method": "UPI",
            "payment_channel": "PAYTM_UPI_QR",
            "amount": f"{amount:.2f}",
            "status": "SUCCESS",
            "failure_reason": "",
            "settlement_status": "SETTLED",
            "fee_amount": "0.00",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    # 95 everyday UPI accessories/service tickets (₹250 - ₹1,650) + 23 Card/NetBanking receipts
    for i in range(95):
        days_ago = rng.randint(0, 45)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(10, 21), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(250, 1650), 2)
        rows.append({
            "reference_id": f"PTM-EL-{idx:04d}",
            "customer_label": f"Buyer-{300 + (i % 45)}",
            "payment_method": "UPI",
            "payment_channel": rng.choice(["PAYTM_UPI_QR", "PAYTM_SOUNDBOX_UPI", "GPAY_UPI"]),
            "amount": f"{amount:.2f}",
            "status": "SUCCESS",
            "failure_reason": "",
            "settlement_status": "PENDING_SETTLEMENT" if days_ago == 0 else "SETTLED",
            "fee_amount": "0.00",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    for i in range(23):
        days_ago = rng.randint(1, 40)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(11, 20), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(1800, 12500), 2)
        fee = round(amount * 0.0185, 2)
        rows.append({
            "reference_id": f"PTM-EL-{idx:04d}",
            "customer_label": f"Buyer-{400 + i}",
            "payment_method": "CARD",
            "payment_channel": "CREDIT_CARD",
            "amount": f"{amount:.2f}",
            "status": "SUCCESS",
            "failure_reason": "",
            "settlement_status": "SETTLED",
            "fee_amount": f"{fee:.2f}",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    rows.sort(key=lambda r: r["transaction_time"], reverse=True)
    return rows


def generate_kirana_exempt(rng, anchor_date):
    rows = []
    for idx in range(1, 76):
        days_ago = rng.randint(0, 35)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(8, 21), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(45, 480), 2)
        rows.append({
            "reference_id": f"PTM-KR-{idx:04d}",
            "customer_label": f"Buyer-{500 + (idx % 30)}",
            "payment_method": "UPI",
            "payment_channel": rng.choice(["PAYTM_SOUNDBOX_UPI", "PAYTM_UPI_QR"]),
            "amount": f"{amount:.2f}",
            "status": "SUCCESS",
            "failure_reason": "",
            "settlement_status": "PENDING_SETTLEMENT" if days_ago == 0 else "SETTLED",
            "fee_amount": "0.00",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
    rows.sort(key=lambda r: r["transaction_time"], reverse=True)
    return rows


def main():
    rng = random.Random(20261220)
    anchor = datetime(2026, 12, 17, 18, 0, 0)

    el_rows = generate_at_risk_electronics(rng, anchor)
    kr_rows = generate_kirana_exempt(rng, anchor)

    write_csv("demo-data/paytm_electronics_at_risk.csv", el_rows)
    write_csv("demo-data/paytm_kirana_exempt.csv", kr_rows)

    el_upi_gt2k = sum(float(r["amount"]) for r in el_rows if r["payment_method"] == "UPI" and r["status"] == "SUCCESS" and float(r["amount"]) > 2000)
    el_upi_total = sum(float(r["amount"]) for r in el_rows if r["payment_method"] == "UPI" and r["status"] == "SUCCESS")
    kr_upi_total = sum(float(r["amount"]) for r in kr_rows)
    print(f"Generated paytm_electronics_at_risk.csv: {len(el_rows)} rows, total UPI=₹{el_upi_total:,.2f}, UPI >2k=₹{el_upi_gt2k:,.2f}")
    print(f"Generated paytm_kirana_exempt.csv: {len(kr_rows)} rows, total UPI=₹{kr_upi_total:,.2f}")


if __name__ == "__main__":
    main()
