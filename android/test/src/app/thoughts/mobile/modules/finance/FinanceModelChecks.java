package app.thoughts.mobile.modules.finance;

import org.json.JSONArray;
import org.json.JSONObject;

/** Draft creation must carry amounts forward without changing earlier server snapshots. */
public final class FinanceModelChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  public static void run() throws Exception {
    FinanceDiffChecks.run();
    JSONObject source =
        new JSONObject()
            .put("id", "custom")
            .put("name", "新名称")
            .put("kind", "bank")
            .put("brand", JSONObject.NULL)
            .put(
                "items",
                new JSONArray().put(new JSONObject().put("id", "card").put("name", "工资卡")));
    JSONObject state = new JSONObject().put("sources", new JSONArray().put(source));
    JSONArray empty = FinanceModel.rows(state, null);
    check(
        empty.getJSONObject(0).getLong("assets") == 0
            && empty.getJSONObject(0).getJSONArray("items").getJSONObject(0).getLong("assets") == 0,
        "New sources must start at zero");
    JSONObject oldRow =
        new JSONObject()
            .put("sourceId", "custom")
            .put("name", "旧名称")
            .put("kind", "bank")
            .put("assets", 12345)
            .put("liabilities", 12)
            .put("checkedOn", "2026-09-30")
            .put(
                "items",
                new JSONArray()
                    .put(
                        new JSONObject()
                            .put("id", "card")
                            .put("name", "旧细分名称")
                            .put("assets", 12345)));
    JSONObject old = new JSONObject().put("rows", new JSONArray().put(oldRow));
    state.put("latest_detailed", old);
    String unchanged = old.toString();
    JSONArray draft = FinanceModel.rows(state, null);
    check(
        draft.getJSONObject(0).getString("name").equals("新名称"),
        "New records should use the current source name");
    check(
        draft.getJSONObject(0).getLong("assets") == 12345,
        "Previous exact amounts must carry forward");
    draft
        .getJSONObject(0)
        .getJSONArray("items")
        .getJSONObject(0)
        .put("name", "修改名称")
        .put("assets", 999);
    check(old.toString().equals(unchanged), "Editing a draft mutated a historical snapshot");
    state
        .getJSONArray("sources")
        .put(
            new JSONObject()
                .put("id", "another")
                .put("name", "后来添加")
                .put("kind", "custom")
                .put("items", new JSONArray()));
    JSONArray historical = FinanceModel.rows(state, old);
    check(
        historical.length() == 1 && historical.getJSONObject(0).getString("name").equals("旧名称"),
        "Historical editing must retain original source membership and names");
    historical.getJSONObject(0).put("assets", 0);
    check(old.toString().equals(unchanged), "Historical editor must also own a separate draft");

    JSONObject zeroArchived =
        new JSONObject().put("sourceId", "archived-zero").put("assets", 0).put("liabilities", 0);
    JSONObject fundedArchived =
        new JSONObject()
            .put("sourceId", "archived-funded")
            .put("assets", 100)
            .put("liabilities", 100);
    old.getJSONArray("rows").put(zeroArchived).put(fundedArchived);
    JSONArray fresh = FinanceModel.rows(state, null);
    check(
        FinanceModel.find(fresh, "sourceId", "archived-zero") == null,
        "Zero archived accounts must not reappear in new monthly drafts");
    check(
        FinanceModel.find(fresh, "sourceId", "archived-funded") != null,
        "Legacy archived accounts with assets and debt cannot silently lose their balances");
    check(
        FinanceModel.rows(state, old).length() == 3,
        "Historical editing must still retain archived account rows");
    check(
        FinanceModel.hasBalance(new JSONObject().put("assets", 0).put("native_assets", 1)),
        "Foreign cents that round to zero must not be hidden as an empty account");
    state.put("archived_sources", new JSONArray());
    check(
        FinanceModel.find(FinanceModel.rows(state, null), "sourceId", "archived-funded") == null,
        "A deleted account must not return to new drafts via an earlier funded snapshot");
    JSONObject mixed =
        new JSONObject()
            .put("currency", "USD")
            .put("native_liabilities", 200)
            .put(
                "items",
                new JSONArray(
                    "[{\"currency\":\"USD\",\"native_assets\":10000},{\"currency\":\"USD\",\"native_assets\":50},{\"currency\":\"HKD\",\"native_assets\":50000}]"));
    java.util.Map<String, Long> nativeValues = FinanceModel.nativeBalances(mixed);
    check(
        nativeValues.size() == 2
            && nativeValues.get("USD") == 9850
            && nativeValues.get("HKD") == 50000,
        "Original values must sum within each currency and deduct same-currency debt only");
    JSONObject node = new JSONObject().put("id", "node").put("date", "2026-10-02");
    JSONArray all =
        new JSONArray(
            "[{\"id\":\"future\",\"date\":\"2026-11-01\"},{\"id\":\"past\",\"date\":\"2026-10-01\"}]");
    String frozen = all.toString();
    JSONArray through = FinanceModel.recordsThrough(all, node);
    check(
        through.length() == 2
            && through.getJSONObject(0).getString("id").equals("node")
            && through.getJSONObject(1).getString("id").equals("past")
            && all.toString().equals(frozen),
        "A checkout trend must stop at that node, in date order, without changing live history");
  }

  public static void main(String[] args) throws Exception {
    run();
    System.out.println("PASS: source carry-forward, zero defaults and immutable historical drafts");
  }
}
