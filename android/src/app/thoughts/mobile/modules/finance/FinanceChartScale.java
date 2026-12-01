package app.thoughts.mobile.modules.finance;

/** Nice, finite axis ticks for increasing, flat and negative balances. Values are cents. */
final class FinanceChartScale {
  final double low, high, step;

  FinanceChartScale(double[] values) {
    double min = values.length == 0 ? 0 : values[0], max = min;
    for (double value : values) {
      min = Math.min(min, value);
      max = Math.max(max, value);
    }
    if (min == max) {
      double pad = Math.max(100, Math.abs(min) * .05);
      min -= pad;
      max += pad;
    }
    double wanted = (max - min) / 3, power = Math.pow(10, Math.floor(Math.log10(wanted)));
    double fraction = wanted / power;
    step = Math.max(1, (fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10) * power);
    low = Math.floor(min / step) * step;
    high = Math.max(low + step, Math.ceil(max / step) * step);
  }

  double currencyUnit(double greatest) {
    // Keep cent-sized changes legible even when the total is large.
    return greatest >= 1_000_000 && step >= 100 ? 1_000_000 : 100;
  }
}
