package app.thoughts.mobile.modules.authenticator;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** A paginated, selectable view of encrypted backup metadata. */
final class BackupHistory extends Dialog {
  interface Reader {
    JSONObject read(String path) throws Exception;
  }

  private static final Pattern VERSION_ID = Pattern.compile("[a-f0-9]{64}");
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
  private static final String[] KINDS = {"all", "automatic", "snapshot"};
  private static final String[] KIND_NAMES = {"全部", "自动备份", "手动快照"};
  private static final int SELECTED = 0xfff3e8e0;
  private final Feature.Host host;
  private final Ui ui;
  private final Reader reader;
  private final BiConsumer<String, String> restore;
  private final Consumer<Dialog> showChild;
  private final BooleanSupplier live;
  private final SharedPreferences prefs;
  private final ZoneId zone = ZoneId.systemDefault();
  private final List<Version> versions = new ArrayList<>();
  private final Set<String> loadedIds = new HashSet<>();
  private final Button[] kinds = new Button[KINDS.length];
  private final GridView grid;
  private final HistoryAdapter adapter = new HistoryAdapter();
  private final Button dateButton, moreButton, retryButton;
  private final ImageButton layoutButton;
  private final TextView state, selection;
  private final LinearLayout selectionBar;
  private int selectedKind;
  private LocalDate startDay, endDay;
  private boolean twoColumns;
  private int generation;
  private String cursor = "";
  private boolean loading;
  private boolean failed;
  private Version selected;

  BackupHistory(
      Feature.Host host,
      Reader reader,
      BiConsumer<String, String> restore,
      Runnable retention,
      Consumer<Dialog> showChild,
      BooleanSupplier live) {
    super(host.activity(), host.activity().getApplicationInfo().theme);
    requestWindowFeature(Window.FEATURE_NO_TITLE);
    this.host = host;
    this.ui = new Ui(host);
    this.reader = reader;
    this.restore = restore;
    this.showChild = showChild;
    this.live = live;
    prefs = host.activity().getSharedPreferences("authenticator_view", 0);
    twoColumns = prefs.getBoolean("backup_history_two_columns", false);

    LinearLayout root = ui.column();
    root.setBackgroundColor(Ui.PAPER);
    root.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
    root.setOnApplyWindowInsetsListener(
        (view, insets) -> {
          view.setPadding(
              ui.dp(16) + insets.getSystemWindowInsetLeft(),
              ui.dp(8) + insets.getSystemWindowInsetTop(),
              ui.dp(16) + insets.getSystemWindowInsetRight(),
              ui.dp(8) + insets.getSystemWindowInsetBottom());
          return insets;
        });

    LinearLayout titleBar = row();
    titleBar.addView(ui.iconButton("back", "返回", this::dismiss));
    TextView title = ui.text("备份版本", 22, Ui.INK);
    title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
    titleBar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    if (retention != null) {
      Button retentionButton = ui.button("保留设置", retention, false);
      titleBar.addView(retentionButton);
    }
    root.addView(titleBar);
    ui.space(root, 8);

    LinearLayout kindBar = row();
    for (int i = 0; i < kinds.length; i++) {
      final int filter = i;
      kinds[i] =
          ui.button(
              KIND_NAMES[i],
              () -> {
                if (selectedKind == filter) return;
                selectedKind = filter;
                refresh();
              },
              false);
      kinds[i].setTextSize(13);
      kinds[i].setMaxLines(1);
      kinds[i].setMinWidth(0);
      kinds[i].setMinimumWidth(0);
      kinds[i].setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
      if (i > 0) size.setMarginStart(ui.dp(6));
      kindBar.addView(kinds[i], size);
    }
    root.addView(kindBar);

    LinearLayout controls = row();
    dateButton = ui.button("", this::pickDate, false);
    dateButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
    dateButton.setMaxLines(1);
    dateButton.setEllipsize(TextUtils.TruncateAt.END);
    controls.addView(dateButton, new LinearLayout.LayoutParams(0, -2, 1));
    layoutButton = ui.iconButton("layout_columns", "切换双栏布局", this::toggleLayout);
    controls.addView(layoutButton);
    root.addView(controls);

    FrameLayout frame = new FrameLayout(getContext());
    grid = new GridView(getContext());
    grid.setNumColumns(twoColumns ? 2 : 1);
    grid.setHorizontalSpacing(ui.dp(8));
    grid.setVerticalSpacing(ui.dp(8));
    grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
    grid.setSelector(new ColorDrawable(android.graphics.Color.TRANSPARENT));
    grid.setVerticalScrollBarEnabled(false);
    grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
    grid.setAdapter(adapter);
    grid.setOnItemClickListener(
        (parent, view, position, id) -> {
          selected = versions.get(position);
          adapter.notifyDataSetChanged();
          renderSelection();
        });
    frame.addView(grid, new FrameLayout.LayoutParams(-1, -1));

    LinearLayout empty = ui.column();
    empty.setGravity(Gravity.CENTER);
    state = ui.text("", 15, Ui.MUTED);
    state.setGravity(Gravity.CENTER);
    empty.addView(state);
    retryButton = ui.button("重试", this::refresh, false);
    empty.addView(retryButton);
    frame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
    grid.setEmptyView(empty);
    root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));

    moreButton = ui.button("加载更多", this::loadPage, false);
    root.addView(moreButton, new LinearLayout.LayoutParams(-1, -2));

    selectionBar = row();
    selection = ui.text("", 12, Ui.MUTED);
    selection.setMaxLines(2);
    selection.setEllipsize(TextUtils.TruncateAt.END);
    selectionBar.addView(selection, new LinearLayout.LayoutParams(0, -2, 1));
    selectionBar.addView(
        ui.button(
            "恢复此版本",
            () -> {
              if (selected != null && live.getAsBoolean())
                restore.accept(selected.id, selected.label());
            },
            true));
    root.addView(selectionBar, new LinearLayout.LayoutParams(-1, -2));

    setContentView(root);
    Window window = getWindow();
    window.setLayout(-1, -1);
    window.setBackgroundDrawable(new ColorDrawable(Ui.PAPER));
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    app.thoughts.mobile.core.PrivacySettings.applySecureFlag(getContext(), window);
    window.setStatusBarColor(Ui.PAPER);
    window.setNavigationBarColor(Ui.PAPER);
    renderFilters();
    renderSelection();
    renderLoading();
    state.setText("正在读取版本…");
  }

  @Override
  public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    if (!focused) return;
    Window window = getWindow();
    if (Build.VERSION.SDK_INT >= 30) {
      WindowInsetsController controller = window.getInsetsController();
      if (controller != null) {
        int light =
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        controller.setSystemBarsAppearance(light, light);
      }
    } else {
      window
          .getDecorView()
          .setSystemUiVisibility(
              View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    // Dialog.show() attaches its window after onStart().
    grid.post(
        () -> {
          if (isShowing()) refresh();
        });
  }

  @Override
  protected void onStop() {
    generation++;
    super.onStop();
  }

  void refresh() {
    generation++;
    loading = false;
    failed = false;
    cursor = "";
    versions.clear();
    loadedIds.clear();
    selected = null;
    adapter.notifyDataSetChanged();
    grid.setSelection(0);
    renderFilters();
    renderSelection();
    loadPage();
  }

  private void loadPage() {
    if (loading || cursor == null || !isShowing() || !live.getAsBoolean()) return;
    loading = true;
    failed = false;
    renderLoading();
    int ticket = generation;
    String path = requestPath();
    host.executor()
        .execute(
            () -> {
              try {
                JSONObject response = reader.read(path);
                JSONArray items = response.getJSONArray("items");
                List<Version> page = new ArrayList<>(items.length());
                for (int i = 0; i < items.length(); i++) {
                  JSONObject item = items.getJSONObject(i);
                  String id = item.getString("id");
                  String kind = item.getString("kind");
                  if (!VERSION_ID.matcher(id).matches()
                      || !"automatic".equals(kind) && !"snapshot".equals(kind)) continue;
                  ZonedDateTime created =
                      OffsetDateTime.parse(item.getString("created_at")).atZoneSameInstant(zone);
                  page.add(new Version(id, kind, DATE.format(created), TIME.format(created)));
                }
                String next = response.isNull("next") ? null : response.getString("next");
                host.activity()
                    .runOnUiThread(
                        () -> {
                          if (!accept(ticket)) return;
                          if (next != null && !next.equals(cursor)) cursor = next;
                          else cursor = null;
                          for (Version version : page)
                            if (loadedIds.add(version.id)) versions.add(version);
                          loading = false;
                          adapter.notifyDataSetChanged();
                          renderLoading();
                        });
              } catch (Exception e) {
                host.activity()
                    .runOnUiThread(
                        () -> {
                          if (!accept(ticket)) return;
                          loading = false;
                          failed = true;
                          renderLoading();
                        });
              }
            });
  }

  private String requestPath() {
    Uri.Builder path =
        Uri.parse("/authenticator/versions")
            .buildUpon()
            .appendQueryParameter("kind", KINDS[selectedKind]);
    if (startDay != null) {
      path.appendQueryParameter("from", startDay.atStartOfDay(zone).toOffsetDateTime().toString());
      path.appendQueryParameter(
          "until", endDay.plusDays(1).atStartOfDay(zone).toOffsetDateTime().toString());
    }
    if (!cursor.isEmpty()) path.appendQueryParameter("before", cursor);
    return path.build().toString();
  }

  private boolean accept(int ticket) {
    return ticket == generation && isShowing() && live.getAsBoolean();
  }

  private void renderFilters() {
    for (int i = 0; i < kinds.length; i++) {
      boolean active = i == selectedKind;
      kinds[i].setSelected(active);
      kinds[i].setTextColor(active ? Ui.BLUE : Ui.INK);
      kinds[i].setBackground(tileBackground(active));
    }
    String label =
        startDay == null
            ? "全部日期"
            : startDay.equals(endDay)
                ? DATE.format(startDay)
                : DATE.format(startDay) + " – " + DATE.format(endDay);
    dateButton.setText(label + " ▾");
    dateButton.setContentDescription("日期范围，" + label);
    layoutButton.setImageDrawable(Ui.icon(twoColumns ? "layout_rows" : "layout_columns", Ui.INK));
    String layoutLabel = twoColumns ? "切换单栏布局" : "切换双栏布局";
    layoutButton.setContentDescription(layoutLabel);
    layoutButton.setTooltipText(layoutLabel);
  }

  private void renderSelection() {
    selectionBar.setVisibility(selected == null ? View.GONE : View.VISIBLE);
    selection.setText(
        selected == null ? "" : selected.type() + "\n" + selected.date + " " + selected.time);
  }

  private void renderLoading() {
    boolean hasVersions = !versions.isEmpty();
    state.setText(
        loading
            ? "正在读取版本…"
            : failed
                ? "读取失败，请重试"
                : "all".equals(KINDS[selectedKind]) && startDay == null ? "还没有备份" : "没有符合条件的版本");
    retryButton.setVisibility(failed && !hasVersions ? View.VISIBLE : View.GONE);
    moreButton.setVisibility(
        cursor != null && (!cursor.isEmpty() || hasVersions) ? View.VISIBLE : View.GONE);
    moreButton.setText(loading ? "正在加载…" : failed ? "重试加载" : "加载更多");
    moreButton.setEnabled(!loading);
  }

  private void toggleLayout() {
    int anchor = grid.getFirstVisiblePosition();
    twoColumns = !twoColumns;
    prefs.edit().putBoolean("backup_history_two_columns", twoColumns).apply();
    grid.setNumColumns(twoColumns ? 2 : 1);
    adapter.notifyDataSetChanged();
    grid.setSelection(anchor);
    renderFilters();
  }

  private void pickDate() {
    Dialog picker =
        new BackupDateRange(host, LocalDate.now(zone), startDay, endDay)
            .create(
                (start, end) -> {
                  startDay = start;
                  endDay = end;
                  refresh();
                });
    showChild.accept(picker);
  }

  private LinearLayout row() {
    LinearLayout row = new LinearLayout(getContext());
    row.setGravity(Gravity.CENTER_VERTICAL);
    return row;
  }

  private RippleDrawable tileBackground(boolean active) {
    GradientDrawable body = ui.background(active ? SELECTED : Ui.PAPER, 12);
    if (active) body.setStroke(ui.dp(1), Ui.BLUE);
    return new RippleDrawable(ColorStateList.valueOf(0x189b5a43), body, null);
  }

  private static final class Version {
    final String id, kind, date, time;

    Version(String id, String kind, String date, String time) {
      this.id = id;
      this.kind = kind;
      this.date = date;
      this.time = time;
    }

    String type() {
      return "snapshot".equals(kind) ? "手动快照" : "自动备份";
    }

    String label() {
      return date + " " + time + " · " + type();
    }
  }

  private final class HistoryAdapter extends BaseAdapter {
    @Override
    public int getCount() {
      return versions.size();
    }

    @Override
    public Version getItem(int position) {
      return versions.get(position);
    }

    @Override
    public long getItemId(int position) {
      return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
      Version version = getItem(position);
      Tile tile = convertView instanceof Tile ? (Tile) convertView : new Tile();
      tile.bind(version);
      return tile;
    }
  }

  private final class Tile extends LinearLayout {
    private final TextView kind, date, marker;

    Tile() {
      super(BackupHistory.this.getContext());
      setOrientation(VERTICAL);
      setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
      setMinimumHeight(ui.dp(68));
      LinearLayout title = row();
      kind = ui.text("", 14, Ui.INK);
      kind.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      title.addView(kind, new LinearLayout.LayoutParams(0, -2, 1));
      marker = ui.text("✓", 14, Ui.BLUE);
      title.addView(marker);
      addView(title);
      ui.space(this, 6);
      date = ui.text("", 12, Ui.MUTED);
      addView(date);
    }

    void bind(Version version) {
      boolean active = selected != null && version.id.equals(selected.id);
      kind.setText(version.type());
      kind.setTextColor("snapshot".equals(version.kind) ? Ui.BLUE : Ui.INK);
      marker.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
      date.setText(version.date + (twoColumns ? "\n" : "  ") + version.time);
      setBackground(tileBackground(active));
      setSelected(active);
      setContentDescription(version.label());
    }
  }
}
