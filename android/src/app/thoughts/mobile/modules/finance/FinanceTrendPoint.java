package app.thoughts.mobile.modules.finance;

import java.time.LocalDate;
import org.json.JSONObject;

final class FinanceTrendPoint {
  final String id;
  final LocalDate date;
  final Long amount;
  final JSONObject original;

  FinanceTrendPoint(JSONObject value, boolean overview) {
    id = value.optString("id");
    date = LocalDate.parse(value.optString("date"));
    amount =
        overview
            ? Long.valueOf(FinanceModel.net(value))
            : value.isNull("amount") ? null : Long.valueOf(value.optLong("amount"));
    original = value.optJSONObject("native");
  }

  long day() {
    return date.toEpochDay();
  }
}
