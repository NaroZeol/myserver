package app.thoughts.mobile.modules.finance;

import java.math.BigDecimal;
import java.util.Locale;

final class Money {
  static long parse(String value, boolean allowZero) {
    String amount = value.trim();
    if (!amount.matches("[0-9]+(?:\\.[0-9]{1,2})?")) throw new IllegalArgumentException("金额最多两位小数");
    try {
      long cents = new BigDecimal(amount).movePointRight(2).longValueExact();
      if (cents < (allowZero ? 0 : 1) || cents > 1_000_000_000_000L)
        throw new ArithmeticException();
      return cents;
    } catch (ArithmeticException error) {
      throw new IllegalArgumentException("金额超出范围");
    }
  }

  static final String[] CURRENCIES = {
    "CNY", "USD", "HKD", "EUR", "GBP", "JPY", "SGD", "AUD", "CAD", "CHF", "USDT", "USDC"
  };

  static String rate(String currency, String value) {
    if (!java.util.Arrays.asList(CURRENCIES).contains(currency))
      throw new IllegalArgumentException("币种无效");
    if (!value.matches("[0-9]{1,6}(?:\\.[0-9]{1,8})?"))
      throw new IllegalArgumentException("请填写汇率，最多八位小数");
    BigDecimal rate = new BigDecimal(value);
    if (rate.signum() <= 0
        || rate.compareTo(new BigDecimal("100000")) > 0
        || currency.equals("CNY") && rate.compareTo(BigDecimal.ONE) != 0)
      throw new IllegalArgumentException("汇率无效");
    return rate.toPlainString();
  }

  static long convert(long value, String currency, String exchange) {
    try {
      long result =
          BigDecimal.valueOf(value)
              .multiply(new BigDecimal(rate(currency, exchange)))
              .setScale(0, java.math.RoundingMode.HALF_UP)
              .longValueExact();
      if (result < 0 || result > 1_000_000_000_000L) throw new ArithmeticException();
      return result;
    } catch (ArithmeticException error) {
      throw new IllegalArgumentException("折合金额超出范围");
    }
  }

  static String original(long value, String currency) {
    return String.format(Locale.CHINA, "%s %,.2f", currency, BigDecimal.valueOf(value, 2));
  }

  static String decimal(long cents) {
    return BigDecimal.valueOf(cents, 2).toPlainString();
  }

  static String format(long cents) {
    return String.format(Locale.CHINA, "¥ %,.2f", BigDecimal.valueOf(cents, 2));
  }
}
