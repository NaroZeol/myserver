package app.thoughts.mobile.modules.finance;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.*;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.connection.CapabilityEnrollment;
import app.thoughts.mobile.core.connection.ConnectionFailure;
import app.thoughts.mobile.core.connection.ServerApi;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Scheme A: source allocation and net-asset history, backed by authorized SSH RPC. */
public final class FinanceFeature extends FinanceUi implements Feature {
  private static final ExecutorService WORK = Executors.newSingleThreadExecutor();

  interface Transport {
    JSONObject request(ServerProfile profile, String path, String method, JSONObject body)
        throws Exception;
  }

  private final Transport transport;
  private final FinanceSources icons;
  private JSONObject data, selected, checkedOut;
  private ServerProfile renderedProfile;
  private FinanceCompare comparison;
  private String page = "overview", allocation = "assets", failure = "";
  private int generation;
  private boolean loading, writing, enableNeeded;

  public FinanceFeature(Feature.Host host) {
    this(host, (profile, path, method, body) -> new ServerApi(profile).request(path, method, body));
  }

  FinanceFeature(Feature.Host host, Transport transport) {
    super(host);
    this.transport = transport;
    icons = new FinanceSources(activity);
  }

  Feature.Host host() {
    return host;
  }

  public String id() {
    return "finance";
  }

  public String label() {
    return "财务";
  }

  public String title() {
    checkProfile();
    return page.equals("overview")
        ? "财务"
        : page.equals("sources")
            ? "账户管理"
            : page.equals("history") ? "历史记录" : page.equals("compare") ? "历史对比" : "记录详情";
  }

  public boolean hasBack() {
    checkProfile();
    return !page.equals("overview") || checkedOut != null;
  }

  public void back() {
    if (page.equals("overview") && checkedOut != null) {
      returnLatest();
      return;
    }
    page = page.equals("compare") || page.equals("detail") ? "history" : "overview";
    comparison = null;
    selected = null;
    host.redraw();
  }

  public String headerAction() {
    if (data == null) return "";
    if (page.equals("overview") && checkedOut != null) return "返回最新";
    if (page.equals("history")) {
      JSONArray records = data.optJSONArray("snapshots");
      return records != null && records.length() > 1 ? "对比" : "";
    }
    if (page.equals("compare") || checkedOut != null || !host.account().can("finance.write"))
      return "";
    return page.equals("sources") ? "添加账户" : page.equals("detail") ? "编辑" : "批量更新";
  }

  public String headerIcon() {
    if (page.equals("history") || checkedOut != null) return "";
    return page.equals("detail") ? "capture" : page.equals("sources") ? "add" : "";
  }

  public void performHeaderAction() {
    if (page.equals("overview") && checkedOut != null) {
      returnLatest();
      return;
    }
    if (page.equals("history")) {
      JSONArray records = data.optJSONArray("snapshots");
      if (records != null && records.length() > 1) {
        page = "compare";
        failure = "";
        comparison = new FinanceCompare(this, records);
        host.redraw();
      }
    } else if (page.equals("sources")) sourceForm(null);
    else if (!page.equals("compare")) editor(page.equals("detail") ? selected : null, null);
  }

  public void enter() {
    refresh();
  }

  public void resume() {
    FinanceReminder.changedServer(activity);
    FinanceReminder.check(activity);
    if (data != null && host.activeFeature().equals(id())) host.redraw();
  }

  public void refresh() {
    if (page.equals("compare") && comparison != null) {
      comparison.refresh();
      return;
    }
    String detail = page.equals("detail") && selected != null ? selected.optString("id") : null;
    String historical = checkedOut == null ? null : checkedOut.optString("id");
    load(
        "/finance",
        () -> {
          if (detail != null) load("/finance/snapshots/" + detail, null);
          else if (historical != null && page.equals("overview")) checkout(historical);
        });
  }

  public void render(LinearLayout surface) {
    activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    checkProfile();
    if (host.serverProfile() == null) {
      surface.addView(text("尚未连接服务器", 14, MUTED));
      space(surface, 16);
      surface.addView(button("配置服务器", () -> host.navigate("server"), true));
      return;
    }
    renderConnected(surface);
  }

  private void checkProfile() {
    ServerProfile current = host.serverProfile();
    if (renderedProfile == null && current == null) return;
    if (!FinanceReminder.same(renderedProfile, current)) {
      generation++;
      loading = writing = enableNeeded = false;
      data = selected = checkedOut = null;
      comparison = null;
      failure = "";
      page = "overview";
      renderedProfile = current;
    }
  }

  private void renderConnected(LinearLayout surface) {
    if (!host.account().can("finance.read") || enableNeeded) {
      surface.addView(text("财务尚未启用", 14, MUTED));
      space(surface, 16);
      surface.addView(
          button(
              "启用财务",
              () ->
                  CapabilityEnrollment.show(
                      host,
                      "finance.write",
                      () -> {
                        enableNeeded = false;
                        refresh();
                      }),
              true));
      return;
    }
    LinearLayout tools = new LinearLayout(activity);
    tools.setGravity(Gravity.CENTER_VERTICAL);
    TextView state = text(loading ? "正在读取…" : failure.isEmpty() ? "" : "刷新失败", 12, MUTED);
    tools.addView(state, new LinearLayout.LayoutParams(0, -2, 1));
    tools.addView(iconButton("sync", "刷新财务", this::refresh));
    if (data == null
        || (!page.equals("overview") && !page.equals("compare"))
        || loading
        || !failure.isEmpty()) surface.addView(tools);
    if (data == null) {
      if (!failure.isEmpty()) {
        surface.addView(text(failure, 13, MUTED));
        space(surface, 12);
        surface.addView(button("重试", this::refresh, false));
      } else if (!loading) surface.addView(text("暂无记录", 14, MUTED));
      return;
    }
    if (page.equals("compare") && comparison != null) comparison.render(surface);
    else if (page.equals("sources")) renderSources(surface);
    else if (page.equals("history")) renderHistory(surface);
    else if (page.equals("detail") && selected != null) renderDetail(surface);
    else renderOverview(surface);
  }

  private void load(String path, Runnable success) {
    checkProfile();
    ServerProfile profile = host.serverProfile();
    if (profile == null || loading || writing || !host.account().can("finance.read")) return;
    int token = ++generation;
    loading = true;
    failure = "";
    if (host.activeFeature().equals(id())) host.redraw();
    WORK.execute(
        () -> {
          try {
            JSONObject value = transport.request(profile, path, "GET", null);
            runOnUiThread(
                () -> {
                  if (!accept(token, profile)) return;
                  loading = false;
                  if (path.equals("/finance")) {
                    data = value;
                    FinanceReminder.sync(activity, profile, value.optJSONObject("reminder"));
                    offerNotifications(value.optJSONObject("reminder"));
                  } else if (path.startsWith("/finance/snapshots?")) {
                    JSONArray old = data.optJSONArray("snapshots"),
                        more = value.optJSONArray("items");
                    if (old != null && more != null)
                      for (int i = 0; i < more.length(); i++) old.put(more.optJSONObject(i));
                    try {
                      data.put("has_more", value.optBoolean("has_more"));
                    } catch (Exception ignored) {
                    }
                  } else {
                    selected = value;
                    page = "detail";
                  }
                  if (success != null) success.run();
                  if (host.activeFeature().equals(id())) host.redraw();
                });
          } catch (Exception error) {
            runOnUiThread(
                () -> {
                  if (!accept(token, profile)) return;
                  loading = false;
                  failure = errorMessage(error);
                  enableNeeded =
                      error instanceof ConnectionFailure
                          && (((ConnectionFailure) error).code == 401
                              || ((ConnectionFailure) error).code == 403);
                  if (path.startsWith("/finance/snapshots/")
                      && error instanceof ConnectionFailure
                      && ((ConnectionFailure) error).code == 404) {
                    selected = null;
                    if (checkedOut != null) {
                      checkedOut = null;
                      page = "overview";
                    } else page = "history";
                  }
                  if (host.activeFeature().equals(id())) {
                    host.redraw();
                    status(failure);
                  }
                });
          }
        });
  }

  private boolean accept(int token, ServerProfile profile) {
    return token == generation
        && !activity.isDestroyed()
        && FinanceReminder.same(profile, host.serverProfile());
  }

  boolean saving() {
    return writing;
  }

  boolean comparing(FinanceCompare value) {
    return page.equals("compare") && comparison == value;
  }

  void compareRecords(
      String first,
      String second,
      java.util.function.BiConsumer<JSONObject, JSONObject> success,
      java.util.function.Consumer<String> failed) {
    ServerProfile profile = host.serverProfile();
    WORK.execute(
        () -> {
          try {
            JSONObject before =
                transport.request(profile, "/finance/snapshots/" + first, "GET", null);
            JSONObject after =
                transport.request(profile, "/finance/snapshots/" + second, "GET", null);
            runOnUiThread(
                () -> {
                  if (!activity.isDestroyed()
                      && FinanceReminder.same(profile, host.serverProfile()))
                    success.accept(before, after);
                });
          } catch (Exception error) {
            runOnUiThread(
                () -> {
                  if (!activity.isDestroyed()
                      && FinanceReminder.same(profile, host.serverProfile()))
                    failed.accept(errorMessage(error));
                });
          }
        });
  }

  void rates(
      ServerProfile target,
      String day,
      java.util.function.Consumer<JSONObject> success,
      java.util.function.Consumer<String> failed) {
    WORK.execute(
        () -> {
          try {
            JSONObject value = transport.request(target, "/finance/rates?date=" + day, "GET", null);
            runOnUiThread(
                () -> {
                  if (activity.isDestroyed()) return;
                  if (!FinanceReminder.same(target, host.serverProfile()))
                    failed.accept("服务器已切换，请重新打开表单");
                  else success.accept(value);
                });
          } catch (Exception error) {
            runOnUiThread(
                () -> {
                  if (!activity.isDestroyed()) failed.accept(errorMessage(error));
                });
          }
        });
  }

  void write(
      ServerProfile target,
      String path,
      String method,
      JSONObject body,
      AlertDialog dialog,
      TextView error,
      Runnable success) {
    if (!FinanceReminder.same(target, host.serverProfile())) {
      error.setText("服务器已切换，请关闭并重新打开表单");
      return;
    }
    if (writing || loading) {
      error.setText("正在读取，请稍后重试");
      return;
    }
    if (!host.account().can("finance.write")) {
      error.setText("这台设备没有财务写入权限");
      return;
    }
    ServerProfile profile = target;
    int token = ++generation;
    writing = true;
    dialog.setCancelable(false);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
    WORK.execute(
        () -> {
          try {
            transport.request(profile, path, method, body);
            JSONObject refreshed = null;
            try {
              refreshed = transport.request(profile, "/finance", "GET", null);
            } catch (Exception ignored) {
            }
            final JSONObject result = refreshed;
            runOnUiThread(
                () -> {
                  dialog.dismiss();
                  if (!accept(token, profile)) return;
                  writing = false;
                  if (result != null) {
                    data = result;
                    failure = "";
                    FinanceReminder.sync(activity, profile, result.optJSONObject("reminder"));
                    offerNotifications(result.optJSONObject("reminder"));
                    if (page.equals("detail")) {
                      JSONObject latest = result.optJSONObject("latest");
                      if (latest != null
                          && selected != null
                          && latest.optString("id").equals(selected.optString("id")))
                        selected = latest;
                      else page = "history";
                    }
                  } else {
                    data = null;
                    failure = "已保存，暂时无法刷新";
                  }
                  success.run();
                  if (host.activeFeature().equals(id())) host.redraw();
                  status(result == null ? "已保存，请刷新查看" : "已保存");
                });
          } catch (Exception failure) {
            runOnUiThread(
                () -> {
                  if (!accept(token, profile)) {
                    dialog.dismiss();
                    return;
                  }
                  writing = false;
                  dialog.setCancelable(true);
                  dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                  dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                  error.setText(errorMessage(failure));
                });
          }
        });
  }

  private LinearLayout line(LinearLayout parent) {
    LinearLayout row = new LinearLayout(activity);
    row.setGravity(Gravity.CENTER_VERTICAL);
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    return row;
  }

  private void section(LinearLayout parent, String title, String action, Runnable click) {
    space(parent, 22);
    LinearLayout row = line(parent);
    TextView label = text(title, 14, INK);
    label.setTypeface(Typeface.create("sans-serif-medium", 0));
    row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    if (action != null) {
      Button button = button(action, click, false);
      button.setTextSize(12);
      button.setTextColor(BLUE);
      row.addView(button);
    }
  }

  private void go(String target) {
    page = target;
    host.redraw();
  }

  private void returnLatest() {
    generation++;
    loading = false;
    checkedOut = null;
    selected = null;
    page = "overview";
    host.redraw();
  }

  private void checkout(String id) {
    load(
        "/finance/snapshots/" + id,
        () -> {
          checkedOut = FinanceModel.copy(selected);
          selected = null;
          page = "overview";
        });
  }

  private void renderOverview(LinearLayout surface) {
    JSONObject latest = checkedOut == null ? data.optJSONObject("latest") : checkedOut;
    if (latest == null) {
      space(surface, 24);
      surface.addView(text("还没有资产记录", 18, INK));
      space(surface, 16);
      if (host.account().can("finance.write"))
        surface.addView(button("添加记录", () -> editor(null, null), true));
      section(surface, "我的账户", "账户管理", () -> go("sources"));
      allocation(surface, new JSONArray());
      reminderRow(surface);
      return;
    }
    if (checkedOut != null) {
      LinearLayout historical = line(surface);
      historical.setPadding(dp(12), dp(4), dp(8), dp(4));
      historical.setBackground(flatBackground(SELECTED, 12));
      historical.addView(
          text("历史视图 · " + latest.optString("date"), 12, BLUE),
          new LinearLayout.LayoutParams(0, -2, 1));
      historical.addView(button("切换记录", () -> go("history"), false));
      space(surface, 12);
    }
    LinearLayout summary = panel(surface, 18, SURFACE);
    LinearLayout heading = line(summary);
    heading.addView(text("净资产 · CNY", 12, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
    heading.addView(text(latest.optString("date"), 11, MUTED));
    heading.addView(iconButton("sync", "刷新财务", this::refresh));
    TextView total = text(Money.format(FinanceModel.net(latest)), 32, INK);
    total.setTypeface(Typeface.create("sans-serif-medium", 0));
    total.setMaxLines(1);
    total.setAutoSizeTextTypeUniformWithConfiguration(
        20, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    space(summary, 8);
    summary.addView(total);
    space(summary, 8);
    JSONArray records = FinanceModel.recordsThrough(data.optJSONArray("snapshots"), latest);
    JSONObject previous = null;
    for (int i = 0; i < records.length(); i++) {
      JSONObject record = records.optJSONObject(i);
      if (record.optString("date").compareTo(latest.optString("date")) < 0
          && (previous == null
              || record.optString("date").compareTo(previous.optString("date")) > 0))
        previous = record;
    }
    if (previous != null) {
      long delta = FinanceModel.net(latest) - FinanceModel.net(previous);
      summary.addView(
          text(
              (delta >= 0 ? "+" : "−") + Money.format(Math.abs(delta)) + "  较上次",
              12,
              delta >= 0 ? 0xff637f65 : BLUE));
    }
    space(summary, 18);
    totals(summary, latest);
    section(surface, "我的账户", checkedOut == null ? "账户管理" : null, () -> go("sources"));
    JSONArray rows = latest.optJSONArray("rows");
    if (rows == null) {
      row(surface, "未分配", Money.format(latest.optLong(allocation)));
      if (checkedOut == null) {
        if (host.account().can("finance.write"))
          surface.addView(button("按账户更新", () -> editor(null, ""), false));
        allocation(surface, new JSONArray());
      }
    } else allocation(surface, rows);
    section(surface, "净资产趋势", "全部记录", () -> go("history"));
    surface.addView(new FinanceChart(activity, records), new LinearLayout.LayoutParams(-1, -2));
    if (checkedOut == null) reminderRow(surface);
  }

  private void totals(LinearLayout surface, JSONObject value) {
    LinearLayout line = line(surface);
    for (String key : new String[] {"assets", "liabilities"}) {
      LinearLayout column = column();
      column.setPadding(0, 0, dp(12), 0);
      column.addView(text(key.equals("assets") ? "总资产" : "总负债", 11, MUTED));
      space(column, 7);
      TextView amount = text(Money.format(value.optLong(key)), 16, INK);
      amount.setMaxLines(1);
      amount.setAutoSizeTextTypeUniformWithConfiguration(
          11, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      column.addView(amount);
      line.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
    }
  }

  private void allocation(LinearLayout surface, JSONArray rows) {
    List<JSONObject> sources = new ArrayList<>();
    JSONArray configured = data.optJSONArray("sources");
    if (checkedOut == null)
      for (int i = 0; configured != null && i < configured.length(); i++)
        sources.add(configured.optJSONObject(i));
    // Old app versions could archive a nonzero account. Keep its value visible until
    // cleared/restored.
    for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.optJSONObject(i);
      if (checkedOut != null
          || (FinanceModel.hasBalance(row)
              && FinanceModel.find(configured, "id", row.optString("sourceId")) == null
              && FinanceModel.find(
                      data.optJSONArray("archived_sources"), "id", row.optString("sourceId"))
                  != null)) {
        JSONObject legacy = FinanceModel.copy(row);
        try {
          legacy.put("id", row.optString("sourceId")).put("legacy", checkedOut == null);
        } catch (Exception ignored) {
        }
        sources.add(legacy);
      }
    }
    LinearLayout gridRow = null;
    int visible = 0;
    space(surface, 12);
    for (JSONObject source : sources) {
      JSONObject balance = FinanceModel.find(rows, "sourceId", source.optString("id"));
      if (visible % 2 == 0) {
        gridRow = line(surface);
        gridRow.setGravity(Gravity.TOP);
      }
      LinearLayout card = column();
      card.setPadding(dp(14), dp(14), dp(14), dp(14));
      card.setMinimumHeight(dp(112));
      touchSurface(card, false);
      LinearLayout title = line(card);
      LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(24), dp(24));
      iconSize.setMargins(0, 0, dp(8), 0);
      title.addView(icons.icon(source), iconSize);
      TextView name = text(source.optString("name"), 13, INK);
      name.setSingleLine(true);
      name.setEllipsize(android.text.TextUtils.TruncateAt.END);
      title.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
      space(card, 12);
      TextView amount =
          text(balance == null ? "—" : Money.format(FinanceModel.net(balance)), 19, INK);
      amount.setTypeface(Typeface.create("sans-serif-medium", 0));
      amount.setMaxLines(1);
      amount.setAutoSizeTextTypeUniformWithConfiguration(
          12, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
      card.addView(amount);
      java.util.LinkedHashMap<String, Long> originals = FinanceModel.nativeBalances(balance);
      boolean foreign = false;
      for (String currency : originals.keySet()) if (!currency.equals("CNY")) foreign = true;
      LinearLayout originalsArea = column();
      originalsArea.setMinimumHeight(dp(28));
      space(card, 7);
      card.addView(originalsArea);
      if (foreign) {
        for (java.util.Map.Entry<String, Long> original : originals.entrySet()) {
          TextView nativeAmount =
              text(Money.original(original.getValue(), original.getKey()), 11, MUTED);
          nativeAmount.setSingleLine(true);
          nativeAmount.setAutoSizeTextTypeUniformWithConfiguration(
              9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
          originalsArea.addView(nativeAmount);
        }
      } else if (balance == null || source.optBoolean("legacy")) {
        originalsArea.addView(text(balance == null ? "尚未记录" : "历史余额", 10, MUTED));
      }
      String id = source.optString("id");
      if (checkedOut != null) {
        card.setOnClickListener(v -> showAccount(source, balance));
        card.setFocusable(true);
      } else if (host.account().can("finance.write")) {
        card.setOnClickListener(v -> editor(null, id));
        card.setFocusable(true);
      }
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -1, 1);
      size.setMargins(visible % 2 == 0 ? 0 : dp(5), 0, visible % 2 == 0 ? dp(5) : 0, dp(10));
      gridRow.addView(card, size);
      visible++;
    }
    if (visible % 2 == 1) {
      LinearLayout.LayoutParams spacer = new LinearLayout.LayoutParams(0, -1, 1);
      spacer.setMargins(dp(5), 0, 0, 0);
      gridRow.addView(new android.view.View(activity), spacer);
    }
    if (visible == 0) surface.addView(text("暂无账户", 13, MUTED));
  }

  private void showAccount(JSONObject source, JSONObject balance) {
    if (balance == null) return;
    LinearLayout form = column();
    form.setPadding(dp(22), dp(12), dp(22), dp(12));
    row(form, "净值 · 人民币", Money.format(FinanceModel.net(balance)));
    row(form, "资产", Money.format(balance.optLong("assets")));
    if (balance.optLong("liabilities") != 0)
      row(form, "负债", Money.format(balance.optLong("liabilities")));
    breakdown(form, balance);
    if (balance.optJSONArray("items") == null)
      for (java.util.Map.Entry<String, Long> entry :
          FinanceModel.nativeBalances(balance).entrySet())
        if (!entry.getKey().equals("CNY"))
          row(form, "原币净值", Money.original(entry.getValue(), entry.getKey()));
    ScrollView scroll = new ScrollView(activity);
    scroll.addView(form);
    AlertDialog detail =
        new AlertDialog.Builder(activity)
            .setTitle(source.optString("name"))
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .create();
    showDialog(detail);
  }

  private void reminderRow(LinearLayout surface) {
    JSONObject reminder = data.optJSONObject("reminder");
    if (reminder == null) return;
    boolean overdue =
        !reminder.optString("interval").equals("off")
            && reminder.optString("next_due_on").compareTo(FinanceModel.today()) <= 0;
    boolean blocked =
        reminder.optBoolean("notifications") && !FinanceReminder.notificationsEnabled(activity);
    space(surface, 18);
    setting(
        surface,
        "off".equals(reminder.optString("interval")) ? "提醒已关闭" : overdue ? "待更新" : "下次提醒",
        "off".equals(reminder.optString("interval"))
            ? ""
            : blocked ? "通知未开启" : reminder.optString("next_due_on"),
        host.account().can("finance.write") ? this::reminderForm : null);
  }

  private void renderSources(LinearLayout surface) {
    JSONArray sources = data.optJSONArray("sources");
    JSONObject latest = data.optJSONObject("latest_detailed");
    if (sources == null || sources.length() == 0) surface.addView(text("还没有账户", 13, MUTED));
    for (int i = 0; sources != null && i < sources.length(); i++) {
      JSONObject source = sources.optJSONObject(i);
      LinearLayout row = line(surface);
      row.setPadding(0, dp(14), 0, dp(14));
      LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(30), dp(30));
      size.setMargins(0, 0, dp(10), 0);
      row.addView(icons.icon(source), size);
      LinearLayout info = column();
      info.addView(text(source.optString("name"), 14, INK));
      JSONObject balance =
          latest == null
              ? null
              : FinanceModel.find(latest.optJSONArray("rows"), "sourceId", source.optString("id"));
      info.addView(
          text(
              FinanceModel.hasBalance(balance)
                  ? Money.format(FinanceModel.net(balance))
                      + " · "
                      + FinanceModel.currencies(balance)
                  : "零余额",
              11,
              MUTED));
      row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
      if (host.account().can("finance.write")) {
        {
          row.addView(
              iconButton(
                  "more",
                  "账户设置" + source.optString("name"),
                  () -> {
                    new AlertDialog.Builder(activity)
                        .setTitle(source.optString("name"))
                        .setItems(
                            new String[] {"修改名称和类型", "删除账户"},
                            (dialog, which) -> {
                              if (which == 0) sourceForm(source);
                              else deleteSource(source);
                            })
                        .show();
                  }));
          row.setOnClickListener(v -> editor(null, source.optString("id")));
        }
      }
      divider(surface);
    }
  }

  private void deleteSource(JSONObject source) {
    JSONObject detailed = data.optJSONObject("latest_detailed");
    JSONObject balance =
        detailed == null
            ? null
            : FinanceModel.find(detailed.optJSONArray("rows"), "sourceId", source.optString("id"));
    if (FinanceModel.hasBalance(balance)) {
      new AlertDialog.Builder(activity)
          .setTitle("账户仍有余额")
          .setMessage("先将余额更新为零，再删除。")
          .setPositiveButton("更新余额", (dialog, which) -> editor(null, source.optString("id")))
          .setNegativeButton("取消", null)
          .show();
      return;
    }
    ServerProfile target = host.serverProfile();
    long revision = data.optLong("revision");
    LinearLayout form = column();
    form.setPadding(dp(22), dp(12), dp(22), dp(12));
    form.addView(text("删除账户，历史记录保留。", 13, MUTED));
    TextView error = text("", 12, ALERT);
    form.addView(error);
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("删除 " + source.optString("name"))
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("删除", null)
            .create();
    dialog.setOnShowListener(
        ignored ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        JSONObject payload = new JSONObject().put("revision", revision);
                        write(
                            target,
                            "/finance/sources/" + source.getString("id"),
                            "DELETE",
                            payload,
                            dialog,
                            error,
                            () -> {});
                      } catch (Exception failure) {
                        error.setText(failure.getMessage());
                      }
                    }));
    showDialog(dialog);
  }

  private void renderHistory(LinearLayout surface) {
    JSONArray records = data.optJSONArray("snapshots");
    if (records == null || records.length() == 0) {
      surface.addView(text("暂无记录", 14, MUTED));
      if (host.account().can("finance.write")) surface.addView(button("补记", this::backfill, true));
      return;
    }
    surface.addView(new FinanceChart(activity, records), new LinearLayout.LayoutParams(-1, -2));
    section(
        surface,
        "历史记录",
        checkedOut == null && host.account().can("finance.write") ? "补记" : null,
        this::backfill);
    for (int i = 0; i < records.length(); i++) {
      JSONObject record = records.optJSONObject(i);
      LinearLayout row = line(surface);
      row.setPadding(0, dp(16), 0, dp(16));
      LinearLayout info = column();
      info.addView(text(record.optString("date"), 13, INK));
      String note = record.optString("note");
      if (!note.isEmpty()) {
        TextView subtitle = text(note, 10, MUTED);
        subtitle.setMaxLines(1);
        subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(subtitle);
      }
      row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(text(Money.format(FinanceModel.net(record)), 14, INK));
      row.setOnClickListener(v -> load("/finance/snapshots/" + record.optString("id"), null));
      row.setFocusable(true);
      divider(surface);
    }
    if (data.optBoolean("has_more"))
      surface.addView(
          button(
              "更早记录",
              () -> {
                JSONArray values = data.optJSONArray("snapshots");
                load(
                    "/finance/snapshots?before="
                        + values.optJSONObject(values.length() - 1).optString("date"),
                    null);
              },
              false));
  }

  private void renderDetail(LinearLayout surface) {
    LinearLayout heading = line(surface);
    heading.addView(
        text(selected.optString("date"), 12, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
    heading.addView(button("在首页查看", () -> checkout(selected.optString("id")), false));
    space(surface, 12);
    surface.addView(text("净资产（人民币）", 12, MUTED));
    surface.addView(text(Money.format(FinanceModel.net(selected)), 28, INK));
    space(surface, 18);
    totals(surface, selected);
    if (!selected.optString("note").isEmpty()) {
      space(surface, 16);
      surface.addView(text(selected.optString("note"), 13, MUTED));
    }
    JSONArray rows = selected.optJSONArray("rows");
    if (rows != null)
      for (int i = 0; i < rows.length(); i++) {
        JSONObject row = rows.optJSONObject(i);
        section(surface, row.optString("name"), null, null);
        row(surface, "资产", Money.format(row.optLong("assets")));
        if (row.optLong("liabilities") != 0)
          row(surface, "负债", Money.format(row.optLong("liabilities")));
        if (!row.optString("currency", "CNY").equals("CNY")) {
          if (row.optJSONArray("items") == null)
            row(
                surface,
                "原币资产",
                Money.original(row.optLong("native_assets"), row.optString("currency")));
          row(
              surface,
              "原币负债",
              Money.original(row.optLong("native_liabilities"), row.optString("currency")));
          surface.addView(
              text(
                  "1 "
                      + row.optString("currency")
                      + " = "
                      + row.optString("rate")
                      + " CNY"
                      + quoteOrigin(row),
                  11,
                  MUTED));
        }
        breakdown(surface, row);
        if (!row.isNull("checkedOn"))
          surface.addView(text("核对于 " + row.optString("checkedOn"), 10, MUTED));
        divider(surface);
      }
    if (checkedOut == null && host.account().can("finance.write")) {
      space(surface, 20);
      surface.addView(button("删除记录", this::deleteRecord, false));
    }
  }

  private void breakdown(LinearLayout parent, JSONObject row) {
    JSONArray items = row.optJSONArray("items");
    if (items != null)
      for (int i = 0; i < items.length(); i++) {
        JSONObject item = items.optJSONObject(i);
        row(
            parent,
            item.optString("name"),
            Money.original(
                item.optLong("native_assets", item.optLong("assets")),
                item.optString("currency", "CNY")));
        if (!item.optString("currency", "CNY").equals("CNY"))
          parent.addView(
              text(
                  "1 "
                      + item.optString("currency")
                      + " = "
                      + item.optString("rate")
                      + " CNY · 折合 "
                      + Money.format(item.optLong("cny_assets"))
                      + quoteOrigin(item),
                  11,
                  MUTED));
      }
  }

  private String quoteOrigin(JSONObject value) {
    return value.optString("rate_source").equals("Frankfurter")
        ? " · Frankfurter · " + value.optString("rate_date")
        : " · 手动";
  }

  private void backfill() {
    if (checkedOut != null) return;
    LocalDate now = LocalDate.parse(FinanceModel.today());
    DatePickerDialog picker =
        new DatePickerDialog(
            activity,
            (view, year, month, day) -> {
              String date = LocalDate.of(year, month + 1, day).toString();
              openPastDate(date);
            },
            now.getYear(),
            now.getMonthValue() - 1,
            now.getDayOfMonth());
    picker
        .getDatePicker()
        .setMinDate(
            LocalDate.of(1900, 1, 1)
                .atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli());
    picker
        .getDatePicker()
        .setMaxDate(
            now.plusDays(1)
                    .atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                - 1);
    picker.show();
  }

  private void openPastDate(String date) {
    checkProfile();
    if (loading || writing || data == null || !page.equals("history")) return;
    ServerProfile profile = host.serverProfile();
    int token = ++generation;
    loading = true;
    failure = "";
    host.redraw();
    WORK.execute(
        () -> {
          try {
            JSONObject history =
                transport.request(
                    profile,
                    "/finance/snapshots?before=" + LocalDate.parse(date).plusDays(1),
                    "GET",
                    null);
            JSONObject summary = FinanceModel.find(history.optJSONArray("items"), "date", date);
            JSONObject existing =
                summary == null
                    ? null
                    : transport.request(
                        profile, "/finance/snapshots/" + summary.getString("id"), "GET", null);
            runOnUiThread(
                () -> {
                  if (!accept(token, profile)) return;
                  loading = false;
                  if (!page.equals("history")) {
                    host.redraw();
                    return;
                  }
                  host.redraw();
                  editor(existing, null, date);
                });
          } catch (Exception error) {
            runOnUiThread(
                () -> {
                  if (!accept(token, profile)) return;
                  loading = false;
                  failure = errorMessage(error);
                  host.redraw();
                  status(failure);
                });
          }
        });
  }

  private void editor(JSONObject editing, String source) {
    editor(editing, source, null);
  }

  private void editor(JSONObject editing, String source, String date) {
    if (checkedOut != null) {
      status("返回最新后可更新账本");
      return;
    }

    if (data == null || loading || writing) {
      status("请先读取最新记录");
      return;
    }
    if (!host.account().can("finance.write")) {
      status("这台设备没有财务写入权限");
      return;
    }
    try {
      new FinanceEditor(this, data, editing, source, date);
    } catch (Exception error) {
      status(errorMessage(error));
    }
  }

  private void sourceForm(JSONObject source) {
    if (data == null || checkedOut != null || !host.account().can("finance.write")) return;
    if (source == null) {
      JSONArray choices = new JSONArray();
      for (int i = 0; i < icons.catalog.length(); i++) choices.put(icons.catalog.optJSONObject(i));
      try {
        choices.put(
            new JSONObject().put("id", "custom").put("name", "自定义账户").put("kind", "custom"));
      } catch (Exception ignored) {
      }
      ServerProfile profile = host.serverProfile();
      new FinanceAccountPicker(
          host,
          "选择账户来源",
          choices,
          false,
          chosen -> {
            if (FinanceReminder.same(profile, host.serverProfile()))
              sourceForm(null, chosen.get(0));
          });
    } else sourceForm(source, null);
  }

  private void sourceForm(JSONObject source, JSONObject template) {
    if (data == null || !host.account().can("finance.write")) return;
    final ServerProfile target = host.serverProfile();
    LinearLayout form = column();
    form.setPadding(dp(22), dp(8), dp(22), dp(12));
    EditText name = input("账户名称", false);
    name.setSingleLine(true);
    name.setContentDescription("账户名称");
    name.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(40)});
    String proposed =
        source != null
            ? source.optString("name")
            : template != null && !template.optString("id").equals("custom")
                ? template.optString("name")
                : "";
    if (source == null && !proposed.isEmpty()) {
      String base = proposed;
      int suffix = 2;
      while (FinanceModel.find(data.optJSONArray("sources"), "name", proposed) != null)
        proposed = base + " " + suffix++;
    }
    name.setText(proposed);
    form.addView(name);
    Spinner kind = new Spinner(activity);
    String[] keys = {"wallet", "bank", "investment", "custom"};
    kind.setAdapter(
        new ArrayAdapter<String>(
            activity,
            android.R.layout.simple_spinner_dropdown_item,
            new String[] {"支付", "银行", "投资", "其他"}));
    kind.setContentDescription("账户类型");
    kind.setSelection(
        java.util.Arrays.asList(keys)
            .indexOf(
                source != null
                    ? source.optString("kind")
                    : template == null ? "custom" : template.optString("kind")));
    space(form, 12);
    form.addView(kind);
    name.addTextChangedListener(
        watcher(
            () -> {
              JSONObject brand = icons.match(name.getText().toString());
              if (brand != null)
                kind.setSelection(java.util.Arrays.asList(keys).indexOf(brand.optString("kind")));
            }));
    TextView error = text("", 12, ALERT);
    form.addView(error);
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle(source == null ? "添加账户" : "编辑账户")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create();
    long revision = data.optLong("revision");
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        String value = name.getText().toString().trim();
                        if (value.isEmpty()) throw new IllegalArgumentException("请填写账户名称");
                        JSONObject brand = icons.match(value);
                        if (brand == null && source != null) brand = icons.resolve(source);
                        if (brand == null
                            && template != null
                            && !template.optString("id").equals("custom")) brand = template;
                        JSONObject payload =
                            new JSONObject()
                                .put("revision", revision)
                                .put("name", value)
                                .put("kind", keys[kind.getSelectedItemPosition()])
                                .put(
                                    "brand",
                                    brand == null ? JSONObject.NULL : brand.optString("id"));
                        write(
                            target,
                            "/finance/sources/"
                                + (source == null
                                    ? UUID.randomUUID().toString()
                                    : source.optString("id")),
                            "PUT",
                            payload,
                            dialog,
                            error,
                            () -> {});
                      } catch (Exception failure) {
                        error.setText(failure.getMessage());
                      }
                    }));
    showDialog(dialog);
  }

  private void reminderForm() {
    if (!host.account().can("finance.write")) return;
    final ServerProfile target = host.serverProfile();
    JSONObject reminder = data.optJSONObject("reminder");
    if (reminder == null) return;
    LinearLayout form = column();
    form.setPadding(dp(22), dp(8), dp(22), dp(12));
    String[] keys = {"monthly", "weekly", "off"};
    Spinner interval = new Spinner(activity);
    interval.setContentDescription("提醒周期");
    interval.setAdapter(
        new ArrayAdapter<String>(
            activity,
            android.R.layout.simple_spinner_dropdown_item,
            new String[] {"每月一次", "每周一次", "暂不提醒"}));
    interval.setSelection(java.util.Arrays.asList(keys).indexOf(reminder.optString("interval")));
    form.addView(interval);
    space(form, 12);
    EditText due = input("下次提醒日期", false);
    due.setText(reminder.optString("next_due_on"));
    due.setSingleLine(true);
    due.setFocusable(false);
    due.setContentDescription("下次提醒日期");
    due.setOnClickListener(
        v -> {
          LocalDate day = LocalDate.parse(due.getText().toString());
          new DatePickerDialog(
                  activity,
                  (d, year, month, date) ->
                      due.setText(LocalDate.of(year, month + 1, date).toString()),
                  day.getYear(),
                  day.getMonthValue() - 1,
                  day.getDayOfMonth())
              .show();
        });
    form.addView(due);
    CheckBox notifications = new CheckBox(activity);
    notifications.setText("系统通知提醒");
    notifications.setChecked(reminder.optBoolean("notifications"));
    form.addView(notifications);
    if (!FinanceReminder.notificationsEnabled(activity))
      form.addView(button("开启系统通知", () -> FinanceReminder.enableNotifications(activity), false));
    TextView error = text("", 12, ALERT);
    form.addView(error);
    long revision = data.optLong("revision");
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("更新提醒")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        JSONObject value =
                            new JSONObject()
                                .put("revision", revision)
                                .put("interval", keys[interval.getSelectedItemPosition()])
                                .put(
                                    "next_due_on",
                                    LocalDate.parse(due.getText().toString()).toString())
                                .put("notifications", notifications.isChecked());
                        write(target, "/finance/reminder", "PUT", value, dialog, error, () -> {});
                      } catch (Exception failure) {
                        error.setText(failure.getMessage());
                      }
                    }));
    showDialog(dialog);
  }

  private void deleteRecord() {
    final ServerProfile target = host.serverProfile();
    final String recordId = selected.optString("id");
    final long revision = data.optLong("revision");
    TextView error = text("", 12, ALERT);
    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle("删除这份记录？")
            .setView(error)
            .setNegativeButton("取消", null)
            .setPositiveButton("删除", null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        write(
                            target,
                            "/finance/snapshots/" + recordId,
                            "DELETE",
                            new JSONObject().put("revision", revision),
                            dialog,
                            error,
                            () -> {
                              page = "history";
                              selected = null;
                            });
                      } catch (Exception failure) {
                        error.setText(failure.getMessage());
                      }
                    }));
    showDialog(dialog);
  }

  private void showDialog(AlertDialog dialog) {
    dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    dialog.show();
  }

  private void offerNotifications(JSONObject reminder) {
    if (reminder != null
        && reminder.optBoolean("notifications")
        && !"off".equals(reminder.optString("interval"))
        && host.activeFeature().equals(id())) FinanceReminder.offerNotifications(activity);
  }
}
