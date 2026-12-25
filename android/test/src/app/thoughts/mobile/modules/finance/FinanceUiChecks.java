package app.thoughts.mobile.modules.finance;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import app.thoughts.mobile.MainActivity;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Native user flows with a disposable transport, never the user's financial database. */
public final class FinanceUiChecks {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private static void visit(
      AccessibilityNodeInfo root, String label, List<AccessibilityNodeInfo> result) {
    if (root == null) return;
    // Dialog action labels change in place; refresh cached accessibility button nodes.
    if ("android.widget.Button".contentEquals(root.getClassName())) root.refresh();
    if (label.contentEquals(
            root.getContentDescription() == null ? "" : root.getContentDescription())
        || label.contentEquals(root.getText() == null ? "" : root.getText())) result.add(root);
    for (int i = 0; i < root.getChildCount(); i++) visit(root.getChild(i), label, result);
  }

  private static List<AccessibilityNodeInfo> nodes(Instrumentation test, String label) {
    List<AccessibilityNodeInfo> result = new ArrayList<>();
    visit(test.getUiAutomation().getRootInActiveWindow(), label, result);
    return result;
  }

  private static AccessibilityNodeInfo node(Instrumentation test, String label, int index)
      throws Exception {
    long end = System.nanoTime() + 30_000_000_000L;
    do {
      List<AccessibilityNodeInfo> values = nodes(test, label);
      if (values.size() > index) return values.get(index);
      Thread.sleep(40);
    } while (System.nanoTime() < end);
    StringBuilder visible = new StringBuilder();
    describe(test.getUiAutomation().getRootInActiveWindow(), visible);
    throw new AssertionError(
        "Missing financial control: " + label + " #" + index + " Visible: " + visible);
  }

  private static void describe(AccessibilityNodeInfo node, StringBuilder result) {
    if (node == null || result.length() > 1800) return;
    if (node.getText() != null) result.append(node.getText()).append(" | ");
    for (int i = 0; i < node.getChildCount(); i++) describe(node.getChild(i), result);
  }

  private static void click(Instrumentation test, String label) throws Exception {
    if (nodes(test, label).isEmpty() && (label.equals("管理资产项") || label.equals("＋ 添加资产项"))) {
      List<AccessibilityNodeInfo> menus = new ArrayList<>();
      findAccountMenu(test.getUiAutomation().getRootInActiveWindow(), menus);
      check(
          !menus.isEmpty() && menus.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK),
          "Missing account actions");
      test.waitForIdleSync();
      if (label.equals("＋ 添加资产项")) label = "添加资产项";
    }
    AccessibilityNodeInfo value = node(test, label, 0);
    if (value.isEditable()) {
      // A search query can equal a result's name; click the result, not the search field.
      final String targetLabel = label;
      await(() -> nodes(test, targetLabel).stream().anyMatch(candidate -> !candidate.isEditable()));
      value =
          nodes(test, label).stream()
              .filter(candidate -> !candidate.isEditable())
              .findFirst()
              .get();
    }
    value.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
    test.waitForIdleSync();
    while (value != null && !value.isClickable()) value = value.getParent();
    check(value != null, "Cannot click " + label);
    int previousWindow = value.getWindowId();
    boolean handled = value.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    test.waitForIdleSync();
    // Opening a dialog can detach the clicked node before the accessibility reply arrives,
    // and WindowManager focus updates can lag on slow software-rendered emulators.
    if (!handled) {
      long deadline = System.nanoTime() + 5_000_000_000L;
      do {
        AccessibilityNodeInfo nextWindow = test.getUiAutomation().getRootInActiveWindow();
        if (nextWindow != null && nextWindow.getWindowId() != previousWindow) {
          handled = true;
          break;
        }
        Thread.sleep(50);
      } while (System.nanoTime() < deadline);
    }
    check(handled, "Cannot click " + label);

  }

  private static void findAccountMenu(
      AccessibilityNodeInfo node, List<AccessibilityNodeInfo> result) {
    if (node == null) return;
    if (node.getContentDescription() != null
        && node.getContentDescription().toString().startsWith("账户操作")) result.add(node);
    for (int i = 0; i < node.getChildCount(); i++) findAccountMenu(node.getChild(i), result);
  }

  private static void input(Instrumentation test, String label, int index, String text)
      throws Exception {
    List<AccessibilityNodeInfo> editable = new ArrayList<>();
    for (AccessibilityNodeInfo match : nodes(test, label))
      if (match.isEditable()) editable.add(match);
    check(editable.size() > index, "Missing editable financial field: " + label);
    AccessibilityNodeInfo value = editable.get(index);
    value.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
    test.waitForIdleSync();
    Bundle args = new Bundle();
    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
    check(value.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "Cannot type " + label);
    test.waitForIdleSync();
  }

  private static void await(java.util.function.BooleanSupplier ready) throws Exception {
    long end = System.nanoTime() + 30_000_000_000L;
    while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(40);
    check(ready.getAsBoolean(), "Financial operation did not complete");
  }

  private static void save(Instrumentation test, Memory memory) throws Exception {
    long revision = memory.revision;
    click(test, nodes(test, "更新当日记录").isEmpty() ? "保存" : "更新当日记录");
    await(() -> memory.revision > revision);
    test.waitForIdleSync();
    await(() -> nodes(test, "取消").isEmpty());
  }

  private static final class Memory implements FinanceFeature.Transport {
    final List<JSONObject> records = new ArrayList<>();
    final JSONArray sources = new JSONArray();
    volatile long revision;
    volatile boolean failWrite;
    volatile boolean failRates;
    volatile int rateRequests;
    volatile CountDownLatch ratesStarted, ratesRelease;
    volatile CountDownLatch started, release;

    Memory() throws Exception {
      for (String[] entry :
          new String[][] {
            {"alipay", "支付宝", "wallet"},
            {"wechat", "微信", "wallet"},
            {"cmb", "招商银行", "bank"},
            {"eastmoney", "东方财富", "investment"},
            {"binance", "币安", "investment"}
          })
        sources.put(
            new JSONObject()
                .put("id", entry[0])
                .put("name", entry[1])
                .put("kind", entry[2])
                .put("brand", entry[0])
                .put(
                    "items",
                    entry[0].equals("alipay")
                        ? new JSONArray(
                            "[{\"id\":\"yuebao\",\"name\":\"余额宝\"},{\"id\":\"funds\",\"name\":\"基金账户\"}]")
                        : new JSONArray()));
    }

    synchronized JSONObject state() throws Exception {
      records.sort((a, b) -> b.optString("date").compareTo(a.optString("date")));
      JSONArray summaries = new JSONArray();
      JSONObject detailed = null;
      for (JSONObject record : records) {
        summaries.put(summary(record));
        if (detailed == null && record.optJSONArray("rows") != null) detailed = record;
      }
      JSONArray active = new JSONArray(), archived = new JSONArray();
      for (int i = 0; i < sources.length(); i++) {
        JSONObject source = sources.getJSONObject(i);
        (source.optBoolean("active", true) ? active : archived).put(FinanceModel.copy(source));
      }
      return new JSONObject()
          .put("revision", revision)
          .put("sources", active)
          .put("archived_sources", archived)
          .put("snapshots", summaries)
          .put("latest", records.isEmpty() ? JSONObject.NULL : FinanceModel.copy(records.get(0)))
          .put("latest_detailed", detailed == null ? JSONObject.NULL : FinanceModel.copy(detailed))
          .put("has_more", false)
          .put(
              "reminder",
              new JSONObject()
                  .put("interval", "off")
                  .put("notifications", false)
                  .put("next_due_on", FinanceModel.today()));
    }

    synchronized JSONObject record(String id) {
      for (JSONObject value : records)
        if (id.equals(value.optString("id"))) return FinanceModel.copy(value);
      return null;
    }

    private JSONObject summary(JSONObject record) {
      JSONObject value = FinanceModel.copy(record);
      value.remove("rows");
      return value;
    }

    public JSONObject request(ServerProfile profile, String path, String method, JSONObject body)
        throws Exception {
      if (method.equals("GET") && path.startsWith("/finance/rates?date=")) {
        rateRequests++;
        if (ratesStarted != null) {
          CountDownLatch signal = ratesStarted, wait = ratesRelease;
          ratesStarted = null;
          signal.countDown();
          check(wait.await(10, TimeUnit.SECONDS), "Unreleased exchange-rate response");
        }
        if (failRates) throw new ConnectionFailure(503, "汇率服务暂不可用");
        return new JSONObject()
            .put("source", "Frankfurter")
            .put("stale", false)
            .put(
                "rates",
                new JSONObject()
                    .put(
                        "USD",
                        new JSONObject()
                            .put("rate", "7.2")
                            .put("date", path.substring(path.indexOf('=') + 1)))
                    .put(
                        "HKD",
                        new JSONObject()
                            .put("rate", "0.9")
                            .put("date", path.substring(path.indexOf('=') + 1))));
      }
      if (method.equals("GET") && path.equals("/finance") && started != null) {
        CountDownLatch signal = started, wait = release;
        started = null;
        signal.countDown();
        check(wait.await(10, TimeUnit.SECONDS), "Unreleased financial response");
      }
      synchronized (this) {
        if (method.equals("GET") && path.startsWith("/finance/trends/")) {
          android.net.Uri uri = android.net.Uri.parse(path);
          String source = uri.getLastPathSegment(), item = uri.getQueryParameter("item");
          String through = uri.getQueryParameter("through");
          JSONArray values = new JSONArray();
          for (JSONObject record : records) {
            String date = record.optString("date");
            if (date.compareTo(through) > 0) continue;
            JSONObject value = FinanceDiff.account(record, source);
            if (item != null) value = FinanceDiff.item(value, item);
            JSONObject point = new JSONObject().put("date", date).put("id", record.optString("id"));
            point.put("amount", value == null ? JSONObject.NULL : FinanceDiff.net(value));
            if (value != null) {
              JSONObject balances = new JSONObject(FinanceModel.nativeBalances(value));
              balances.remove("CNY");
              point.put("native", balances);
            }
            values.put(point);
          }
          return new JSONObject().put("points", values).put("has_more", false);
        }
        if (method.equals("GET") && path.startsWith("/finance/snapshots?before=")) {
          String before = path.substring(path.indexOf('=') + 1);
          JSONArray result = new JSONArray();
          for (JSONObject record : records)
            if (record.optString("date").compareTo(before) < 0)
              result.put(summary(record));
          return new JSONObject().put("items", result).put("has_more", false);
        }
        if (method.equals("GET"))
          return path.equals("/finance")
              ? state()
              : record(path.substring(path.lastIndexOf('/') + 1));
        if (failWrite) throw new ConnectionFailure(503, "模拟连接失败");
        if (body.optLong("revision") != revision) throw new ConnectionFailure(409, "记录已更新");
        String id = path.substring(path.lastIndexOf('/') + 1);
        if (path.startsWith("/finance/snapshots/")) {
          records.removeIf(value -> id.equals(value.optString("id")));
          if (!method.equals("DELETE")) records.add(FinanceModel.copy(body).put("id", id));
        } else if (path.startsWith("/finance/sources/")) {
          JSONObject source = FinanceModel.find(sources, "id", id);
          if (source == null) {
            source = new JSONObject().put("id", id).put("items", new JSONArray());
            sources.put(source);
          }
          if (method.equals("DELETE")) {
            for (int i = 0; i < sources.length(); i++)
              if (sources.optJSONObject(i).optString("id").equals(id)) {
                sources.remove(i);
                break;
              }
            revision++;
            return new JSONObject().put("revision", revision);
          }
          source
              .put("active", true)
              .put("name", body.getString("name"))
              .put("kind", body.getString("kind"))
              .put("brand", body.opt("brand"));
        }
        revision++;
        return new JSONObject().put("revision", revision);
      }
    }
  }

  public static void run(Instrumentation test, MainActivity main) throws Exception {
    run(test, main, false);
  }

  public static void run(Instrumentation test, MainActivity main, boolean focused)
      throws Exception {
    FinanceLogicChecks.run();
    FinanceModelChecks.run();
    FinanceReminderChecks.run(test, main);
    check(
        new FinanceSources(main).match("中行").optString("id").equals("boc"),
        "Bank aliases must resolve to bundled brand marks");
    FinanceSources presets = new FinanceSources(main);
    check(presets.catalog.length() == 94, "Shared preset catalog is incomplete");
    check(presets.match("第一证券").optString("id").equals("firstrade"), "Firstrade preset is missing");
    check(presets.match("Firstrade").optString("id").equals("firstrade"), "Firstrade alias is missing");
    check(presets.match("微牛").optString("id").equals("webull"), "Webull alias is missing");
    check(presets.match("公积金").optString("id").equals("housing_fund"), "Housing fund alias is missing");
    check(presets.match("IBKR").optString("id").equals("ibkr"), "IBKR alias is missing");
    check(presets.match("富途牛牛").optString("id").equals("futu"), "Futu alias is missing");
    check(
        presets.matches(
            new JSONObject().put("name", "我的盈透账户").put("brand", "ibkr"), "Interactive Brokers"),
        "Alias search ignored the stored source brand");
    check(presets.match("微众").optString("id").equals("webank"), "WeBank alias is missing");
    check(presets.match("蛋卷基金").optString("id").equals("xueqiu"), "Fund platform alias is missing");
    String previous = main.activeFeature();
    Context accountContext =
        new ContextWrapper(main) {
          public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences("finance_test_" + name, mode);
          }
        };
    DeviceAccount account = new DeviceAccount(accountContext);
    account.verified(
        new JSONObject()
            .put("capabilities", new JSONArray().put("finance.read").put("finance.write")));
    Memory memory = new Memory(), other = new Memory();
    ServerProfile original =
        new ServerProfile("finance", "Financial fixture", "finance.invalid", 22, "fixture", "");
    ServerProfile[] profile = {original};
    FinanceFeature[] feature = {null};
    LinearLayout[] surface = {null};
    Feature.Host host =
        new Feature.Host() {
          public Activity activity() {
            return main;
          }

          public ServerProfile serverProfile() {
            return profile[0];
          }

          public ServerApi api() {
            return new ServerApi(profile[0]);
          }

          public DeviceAccount account() {
            return account;
          }

          public void authorizationChanged() {}

          public void renderFeatureSettings(LinearLayout surface) {}

          public void configure(ServerProfile value) {
            profile[0] = value;
          }

          public ExecutorService executor() {
            return main.executor();
          }

          public String activeFeature() {
            return "finance";
          }

          public void navigate(String id) {}

          public void status(String message) {}

          public void redraw() {
            Ui ui = new Ui(this);
            LinearLayout root = ui.column();
            root.setBackgroundColor(Ui.PAPER);
            root.setPadding(ui.dp(20), ui.dp(28), ui.dp(20), ui.dp(16));
            LinearLayout header = new LinearLayout(main);
            if (feature[0].hasBack()) header.addView(ui.iconButton("back", "返回", feature[0]::back));
            header.addView(
                ui.text(feature[0].title(), 22, Ui.INK), new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(
                ui.button(feature[0].headerAction(), feature[0]::performHeaderAction, false));
            root.addView(header);
            surface[0] = ui.column();
            ScrollView scroll = new ScrollView(main);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(surface[0]);
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            main.setContentView(root);
            feature[0].render(surface[0]);
            main.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
          }
        };
    if (focused) seedCheckout(memory);
    try {
      test.runOnMainSync(
          () -> {
            main.navigate("settings");
            feature[0] =
                new FinanceFeature(
                    host,
                    (p, path, method, body) ->
                        (p.host.equals(original.host) ? memory : other)
                            .request(p, path, method, body));
            host.redraw();
            feature[0].enter();
          });
      if (focused) {
        checkoutFlow(test, main, feature[0], memory);
        return;
      }
      node(test, "还没有资产记录", 0);
      click(test, "添加记录");
      click(test, "只记总额");
      input(test, "总资产（元）", 0, "1000.01");
      input(test, "总负债（元）", 0, "100.02");
      save(test, memory);
      check(
          memory.state().getJSONObject("latest").getLong("assets") == 100001,
          "Simple total did not persist");
      // An older server snapshot supplies previous balances; UI changes must never mutate it.
      JSONObject old =
          new JSONObject()
              .put("id", "older")
              .put("date", LocalDate.parse(FinanceModel.today()).minusMonths(1).toString())
              .put("mode", "sources")
              .put("rows", FinanceModel.rows(memory.state(), null))
              .put("assets", 0)
              .put("liabilities", 0)
              .put("note", "历史记录");
      synchronized (memory) {
        memory.records.add(old);
        memory.revision++;
      }
      String oldCopy = old.toString();
      test.runOnMainSync(feature[0]::refresh);
      test.waitForIdleSync();
      await(() -> nodes(test, "正在读取…").isEmpty());
      node(test, "账户管理", 0);
      click(test, "账户管理");
      click(test, "支付宝");
      input(test, "细分金额（元）", 0, "2100.03");
      input(test, "细分金额（元）", 1, "100.02");
      click(test, "＋ 添加资产项");
      input(test, "细分名称", 0, "备用资金");
      input(test, "细分金额（元）", 2, "99.99");
      save(test, memory);
      JSONObject current = memory.state().getJSONObject("latest");
      check(
          current.getLong("assets") == 230004
              && current.getJSONArray("rows").getJSONObject(0).getJSONArray("items").length() == 3,
          "Custom balances must sum exactly once");
      check(
          memory.record("older").toString().equals(oldCopy),
          "Adding a subitem changed a historical record");
      click(test, "支付宝");
      click(test, "管理资产项");
      input(test, "细分名称", 0, "日常账户");
      save(test, memory);
      check(
          memory
              .state()
              .getJSONObject("latest")
              .getJSONArray("rows")
              .getJSONObject(0)
              .getJSONArray("items")
              .getJSONObject(0)
              .getString("name")
              .equals("日常账户"),
          "Subitem rename did not persist");
      click(test, "招商银行");
      input(test, "招商银行资产（元）", 0, "12345.67");
      click(test, "＋ 添加资产项");
      check(
          node(test, "细分金额（元）", 0).getText().toString().equals("12345.67"),
          "First split must preserve the existing total");
      input(test, "细分名称", 0, "工资卡");
      save(test, memory);
      click(test, "返回");
      node(test, "净资产趋势", 0);
      click(test, "账户管理");
      click(test, "添加账户");
      click(test, "自定义账户");
      input(test, "账户名称", 0, "我的备用账户");
      save(test, memory);
      click(test, "我的备用账户");
      input(test, "我的备用账户资产（元）", 0, "100.01");
      click(test, "＋ 添加资产项");
      input(test, "细分名称", 0, "现金");
      memory.failWrite = true;
      click(test, "更新当日记录");
      node(test, "模拟连接失败", 0);
      check(
          node(test, "细分金额（元）", 0).getText().toString().equals("100.01"),
          "A failed save must keep the form");
      memory.failWrite = false;
      save(test, memory);
      click(test, "我的备用账户");
      click(test, "管理资产项");
      click(test, "合并为人民币总额");
      check(
          node(test, "我的备用账户资产（元）", 0).getText().toString().equals("100.01"),
          "Merging subitems lost money");
      click(test, "取消");
      click(test, "我的备用账户");
      click(test, "管理资产项");
      click(test, "删除细分项现金");
      check(
          node(test, "我的备用账户资产（元）", 0).getText().toString().equals("0.00"),
          "Deleting the last item must clear the current draft total");
      click(test, "取消");
      click(test, "返回");
      node(test, "净资产趋势", 0);
      check(memory.record("older").toString().equals(oldCopy), "Current editing changed old data");
      String latestBeforeHistory = memory.state().getJSONObject("latest").toString();
      click(test, "全部记录");
      click(test, old.getString("date"));
      node(test, "余额宝", 0);
      click(test, "编辑");
      check(nodes(test, "支付宝").isEmpty(), "Historical zero balances cluttered the form");
      click(test, "添加账户");
      click(test, "支付宝");
      click(test, "添加（1）");
      input(test, "细分金额（元）", 0, "0.01");
      save(test, memory);
      check(
          memory.record("older").getLong("assets") == 1,
          "Historical editing must save to the original record");
      check(
          memory.state().getJSONObject("latest").toString().equals(latestBeforeHistory),
          "Historical editing must not change the latest snapshot");
      node(test, "补记", 0);
      click(test, "返回");

      click(test, "账户管理");
      click(test, "微信");
      click(test, "币种");
      click(test, "美元 USD");
      node(test, "自动 · " + FinanceModel.today(), 0);
      input(test, "微信资产（USD）", 0, "100.00");
      save(test, memory);
      JSONObject usd =
          FinanceModel.find(
              memory.state().getJSONObject("latest").getJSONArray("rows"), "sourceId", "wechat");
      check(
          usd.getLong("assets") == 72000 && usd.getString("rate_source").equals("Frankfurter"),
          "Automatic quotes must convert original balances and retain provenance");

      CountDownLatch ratesStarted = new CountDownLatch(1), ratesRelease = new CountDownLatch(1);
      memory.ratesStarted = ratesStarted;
      memory.ratesRelease = ratesRelease;
      click(test, "微信");
      check(ratesStarted.await(5, TimeUnit.SECONDS), "Automatic rate fetch did not start");
      click(test, "汇率设置");
      input(test, "汇率：1 原币折合人民币", 0, "8.5");
      click(test, "完成");
      ratesRelease.countDown();
      // A second FIFO request lets both transport and UI callbacks finish deterministically.
      CountDownLatch drained = new CountDownLatch(1);
      test.runOnMainSync(
          () ->
              feature[0].rates(
                  original,
                  FinanceModel.today(),
                  value -> drained.countDown(),
                  message -> drained.countDown()));
      check(drained.await(5, TimeUnit.SECONDS), "Delayed rate callback did not drain");
      click(test, "汇率设置");
      check(
          node(test, "汇率：1 原币折合人民币", 0).getText().toString().equals("8.5"),
          "A delayed quote overwrote a manual exchange rate");
      click(test, "完成");
      save(test, memory);
      usd =
          FinanceModel.find(
              memory.state().getJSONObject("latest").getJSONArray("rows"), "sourceId", "wechat");
      check(
          usd.getLong("assets") == 85000 && usd.getString("rate_source").equals("manual"),
          "Manual rate overrides must persist as manual");

      memory.failRates = true;
      click(test, "微信");
      node(test, "获取失败 · 沿用原汇率", 0);
      click(test, "汇率设置");
      check(
          node(test, "汇率：1 原币折合人民币", 0).getText().toString().equals("8.5"),
          "Failed automatic rate fetch discarded the previous usable rate");
      click(test, "完成");
      click(test, "取消");
      memory.failRates = false;
      click(test, "返回");
      click(test, "批量更新");
      check(
          nodes(test, "汇率：1 原币折合人民币").isEmpty(),
          "Daily editing should keep rate fields in secondary settings");
      check(nodes(test, "币安").isEmpty(), "Unused active account cluttered the monthly form");
      click(test, "添加账户");
      input(test, "搜索账户", 0, "东方");
      click(test, "东方财富");
      node(test, "添加（1）", 0);
      input(test, "搜索账户", 0, "币安");
      click(test, "币安");
      node(test, "添加（2）", 0);
      input(test, "搜索账户", 0, "");
      screenshot(test, main, "finance-account-multi-picker.png");
      click(test, "添加（2）");
      input(test, "东方财富资产（元）", 0, "50.00");
      node(test, "币安资产（元）", 0);
      input(test, "细分金额（元）", 0, "2200.03");
      input(test, "微信资产（USD）", 0, "110.00");
      click(test, "其余余额未变");
      screenshot(test, main, "finance-update-batch.png");
      save(test, memory);
      JSONObject batch = memory.state().getJSONObject("latest");
      check(
          FinanceModel.find(batch.getJSONArray("rows"), "sourceId", "wechat").getLong("assets")
              == 79200,
          "Monthly update must convert multiple accounts in one save");
      check(
          FinanceModel.find(batch.getJSONArray("rows"), "sourceId", "alipay")
                  .getJSONArray("items")
                  .getJSONObject(0)
                  .getLong("native_assets")
              == 220003,
          "Monthly update lost a second account's changed original amount");
      JSONObject untouchedUsd =
          FinanceModel.copy(FinanceModel.find(batch.getJSONArray("rows"), "sourceId", "wechat"));
      click(test, "账户管理");
      int requestsBeforeSingle = memory.rateRequests;
      click(test, "支付宝");
      input(test, "细分金额（元）", 0, "2300.03");
      screenshot(test, main, "finance-update-account.png");
      save(test, memory);
      check(
          memory.rateRequests == requestsBeforeSingle,
          "Updating one CNY account fetched unrelated foreign quotes");
      JSONObject preservedUsd =
          FinanceModel.find(
              memory.state().getJSONObject("latest").getJSONArray("rows"), "sourceId", "wechat");
      check(
          untouchedUsd.toString().equals(preservedUsd.toString()),
          "Updating one account changed another account's amount, quote or confirmation");

      click(test, "微信");
      click(test, "＋ 添加资产项");
      input(test, "细分名称", 0, "美元余额");
      save(test, memory);
      click(test, "微信");
      click(test, "＋ 添加资产项");
      input(test, "细分名称", 0, "港元余额");
      AccessibilityNodeInfo secondCurrency = node(test, "币种", 1);
      check(
          secondCurrency.performAction(AccessibilityNodeInfo.ACTION_CLICK),
          "Cannot choose a second item's currency");
      test.waitForIdleSync();
      click(test, "港元 HKD");
      input(test, "细分金额（HKD）", 0, "1000.00");
      screenshot(test, main, "finance-mixed-currencies.png");
      save(test, memory);
      JSONObject mixed =
          FinanceModel.find(
              memory.state().getJSONObject("latest").getJSONArray("rows"), "sourceId", "wechat");
      check(
          mixed.getLong("assets") == 169200
              && mixed.getJSONArray("items").getJSONObject(0).getString("currency").equals("USD")
              && mixed.getJSONArray("items").getJSONObject(1).getString("currency").equals("HKD"),
          "One account must preserve separate original currencies and sum converted values exactly"
              + " once");

      click(test, "返回");
      check(
          !nodes(test, "币安").isEmpty(),
          "The overview must include every enabled account, including zero balances");
      node(test, "USD 110.00", 0);
      node(test, "HKD 1,000.00", 0);
      screenshot(test, main, "finance-overview-grid.png");
      click(test, "全部记录");
      String beforeBackfill = memory.state().getJSONObject("latest").toString();
      LocalDate backfillOn = LocalDate.parse(old.getString("date")).minusDays(1);
      backfillDate(test, backfillOn);
      node(test, "补记记录", 0);
      click(test, "只记总额");
      input(test, "总资产（元）", 0, "500.00");
      save(test, memory);
      check(
          memory.records.size() == 3
              && memory.state().getJSONObject("latest").toString().equals(beforeBackfill),
          "Backfilling a past date changed the current balance or lost a previous record");
      backfillDate(test, LocalDate.parse(old.getString("date")));
      node(test, "编辑记录", 0);
      input(test, "细分金额（元）", 0, "0.02");
      save(test, memory);
      check(
          memory.records.size() == 3 && memory.record("older").getLong("assets") == 2,
          "Backfill must edit an existing date instead of creating a duplicate");
      click(test, "对比");
      node(test, "净资产变化 · 人民币", 0);
      node(test, "账户变化 · 5", 0);
      click(test, "对比账户微信");
      node(test, "港元余额", 0);
      screenshot(test, main, "finance-history-compare.png");
      click(test, "选择起始记录");
      click(test, backfillOn.toString());
      node(test, "仅记总额的记录没有账户明细", 0);
      click(test, "选择起始记录");
      click(test, old.getString("date"));
      node(test, "账户变化 · 5", 0);
      click(test, "返回");
      node(test, "补记", 0);
      click(test, "返回");
      click(test, "账户管理");
      click(test, "账户设置币安");
      click(test, "删除账户");
      long beforeDelete = memory.revision;
      String historyBeforeDelete = memory.record("older").toString();
      click(test, "删除");
      await(() -> memory.revision > beforeDelete && nodes(test, "删除").isEmpty());
      check(
          FinanceModel.find(memory.state().getJSONArray("sources"), "id", "binance") == null,
          "Deleted account remained in active configuration");
      check(
          memory.record("older").toString().equals(historyBeforeDelete),
          "Deleting an account changed its historical snapshot");
      click(test, "返回");
      check(nodes(test, "币安").isEmpty(), "Deleted account reappeared in the current overview");
      click(test, "批量更新");
      check(nodes(test, "币安").isEmpty(), "Deleted account reappeared in the monthly form");
      click(test, "取消");
      click(test, "全部记录");
      click(test, old.getString("date"));
      String liveBeforeCheckout = memory.state().getJSONObject("latest").toString();
      long revisionBeforeCheckout = memory.revision;
      click(test, "在首页查看");
      node(test, "历史视图 · " + old.getString("date"), 0);
      node(test, "返回最新", 0);
      check(nodes(test, "我的备用账户").isEmpty(), "A historical checkout included accounts added later");
      check(
          !nodes(test, "币安").isEmpty(),
          "A historical checkout lost an account that was deleted later");
      check(
          nodes(test, "批量更新").isEmpty() && nodes(test, "账户管理").isEmpty(),
          "A historical checkout exposed current write actions");
      click(test, "支付宝");
      node(test, "余额宝", 0);
      check(nodes(test, "更新余额").isEmpty(), "A checked-out account exposed a write action");
      click(test, "返回");
      screenshot(test, main, "finance-checkout.png");
      test.runOnMainSync(feature[0]::refresh);
      node(test, "历史视图 · " + old.getString("date"), 0);
      click(test, "返回最新");
      node(test, "账户管理", 0);
      check(
          !nodes(test, "我的备用账户").isEmpty() && nodes(test, "币安").isEmpty(),
          "Returning to latest did not restore current account membership");
      check(
          memory.revision == revisionBeforeCheckout
              && memory.state().getJSONObject("latest").toString().equals(liveBeforeCheckout),
          "Checking out and leaving a historical node wrote or replaced current balances");
      click(test, "账户管理");
      click(test, "添加账户");
      input(test, "搜索账户", 0, "HSBC");
      screenshot(test, main, "finance-account-brand-picker.png");
      click(test, "汇丰银行");
      check(
          node(test, "账户名称", 0).getText().toString().equals("汇丰银行"),
          "Built-in source choice did not prefill the account");
      save(test, memory);
      click(test, "返回");
      node(test, "汇丰银行", 0);
      click(test, "批量更新");
      click(test, "只记总额");
      input(test, "总资产（元）", 0, "9999.99");
      test.runOnMainSync(
          () ->
              profile[0] =
                  new ServerProfile(
                      "other", "Other server", "other-finance.invalid", 22, "fixture", ""));
      click(test, "更新当日记录");
      node(test, "服务器已切换，请关闭并重新打开表单", 0);
      check(
          other.records.isEmpty(),
          "An open form must never write its balances to a different server");
      click(test, "取消");
      test.runOnMainSync(
          () -> {
            profile[0] = original;
            host.redraw();
          });
      CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
      memory.started = started;
      memory.release = release;
      test.runOnMainSync(feature[0]::refresh);
      check(started.await(5, TimeUnit.SECONDS), "Delayed request not started");
      test.runOnMainSync(
          () -> {
            profile[0] =
                new ServerProfile(
                    "other", "Other server", "other-finance.invalid", 22, "fixture", "");
            host.redraw();
          });
      release.countDown();
      test.runOnMainSync(feature[0]::refresh);
      node(test, "还没有资产记录", 0);
      check(
          nodes(test, "日常账户").isEmpty(), "Previous server balances crossed the identity boundary");
      test.runOnMainSync(
          () -> {
            profile[0] = original;
            host.redraw();
            feature[0].refresh();
          });
      node(test, "净资产趋势", 0);
      screenshot(test, main, "finance-native.png");
      test.runOnMainSync(
          () -> {
            View ancestor = surface[0];
            while (!(ancestor instanceof ScrollView) && ancestor.getParent() instanceof View)
              ancestor = (View) ancestor.getParent();
            check(ancestor instanceof ScrollView, "Financial overview must scroll");
            ((ScrollView) ancestor).fullScroll(View.FOCUS_DOWN);
          });
      screenshot(test, main, "finance-chart.png");
    } catch (Exception | AssertionError failure) {
      try {
        screenshot(test, main, "finance-failure.png");
      } catch (Exception ignored) {
      }
      throw failure;
    } finally {
      account.clear();
      test.runOnMainSync(
          () -> {
            feature[0].leave();
            main.navigate(previous);
            main.redraw();
          });
    }
  }

  private static void seedCheckout(Memory memory) throws Exception {
    JSONArray rows = FinanceModel.rows(memory.state(), null);
    JSONObject alipay = FinanceModel.find(rows, "sourceId", "alipay");
    alipay.put("assets", 10000);
    alipay.getJSONArray("items").getJSONObject(0).put("assets", 10000);
    JSONObject wechat = FinanceModel.find(rows, "sourceId", "wechat");
    wechat
        .put("assets", 70000)
        .put(
            "items",
            new JSONArray(
                "[{\"id\":\"usd\",\"name\":\"美元活期\",\"currency\":\"USD\",\"rate\":\"7\",\"native_assets\":10000,\"assets\":70000,\"cny_assets\":70000}]"));
    LocalDate today = LocalDate.parse(FinanceModel.today());
    LocalDate comparisonStart = today.minusMonths(1);
    JSONObject older =
        new JSONObject()
            .put("id", "focused-old")
            .put("date", comparisonStart.toString())
            .put("mode", "sources")
            .put("rows", rows)
            .put("assets", 80000)
            .put("liabilities", 0)
            .put("note", "月末记录");
    memory.records.add(older);
    JSONObject earliest =
        FinanceModel.copy(older)
            .put("id", "focused-earliest")
            .put("date", comparisonStart.minusDays(7).toString())
            .put("assets", 73000);
    JSONObject earlierWechat =
        FinanceModel.find(earliest.getJSONArray("rows"), "sourceId", "wechat");
    earlierWechat.put("assets", 63000);
    earlierWechat
        .getJSONArray("items")
        .getJSONObject(0)
        .put("assets", 63000)
        .put("cny_assets", 63000)
        .put("native_assets", 9000);
    memory.records.add(earliest);
    memory.records.add(
        new JSONObject()
            .put("id", "focused-total")
            .put("date", today.minusDays(1).toString())
            .put("mode", "total")
            .put("assets", 120000)
            .put("liabilities", 0)
            .put("note", ""));
    JSONObject latest =
        FinanceModel.copy(older)
            .put("id", "focused-latest")
            .put("date", today.toString())
            .put("assets", 172000)
            .put("note", "");
    JSONObject latestWechat =
        FinanceModel.find(latest.getJSONArray("rows"), "sourceId", "wechat");
    latestWechat
        .put("currency", "CNY")
        .put("rate", "1")
        .put("assets", 162000)
        .put("native_liabilities", 0)
        .put(
            "items",
            new JSONArray(
                "[{\"id\":\"usd\",\"name\":\"美元余额\",\"currency\":\"USD\",\"rate\":\"7.2\",\"native_assets\":10000,\"assets\":72000,\"cny_assets\":72000},{\"id\":\"hkd\",\"name\":\"港元余额\",\"currency\":\"HKD\",\"rate\":\"0.9\",\"native_assets\":100000,\"assets\":90000,\"cny_assets\":90000}]"));
    memory.sources.put(
        new JSONObject()
            .put("id", "later")
            .put("name", "后来添加")
            .put("kind", "custom")
            .put("items", new JSONArray()));
    latest
        .getJSONArray("rows")
        .put(
            new JSONObject()
                .put("sourceId", "later")
                .put("name", "后来添加")
                .put("kind", "custom")
                .put("assets", 0)
                .put("liabilities", 0));
    memory.records.add(latest);
  }

  private static void checkoutFlow(
      Instrumentation test, MainActivity main, FinanceFeature feature, Memory memory)
      throws Exception {
    node(test, "我的账户", 0);
    node(test, "币安", 0);
    node(test, "后来添加", 0);
    node(test, "USD 100.00", 0);
    node(test, "HKD 1,000.00", 0);
    check(nodes(test, "余额趋势").isEmpty(), "The overview exposed per-account actions");
    screenshot(test, main, "finance-overview-grid.png");
    click(test, "选点对比");
    scrubOverview(test, main);
    node(test, "+¥ 990.00", 0);
    click(test, "下一条记录");
    click(test, "下一条记录");
    node(test, "+¥ 520.00", 0);
    screenshot(test, main, "finance-overview-trend.png");
    click(test, "结束对比");
    click(test, "记录详情");
    node(test, "记录详情", 0);
    click(test, "返回");
    node(test, "净资产趋势", 0);
    click(test, "支付宝");
    node(test, "余额宝", 0);
    if (android.os.Build.VERSION.SDK_INT >= 29) {
      opensFullScreen(test, main.getWindow().getDecorView(), "支付宝");
      check(nodes(test, "财务备注").isEmpty(), "Account editor still exposed a memo field");
      click(test, "＋ 添加负债");
      node(test, "支付宝负债（元）", 0);
      click(test, "移除负债");
      click(test, "取消");
    }
    click(test, "余额宝");
    node(test, "细分项趋势", 0);
    click(test, "选点对比");
    click(test, "上一条记录");
    node(test, "¥ 0.00", 0);
    click(test, "返回");
    click(test, "返回");
    scopedComparison(test, main, memory);
    click(test, "批量更新");
    check(nodes(test, "币安").isEmpty(), "Unused account cluttered the default monthly form");
    click(test, "添加账户");
    input(test, "搜索账户", 0, "招商");
    click(test, "招商银行");
    node(test, "添加（1）", 0);
    input(test, "搜索账户", 0, "东方");
    click(test, "东方财富");
    node(test, "添加（2）", 0);
    input(test, "搜索账户", 0, "");
    screenshot(test, main, "finance-account-multi-picker.png");
    click(test, "添加（2）");
    node(test, "招商银行资产（元）", 0);
    node(test, "东方财富资产（元）", 0);
    click(test, "取消");
    click(test, "账户管理");
    click(test, "账户设置币安");
    click(test, "删除账户");
    String oldCopy = memory.record("focused-old").toString();
    long revision = memory.revision;
    click(test, "删除");
    await(() -> memory.revision > revision && nodes(test, "删除").isEmpty());
    check(
        FinanceModel.find(memory.state().getJSONArray("sources"), "id", "binance") == null
            && memory.record("focused-old").toString().equals(oldCopy),
        "Deletion altered historical data");
    click(test, "返回");
    check(nodes(test, "币安").isEmpty(), "Deleted account remained in overview");
    String live = memory.state().getJSONObject("latest").toString();
    long beforeCheckout = memory.revision;
    click(test, "全部记录");
    String day = memory.record("focused-old").getString("date");
    click(test, day);
    node(test, "月末记录", 0);
    node(test, "在首页查看", 0);
    screenshot(test, main, "finance-record-detail.png");
    click(test, "在首页查看");
    node(test, "历史视图 · " + day, 0);
    node(test, "币安", 0);
    check(
        nodes(test, "后来添加").isEmpty()
            && nodes(test, "批量更新").isEmpty()
            && nodes(test, "账户管理").isEmpty(),
        "Historical view leaked later membership or write actions");
    click(test, "支付宝");
    node(test, "余额宝", 0);
    check(nodes(test, "更新余额").isEmpty(), "Historical account is editable");
    click(test, "余额趋势");
    node(test, "账户趋势", 0);
    node(test, day, 0);
    check(!node(test, "下一条记录", 0).isEnabled(), "Checkout trend extended after the anchor");
    click(test, "上一条记录");
    node(test, memory.record("focused-earliest").getString("date"), 0);
    click(test, "返回");
    node(test, "余额宝", 0);
    click(test, "返回");
    screenshot(test, main, "finance-checkout.png");
    click(test, "返回最新");
    node(test, "后来添加", 0);
    check(
        nodes(test, "币安").isEmpty()
            && memory.revision == beforeCheckout
            && live.equals(memory.state().getJSONObject("latest").toString()),
        "Checkout wrote current balances or failed to restore current membership");
    click(test, "账户管理");
    click(test, "添加账户");
    input(test, "搜索账户", 0, "HSBC");
    await(
        () ->
            nodes(test, "汇丰银行").stream()
                .anyMatch(value -> value.isVisibleToUser() && !value.isEditable()));
    screenshot(test, main, "finance-account-brand-picker.png");
    click(test, "汇丰银行");
    check(
        node(test, "账户名称", 0).getText().toString().equals("汇丰银行"),
        "Brand selection did not prefill the account");
    save(test, memory);
    click(test, "返回");
    node(test, "汇丰银行", 0);
    click(test, "账户管理");
    click(test, "添加账户");
    input(test, "搜索账户", 0, "微众");
    node(test, "微众银行", 0);
    input(test, "搜索账户", 0, "IBKR");
    node(test, "盈透证券", 0);
    screenshot(test, main, "finance-source-search.png");
    click(test, "盈透证券");
    check(
        node(test, "账户名称", 0).getText().toString().equals("盈透证券"),
        "New source search did not preserve its preset");
    save(test, memory);
    click(test, "返回");
    node(test, "盈透证券", 0);
  }

  private static void scopedComparison(Instrumentation test, MainActivity main, Memory memory)
      throws Exception {
    long revision = memory.revision;
    int rateRequests = memory.rateRequests;
    String latest = memory.record("focused-latest").toString();
    click(test, "微信");
    node(test, "美元余额", 0);
    node(test, "港元余额", 0);
    screenshot(test, main, "finance-account-detail.png");
    click(test, "余额趋势");
    node(test, "账户趋势", 0);
    node(test, "USD 100.00 · HKD 1,000.00", 0);
    click(test, "选点对比");
    click(test, "上一条记录");
    node(test, "+¥ 920.00", 0);
    check(nodes(test, "支付宝").isEmpty(), "Account trend exposed unrelated balances");
    screenshot(test, main, "finance-account-trend.png");
    click(test, "返回");
    click(test, "美元余额");
    node(test, "细分项趋势", 0);
    click(test, "选点对比");
    click(test, "上一条记录");
    node(test, "+¥ 20.00", 0);
    node(test, "USD 0.00", 0);
    node(test, memory.record("focused-old").getString("date"), 0);
    click(test, "上一条记录");
    node(test, "+¥ 90.00", 0);
    node(test, "¥ 630.00", 0);
    node(test, "+USD 10.00", 0);
    screenshot(test, main, "finance-subitem-trend.png");
    click(test, "结束对比");
    click(test, "近3个月");
    check(node(test, "近3个月", 0).isSelected(), "Trend window did not change");
    click(test, "返回");
    click(test, "港元余额");
    node(test, "¥ 900.00", 0);
    check(!node(test, "上一条记录", 0).isEnabled(), "An unrecorded subitem was plotted as zero");
    click(test, "返回");
    click(test, "返回");
    check(
        memory.revision == revision
            && memory.rateRequests == rateRequests
            && latest.equals(memory.record("focused-latest").toString()),
        "Comparing saved balances made a write or fetched live exchange rates");
  }

  private static void scrubOverview(Instrumentation test, MainActivity main) {
    test.runOnMainSync(() -> {
      View chart = findChart(main.getWindow().getDecorView());
      check(chart != null && chart.getWidth() > 0, "Interactive overview chart is missing");
      float y = chart.getHeight() / 2f, right = chart.getWidth() * .95f, left = 2;
      long now = android.os.SystemClock.uptimeMillis();
      for (int action : new int[] {android.view.MotionEvent.ACTION_DOWN,
          android.view.MotionEvent.ACTION_MOVE, android.view.MotionEvent.ACTION_UP}) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(
            now, now, action, action == android.view.MotionEvent.ACTION_DOWN ? right : left, y, 0);
        chart.dispatchTouchEvent(event);
        event.recycle();
      }
    });
  }

  private static FinanceChart findChart(View root) {
    if (root instanceof FinanceChart) return (FinanceChart) root;
    if (root instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        FinanceChart chart = findChart(group.getChildAt(i));
        if (chart != null) return chart;
      }
    }
    return null;
  }

  private static void opensFullScreen(Instrumentation test, View root, String label) {
    test.runOnMainSync(
        () -> {
          View edit = findLabel(root, "更新余额");
          check(edit != null && edit.isClickable(), "Missing balance editor action: " + label);
          List<View> before = android.view.inspector.WindowInspector.getGlobalWindowViews();
          check(edit.performClick(), "Cannot open account editor: " + label);
          for (View view : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            if (before.contains(view) || findLabel(view, label) == null) continue;
            android.view.WindowManager.LayoutParams size =
                (android.view.WindowManager.LayoutParams) view.getLayoutParams();
            check(size.width == -1 && size.height == -1,
                "Account editor opened at " + size.width + " × " + size.height
                    + " before its fullscreen relayout");
            check(findLabel(view, "余额宝") != null,
                "Account amounts must be populated before the first frame");
            check(findLabel(view, "保存后净资产 · 人民币") == null,
                "The single-account editor contains a portfolio preview");
            return;
          }
          throw new AssertionError("Missing account editor window: " + label);
        });
  }

  private static View findLabel(View root, String label) {
    if (root.getContentDescription() != null && label.contentEquals(root.getContentDescription())) return root;
    if (root instanceof TextView && label.contentEquals(((TextView) root).getText())) return root;
    if (root instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        View found = findLabel(group.getChildAt(i), label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static DatePicker findDatePicker(View root) {
    if (root instanceof DatePicker) return (DatePicker) root;
    if (root instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        DatePicker found = findDatePicker(group.getChildAt(i));
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void backfillDate(Instrumentation test, LocalDate date) throws Exception {
    click(test, "补记");
    test.runOnMainSync(
        () -> {
          for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            DatePicker picker = findDatePicker(root);
            if (picker == null) continue;
            picker.updateDate(date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
            View confirm = root.findViewById(android.R.id.button1);
            check(confirm != null && confirm.performClick(), "Cannot confirm the backfill date");
            return;
          }
          throw new AssertionError("Backfill date picker is missing");
        });
    test.waitForIdleSync();
  }

  private static void screenshot(Instrumentation test, MainActivity main, String name)
      throws Exception {
    java.io.File directory = new java.io.File(main.getExternalFilesDir(null), "screenshots");
    directory.mkdirs();
    test.runOnMainSync(
        () -> {
          // Synthetic fixtures only; production financial windows remain secure.
          if (android.os.Build.VERSION.SDK_INT >= 29)
            for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
              if (root.getLayoutParams() instanceof android.view.WindowManager.LayoutParams) {
                android.view.WindowManager.LayoutParams params =
                    (android.view.WindowManager.LayoutParams) root.getLayoutParams();
                params.flags &= ~android.view.WindowManager.LayoutParams.FLAG_SECURE;
                main.getWindowManager().updateViewLayout(root, params);
              }
            }
        });
    test.waitForIdleSync();
    android.os.SystemClock.sleep(200);
    android.graphics.Bitmap bitmap = test.getUiAutomation().takeScreenshot();
    check(bitmap != null, "Financial screenshot unavailable");
    try (java.io.FileOutputStream output =
        new java.io.FileOutputStream(new java.io.File(directory, name))) {
      bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
    } finally {
      bitmap.recycle();
    }
  }
}
