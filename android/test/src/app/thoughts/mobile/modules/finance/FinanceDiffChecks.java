package app.thoughts.mobile.modules.finance;

import java.util.*;
import org.json.*;

/** History comparisons preserve saved valuation, stable identity, debt and subitem changes. */
public final class FinanceDiffChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private static JSONObject row(String id, String name, long assets, long debt) throws Exception {
    return new JSONObject()
        .put("sourceId", id)
        .put("name", name)
        .put("assets", assets)
        .put("liabilities", debt);
  }

  private static JSONObject snapshot(JSONObject... rows) throws Exception {
    return new JSONObject().put("rows", new JSONArray(Arrays.asList(rows)));
  }

  public static void run() throws Exception {
    JSONObject old = row("bank", "旧名称", 10000, 10000), current = row("bank", "新名称", 10000, 10000);
    List<FinanceDiff.Entry> changes = FinanceDiff.accounts(snapshot(old), snapshot(current));
    check(
        changes.size() == 1 && changes.get(0).changed && changes.get(0).delta() == 0,
        "Renaming must preserve identity; zero net assets with debt must remain visible");
    current = FinanceModel.copy(old).put("checkedOn", "2026-11-15");
    check(
        !FinanceDiff.accounts(snapshot(old), snapshot(current)).get(0).changed,
        "Confirmation dates must not create spurious balance differences");

    JSONObject usd =
        row("usd", "美元账户", 70000, 0)
            .put("currency", "USD")
            .put("rate", "7")
            .put("native_assets", 10000);
    JSONObject repriced = FinanceModel.copy(usd).put("assets", 72000).put("rate", "7.2");
    String frozen = usd.toString();
    FinanceDiff.Entry fx = FinanceDiff.accounts(snapshot(usd), snapshot(repriced)).get(0);
    check(
        fx.delta() == 2000
            && fx.before.getLong("native_assets") == fx.after.getLong("native_assets"),
        "Historical conversion must use saved rates while preserving original amounts");
    check(usd.toString().equals(frozen), "Comparing history mutated a saved balance");

    JSONObject first =
        row("split", "投资", 200, 0)
            .put(
                "items",
                new JSONArray(
                    "[{\"id\":\"a\",\"name\":\"基金A\",\"assets\":100},{\"id\":\"b\",\"name\":\"基金B\",\"assets\":100}]"));
    JSONObject second = FinanceModel.copy(first);
    second.getJSONArray("items").getJSONObject(0).put("assets", 0);
    second.getJSONArray("items").getJSONObject(1).put("assets", 200);
    FinanceDiff.Entry split = FinanceDiff.accounts(snapshot(first), snapshot(second)).get(0);
    check(
        split.changed && split.delta() == 0 && split.parts.size() == 2,
        "Reallocation between subitems cannot disappear behind an unchanged account total");
    check(
        split.parts.get(0).delta() == -100 && split.parts.get(1).delta() == 100,
        "Subitem changes must match by stable ID");

    changes =
        FinanceDiff.accounts(
            snapshot(usd, row("unused", "不用", 0, 0)), snapshot(row("new", "新账户", 100, 0)));
    check(
        changes.size() == 2 && changes.get(0).before == null && changes.get(1).after == null,
        "Added and removed funded accounts must be included; unused zero accounts stay out");
    check(
        FinanceDiff.accounts(new JSONObject().put("mode", "total"), snapshot(usd)).isEmpty(),
        "Total-only history cannot fabricate an account comparison");
  }
}
