package app.thoughts.mobile.modules.finance;

import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class FinanceTrend extends FinanceUi {
  private final FinanceFeature feature;
  private final JSONObject source, item;
  private final List<FinanceTrendPoint> points = new ArrayList<>();
  private final List<FinanceTrendPoint> visible = new ArrayList<>();
  private LocalDate through, selected, baseline;
  private int range = 1, request;
  private boolean loading, hasMore;
  private String failure = "";
  private LinearLayout content, result;
  private FinanceChart chart;
  private ImageButton previous, next;
  private TextView day, amount, originals;
  private Button compare, open;
  private int cursor;

  FinanceTrend(FinanceFeature feature, JSONObject source, JSONObject item, LocalDate through) {
    super(feature.host());
    this.feature = feature;
    this.source = source;
    this.item = item;
    this.through = through;
  }

  String title() {
    return source == null ? "净资产趋势" : item == null ? "账户趋势" : "细分项趋势";
  }

  void overview(LinearLayout surface, JSONArray snapshots, LocalDate date, boolean older) {
    if (!date.equals(through)) selected = baseline = null;
    through = date;
    points.clear();
    add(snapshots);
    hasMore = older;
    render(surface);
  }

  void refresh() {
    load(false);
  }

  private void add(JSONArray values) {
    for (int i = 0; values != null && i < values.length(); i++)
      points.add(new FinanceTrendPoint(values.optJSONObject(i), source == null));
    points.sort(Comparator.comparing(point -> point.date));
  }

  private void load(boolean older) {
    if (source == null) {
      feature.loadOlderRecords();
      return;
    }
    int token = ++request;
    loading = true;
    failure = "";
    if (content != null) draw();
    String before = older && !points.isEmpty() ? points.get(0).date.toString() : "";
    feature.readTrend(
        source.optString("id"),
        item == null ? "" : item.optString("id"),
        through,
        before,
        value -> {
          if (token != request || !feature.showingTrend(this)) return;
          loading = false;
          hasMore = value.optBoolean("has_more");
          if (!older) points.clear();
          add(value.optJSONArray("points"));
          draw();
        },
        message -> {
          if (token != request || !feature.showingTrend(this)) return;
          loading = false;
          failure = message;
          draw();
        });
  }

  void render(LinearLayout surface) {
    content = panel(surface, 12, SOFT);
    draw();
  }

  private void draw() {
    if (content == null) return;
    content.removeAllViews();
    if (source != null) {
      String name = source.optString("name");
      if (item != null) name += " / " + item.optString("name");
      content.addView(text(name, 14, INK));
      space(content, 8);
    }
    LinearLayout ranges = new LinearLayout(activity);
    String[] labels = {"近3个月", "近1年", "全部"};
    for (int i = 0; i < labels.length; i++) {
      int selection = i;
      Button tab =
          button(
              labels[i],
              () -> {
                range = selection;
                draw();
              },
              false);
      tab.setSelected(range == i);
      touchSurface(tab, range == i);
      tab.setTextColor(range == i ? BLUE : MUTED);
      ranges.addView(tab, new LinearLayout.LayoutParams(0, dp(44), 1));
    }
    content.addView(ranges);
    space(content, 8);

    visible.clear();
    LocalDate start = range == 0 ? through.minusMonths(3) : through.minusYears(1);
    for (FinanceTrendPoint point : points)
      if (range == 2 || !point.date.isBefore(start)) visible.add(point);
    int recorded = 0, latest = -1;
    for (int i = 0; i < visible.size(); i++) {
      if (visible.get(i).amount == null) continue;
      recorded++;
      latest = i;
    }
    if (latest >= 0) {
      cursor = index(selected);
      if (cursor < 0) cursor = latest;
      if (index(baseline) < 0) baseline = null;
      chart = new FinanceChart(activity, visible, title(), this::select);
      content.addView(chart, new LinearLayout.LayoutParams(-1, -2));

      LinearLayout readout = new LinearLayout(activity);
      readout.setGravity(Gravity.CENTER_VERTICAL);
      previous = iconButton("back", "上一条记录", () -> select(adjacent(-1)));
      next = iconButton("back", "下一条记录", () -> select(adjacent(1)));
      next.setScaleX(-1);
      readout.addView(previous);
      LinearLayout value = column();
      value.setGravity(Gravity.CENTER_HORIZONTAL);
      day = text("", 12, MUTED);
      day.setGravity(Gravity.CENTER);
      value.addView(day);
      amount = text("", 22, INK);
      amount.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      amount.setMaxLines(1);
      amount.setGravity(Gravity.CENTER);
      amount.setAutoSizeTextTypeUniformWithConfiguration(12, 22, 1, TypedValue.COMPLEX_UNIT_SP);
      value.addView(amount);
      originals = text("", 11, MUTED);
      originals.setGravity(Gravity.CENTER);
      value.addView(originals);
      readout.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
      readout.addView(next);
      content.addView(readout);
      result = column();
      content.addView(result);
      LinearLayout actions = new LinearLayout(activity);
      compare =
          button(
              "选点对比",
              () -> {
                baseline = baseline == null ? visible.get(cursor).date : null;
                updateSelection();
              },
              false);
      compare.setEnabled(recorded > 1);
      actions.addView(compare, new LinearLayout.LayoutParams(0, -2, 1));
      open =
          source == null
              ? button("记录详情", () -> feature.openTrendRecord(visible.get(cursor).id), false)
              : null;
      if (open != null) actions.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
      content.addView(actions);
      updateSelection();
    } else if (!loading && failure.isEmpty()) {
      content.addView(text("这个时间范围内没有余额记录", 13, MUTED));
      space(content, 12);
    }
    if (loading) content.addView(text("正在读取记录…", 13, MUTED));
    else if (!failure.isEmpty()) {
      content.addView(text(failure, 13, ALERT));
      content.addView(button("重试", () -> load(!points.isEmpty()), false));
    } else if (hasMore && (range == 2 || points.isEmpty() || !points.get(0).date.isBefore(start)))
      content.addView(button("更早记录", () -> load(true), false));
  }

  private int index(LocalDate date) {
    if (date != null)
      for (int i = 0; i < visible.size(); i++)
        if (visible.get(i).amount != null && visible.get(i).date.equals(date)) return i;
    return -1;
  }

  private int adjacent(int step) {
    for (int i = cursor + step; i >= 0 && i < visible.size(); i += step)
      if (visible.get(i).amount != null) return i;
    return -1;
  }

  private void select(int position) {
    if (position < 0 || position == cursor) return;
    cursor = position;
    selected = visible.get(cursor).date;
    updateSelection();
  }

  private void updateSelection() {
    FinanceTrendPoint point = visible.get(cursor);
    day.setText(point.date.toString());
    amount.setText(Money.format(point.amount));
    String original = original(point.original);
    originals.setText(original);
    originals.setVisibility(
        original.isEmpty() ? android.view.View.GONE : android.view.View.VISIBLE);
    previous.setEnabled(adjacent(-1) >= 0);
    next.setEnabled(adjacent(1) >= 0);
    previous.setAlpha(previous.isEnabled() ? 1 : .3f);
    next.setAlpha(next.isEnabled() ? 1 : .3f);
    int base = index(baseline);
    chart.selection(cursor, base);
    compare.setText(base < 0 ? "选点对比" : "结束对比");
    compare.setTextColor(base < 0 ? BLUE : INK);
    result.removeAllViews();
    if (base < 0) return;
    space(result, 8);
    LinearLayout panel = panel(result, 12, SELECTED);
    if (base == cursor) {
      panel.addView(text("已选一条 · 再选一条记录", 12, INK));
      return;
    }
    FinanceTrendPoint old = visible.get(Math.min(base, cursor));
    FinanceTrendPoint current = visible.get(Math.max(base, cursor));
    panel.addView(text(old.date + " → " + current.date, 11, MUTED));
    TextView delta = text(FinanceDiff.signed(current.amount - old.amount), 20, INK);
    delta.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    panel.addView(delta);
    panel.addView(text(Money.format(old.amount) + " → " + Money.format(current.amount), 12, MUTED));
    Set<String> currencies = new LinkedHashSet<>();
    if (old.original != null) old.original.keys().forEachRemaining(currencies::add);
    if (current.original != null) current.original.keys().forEachRemaining(currencies::add);
    for (String code : currencies) {
      boolean a = old.original != null && old.original.has(code);
      boolean b = current.original != null && current.original.has(code);
      String before = a ? Money.original(old.original.optLong(code), code) : "—";
      String after = b ? Money.original(current.original.optLong(code), code) : "—";
      panel.addView(text(before + " → " + after, 11, MUTED));
      if (a && b) {
        long change = current.original.optLong(code) - old.original.optLong(code);
        panel.addView(text((change > 0 ? "+" : "") + Money.original(change, code), 11, INK));
      }
    }
  }

  private String original(JSONObject value) {
    if (value == null) return "";
    List<String> parts = new ArrayList<>();
    value.keys().forEachRemaining(code -> parts.add(Money.original(value.optLong(code), code)));
    return String.join(" · ", parts);
  }
}
