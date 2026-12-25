package app.thoughts.mobile.core;

import android.app.AlertDialog;
import android.content.Context;
import android.view.Window;
import android.view.WindowManager;

/** Global preference controlling whether sensitive screens and dialogs apply FLAG_SECURE. */
public final class PrivacySettings {

  private static final String PREFS = "privacy_settings";
  private static final String KEY_BLOCK_SCREENSHOTS = "block_screenshots";

  private PrivacySettings() {}

  public static boolean blockScreenshots(Context context) {
    return context.getSharedPreferences(PREFS, 0).getBoolean(KEY_BLOCK_SCREENSHOTS, true);
  }

  public static boolean setBlockScreenshots(Context context, boolean block) {
    return context
        .getSharedPreferences(PREFS, 0)
        .edit()
        .putBoolean(KEY_BLOCK_SCREENSHOTS, block)
        .commit();
  }

  public static String label(Context context) {
    return blockScreenshots(context) ? "已开启" : "已关闭";
  }

  public static void applySecureFlag(Context context, Window window) {
    if (context == null || window == null) return;
    if (blockScreenshots(context)) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    } else {
      window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
  }

  public static AlertDialog createToggleDialog(Context context, Runnable changed) {
    boolean blocking = blockScreenshots(context);
    return new AlertDialog.Builder(context)
        .setTitle(blocking ? "关闭禁止截图？" : "开启禁止截图？")
        .setMessage(
            blocking
                ? "关闭后，验证器、证件夹、银行卡、财务、收件箱和终端将允许系统截图与最近任务预览。"
                : "开启后，验证器、证件夹、银行卡、财务、收件箱和终端将禁止系统截图并隐藏最近任务预览。")
        .setNegativeButton("取消", null)
        .setPositiveButton(
            blocking ? "关闭" : "开启",
            (dialog, which) -> {
              if (setBlockScreenshots(context, !blocking) && changed != null) {
                changed.run();
              }
            })
        .create();
  }
}
