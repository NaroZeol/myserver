package app.thoughts.mobile.modules.finance;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class FinanceAccountDetail extends FinanceUi {
  private final FinanceFeature feature;
  private final JSONObject source;
  private final JSONObject balance;
  private final String date;

  FinanceAccountDetail(FinanceFeature feature, JSONObject source, JSONObject balance, String date) {
    super(feature.host());
    this.feature = feature;
    this.source = source;
    this.balance = balance;
    this.date = date;
  }

  void render(LinearLayout surface, View icon, Runnable edit) {
    LinearLayout hero = panel(surface, 18, SURFACE);
    LinearLayout heading = new LinearLayout(activity);
    heading.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(26), dp(26));
    iconSize.rightMargin = dp(10);
    heading.addView(icon, iconSize);
    heading.addView(text("账户净值 · CNY", 12, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
    if (!date.isEmpty()) heading.addView(text(date, 11, MUTED));
    hero.addView(heading);
    space(hero, 14);
    TextView net = text(balance == null ? "尚未记录" : Money.format(FinanceDiff.net(balance)), 32, INK);
    net.setTypeface(Typeface.create("sans-serif-medium", 0));
    net.setMaxLines(1);
    net.setAutoSizeTextTypeUniformWithConfiguration(16, 32, 1, TypedValue.COMPLEX_UNIT_SP);
    LinearLayout balanceLine = new LinearLayout(activity);
    balanceLine.setGravity(Gravity.CENTER_VERTICAL);
    int available = activity.getResources().getDisplayMetrics().widthPixels;
    net.setMaxWidth(Math.min(dp(540), available - dp(edit == null ? 84 : 132)));
    balanceLine.addView(net);
    if (edit != null) balanceLine.addView(iconButton("capture", "更新余额", edit));
    hero.addView(balanceLine);
    for (Map.Entry<String, Long> value : FinanceModel.nativeBalances(balance).entrySet()) {
      if (value.getKey().equals("CNY")) continue;
      space(hero, 5);
      hero.addView(text(Money.original(value.getValue(), value.getKey()), 12, MUTED));
    }
    if (FinanceDiff.amount(balance, "liabilities") != 0) {
      space(hero, 8);
      row(hero, "资产", Money.format(balance.optLong("assets")));
      row(hero, "负债", Money.format(balance.optLong("liabilities")));
    }
    space(surface, 10);
    Button compare = button("余额趋势", () -> feature.showAccountTrend(source, null), false);
    compare.setTextColor(BLUE);
    touchSurface(compare, false);
    surface.addView(compare);

    Map<String, JSONObject> items = new LinkedHashMap<>();
    for (JSONObject value : new JSONObject[] {balance, source}) {
      JSONArray list = value == null ? null : value.optJSONArray("items");
      for (int i = 0; list != null && i < list.length(); i++) {
        JSONObject item = list.optJSONObject(i);
        items.putIfAbsent(item.optString("id"), item);
      }
    }
    if (items.isEmpty()) return;
    space(surface, 16);
    surface.addView(text("细分项", 14, INK));
    space(surface, 8);
    for (JSONObject item : items.values()) {
      itemRow(surface, item, FinanceDiff.item(balance, item.optString("id")));
      divider(surface);
    }
  }

  private void itemRow(LinearLayout surface, JSONObject item, JSONObject recorded) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(dp(52));
    row.setPadding(dp(4), dp(8), dp(4), dp(8));
    row.addView(text(item.optString("name"), 14, INK), new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout values = column();
    values.setGravity(Gravity.END);
    TextView amount =
        text(recorded == null ? "未记录" : Money.format(recorded.optLong("assets")), 14, INK);
    amount.setGravity(Gravity.END);
    values.addView(amount);
    if (recorded != null) {
      String currency = recorded.optString("currency", "CNY");
      if (!currency.equals("CNY")) {
        TextView original =
            text(
                Money.original(
                    recorded.optLong("native_assets", recorded.optLong("assets")), currency),
                11,
                MUTED);
        original.setGravity(Gravity.END);
        values.addView(original);
      }
    }
    row.addView(values, new LinearLayout.LayoutParams(0, -2, 1));
    TextView arrow = text("›", 19, MUTED);
    arrow.setPadding(dp(10), 0, 0, 0);
    row.addView(arrow);
    row.setOnClickListener(v -> feature.showAccountTrend(source, item));
    row.setFocusable(true);
    surface.addView(row);
  }
}
