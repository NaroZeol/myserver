package app.thoughts.mobile.modules.finance;

import java.time.LocalDate;
import java.time.ZoneId;
import org.json.JSONArray;
import org.json.JSONObject;

/** Financial values stay in memory; the server is the record of truth. */
final class FinanceModel {
  static String today() {
    return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
  }

  static JSONObject copy(JSONObject value) {
    try {
      return new JSONObject(value.toString());
    } catch (Exception error) {
      throw new IllegalArgumentException("记录格式无效", error);
    }
  }

  static long net(JSONObject value) {
    return value.optLong("assets") - value.optLong("liabilities");
  }

  static boolean hasBalance(JSONObject row) {
    if (row == null) return false;
    if (row.optLong("assets") != 0
        || row.optLong("liabilities") != 0
        || row.optLong("native_assets") != 0
        || row.optLong("native_liabilities") != 0) return true;
    JSONArray items = row.optJSONArray("items");
    if (items != null)
      for (int i = 0; i < items.length(); i++) {
        JSONObject item = items.optJSONObject(i);
        if (item != null && item.optLong("native_assets", item.optLong("assets")) != 0) return true;
      }
    return false;
  }

  static String currencies(JSONObject row) {
    if (row == null) return "尚未记录";
    java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
    JSONArray items = row.optJSONArray("items");
    if (items != null && items.length() > 0) {
      for (int i = 0; i < items.length(); i++)
        values.add(items.optJSONObject(i).optString("currency", "CNY"));
    } else values.add(row.optString("currency", "CNY"));
    if (row.optLong("liabilities") > 0) values.add(row.optString("currency", "CNY"));
    return String.join(" · ", values);
  }

  static java.util.LinkedHashMap<String, Long> nativeBalances(JSONObject row) {
    java.util.LinkedHashMap<String, Long> values = new java.util.LinkedHashMap<>();
    if (row == null) return values;
    String currency = row.optString("currency", "CNY");
    JSONArray items = row.optJSONArray("items");
    if (items != null && items.length() > 0) {
      for (int i = 0; i < items.length(); i++) {
        JSONObject item = items.optJSONObject(i);
        String code = item.optString("currency", currency);
        long amount = item.optLong("native_assets", item.optLong("assets"));
        values.put(code, Math.addExact(values.getOrDefault(code, 0L), amount));
      }
    } else values.put(currency, row.optLong("native_assets", row.optLong("assets")));
    long debt = row.optLong("native_liabilities", row.optLong("liabilities"));
    if (debt != 0)
      values.put(currency, Math.subtractExact(values.getOrDefault(currency, 0L), debt));
    return values;
  }

  static JSONArray recordsThrough(JSONArray records, JSONObject snapshot) {
    java.util.List<JSONObject> values = new java.util.ArrayList<>();
    boolean included = false;
    for (int i = 0; records != null && i < records.length(); i++) {
      JSONObject record = records.optJSONObject(i);
      if (record.optString("date").compareTo(snapshot.optString("date")) <= 0) {
        values.add(record);
        included |= record.optString("id").equals(snapshot.optString("id"));
      }
    }
    if (!included) values.add(snapshot);
    values.sort((a, b) -> b.optString("date").compareTo(a.optString("date")));
    JSONArray result = new JSONArray();
    for (JSONObject record : values) result.put(record);
    return result;
  }

  static JSONObject find(JSONArray values, String key, String id) {
    if (values != null)
      for (int i = 0; i < values.length(); i++) {
        JSONObject value = values.optJSONObject(i);
        if (value != null && id.equals(value.optString(key))) return value;
      }
    return null;
  }

  static JSONArray rows(JSONObject state, JSONObject editing) throws Exception {
    if (editing != null && editing.optJSONArray("rows") != null)
      return new JSONArray(editing.getJSONArray("rows").toString());
    JSONObject base =
        editing != null && editing.optJSONArray("rows") != null
            ? editing
            : state.optJSONObject("latest_detailed");
    JSONArray old = base == null ? null : base.optJSONArray("rows"), result = new JSONArray();
    JSONArray sources = state.getJSONArray("sources");
    for (int i = 0; i < sources.length(); i++) {
      JSONObject source = sources.getJSONObject(i),
          row = find(old, "sourceId", source.getString("id"));
      if (row != null) {
        row = copy(row);
        if (editing == null)
          row.put("name", source.getString("name"))
              .put("kind", source.getString("kind"))
              .put("brand", source.opt("brand"));
      } else {
        row =
            new JSONObject()
                .put("sourceId", source.getString("id"))
                .put("name", source.getString("name"))
                .put("kind", source.getString("kind"))
                .put("brand", source.opt("brand"))
                .put("assets", 0)
                .put("liabilities", 0)
                .put("checkedOn", JSONObject.NULL);
        JSONArray definitions = source.optJSONArray("items"), parts = new JSONArray();
        if (definitions != null)
          for (int j = 0; j < definitions.length(); j++)
            parts.put(copy(definitions.getJSONObject(j)).put("assets", 0));
        if (parts.length() > 0) row.put("items", parts);
      }
      result.put(row);
    }
    // Keep legacy archived balances until explicitly cleared; zero archived rows stay out of new
    // drafts.
    if (old != null)
      for (int i = 0; i < old.length(); i++) {
        JSONObject row = old.getJSONObject(i);
        if (hasBalance(row)
            && find(result, "sourceId", row.getString("sourceId")) == null
            && (state.optJSONArray("archived_sources") == null
                || find(state.optJSONArray("archived_sources"), "id", row.getString("sourceId"))
                    != null)) result.put(copy(row));
      }
    return result;
  }
}
