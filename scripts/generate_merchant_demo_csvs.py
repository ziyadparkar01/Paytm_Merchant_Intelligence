#!/usr/bin/env python3
"""
Generates two clearly labeled SYNTHETIC, PII-free Paytm merchant CSV datasets for demo & testing:
  1. demo-data/paytm_electronics_at_risk.csv -> High-ticket electronics retailer (>₹1L/mo UPI,
     high >₹2,000 share, elevated high-ticket failure & cancellation friction, mild softening trend).
  2. demo-data/paytm_kirana_exempt.csv -> Everyday neighborhood kirana/grocery store (<₹1L/mo UPI,
     frequent low-ticket UPI receipts, very low failures, steady acceptance).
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

    # 24 large UPI receipts (> ₹2,000) weighted heavier in earlier fortnight to show digital softening
    for i in range(24):
        days_ago = rng.randint(15, 29) if i < 16 else rng.randint(1, 14)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.choice([11, 13, 15, 18, 19, 20]), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(2800, 7400), 2)
        if i < 4:
            status = "FAILED"
            failure_reason = rng.choice(["BANK_TIMEOUT", "UPI_LIMIT_EXCEEDED", "ISSUER_DECLINED"])
        elif i < 7:
            status = "FAILED"
            failure_reason = "CUSTOMER_CANCELLED"
        else:
            status = "SUCCESS"
            failure_reason = ""
        settlement = "NOT_APPLICABLE" if status == "FAILED" else ("PENDING_SETTLEMENT" if days_ago <= 1 else "SETTLED")
        rows.append({
            "reference_id": f"SYNTH-EL-{idx:04d}",
            "customer_label": f"SynthBuyer-{100 + (i % 18)}",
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

    # 6 near-threshold UPI receipts (₹1,850 - ₹1,995) showing >₹2k threshold hesitation
    for i in range(6):
        days_ago = rng.randint(4, 26)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(12, 20), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(1850, 1995), 2)
        rows.append({
            "reference_id": f"SYNTH-EL-{idx:04d}",
            "customer_label": f"SynthBuyer-{200 + i}",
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

    # 12 everyday accessory/service UPI tickets (₹650 - ₹1,650)
    for i in range(12):
        days_ago = rng.randint(3, 28)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(10, 21), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(650, 1650), 2)
        failed = i == 0
        rows.append({
            "reference_id": f"SYNTH-EL-{idx:04d}",
            "customer_label": f"SynthBuyer-{300 + i}",
            "payment_method": "UPI",
            "payment_channel": rng.choice(["PAYTM_UPI_QR", "PAYTM_SOUNDBOX_UPI"]),
            "amount": f"{amount:.2f}",
            "status": "FAILED" if failed else "SUCCESS",
            "failure_reason": "GATEWAY_TIMEOUT" if failed else "",
            "settlement_status": "NOT_APPLICABLE" if failed else "SETTLED",
            "fee_amount": "0.00",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    # 6 high-value Card receipts
    for i in range(6):
        days_ago = rng.randint(10, 27)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(11, 20), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(2600, 5800), 2)
        failed = i == 0
        fee = 0.0 if failed else round(amount * 0.0185, 2)
        rows.append({
            "reference_id": f"SYNTH-EL-{idx:04d}",
            "customer_label": f"SynthBuyer-{400 + i}",
            "payment_method": "CARD",
            "payment_channel": "CREDIT_CARD",
            "amount": f"{amount:.2f}",
            "status": "FAILED" if failed else "SUCCESS",
            "failure_reason": "3DS_AUTH_DROPPED" if failed else "",
            "settlement_status": "NOT_APPLICABLE" if failed else "SETTLED",
            "fee_amount": f"{fee:.2f}",
            "transaction_time": dt.strftime("%Y-%m-%dT%H:%M:%S"),
        })
        idx += 1

    rows.sort(key=lambda r: r["transaction_time"], reverse=True)
    return rows


def generate_kirana_exempt(rng, anchor_date):
    rows = []
    for idx in range(1, 145):
        days_ago = rng.randint(0, 14) if idx <= 80 else rng.randint(15, 29)
        dt = anchor_date - timedelta(days=days_ago)
        dt = dt.replace(hour=rng.randint(7, 21), minute=rng.randint(0, 59), second=0)
        amount = round(rng.uniform(55, 490), 2)
        failed = idx == 12
        rows.append({
            "reference_id": f"SYNTH-KR-{idx:04d}",
            "customer_label": f"SynthRegular-{500 + (idx % 95)}",
            "payment_method": "UPI",
            "payment_channel": rng.choice(["PAYTM_SOUNDBOX_UPI", "PAYTM_UPI_QR"]),
            "amount": f"{amount:.2f}",
            "status": "FAILED" if failed else "SUCCESS",
            "failure_reason": "USER_CANCELLED" if failed else "",
            "settlement_status": "NOT_APPLICABLE" if failed else ("PENDING_SETTLEMENT" if days_ago == 0 else "SETTLED"),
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
    kr_upi_total = sum(float(r["amount"]) for r in kr_rows if r["status"] == "SUCCESS")
    print(f"Generated synthetic paytm_electronics_at_risk.csv: {len(el_rows)} rows, total UPI=₹{el_upi_total:,.2f}, UPI >2k=₹{el_upi_gt2k:,.2f}")
    print(f"Generated synthetic paytm_kirana_exempt.csv: {len(kr_rows)} rows, total UPI=₹{kr_upi_total:,.2f}")


if __name__ == "__main__":
    main()
