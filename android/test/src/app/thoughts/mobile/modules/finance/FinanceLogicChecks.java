package app.thoughts.mobile.modules.finance;

/** Shared JVM/instrumentation checks for cents and readable axis ranges. */
public final class FinanceLogicChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  public static void run() {
    check(
        Money.convert(10001, "USD", "7.12345678") == 71242,
        "Foreign amounts must convert with decimal arithmetic");
    check(Money.convert(1, "HKD", "0.5") == 1, "Exchange rounding must be half up to one cent");
    check(Money.convert(20002, "HKD", "0.9") == 18002, "HKD conversion must retain cents");
    for (String invalid : new String[] {"0", "-1", "NaN", "1.000000001"}) {
      try {
        Money.rate("USD", invalid);
        throw new AssertionError("Accepted invalid exchange rate");
      } catch (IllegalArgumentException expected) {
      }
    }

    check(
        FinanceSchedule.occurrence("monthly", "2026-01-31", 31, java.time.LocalDate.of(2026, 3, 30))
            .equals("2026-02-28"),
        "Monthly reminders must retain the month-end anchor");
    check(
        FinanceSchedule.occurrence("monthly", "2026-01-31", 31, java.time.LocalDate.of(2026, 3, 31))
            .equals("2026-03-31"),
        "An ignored reminder must repeat in the next period");
    check(
        FinanceSchedule.occurrence("weekly", "2026-10-01", 1, java.time.LocalDate.of(2026, 10, 18))
            .equals("2026-10-15"),
        "Weekly reminders must not duplicate within a week");
    check(
        FinanceSchedule.occurrence("off", "2026-01-01", 1, java.time.LocalDate.of(2026, 10, 18))
            .isEmpty(),
        "Disabled reminders cannot notify");
    check(
        new FinanceChartScale(new double[] {26_000_000, 26_000_001}).currencyUnit(26_000_001)
            == 100,
        "Small changes must keep readable yuan/cent ticks");
    check(Money.parse("12345.67", true) == 1234567, "Decimal cents must remain exact");
    check(Money.parse("0", true) == 0, "Zero balances are valid");
    check(Money.decimal(1).equals("0.01"), "A cent must survive a round trip");
    check(Money.format(-19999).equals("¥ -199.99"), "Negative net values must display");
    for (String invalid :
        new String[] {"-1", "0.001", "1e3", "NaN", "", "1,000", "10000000000.01"}) {
      try {
        Money.parse(invalid, true);
        throw new AssertionError("Accepted invalid money: " + invalid);
      } catch (IllegalArgumentException expected) {
      }
    }
    for (double[] values :
        new double[][] {
          {}, {0}, {10000}, {-20000, -10000}, {-100, 0, 200}, {1, 2}, {26_000_000, 26_000_001}
        }) {
      FinanceChartScale scale = new FinanceChartScale(values);
      check(
          Double.isFinite(scale.low) && Double.isFinite(scale.high) && scale.high > scale.low,
          "Flat/empty charts need a finite range");
      check(scale.step >= 1, "Axis ticks cannot imply fractions of a cent");
      for (double value : values)
        check(value >= scale.low && value <= scale.high, "Axis must contain each balance");
      check((scale.high - scale.low) / scale.step <= 6, "Chart must stay simple");
    }
  }

  public static void main(String[] args) {
    run();
    System.out.println("PASS: exact financial cents and positive, flat, negative chart axes");
  }
}
