package app.thoughts.mobile.modules.finance;

import java.util.*;
import org.json.*;

/** Compare saved values by stable IDs; never revalue an older snapshot at today's rates. */
final class FinanceDiff {
  static long amount(JSONObject value, String field) {
    return value == null ? 0 : value.optLong(field);
  }

  static long net(JSONObject value) {
    return amount(value, "assets") - amount(value, "liabilities");
  }

  static String signed(long value) {
    return (value > 0 ? "+" : value < 0 ? "−" : "") + Money.format(Math.abs(value));
  }

  static JSONObject account(JSONObject record, String id) {
    return record == null ? null : FinanceModel.find(record.optJSONArray("rows"), "sourceId", id);
  }

  static JSONObject item(JSONObject account, String id) {
    return FinanceModel.find(array(account), "id", id);
  }

  static final class Entry {
    final String id;
    final JSONObject before, after;
    final boolean changed;
    final List<Entry> parts;

    Entry(String id, JSONObject before, JSONObject after, boolean account) {
      this.id = id;
      this.before = before;
      this.after = after;
      parts = account ? entries(array(before), array(after), "id", false) : Collections.emptyList();
      boolean different = !equivalent(before, after);
      for (Entry part : parts) different |= part.changed;
      changed = different;
    }

    JSONObject identity() {
      return after == null ? before : after;
    }

    String name() {
      return identity().optString("name");
    }

    long delta() {
      return net(after) - net(before);
    }
  }

  static List<Entry> accounts(JSONObject before, JSONObject after) {
    if (before.optJSONArray("rows") == null || after.optJSONArray("rows") == null)
      return Collections.emptyList();
    return entries(before.optJSONArray("rows"), after.optJSONArray("rows"), "sourceId", true);
  }

  private static JSONArray array(JSONObject value) {
    return value == null ? null : value.optJSONArray("items");
  }

  private static List<Entry> entries(
      JSONArray before, JSONArray after, String key, boolean account) {
    LinkedHashSet<String> ids = new LinkedHashSet<>();
    for (JSONArray values : new JSONArray[] {after, before})
      for (int i = 0; values != null && i < values.length(); i++)
        ids.add(values.optJSONObject(i).optString(key));
    List<Entry> result = new ArrayList<>();
    for (String id : ids) {
      JSONObject old = FinanceModel.find(before, key, id),
          current = FinanceModel.find(after, key, id);
      if (!FinanceModel.hasBalance(old) && !FinanceModel.hasBalance(current)) continue;
      result.add(new Entry(id, old, current, account));
    }
    return result;
  }

  private static boolean equivalent(JSONObject a, JSONObject b) {
    if (a == null || b == null) return a == b;
    for (String field : new String[] {"assets", "liabilities"})
      if (amount(a, field) != amount(b, field)) return false;
    for (String field : new String[] {"assets", "liabilities"})
      if (a.optLong("native_" + field, amount(a, field))
          != b.optLong("native_" + field, amount(b, field))) return false;
    return a.optString("name").equals(b.optString("name"))
        && a.optString("currency", "CNY").equals(b.optString("currency", "CNY"))
        && a.optString("rate", "1").equals(b.optString("rate", "1"));
  }
}
