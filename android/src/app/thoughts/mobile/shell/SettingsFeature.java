package app.thoughts.mobile.shell;

import android.app.AlertDialog;
import android.widget.LinearLayout;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.PrivacySettings;
import app.thoughts.mobile.core.Ui;
import app.thoughts.mobile.modules.server.MonitorSettings;

public final class SettingsFeature extends Ui implements Feature {

  private final NavigationSettings navigation;

  public SettingsFeature(Feature.Host host, NavigationSettings navigation) {
    super(host);
    this.navigation = navigation;
  }

  public String id() {
    return "settings";
  }

  public String label() {
    return "设置";
  }

  public void render(LinearLayout surface) {
    LinearLayout general = card(surface, "通用", "");
    setting(
        general,
        "开屏页面",
        navigation.startupLabel(),
        navigation::chooseStartup);
    setting(general, "自定义导航栏", navigation.pinnedModules().size() + " 个模块", navigation::edit);
    setting(
        general,
        "禁止截图",
        PrivacySettings.label(activity),
        () ->
            PrivacySettings.createToggleDialog(
                    activity,
                    () -> {
                      PrivacySettings.applySecureFlag(activity, activity.getWindow());
                      host.redraw();
                    })
                .show());
    LinearLayout monitoring = card(surface, "监控", "");
    setting(
        monitoring,
        "刷新间隔",
        MonitorSettings.label(activity),
        () -> MonitorSettings.show(activity, () -> host.redraw()));
    host.renderFeatureSettings(surface);
    LinearLayout about = card(surface, "关于", "");
    String version = "";
    try {
      version =
          activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
    } catch (Exception ignored) {
    }
    setting(about, "myserver", version, null);
    app.thoughts.mobile.shell.updates.UpdateCatalog.Release update =
        app.thoughts.mobile.shell.updates.UpdateManager.selected(activity);
    setting(
        about,
        "应用更新",
        update != null
                && update.code
                    > app.thoughts.mobile.shell.updates.UpdateManager.installedCode(
                        activity, update.packageName)
            ? "发现新版本"
            : "",
        () ->
            activity.startActivity(
                new android.content.Intent(
                    activity, app.thoughts.mobile.shell.updates.UpdateActivity.class)));
    setting(about, "开源许可", "", () -> showLicenses());
  }

  private void showLicenses() {
    try (java.io.InputStream input = activity.getAssets().open("THIRD_PARTY_NOTICES.txt")) {
      java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int count;
      while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
      android.widget.TextView content = text(output.toString("UTF-8"), 13, INK);
      content.setPadding(dp(24), dp(16), dp(24), dp(16));
      content.setTextIsSelectable(true);
      android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
      scroll.addView(content);
      new AlertDialog.Builder(activity)
          .setTitle("开源组件与许可")
          .setView(scroll)
          .setPositiveButton("关闭", null)
          .show();
    } catch (Exception e) {
      status("暂时无法读取许可文件");
    }
  }
}
