package app.thoughts.mobile.modules.finance;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** Two dates, one compact summary, account details revealed on request. */
final class FinanceCompare extends FinanceUi {
  private final FinanceFeature feature;
  private JSONArray records;
  private final FinanceSources icons;
  private final JSONObject source, part, anchor;
  private final Set<String> expanded = new HashSet<>();
  private JSONObject before, after;
  private String first = "", second = "", failure = "";
  private boolean loading, showUnchanged;
  private int generation;

  FinanceCompare(FinanceFeature feature, JSONArray records) {
    this(feature, records, null, null, null);
  }

  FinanceCompare(
      FinanceFeature feature,
      JSONArray records,
      JSONObject source,
      JSONObject part,
      JSONObject anchor) {
    super(feature.host());
    this.feature = feature;
    this.source = source;
    this.part = part;
    this.anchor = anchor;
    icons = new FinanceSources(activity);
    setRecords(records);
  }

  String title() {
    return source == null ? "历史对比" : part == null ? "账户对比" : "细分项对比";
  }

  private void setRecords(JSONArray values) {
    records = values;
    if (values.length() < 2 || !first.isEmpty()) return;
    int later = 0;
    if (anchor != null) {
      while (later < values.length() - 2
          && !values.optJSONObject(later).optString("id").equals(anchor.optString("id"))) later++;
    }
    second = values.optJSONObject(later).optString("id");
    first = values.optJSONObject(later + 1).optString("id");
    fetch();
  }

  void refresh() {
    fetch();
    host.redraw();
  }

  private void fetch() {
    if (first.isEmpty()) return;
    int token = ++generation;
    loading = true;
    before = after = null;
    failure = "";
    expanded.clear();
    feature.compareRecords(
        first,
        second,
        (old, current) -> {
          if (token != generation || !feature.comparing(this)) return;
          before = old;
          after = current;
          loading = false;
          host.redraw();
        },
        message -> {
          if (token != generation || !feature.comparing(this)) return;
          loading = false;
          failure = message;
          host.redraw();
        });
  }

  void render(LinearLayout surface) {
    if (source != null) {
      String scope = source.optString("name");
      if (part != null) scope += " / " + part.optString("name");
      surface.addView(text(scope, 14, INK));
      space(surface, 12);
    }
    if (first.isEmpty()) {
      surface.addView(text("至少需要两条按账户记录才能对比", 13, MUTED));
      if (feature.hasOlderRecords()) surface.addView(button("更早记录", this::loadEarlier, false));
      return;
    }
    LinearLayout dates = new LinearLayout(activity);
    dates.setGravity(Gravity.CENTER_VERTICAL);
    dateChoice(dates, "从", first, true);
    TextView arrow = text("→", 16, MUTED);
    arrow.setPadding(dp(10), 0, dp(10), 0);
    dates.addView(arrow);
    dateChoice(dates, "到", second, false);
    surface.addView(dates);
    space(surface, 24);
    if (loading) {
      surface.addView(text("正在读取记录…", 13, MUTED));
      return;
    }
    if (!failure.isEmpty()) {
      surface.addView(text(failure, 13, ALERT));
      surface.addView(
          button(
              "重试",
              () -> {
                fetch();
                host.redraw();
              },
              false));
      return;
    }
    if (before == null || after == null) return;
    if (source != null) {
      scoped(surface);
      return;
    }
    surface.addView(text("净资产变化 · 人民币", 12, MUTED));
    space(surface, 10);
    TextView net =
        text(FinanceDiff.signed(FinanceDiff.net(after) - FinanceDiff.net(before)), 32, INK);
    net.setTypeface(Typeface.create("sans-serif-medium", 0));
    net.setSingleLine(true);
    net.setAutoSizeTextTypeUniformWithConfiguration(
        18, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    surface.addView(net);
    space(surface, 10);
    surface.addView(
        text(
            Money.format(FinanceDiff.net(before)) + " → " + Money.format(FinanceDiff.net(after)),
            12,
            MUTED));
    space(surface, 22);
    LinearLayout totals = new LinearLayout(activity);
    for (String field : new String[] {"assets", "liabilities"}) {
      LinearLayout column = column();
      column.setPadding(
          field.equals("assets") ? 0 : dp(10), 0, field.equals("assets") ? dp(10) : 0, 0);
      column.addView(text(field.equals("assets") ? "总资产变化" : "总负债变化", 11, MUTED));
      space(column, 7);
      TextView value =
          text(
              FinanceDiff.signed(
                  FinanceDiff.amount(after, field) - FinanceDiff.amount(before, field)),
              17,
              INK);
      value.setSingleLine(true);
      value.setAutoSizeTextTypeUniformWithConfiguration(
          11, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      column.addView(value);
      totals.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
    }
    surface.addView(totals);
    space(surface, 28);
    if (before.optJSONArray("rows") == null || after.optJSONArray("rows") == null) {
      surface.addView(text("仅记总额的记录没有账户明细", 13, MUTED));
      return;
    }
    List<FinanceDiff.Entry> accounts = FinanceDiff.accounts(before, after);
    int changed = 0;
    for (FinanceDiff.Entry account : accounts) if (account.changed) changed++;
    surface.addView(text("账户变化" + (changed == 0 ? "" : " · " + changed), 14, INK));
    space(surface, 8);
    if (changed == 0) surface.addView(text("账户余额未变化", 12, MUTED));
    for (FinanceDiff.Entry account : accounts)
      if (account.changed || showUnchanged) account(surface, account);
    int unchanged = accounts.size() - changed;
    if (unchanged > 0)
      surface.addView(
          button(
              (showUnchanged ? "收起未变化账户" : "查看未变化账户") + "（" + unchanged + "）",
              () -> {
                showUnchanged = !showUnchanged;
                host.redraw();
              },
              false));
  }

  private void dateChoice(LinearLayout parent, String label, String id, boolean earlier) {
    JSONObject record = FinanceModel.find(records, "id", id);
    LinearLayout choice = column();
    choice.setPadding(dp(12), dp(12), dp(12), dp(12));
    touchSurface(choice, false);
    choice.addView(text(label, 10, MUTED));
    space(choice, 7);
    TextView date = text(record.optString("date") + " ▾", 13, INK);
    date.setSingleLine(true);
    date.setAutoSizeTextTypeUniformWithConfiguration(
        10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    choice.addView(date);
    choice.setContentDescription(earlier ? "选择起始记录" : "选择结束记录");
    choice.setOnClickListener(v -> choose(earlier));
    choice.setFocusable(true);
    parent.addView(choice, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private void choose(boolean earlier) {
    List<JSONObject> options = new ArrayList<>();
    for (int i = 0; i < records.length(); i++) {
      JSONObject record = records.optJSONObject(i);
      if (!record.optString("id").equals(earlier ? second : first)) options.add(record);
    }
    String[] labels = new String[options.size()];
    int selected = -1;
    for (int i = 0; i < labels.length; i++) {
      labels[i] = options.get(i).optString("date");
      if (options.get(i).optString("id").equals(earlier ? first : second)) selected = i;
    }
    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity)
            .setTitle(earlier ? "起始记录" : "结束记录")
            .setSingleChoiceItems(
                labels,
                selected,
                (dialog, which) -> {
                  String id = options.get(which).optString("id");
                  if (earlier) first = id;
                  else second = id;
                  if (FinanceModel.find(records, "id", first)
                          .optString("date")
                          .compareTo(FinanceModel.find(records, "id", second).optString("date"))
                      > 0) {
                    String swap = first;
                    first = second;
                    second = swap;
                  }
                  dialog.dismiss();
                  fetch();
                  host.redraw();
                })
            .setNegativeButton("取消", null);
    if (source != null && feature.hasOlderRecords())
      builder.setNeutralButton("更早记录", (dialog, which) -> loadEarlier());
    AlertDialog picker = builder.create();
    picker.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    picker.show();
  }

  private void loadEarlier() {
    feature.loadOlderRecords(
        () -> {
          if (feature.comparing(this)) setRecords(feature.accountRecords());
        });
  }

  private void scoped(LinearLayout surface) {
    if (before.optJSONArray("rows") == null || after.optJSONArray("rows") == null) {
      surface.addView(text("仅记总额的记录没有账户明细", 13, MUTED));
      return;
    }
    String id = source.optString("id");
    JSONObject old = FinanceDiff.account(before, id), current = FinanceDiff.account(after, id);
    if (part != null) {
      old = FinanceDiff.item(old, part.optString("id"));
      current = FinanceDiff.item(current, part.optString("id"));
    }

    LinearLayout summary = panel(surface, 18, SURFACE);
    summary.addView(text(part == null ? "净值变化 · 人民币" : "金额变化 · 人民币", 12, MUTED));
    space(summary, 8);
    TextView delta =
        text(
            old == null || current == null
                ? "—"
                : FinanceDiff.signed(FinanceDiff.net(current) - FinanceDiff.net(old)),
            32,
            INK);
    delta.setTypeface(Typeface.create("sans-serif-medium", 0));
    delta.setMaxLines(1);
    delta.setAutoSizeTextTypeUniformWithConfiguration(16, 32, 1, TypedValue.COMPLEX_UNIT_SP);
    summary.addView(delta);
    space(summary, 14);
    amounts(summary, cny(old, null), cny(current, null));

    if (part == null
        && (FinanceDiff.amount(old, "liabilities") != 0
            || FinanceDiff.amount(current, "liabilities") != 0)) {
      for (String key : new String[] {"assets", "liabilities"}) {
        space(surface, 16);
        surface.addView(text(key.equals("assets") ? "资产 · 人民币" : "负债 · 人民币", 12, MUTED));
        space(surface, 6);
        amounts(surface, cny(old, key), cny(current, key));
      }
    }
    Map<String, Long> oldNative = FinanceModel.nativeBalances(old);
    Map<String, Long> newNative = FinanceModel.nativeBalances(current);
    Set<String> currencies = new LinkedHashSet<>(newNative.keySet());
    currencies.addAll(oldNative.keySet());
    for (String currency : currencies) {
      if (currency.equals("CNY")) continue;
      Long x = oldNative.get(currency), y = newNative.get(currency);
      space(surface, 12);
      LinearLayout original = panel(surface, 14, SOFT);
      LinearLayout heading = new LinearLayout(activity);
      heading.addView(text(currency + " · 原币", 12, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
      if (x != null && y != null)
        heading.addView(text((y > x ? "+" : "") + Money.original(y - x, currency), 12, INK));
      original.addView(heading);
      space(original, 8);
      amounts(
          original,
          x == null ? "—" : Money.original(x, currency),
          y == null ? "—" : Money.original(y, currency));
    }
  }

  private String cny(JSONObject value, String field) {
    if (value == null) return "未记录";
    return Money.format(field == null ? FinanceDiff.net(value) : value.optLong(field));
  }

  private void amounts(LinearLayout parent, String old, String current) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    for (String amount : new String[] {old, current}) {
      if (row.getChildCount() > 0) {
        TextView arrow = text("→", 13, MUTED);
        arrow.setPadding(dp(8), 0, dp(8), 0);
        row.addView(arrow);
      }
      TextView value = text(amount, 14, INK);
      value.setSingleLine(true);
      value.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
      row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
    }
    parent.addView(row);
  }

  private void account(LinearLayout parent, FinanceDiff.Entry account) {
    LinearLayout card = column();
    card.setPadding(0, dp(14), 0, dp(14));
    LinearLayout title = new LinearLayout(activity);
    title.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(26), dp(26));
    icon.setMargins(0, 0, dp(10), 0);
    title.addView(icons.icon(account.identity()), icon);
    TextView name = text(account.name(), 14, INK);
    name.setSingleLine(true);
    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
    title.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    TextView delta =
        text(
            FinanceDiff.signed(account.delta()) + (expanded.contains(account.id) ? "  −" : "  ＋"),
            15,
            INK);
    delta.setSingleLine(true);
    delta.setMaxWidth(activity.getResources().getDisplayMetrics().widthPixels / 2);
    delta.setAutoSizeTextTypeUniformWithConfiguration(
        10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    title.addView(delta);
    card.addView(title);
    space(card, 8);
    TextView values =
        text(
            Money.format(FinanceDiff.net(account.before))
                + " → "
                + Money.format(FinanceDiff.net(account.after)),
            11,
            MUTED);
    values.setPadding(dp(36), 0, 0, 0);
    card.addView(values);
    card.setOnClickListener(
        v -> {
          if (!expanded.add(account.id)) expanded.remove(account.id);
          host.redraw();
        });
    card.setContentDescription("对比账户" + account.name());
    card.setFocusable(true);
    parent.addView(card);
    if (expanded.contains(account.id)) {
      if (account.before == null || account.after == null)
        parent.addView(text(account.before == null ? "本次新增" : "本次移出", 11, MUTED));
      else if (!account.before.optString("name").equals(account.after.optString("name")))
        parent.addView(text("原名称 · " + account.before.optString("name"), 11, MUTED));
      row(parent, "资产 · 人民币", transition(account.before, account.after, "assets"));
      if (FinanceDiff.amount(account.before, "liabilities") != 0
          || FinanceDiff.amount(account.after, "liabilities") != 0)
        row(parent, "负债 · 人民币", transition(account.before, account.after, "liabilities"));
      if (account.parts.isEmpty())
        original(parent, account.before, account.after, "native_assets", "assets");
      if (FinanceDiff.amount(account.before, "liabilities") != 0
          || FinanceDiff.amount(account.after, "liabilities") != 0)
        original(parent, account.before, account.after, "native_liabilities", "liabilities");
      for (FinanceDiff.Entry part : account.parts) {
        if (!part.changed) continue;
        space(parent, 10);
        row(parent, part.name(), FinanceDiff.signed(part.delta()));
        parent.addView(text(transition(part.before, part.after, "assets") + " CNY", 11, MUTED));
        original(parent, part.before, part.after, "native_assets", "assets");
      }
      space(parent, 12);
    }
    divider(parent);
  }

  private String transition(JSONObject old, JSONObject current, String field) {
    return Money.format(FinanceDiff.amount(old, field))
        + " → "
        + Money.format(FinanceDiff.amount(current, field));
  }

  private void original(
      LinearLayout parent,
      JSONObject old,
      JSONObject current,
      String nativeField,
      String fallback) {
    String a = old == null ? "CNY" : old.optString("currency", "CNY"),
        b = current == null ? "CNY" : current.optString("currency", "CNY");
    if (a.equals("CNY") && b.equals("CNY")) return;
    long x = old == null ? 0 : old.optLong(nativeField, old.optLong(fallback)),
        y = current == null ? 0 : current.optLong(nativeField, current.optLong(fallback));
    parent.addView(
        text(
            (old == null ? "—" : Money.original(x, a))
                + " → "
                + (current == null ? "—" : Money.original(y, b)),
            11,
            MUTED));
    if (old != null && current != null && a.equals(b) && !a.equals("CNY"))
      parent.addView(
          text(
              "汇率 " + old.optString("rate", "1") + " → " + current.optString("rate", "1"),
              10,
              MUTED));
  }
}
