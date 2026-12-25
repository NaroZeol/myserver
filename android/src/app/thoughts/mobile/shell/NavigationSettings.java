package app.thoughts.mobile.shell;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.*;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.ReorderRows;
import app.thoughts.mobile.core.Ui;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;

/** Startup and bottom bar preferences for the modules registered by the shell. */
public final class NavigationSettings extends Ui {
  public static final int MAX_PINNED = 5;
  private static final String DEFAULT_PAGE = "authenticator";
  private static final String STARTUP = "startup_page";
  private static final String PINNED = "pinned_modules";
  private static final List<String> DEFAULT_PINS =
      Arrays.asList("authenticator", "server", "inbox", "finance", "thoughts");
  private final Map<String, Feature> modules;
  private final SharedPreferences preferences;

  public NavigationSettings(Feature.Host host, Map<String, Feature> modules) {
    super(host);
    this.modules = modules;
    preferences = activity.getSharedPreferences("app_navigation", 0);
  }

  public String startupPage() {
    String page = preferences.getString(STARTUP, DEFAULT_PAGE);
    if (modules.containsKey(page)) return page;
    return modules.containsKey(DEFAULT_PAGE) ? DEFAULT_PAGE : modules.keySet().iterator().next();
  }

  String startupLabel() {
    return modules.get(startupPage()).label();
  }

  public List<Feature> pinnedModules() {
    List<Feature> pinned = new ArrayList<>();
    for (String id : pinnedIds()) pinned.add(modules.get(id));
    return pinned;
  }

  private List<String> pinnedIds() {
    Set<String> valid = new LinkedHashSet<>();
    try {
      JSONArray saved = new JSONArray(preferences.getString(PINNED, "[]"));
      for (int i = 0; i < saved.length() && valid.size() < MAX_PINNED; i++) {
        String id = saved.optString(i);
        if (modules.containsKey(id)) valid.add(id);
      }
    } catch (JSONException ignored) {
      // Use the default bottom bar if the preference can't be read.
    }
    return valid.isEmpty() ? defaultPins() : new ArrayList<>(valid);
  }

  private List<String> defaultPins() {
    List<String> pinned = new ArrayList<>();
    for (String id : DEFAULT_PINS) if (modules.containsKey(id)) pinned.add(id);
    if (pinned.isEmpty()) pinned.add(modules.keySet().iterator().next());
    return pinned;
  }

  private String[] labels(List<String> ids) {
    String[] labels = new String[ids.size()];
    for (int i = 0; i < ids.size(); i++) labels[i] = modules.get(ids.get(i)).label();
    return labels;
  }

  public AlertDialog chooseStartup() {
    List<String> ids = new ArrayList<>(modules.keySet());
    return new AlertDialog.Builder(activity)
        .setTitle("开屏页面")
        .setSingleChoiceItems(
            labels(ids),
            ids.indexOf(startupPage()),
            (dialog, which) -> {
              if (preferences.edit().putString(STARTUP, ids.get(which)).commit()) {
                dialog.dismiss();
                host.redraw();
              } else status("开屏页面未保存，请重试");
            })
        .setNegativeButton("取消", null)
        .show();
  }

  public Dialog showModules() {
    Dialog panel = new Dialog(activity);
    panel.requestWindowFeature(Window.FEATURE_NO_TITLE);
    panel.setCanceledOnTouchOutside(true);
    Window window = panel.getWindow();
    window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    window.setGravity(Gravity.BOTTOM);
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    window.setDimAmount(.30f);
    window.setWindowAnimations(android.R.style.Animation_InputMethod);
    if ((activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)
            != 0
        && app.thoughts.mobile.core.PrivacySettings.blockScreenshots(activity)) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    LinearLayout sheet = column();
    sheet.setPadding(dp(20), dp(12), dp(20), dp(16));
    GradientDrawable background = flatBackground(PAPER, 0);
    int radius = dp(24);
    background.setCornerRadii(new float[] {radius, radius, radius, radius, 0, 0, 0, 0});
    sheet.setBackground(background);

    LinearLayout header = new LinearLayout(activity);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("模块", 22, INK);
    title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    Button editBar =
        button(
            "编辑底栏",
            () -> {
              panel.dismiss();
              edit();
            },
            false);
    editBar.setTextColor(BLUE);
    header.addView(editBar);
    sheet.addView(header);

    ScrollView scroll = new ScrollView(activity);
    LinearLayout groups = column();
    scroll.addView(groups);
    List<Feature> pinned = pinnedModules();
    List<Feature> other = new ArrayList<>(modules.values());
    other.removeAll(pinned);
    renderModuleTiles(groups, other, panel);
    space(groups, 12);
    TextView pinnedHeading = text("已固定", 13, MUTED);
    if (android.os.Build.VERSION.SDK_INT >= 28) pinnedHeading.setAccessibilityHeading(true);
    groups.addView(pinnedHeading);
    space(groups, 8);
    renderModuleTiles(groups, pinned, panel);
    sheet.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

    panel.setContentView(sheet);
    panel.show();
    window.setLayout(
        Math.min(activity.getResources().getDisplayMetrics().widthPixels, dp(560)), -2);
    return panel;
  }

  private void renderModuleTiles(LinearLayout groups, List<Feature> modules, Dialog panel) {
    LinearLayout row = null;
    for (int index = 0; index < modules.size(); index++) {
      if (index % 3 == 0) {
        row = new LinearLayout(activity);
        groups.addView(row);
      }
      Feature module = modules.get(index);
      boolean selected = module.id().equals(host.activeFeature());
      Button tile =
          button(
              module.label(),
              () -> {
                panel.dismiss();
                host.navigate(module.id());
              },
              false);
      tile.setAllCaps(false);
      tile.setSelected(selected);
      tile.setTextColor(selected ? BLUE : INK);
      tile.setTextSize(13);
      tile.setPadding(dp(4), dp(10), dp(4), dp(8));
      tile.setBackground(
          new RippleDrawable(
              ColorStateList.valueOf(0x229b5a43),
              flatBackground(selected ? 0xfff2e7e0 : 0xfff5f2ed, 14),
              null));
      Drawable symbol = icon(module.id(), selected ? BLUE : INK);
      symbol.setBounds(0, 0, dp(24), dp(24));
      tile.setCompoundDrawables(null, symbol, null, null);
      tile.setCompoundDrawablePadding(dp(6));
      row.addView(tile, moduleTileSize());
    }
    if (row != null && modules.size() % 3 != 0) {
      for (int index = modules.size() % 3; index < 3; index++) {
        row.addView(new Space(activity), moduleTileSize());
      }
    }
  }

  private LinearLayout.LayoutParams moduleTileSize() {
    LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(74), 1);
    size.setMargins(dp(3), dp(3), dp(3), dp(3));
    return size;
  }

  public AlertDialog edit() {
    List<String> draft = pinnedIds();
    LinearLayout rows = column();
    rows.setPadding(dp(24), dp(8), dp(12), dp(16));
    ScrollView scroll = new ScrollView(activity);
    scroll.addView(rows);
    renderEditor(rows, scroll, draft);
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("自定义导航栏")
            .setView(scroll)
            .setNeutralButton("恢复默认", null)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .show();
    dialog
        .getButton(AlertDialog.BUTTON_NEUTRAL)
        .setOnClickListener(
            v -> {
              draft.clear();
              draft.addAll(defaultPins());
              renderEditor(rows, scroll, draft);
              scroll.smoothScrollTo(0, 0);
            });
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (preferences.edit().putString(PINNED, new JSONArray(draft).toString()).commit()) {
                dialog.dismiss();
                host.redraw();
              } else status("导航栏未保存，请重试");
            });
    return dialog;
  }

  private void renderEditor(LinearLayout rows, ScrollView scroll, List<String> draft) {
    rows.removeAllViews();
    section(rows, "底栏模块", draft.size() + " / " + MAX_PINNED);
    ReorderRows ordered =
        new ReorderRows(
            activity,
            scroll,
            (from, to) -> {
              draft.add(to, draft.remove(from));
            });
    rows.addView(ordered);
    for (String id : draft) {
      Feature module = modules.get(id);
      String label = module.label();
      LinearLayout row = moduleRow(module);
      row.setBackgroundColor(PAPER);
      action(
          row,
          "close",
          "移除" + label,
          draft.size() > 1,
          () -> {
            draft.remove(id);
            renderEditor(rows, scroll, draft);
          });
      ImageButton handle = iconButton("drag", "拖动排序 " + label, () -> {});
      row.addView(handle);
      ordered.addRow(row, handle);
    }
    space(rows, 12);
    section(rows, "更多模块", draft.size() == MAX_PINNED ? "移除一项后可添加" : "");
    for (Feature module : modules.values()) {
      if (draft.contains(module.id())) continue;
      LinearLayout row = moduleRow(module);
      rows.addView(row);
      action(
          row,
          "add",
          "固定" + module.label(),
          draft.size() < MAX_PINNED,
          () -> {
            draft.add(module.id());
            renderEditor(rows, scroll, draft);
          });
    }
  }

  private void section(LinearLayout rows, String label, String detail) {
    LinearLayout line = new LinearLayout(activity);
    line.setGravity(Gravity.CENTER_VERTICAL);
    line.setPadding(0, dp(10), dp(12), dp(10));
    line.addView(text(label, 14, INK), new LinearLayout.LayoutParams(0, -2, 1));
    line.addView(text(detail, 12, MUTED));
    rows.addView(line);
    divider(rows);
  }

  private LinearLayout moduleRow(Feature module) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    ImageView icon = new ImageView(activity);
    icon.setImageDrawable(icon(module.id(), MUTED));
    row.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
    TextView label = text(module.label(), 15, INK);
    label.setPadding(dp(10), 0, 0, 0);
    row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    return row;
  }

  private void action(
      LinearLayout row, String icon, String label, boolean enabled, Runnable click) {
    ImageButton button = iconButton(icon, label, click);
    button.setEnabled(enabled);
    button.setAlpha(enabled ? 1 : .28f);
    row.addView(button);
  }
}
