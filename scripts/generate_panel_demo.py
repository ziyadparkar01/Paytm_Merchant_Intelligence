#!/usr/bin/env python3
"""Generate the panel baseline or a simulated follow-up for a given activation."""

import argparse
import csv
import random
from datetime import datetime, timedelta
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--activated-at", type=datetime.fromisoformat,
                        help="Generate only the simulated follow-up, using the activation shown in the app.")
    activation = parser.parse_args().activated_at
    anchor = datetime(2026, 12, 17, 20, 0)
    destinations = (Path("demo-data/merchants/panel_demo_electronics.csv"),
                    Path("frontend/demo/panel_demo_electronics.csv"))
    if activation:
        # Use the next full day after both activation and the panel baseline.
        start = max(activation.date(), anchor.date()) + timedelta(days=1)
        anchor = datetime.combine(start + timedelta(days=27), anchor.time())
        destinations = (Path("output/downloads/Paytm_Merchant_Intelligence_Post_Intervention_Demo.csv"),)
    rng = random.Random(anchor.toordinal() if activation else 20261220)
    rows = []
    for index in range(72):
        days_ago = index % 28
        at = anchor - timedelta(days=days_ago, hours=rng.randrange(0, 10), minutes=rng.randrange(60))
        high_ticket = index % 4 != 0
        amount = rng.randrange(4200, 11500) if high_ticket else rng.randrange(320, 1750)
        # The follow-up illustrates a hypothetical shift, not measured product impact.
        provider = "PAYTM" if index % 5 < (3 if activation else 2) else "OTHER_UPI_PROVIDER"
        failed = high_ticket and index % 9 in ((2,) if activation else (2, 5))
        pending = not failed and days_ago < 2 and index % 3 == 0
        flow = "PG_CHECKOUT" if index % 3 == 0 else "QR"
        rows.append({
            "reference_id": (f"SIM-POST-{start:%Y%m%d}-" if activation else "PANEL-SYN-") + f"{index + 1:04d}",
            "customer_label": f"Synthetic-Buyer-{index % 31 + 1:02d}",
            "payment_method": "UPI",
            "payment_channel": "PAYTM_UPI_QR" if provider == "PAYTM" else "OTHER_UPI_QR",
            "payment_provider": provider,
            "provider_source": "EXPLICIT_SOURCE",
            "payment_flow": flow,
            "merchant_category": "ELECTRONICS",
            "merchant_location_tier": "TIER_2",
            "amount": f"{amount}.00",
            "status": "FAILED" if failed else "SUCCESS",
            "failure_reason": "BANK_TIMEOUT" if failed and index % 2 else ("UPI_LIMIT_EXCEEDED" if failed else ""),
            "settlement_status": "NOT_APPLICABLE" if failed else ("PENDING_SETTLEMENT" if pending else "SETTLED"),
            "transaction_time": at.strftime("%Y-%m-%dT%H:%M:%S"),
            "settled_at": "" if failed or pending else (at + timedelta(hours=18 + index % 6)).strftime("%Y-%m-%dT%H:%M:%S"),
        })
    rows.sort(key=lambda row: row["transaction_time"], reverse=True)
    for destination in destinations:
        destination.parent.mkdir(parents=True, exist_ok=True)
        with destination.open("w", newline="", encoding="utf-8") as output:
            writer = csv.DictWriter(output, fieldnames=list(rows[0]), lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
        print(f"Wrote {len(rows)} synthetic rows to {destination}")


if __name__ == "__main__":
    main()
