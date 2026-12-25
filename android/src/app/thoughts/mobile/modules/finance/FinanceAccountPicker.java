package app.thoughts.mobile.modules.finance;

import android.app.Dialog;
import android.graphics.Typeface;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import app.thoughts.mobile.core.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** One adaptable selection surface with pinned actions and keyboard-aware results. */
final class FinanceAccountPicker extends FinanceUi {
  private final FinanceSources icons;
  private final JSONArray options;
  private final boolean multiple;
  private final Consumer<List<JSONObject>> accepted;
  private final Set<String> selected = new LinkedHashSet<>();
  private final LinearLayout cards, types;
  private final TextView empty;
  private final EditText search;
  private final Dialog dialog;
  private final Button confirm;
  private final String[] keys = {"", "wallet", "bank", "investment", "custom"};
  private String kind = "";

  FinanceAccountPicker(
      Feature.Host host,
      String title,
      JSONArray options,
      boolean multiple,
      Consumer<List<JSONObject>> accepted) {
    super(host);
    icons = new FinanceSources(activity);
    this.options = options;
    this.multiple = multiple;
    this.accepted = accepted;
    dialog = new Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    LinearLayout root = column();
    root.setBackgroundColor(PAPER);
    root.setPadding(dp(20), dp(8), dp(20), dp(8));
    root.setFocusableInTouchMode(true);
    LinearLayout header = new LinearLayout(activity);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.addView(iconButton("back", "取消", dialog::dismiss));
    TextView heading = text(title, 20, INK);
    heading.setTypeface(Typeface.create("sans-serif-medium", 0));
    heading.setSingleLine(true);
    heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
    header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(header);
    space(root, 14);
    search = input("搜索账户、银行或简称", false);
    search.setContentDescription("搜索账户");
    search.setSingleLine(true);
    search.setBackground(flatBackground(SURFACE, 12));
    root.addView(search);
    space(root, 12);
    HorizontalScrollView filters = new HorizontalScrollView(activity);
    filters.setHorizontalScrollBarEnabled(false);
    types = new LinearLayout(activity);
    String[] labels = {"全部", "支付", "银行", "投资", "其他"};
    for (int i = 0; i < keys.length; i++) {
      final String key = keys[i];
      Button filter =
          button(
              labels[i],
              () -> {
                kind = key;
                filters();
                render();
              },
              false);
      filter.setTextSize(12);
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, dp(44));
      size.setMargins(0, 0, dp(6), 0);
      types.addView(filter, size);
    }
    filters.addView(types);
    root.addView(filters);
    space(root, 12);
    cards = column();
    empty = text("没有匹配的账户", 13, MUTED);
    empty.setPadding(0, dp(24), 0, dp(24));
    empty.setGravity(Gravity.CENTER);
    LinearLayout results = column();
    results.addView(empty);
    results.addView(cards);
    ScrollView scroll = new ScrollView(activity);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(results);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    space(root, 10);
    divider(root);
    LinearLayout actions = new LinearLayout(activity);
    actions.setPadding(0, dp(10), 0, dp(2));
    actions.addView(
        button("取消", dialog::dismiss, false), new LinearLayout.LayoutParams(0, dp(50), 1));
    confirm =
        button(
            multiple ? "添加" : "自定义账户",
            () -> {
              List<JSONObject> chosen = new ArrayList<>();
              if (multiple) {
                for (int i = 0; i < options.length(); i++) {
                  JSONObject option = options.optJSONObject(i);
                  if (selected.contains(option.optString("id"))) chosen.add(option);
                }
              } else {
                JSONObject custom = FinanceModel.find(options, "id", "custom");
                if (custom != null) chosen.add(custom);
              }
              if (chosen.isEmpty()) return;
              dialog.dismiss();
              accepted.accept(chosen);
            },
            true);
    actions.addView(confirm, new LinearLayout.LayoutParams(0, dp(50), 2));
    root.addView(actions);
    dialog.setContentView(root);
    Window window = dialog.getWindow();
    window.setLayout(-1, -1);
    app.thoughts.mobile.core.PrivacySettings.applySecureFlag(activity, window);
    window.setStatusBarColor(PAPER);
    window.setNavigationBarColor(PAPER);
    window
        .getDecorView()
        .setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    window.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    search.addTextChangedListener(watcher(this::render));
    filters();
    render();
    root.requestFocus();
    dialog.show();
  }

  private void filters() {
    for (int i = 0; i < keys.length; i++) {
      Button filter = (Button) types.getChildAt(i);
      boolean active = keys[i].equals(kind);
      filter.setSelected(active);
      filter.setTextColor(active ? INK : MUTED);
      filter.setBackground(flatBackground(active ? SURFACE : 0x00000000, 22));
    }
  }

  private void render() {
    cards.removeAllViews();
    String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
    int count = 0;
    LinearLayout row = null;
    for (int i = 0; i < options.length(); i++) {
      JSONObject option = options.optJSONObject(i);
      if (!multiple && option.optString("id").equals("custom")) continue;
      if ((!kind.isEmpty() && !kind.equals(option.optString("kind")))
          || !icons.matches(option, query)) continue;
      if (count % 2 == 0) {
        row = new LinearLayout(activity);
        row.setGravity(Gravity.TOP);
        cards.addView(row);
      }
      LinearLayout card = column();
      card.setPadding(dp(12), dp(12), dp(12), dp(12));
      card.setMinimumHeight(dp(82));
      LinearLayout title = new LinearLayout(activity);
      title.setGravity(Gravity.CENTER_VERTICAL);
      title.addView(icons.icon(option), new LinearLayout.LayoutParams(dp(26), dp(26)));
      TextView mark = text("", 16, BLUE);
      mark.setGravity(Gravity.END);
      mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      if (multiple) title.addView(mark, new LinearLayout.LayoutParams(0, -2, 1));
      card.addView(title);
      space(card, 8);
      TextView name = text(option.optString("name"), 13, INK);
      name.setMaxLines(2);
      name.setEllipsize(android.text.TextUtils.TruncateAt.END);
      card.addView(name);
      card.setFocusable(true);
      card.setContentDescription(option.optString("name"));
      if (multiple)
        card.setAccessibilityDelegate(
            new View.AccessibilityDelegate() {
              @Override
              public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName("android.widget.CheckBox");
                info.setCheckable(true);
                info.setChecked(selected.contains(option.optString("id")));
              }
            });
      Runnable paint =
          () -> {
            boolean chosen = selected.contains(option.optString("id"));
            card.setSelected(chosen);
            touchSurface(card, chosen);
            mark.setText(chosen ? "✓" : "○");
            mark.setTextColor(chosen ? BLUE : MUTED);
          };
      paint.run();
      card.setOnClickListener(
          v -> {
            if (!multiple) {
              dialog.dismiss();
              accepted.accept(Collections.singletonList(option));
            } else {
              if (!selected.add(option.optString("id"))) selected.remove(option.optString("id"));
              paint.run();
              selectionChanged();
            }
          });
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -1, 1);
      size.setMargins(count % 2 == 0 ? 0 : dp(5), 0, count % 2 == 0 ? dp(5) : 0, dp(10));
      row.addView(card, size);
      count++;
    }
    if (count % 2 == 1) {
      LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(0, -1, 1);
      spacer.setMargins(dp(5), 0, 0, 0);
      row.addView(new View(activity), spacer);
    }
    empty.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
    selectionChanged();
  }

  private void selectionChanged() {
    if (multiple) {
      confirm.setEnabled(!selected.isEmpty());
      confirm.setAlpha(selected.isEmpty() ? 0.45f : 1f);
      confirm.setText(selected.isEmpty() ? "添加" : "添加（" + selected.size() + "）");
    }
  }
}
