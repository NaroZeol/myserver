package app.thoughts.mobile.modules.finance;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** The latest due occurrence, so an ignored reminder still repeats once per period. */
final class FinanceSchedule {
  static String occurrence(String interval, String due, int anchor, LocalDate today) {
    if (!interval.equals("monthly") && !interval.equals("weekly")) return "";
    try {
      LocalDate date = LocalDate.parse(due);
      if (date.isAfter(today)) return "";
      if (interval.equals("weekly"))
        return date.plusWeeks(ChronoUnit.DAYS.between(date, today) / 7).toString();
      int day = Math.max(1, Math.min(31, anchor));
      LocalDate next = date;
      do {
        date = next;
        LocalDate month = date.withDayOfMonth(1).plusMonths(1);
        next = month.withDayOfMonth(Math.min(day, month.lengthOfMonth()));
      } while (!next.isAfter(today));
      return date.toString();
    } catch (RuntimeException invalid) {
      return "";
    }
  }
}
