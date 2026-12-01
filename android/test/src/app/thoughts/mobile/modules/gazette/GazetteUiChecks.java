package app.thoughts.mobile.modules.gazette;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.thoughts.mobile.MainActivity;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.core.connection.DeviceAccount;
import app.thoughts.mobile.core.connection.ServerApi;
import app.thoughts.mobile.core.connection.ServerProfile;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native reader and clipboard with a disposable Gazette source. */
public final class GazetteUiChecks extends Instrumentation {
  private boolean screenshots;

  @Override
  public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    screenshots = "true".equals(arguments.getString("screenshots"));
    start();
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    Activity activity = null;
    try {
      activity = startActivitySync(new Intent(getTargetContext(), MainActivity.class)
          .putExtra("open_feature", "gazette")
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
      runChecks(activity);
      result.putString("stream", "PASS: Gazette tab, latest, stale notice, history, Markdown and Gemini clipboard\n");
      finish(Activity.RESULT_OK, result);
    } catch (Throwable failure) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(failure));
      finish(1, result);
    } finally {
      if (activity != null) runOnMainSync(activity::finish);
    }
  }

  private void runChecks(Activity activity) throws Exception {
    require("gazette".equals(((MainActivity) activity).activeFeature()), "Gazette route opens");
    await(activity, "连接服务器后即可阅读报刊。");
    final String headline = "事务发件箱的重复投递边界";
    final String summary = "业务状态和待投递记录在同一事务中提交。";
    JSONObject article = new JSONObject()
        .put("title", headline).put("category", "工程视野").put("tldr", summary)
        .put("markdown", "### 关键机制\n消费者使用稳定的去重键。");
    JSONObject issue = new JSONObject()
        .put("date", "2026-11-22").put("estimated_minutes", 15)
        .put("articles", new JSONArray().put(article));
    JSONObject catalog = new JSONObject().put("issues", new JSONArray().put(
        new JSONObject().put("date", "2026-11-21").put("estimated_minutes", 12)
            .put("titles", new JSONArray().put(headline))));
    DeviceAccount verified = new DeviceAccount(activity);
    verified.verified(new JSONObject().put("capabilities", new JSONArray().put("system.read")));

    class Host implements Feature.Host {
      final ServerProfile profile = new ServerProfile("gazette-test", "", "localhost", 22, "reader", "");
      final ServerApi server = new ServerApi(profile);
      final GazetteFeature feature = new GazetteFeature(this, (ignored, path) -> {
        JSONObject value = path.endsWith("/index") ? catalog
            : path.endsWith("/issues/2026-11-21")
                ? new JSONObject(issue.toString()).put("date", "2026-11-21") : issue;
        return new JSONObject().put("body", value).put("headers",
            new JSONObject().put("X-Gazette-Cache", path.endsWith("/latest") ? "STALE" : "HIT"));
      });

      public Activity activity() { return activity; }
      public ServerProfile serverProfile() { return profile; }
      public ServerApi api() { return server; }
      public DeviceAccount account() { return verified; }
      public void authorizationChanged() {}
      public void renderFeatureSettings(LinearLayout surface) {}
      public void configure(ServerProfile profile) {}
      public ExecutorService executor() { return ((MainActivity) activity).executor(); }
      public String activeFeature() { return feature.id(); }
      public void navigate(String id) {}
      public void status(String message) { throw new AssertionError(message); }

      public void redraw() {
        Ui ui = new Ui(this);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout surface = ui.column();
        scroll.addView(surface);
        surface.setBackgroundColor(Ui.PAPER);
        surface.setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24));
        if (feature.hasBack()) surface.addView(ui.button("返回", feature::back, false));
        surface.addView(ui.text(feature.title(), 22, Ui.INK));
        ui.space(surface, 14);
        feature.render(surface);
        activity.setContentView(scroll);
      }
    }

    try {
      Host host = new Host();
      runOnMainSync(host.feature::enter);
      await(activity, "报刊来源暂时不可用，正在显示缓存。");
      await(activity, headline);
      screenshot(activity, "gazette-latest.png");
      click(activity, "往期目录");
      click(activity, "2026-11-21  ›");
      await(activity, "2026-11-21");
      click(activity, headline);
      await(activity, "关键机制");
      await(activity, "消费者使用稳定的去重键。");
      screenshot(activity, "gazette-article.png");

      IntentFilter gemini = new IntentFilter(Intent.ACTION_VIEW);
      gemini.addDataScheme("https");
      gemini.addDataAuthority("gemini.google.com", null);
      ActivityMonitor browser = addMonitor(gemini, new ActivityResult(Activity.RESULT_OK, null), true);
      click(activity, "去 Gemini 深入钻研");
      runOnMainSync(() -> {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        String prompt = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
        require(prompt.startsWith("我刚在每日技术报刊的「工程视野」栏目中粗略了解了《" + headline +
            "》（核心摘要：" + summary + "）。"), "Gemini prompt was not rendered into the clipboard");
        require(prompt.contains("经典资料（论文、RFC、官方设计文档或开源项目核心代码入口）。"),
            "Gemini prompt was truncated");
      });
      require(browser.getHits() == 1, "Expected Gemini browser intent");
      removeMonitor(browser);
      click(activity, "返回");
      await(activity, "2026-11-21");
      click(activity, "返回");
      await(activity, "往期目录");
    } finally {
      verified.clear();
    }
  }

  private void screenshot(Activity activity, String name) throws Exception {
    if (!screenshots) return;
    try (FileOutputStream output = new FileOutputStream(new File(activity.getExternalFilesDir(null), name))) {
      android.graphics.Bitmap bitmap = getUiAutomation().takeScreenshot();
      if (bitmap != null) bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
    }
  }

  private View await(Activity activity, String label) {
    long deadline = SystemClock.elapsedRealtime() + 12000;
    do {
      View[] view = new View[1];
      runOnMainSync(() -> view[0] = find(activity.getWindow().getDecorView(), label));
      if (view[0] != null) return view[0];
      SystemClock.sleep(50);
    } while (SystemClock.elapsedRealtime() < deadline);
    throw new AssertionError("Missing Gazette control: " + label);
  }

  private void click(Activity activity, String label) {
    View target = await(activity, label);
    runOnMainSync(() -> {
      View candidate = target;
      while (!candidate.isClickable() && candidate.getParent() instanceof View) {
        candidate = (View) candidate.getParent();
      }
      require(candidate.performClick(), "Cannot click " + label);
    });
  }

  private static View find(View root, String label) {
    if (root instanceof TextView && label.contentEquals(((TextView) root).getText())) return root;
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        View result = find(group.getChildAt(i), label);
        if (result != null) return result;
      }
    }
    return null;
  }

  private static void require(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
