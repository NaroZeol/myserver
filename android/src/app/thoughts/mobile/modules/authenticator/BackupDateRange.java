package app.thoughts.mobile.modules.authenticator;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Calendar sheet for an inclusive date range, with a draft until Apply is pressed. */
final class BackupDateRange extends Ui {
  private static final int RANGE = 0xfff3e8e0;
  private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy 年 M 月");
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private final LocalDate today;
  private final Map<LocalDate, Button> dateButtons = new LinkedHashMap<>();
  private LocalDate start, end;
  private YearMonth month;
  private TextView monthLabel, startLabel, endLabel;
  private LinearLayout calendar;
  private ImageButton nextMonth;
  private Button apply;

  BackupDateRange(Feature.Host host, LocalDate today, LocalDate start, LocalDate end) {
    super(host);
    this.today = today;
    this.start = start;
    this.end = end;
    month = YearMonth.from(end == null ? today : end);
  }

  Dialog create(BiConsumer<LocalDate, LocalDate> accepted) {
    Dialog dialog = new Dialog(activity);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setCanceledOnTouchOutside(true);
    Window window = dialog.getWindow();
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.setGravity(Gravity.BOTTOM);
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.setDimAmount(.30f);
    window.setWindowAnimations(android.R.style.Animation_InputMethod);

    LinearLayout sheet = column();
    sheet.setPadding(dp(20), dp(8), dp(20), dp(12));
    GradientDrawable surface = flatBackground(PAPER, 0);
    int corner = dp(24);
    surface.setCornerRadii(new float[] {corner, corner, corner, corner, 0, 0, 0, 0});
    sheet.setSaveFromParentEnabled(false);

    LinearLayout header = row();
    TextView title = text("日期范围", 21, INK);
    title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    header.addView(iconButton("close", "关闭日期筛选", dialog::dismiss));
    sheet.addView(header);

    LinearLayout shortcuts = row();
    Button week = button("近 7 天", () -> preset(7), false);
    Button monthPreset = button("近 30 天", () -> preset(30), false);
    addChoice(shortcuts, week);
    addChoice(shortcuts, monthPreset);
    sheet.addView(shortcuts);
    space(sheet, 10);

    LinearLayout values = row();
    startLabel = text("", 14, INK);
    endLabel = text("", 14, INK);
    addDateSummary(values, "开始", startLabel);
    addDateSummary(values, "结束", endLabel);
    sheet.addView(values);

    LinearLayout nav = row();
    nav.addView(iconButton("back", "上个月", () -> moveMonth(-1)));
    monthLabel = text("", 15, INK);
    monthLabel.setGravity(Gravity.CENTER);
    monthLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    nav.addView(monthLabel, new LinearLayout.LayoutParams(0, -2, 1));
    nextMonth = iconButton("back", "下个月", () -> moveMonth(1));
    nextMonth.setRotation(180);
    nav.addView(nextMonth);
    sheet.addView(nav);

    LinearLayout weekdays = row();
    for (String value : new String[] {"一", "二", "三", "四", "五", "六", "日"}) {
      TextView weekday = text(value, 12, MUTED);
      weekday.setGravity(Gravity.CENTER);
      weekdays.addView(weekday, new LinearLayout.LayoutParams(0, dp(25), 1));
    }
    sheet.addView(weekdays);
    calendar = column();
    sheet.addView(calendar);
    divider(sheet);
    space(sheet, 6);

    LinearLayout actions = row();
    actions.addView(
        button(
            "全部日期",
            () -> {
              dialog.dismiss();
              accepted.accept(null, null);
            },
            false),
        new LinearLayout.LayoutParams(0, -2, 1));
    apply =
        button(
            "应用",
            () -> {
              if (start == null || end == null) return;
              dialog.dismiss();
              accepted.accept(start, end);
            },
            true);
    actions.addView(apply, new LinearLayout.LayoutParams(0, -2, 1));
    sheet.addView(actions);

    ScrollView scroll = new ScrollView(activity);
    scroll.setBackground(surface);
    scroll.setOverScrollMode(ScrollView.OVER_SCROLL_NEVER);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(sheet);
    dialog.setContentView(scroll);
    window.setLayout(
        Math.min(activity.getResources().getDisplayMetrics().widthPixels, dp(480)), -2);
    renderMonth();
    return dialog;
  }

  private LinearLayout row() {
    LinearLayout line = new LinearLayout(activity);
    line.setGravity(Gravity.CENTER_VERTICAL);
    return line;
  }

  private void addChoice(LinearLayout parent, Button button) {
    button.setBackground(
        new RippleDrawable(ColorStateList.valueOf(0x209b5a43), background(PAPER, 10), null));
    LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(0, dp(40), 1);
    space.setMargins(dp(3), 0, dp(3), 0);
    parent.addView(button, space);
  }

  private void addDateSummary(LinearLayout parent, String caption, TextView value) {
    LinearLayout block = column();
    block.setPadding(dp(12), dp(8), dp(12), dp(8));
    block.setBackground(flatBackground(0xfff5f2ed, 10));
    block.addView(text(caption, 12, MUTED));
    space(block, 4);
    value.setSingleLine(true);
    block.addView(value);
    LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
    size.setMargins(dp(3), 0, dp(3), 0);
    parent.addView(block, size);
  }

  private void preset(int days) {
    start = today.minusDays(days - 1);
    end = today;
    month = YearMonth.from(today);
    renderMonth();
  }

  private void moveMonth(int direction) {
    YearMonth target = month.plusMonths(direction);
    if (target.isAfter(YearMonth.from(today))) return;
    month = target;
    renderMonth();
  }

  private void renderMonth() {
    monthLabel.setText(MONTH.format(month));
    nextMonth.setEnabled(month.isBefore(YearMonth.from(today)));
    calendar.removeAllViews();
    dateButtons.clear();
    int offset = month.atDay(1).getDayOfWeek().getValue() - 1;
    int weeks = (offset + month.lengthOfMonth() + 6) / 7;
    for (int week = 0; week < weeks; week++) {
      LinearLayout line = row();
      for (int column = 0; column < 7; column++) {
        int day = week * 7 + column - offset + 1;
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(42), 1);
        if (day < 1 || day > month.lengthOfMonth()) {
          line.addView(new android.widget.Space(activity), size);
          continue;
        }
        LocalDate date = month.atDay(day);
        Button button = button(Integer.toString(day), () -> choose(date), false);
        button.setTextSize(14);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, 0, 0, 0);
        button.setEnabled(!date.isAfter(today));
        line.addView(button, size);
        dateButtons.put(date, button);
      }
      calendar.addView(line);
    }
    updateSelection();
  }

  private void choose(LocalDate date) {
    if (start == null || end != null) {
      start = date;
      end = null;
    } else if (date.isBefore(start)) {
      end = start;
      start = date;
    } else end = date;
    updateSelection();
  }

  private void updateSelection() {
    startLabel.setText(start == null ? "选择日期" : DAY.format(start));
    endLabel.setText(end == null ? "选择日期" : DAY.format(end));
    apply.setEnabled(end != null);
    apply.setAlpha(end == null ? .45f : 1f);
    for (Map.Entry<LocalDate, Button> entry : dateButtons.entrySet()) {
      LocalDate date = entry.getKey();
      Button button = entry.getValue();
      boolean first = date.equals(start), last = date.equals(end);
      boolean boundary = first || last;
      boolean inside = end != null && date.isAfter(start) && date.isBefore(end);
      button.setSelected(boundary || inside);
      button.setContentDescription(
          DAY.format(date) + (first && last ? "，开始和结束日期" : first ? "，开始日期" : last ? "，结束日期" : ""));
      button.setTextColor(
          !button.isEnabled() ? 0xffa7a29a : boundary ? PAPER : date.equals(today) ? BLUE : INK);
      button.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(0x249b5a43),
              flatBackground(boundary ? BLUE : inside ? RANGE : PAPER, boundary ? 12 : 0),
              null));
    }
  }
}
