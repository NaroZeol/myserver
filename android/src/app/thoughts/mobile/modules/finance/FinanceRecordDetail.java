package app.thoughts.mobile.modules.finance;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.thoughts.mobile.core.Feature;
import org.json.JSONArray;
import org.json.JSONObject;

/** A single snapshot, using the amounts and exchange rates saved on its record date. */
final class FinanceRecordDetail extends FinanceUi {
  private final FinanceSources icons;
  private final JSONObject record;
  private final Runnable checkout, delete;

  FinanceRecordDetail(
      Feature.Host host,
      FinanceSources icons,
      JSONObject record,
      Runnable checkout,
      Runnable delete) {
    super(host);
    this.icons = icons;
    this.record = record;
    this.checkout = checkout;
    this.delete = delete;
  }

  void render(LinearLayout surface) {
    LinearLayout summary = panel(surface, 16, SURFACE);
    LinearLayout heading = line(summary);
    heading.addView(text(record.optString("date"), 13, MUTED), weight());
    Button review = button("在首页查看", checkout, false);
    review.setTextColor(BLUE);
    review.setPadding(dp(10), 0, 0, 0);
    heading.addView(review);

    summary.addView(text("净资产 · CNY", 12, MUTED));
    space(summary, 5);
    TextView net = amount(FinanceModel.net(record), 34, 20);
    net.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    summary.addView(net, new LinearLayout.LayoutParams(-1, -2));
    space(summary, 14);
    LinearLayout totals = line(summary);
    total(totals, "总资产", record.optLong("assets"));
    total(totals, "总负债", record.optLong("liabilities"));

    String note = record.optString("note");
    if (!note.isEmpty()) {
      space(surface, 16);
      LinearLayout memo = panel(surface, 14, SOFT);
      memo.addView(text("备注", 11, MUTED));
      space(memo, 5);
      memo.addView(text(note, 13, INK));
    }

    space(surface, 24);
    JSONArray rows = record.optJSONArray("rows");
    if (rows == null) surface.addView(text("仅记录总额", 13, MUTED));
    else {
      TextView headingText = text("账户明细 · CNY", 14, INK);
      headingText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      surface.addView(headingText);
      space(surface, 9);
      LinearLayout accounts = panel(surface, 0, SOFT);
      for (int i = 0; i < rows.length(); i++) {
        if (i > 0) divider(accounts);
        account(accounts, rows.optJSONObject(i));
      }
    }

    if (delete != null) {
      space(surface, 20);
      Button remove = button("删除记录", delete, false);
      remove.setTextColor(ALERT);
      surface.addView(remove);
    }
  }

  private void total(LinearLayout parent, String label, long value) {
    LinearLayout box = column();
    box.setPadding(0, 0, dp(10), 0);
    box.addView(text(label, 11, MUTED));
    space(box, 4);
    box.addView(amount(value, 16, 11), new LinearLayout.LayoutParams(-1, -2));
    parent.addView(box, weight());
  }

  private void account(LinearLayout parent, JSONObject account) {
    LinearLayout group = column();
    group.setPadding(dp(14), dp(13), dp(14), dp(13));
    parent.addView(group, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout heading = line(group);
    LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(30), dp(30));
    iconSize.setMarginEnd(dp(10));
    heading.addView(icons.icon(account), iconSize);

    TextView name = text(account.optString("name"), 14, INK);
    name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    name.setMaxLines(2);
    name.setEllipsize(TextUtils.TruncateAt.END);
    heading.addView(name, weight());
    TextView balance = amount(FinanceModel.net(account), 16, 11);
    balance.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    balance.setGravity(Gravity.END);
    LinearLayout.LayoutParams balanceSpace = new LinearLayout.LayoutParams(0, -2, 1.15f);
    balanceSpace.setMarginStart(dp(6));
    heading.addView(balance, balanceSpace);

    JSONArray items = account.optJSONArray("items");
    boolean split = items != null && items.length() > 0;
    String currency = account.optString("currency", "CNY");
    long liabilities = account.optLong("liabilities");
    boolean hasDebt = liabilities != 0 || account.optLong("native_liabilities") != 0;
    if (hasDebt) {
      metric(
          group,
          "资产",
          account.optLong("assets"),
          split ? "" : original(account, "assets", currency));
      metric(group, "负债", liabilities, original(account, "liabilities", currency));
    } else if (!split && !currency.equals("CNY")) {
      smallRight(group, original(account, "assets", currency));
    }
    if (!currency.equals("CNY") && (!split || hasDebt)) rate(group, account, currency);

    for (int i = 0; split && i < items.length(); i++) {
      JSONObject item = items.optJSONObject(i);
      String originalCurrency = item.optString("currency", currency);
      metric(
          group,
          item.optString("name"),
          item.optLong("assets"),
          original(item, "assets", originalCurrency));
      if (!originalCurrency.equals("CNY")) rate(group, item, originalCurrency);
    }
    String checkedOn = account.optString("checkedOn");
    if (!account.isNull("checkedOn") && !checkedOn.equals(record.optString("date"))) {
      space(group, 6);
      group.addView(text("上次核对 · " + checkedOn, 10, MUTED));
    }
  }

  private void metric(LinearLayout parent, String label, long value, String original) {
    space(parent, 8);
    LinearLayout row = line(parent);
    row.addView(text(label, 12, MUTED), weight());
    TextView amount = amount(value, 13, 10);
    amount.setGravity(Gravity.END);
    row.addView(amount, weight());
    if (!original.isEmpty()) smallRight(parent, original);
  }

  private void smallRight(LinearLayout parent, String value) {
    TextView label = text(value, 11, MUTED);
    label.setGravity(Gravity.END);
    parent.addView(label, new LinearLayout.LayoutParams(-1, -2));
  }

  private String original(JSONObject entry, String field, String currency) {
    return currency.equals("CNY")
        ? ""
        : Money.original(entry.optLong("native_" + field, entry.optLong(field)), currency);
  }

  private void rate(LinearLayout parent, JSONObject entry, String currency) {
    String quote = entry.optString("rate");
    if (quote.isEmpty()) return;
    String origin =
        entry.optString("rate_source").equals("Frankfurter")
            ? "Frankfurter · " + entry.optString("rate_date")
            : "手动";
    TextView detail = text("1 " + currency + " = " + quote + " CNY · " + origin, 10, MUTED);
    detail.setGravity(Gravity.END);
    parent.addView(detail, new LinearLayout.LayoutParams(-1, -2));
  }

  private LinearLayout line(LinearLayout parent) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private LinearLayout.LayoutParams weight() {
    return new LinearLayout.LayoutParams(0, -2, 1);
  }

  private TextView amount(long value, int size, int minimum) {
    TextView label = text(Money.format(value), size, INK);
    label.setSingleLine(true);
    label.setAutoSizeTextTypeUniformWithConfiguration(minimum, size, 1, TypedValue.COMPLEX_UNIT_SP);
    return label;
  }
}
