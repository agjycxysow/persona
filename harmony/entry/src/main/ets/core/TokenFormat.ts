/**
 * Unified token count formatting matching `spec/fixtures/token-count/cases.json` and iOS `TokenFormat.swift`:
 * K / M / B / T (`1e12`) with 3 significant digits, no trailing zeros, and unit rollover (`999_500 -> 1M`,
 * `999_500_000_000 -> 1T`). Numbers under 1,000 render as plain integers.
 */

function trimmedDecimal(raw: string): string {
  if (!raw.includes('.')) return raw;
  let end = raw.length;
  while (end > 0 && raw[end - 1] === '0') end--;
  if (end > 0 && raw[end - 1] === '.') end--;
  return raw.slice(0, end);
}

export class TokenFormat {
  private static readonly units: ReadonlyArray<readonly [number, string]> = [
    [1e3, 'K'],
    [1e6, 'M'],
    [1e9, 'B'],
    [1e12, 'T']
  ];

  static count(n: number): string {
    if (!Number.isFinite(n)) return '0';
    const truncated = Math.trunc(n);
    const sign = truncated < 0 ? '-' : '';
    const v = Math.abs(truncated);
    if (v < 1000) return sign + String(v);
    let i = 0;
    for (let idx = TokenFormat.units.length - 1; idx >= 0; idx--) {
      if (v >= TokenFormat.units[idx][0]) {
        i = idx;
        break;
      }
    }
    while (true) {
      const unitValue = TokenFormat.units[i][0];
      const unitLabel = TokenFormat.units[i][1];
      const x = v / unitValue;
      const digits = x >= 100 ? 0 : x >= 10 ? 1 : 2;
      const scale = Math.pow(10, digits);
      const rounded = Math.round(x * scale) / scale;
      if (rounded >= 1000 && i + 1 < TokenFormat.units.length) {
        i += 1;
        continue;
      }
      return sign + trimmedDecimal(rounded.toFixed(digits)) + unitLabel;
    }
  }

  static perMinute(n: number): string {
    return TokenFormat.count(n) + '/min';
  }
}
