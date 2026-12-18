"""Build the GitHub README charts from the panel ledger and Tribuo manifest."""
import csv
import json
from decimal import Decimal
from html import escape
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'docs' / 'readme'
INK, BLUE, MUTED, TRACK = '#092754', '#0962cc', '#475f79', '#e4edf7'
CYAN, ORANGE = '#42d7ff', '#ff9769'


class Chart:
    def __init__(self, height, title, bg='#f5f9ff'):
        self.lines = [
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1120 {height}" role="img">',
            f'<title>{escape(title)}</title>',
            f'<rect width="1120" height="{height}" rx="24" fill="{bg}"/>',
            '<g font-family="Arial, Helvetica, sans-serif">',
        ]

    def text(self, x, y, value, size=20, color=INK, weight=400, align='start'):
        self.lines.append(f'<text x="{x}" y="{y}" fill="{color}" font-size="{size}" '
                          f'font-weight="{weight}" text-anchor="{align}">{escape(value)}</text>')

    def rect(self, x, y, width, height, color, radius=3):
        self.lines.append(f'<rect x="{x}" y="{y}" width="{width:.2f}" height="{height:.2f}" '
                          f'rx="{radius}" fill="{color}"/>')

    def save(self, name):
        (OUT / name).write_text('\n'.join(self.lines + ['</g>', '</svg>', '']), encoding='utf-8')


def ledger_chart(rows):
    rows = sorted(rows, key=lambda row: row['transaction_time'])
    chart = Chart(356, 'Electronics demo ledger, ordered by transaction time', '#081e42')
    chart.text(42, 55, 'PAYTM   /   MERCHANT ANALYTICS', 17, CYAN, 700)
    chart.text(40, 132, 'Merchant', 60, 'white', 700)
    chart.text(40, 195, 'Intelligence', 60, 'white', 700)
    chart.text(43, 259, 'Find payment failures.', 25, '#c4def5')
    chart.text(43, 293, 'Review what to do next.', 25, '#c4def5')
    chart.rect(440, 40, 1, 276, '#2a4567')
    chart.text(485, 57, f'{len(rows)} UPI attempts', 24, 'white', 700)
    chart.text(1076, 56, 'SYNTHETIC LEDGER', 16, '#b2cee9', 700, 'end')
    amounts = [float(row['amount']) for row in rows]
    step = 576 / len(rows)
    for i, (row, amount) in enumerate(zip(rows, amounts)):
        height = 158 * amount / max(amounts)
        chart.rect(round(489 + i * step, 2), round(244 - height, 2), step * .72, height,
                   CYAN if row['status'] == 'SUCCESS' else ORANGE, 2)
    chart.rect(485, 246, 590, 1, '#3d5879')
    for i, (status, color, label) in enumerate([('SUCCESS', CYAN, 'succeeded'), ('FAILED', ORANGE, 'failed')]):
        x = 486 + 184 * i
        chart.rect(x, 285, 14, 14, color, 7)
        count = sum(row['status'] == status for row in rows)
        chart.text(x + 24, 299, f'{count} {label}', 19, 'white')
    chart.text(1075, 299, 'Height = amount', 18, '#b2cee9', 400, 'end')
    chart.save('ledger.svg')


def mix_chart(rows):
    chart = Chart(300, 'Paytm share by count of attempts and by successful value')
    chart.text(36, 50, 'One payment method, two providers', 28, INK, 700)
    for x, name, color in [(758, 'Paytm', BLUE), (880, 'Other provider', '#98d8f5')]:
        chart.rect(x, 33, 16, 16, color)
        chart.text(x + 24, 48, name, 19)
    for i, (label, values) in enumerate([
        ('All attempts', [1] * len(rows)),
        ('Successful value', [Decimal(r['amount']) if r['status'] == 'SUCCESS' else 0 for r in rows]),
    ]):
        share = float(sum(v for r, v in zip(rows, values) if r['payment_provider'] == 'PAYTM') / sum(values))
        y = 86 + i * 74
        chart.text(36, y + 34, label, 21, INK, 700)
        chart.rect(254, y, 830, 52, '#98d8f5', 8)
        chart.rect(254, y, 830 * share, 52, BLUE, 8)
        chart.text(276, y + 34, f'{share:.2%}', 22, 'white', 700)
        chart.text(1062, y + 34, f'{1 - share:.2%}', 22, INK, 700, 'end')
    chart.text(36, 264, 'Every row identifies its provider. Failed attempts contribute no successful value.', 20, MUTED)
    chart.save('provider-mix.svg')


def validation_chart(metrics):
    chart = Chart(358, 'Opportunity classifier F1 scores and anomaly detector confusion matrix')
    chart.text(34, 48, 'Opportunity classifier', 27, INK, 700)
    chart.text(34, 81, 'F1 by class  /  0 to 1', 19, MUTED)
    labels = [('HIGH_TICKET_RETENTION', 'High-ticket retention'),
              ('SETTLEMENT_RECONCILIATION_OPT', 'Settlement review'),
              ('UPI_GROWTH_ENGAGEMENT', 'UPI growth'),
              ('STABLE_HEALTHY_ACCEPTANCE', 'Stable acceptance')]
    for i, (key, name) in enumerate(labels):
        score = metrics['classifierPerClassF1'][key]
        y = 120 + i * 58
        chart.text(34, y + 17, name)
        chart.rect(246, y, 252, 18, TRACK, 6)
        chart.rect(246, y, score * 252, 18, BLUE, 6)
        chart.text(588, y + 17, f'{score:.4f}', 20, INK, 700, 'end')
    chart.rect(622, 35, 1, 286, '#c8d9ed')
    chart.text(658, 48, 'Anomaly detector', 27, INK, 700)
    chart.text(658, 81, 'Merchant counts by synthetic label', 19, MUTED)
    chart.text(862, 131, 'Flagged', 18, MUTED, 700, 'middle')
    chart.text(1010, 131, 'Unflagged', 18, MUTED, 700, 'middle')
    for i, label in enumerate(['Anomaly', 'Normal']):
        y = 147 + i * 86
        chart.text(658, y + 46, label, 20, INK, 700)
        for j, key in enumerate([['TP', 'FN'], ['FP', 'TN']][i]):
            count = sum(group.get(key, 0) for group in metrics['anomalyConfusionByClass'].values())
            x = 795 + 147 * j
            chart.rect(x, y, 135, 76, '#cff1eb' if i == j else '#ffe3ce', 10)
            chart.text(x + 67, y + 49, str(count), 30, INK, 700, 'middle')
    chart.save('model-results.svg')


if __name__ == '__main__':
    OUT.mkdir(parents=True, exist_ok=True)
    with (ROOT / 'demo-data/merchants/panel_demo_electronics.csv').open(encoding='utf-8') as source:
        ledger = list(csv.DictReader(source))
    manifest = ROOT / 'backend/src/main/resources/ml/model-manifest-v2.1.0.json'
    ledger_chart(ledger)
    mix_chart(ledger)
    validation_chart(json.loads(manifest.read_text(encoding='utf-8'))['evaluation'])
