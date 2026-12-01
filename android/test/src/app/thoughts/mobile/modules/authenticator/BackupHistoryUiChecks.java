package app.thoughts.mobile.modules.authenticator;

import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.Switch;
import android.widget.TextView;
import app.thoughts.mobile.MainActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exercise list, grid, pagination and retention without reading a user's backups. */
public final class BackupHistoryUiChecks extends Instrumentation {
  private boolean screenshot;

  @Override
  public void onCreate(Bundle args) {
    super.onCreate(args);
    screenshot = Boolean.parseBoolean(args.getString("screenshot"));
    start();
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    MainActivity activity = null;
    SharedPreferences prefs = getTargetContext().getSharedPreferences("authenticator_view", 0);
    String layout = "backup_history_two_columns";
    boolean previous = prefs.getBoolean(layout, false), configured = prefs.contains(layout);
    try {
      prefs.edit().putBoolean(layout, false).commit();
      activity =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .putExtra("open_feature", "server")
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
      exerciseHistory(activity);
      result.putString(
          "stream",
          "PASS: backup history layout, pagination, date and kind filters, selection and retention"
              + " confirmation");
    } catch (Throwable error) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
    } finally {
      if (activity != null) {
        MainActivity screen = activity;
        runOnMainSync(screen::finish);
      }
      if (configured) prefs.edit().putBoolean(layout, previous).commit();
      else prefs.edit().remove(layout).commit();
    }
    finish(result.getString("stream", "").startsWith("PASS:") ? -1 : 1, result);
  }

  private void exerciseHistory(MainActivity activity) throws Exception {
    AtomicReference<BackupHistory> history = new AtomicReference<>();
    AtomicReference<Dialog> child = new AtomicReference<>();
    AtomicReference<JSONObject> saved = new AtomicReference<>();
    AtomicReference<String> restore = new AtomicReference<>();
    AtomicReference<Uri> request = new AtomicReference<>();
    JSONObject initial = new JSONObject().put("automatic", JSONObject.NULL).put("snapshots", 12);
    runOnMainSync(
        () -> {
          java.util.function.Consumer<Dialog> show =
              d -> {
                child.set(d);
                d.show();
              };
          BackupHistory page =
              new BackupHistory(
                  activity,
                  path -> {
                    Uri uri = Uri.parse(path);
                    request.set(uri);
                    JSONArray items = new JSONArray();
                    String kind = uri.getQueryParameter("kind");
                    String next = null;
                    if (uri.getQueryParameter("from") != null) items.put(version(3, "snapshot"));
                    else if ("snapshot".equals(kind)) items.put(version(2, "snapshot"));
                    else if (uri.getQueryParameter("before") != null)
                      items.put(version(3, "snapshot"));
                    else {
                      items.put(version(1, "automatic")).put(version(2, "snapshot"));
                      next = "fixture-page-two";
                    }
                    return new JSONObject()
                        .put("items", items)
                        .put("next", next == null ? JSONObject.NULL : next);
                  },
                  (id, label) -> restore.set(id),
                  () ->
                      new BackupRetention(activity, show)
                          .edit(
                              initial,
                              (editor, limits) -> {
                                saved.set(limits);
                                editor.dismiss();
                              }),
                  show,
                  () -> true);
          history.set(page);
          page.show();
        });
    BackupHistory page = history.get();
    try {
      View root = page.getWindow().getDecorView();
      GridView grid = (GridView) findType(root, GridView.class);
      await(() -> grid.getCount() == 2, "first page");
      runOnMainSync(
          () -> {
            check(grid.getNumColumns() == 1, "history defaults to one column");
            click(root, "切换双栏布局");
            grid.performItemClick(null, 1, grid.getAdapter().getItemId(1));
            click(root, "恢复此版本");
          });
      await(() -> grid.getNumColumns() == 2, "two-column layout");
      check(id(2).equals(restore.get()), "selected version passed to restore");
      if (screenshot) saveSyntheticScreenshot(page, "backup-history-synthetic.png");
      runOnMainSync(() -> click(root, "加载更多"));
      await(() -> grid.getCount() == 3, "second page appended");
      check("fixture-page-two".equals(request.get().getQueryParameter("before")), "cursor passed");

      runOnMainSync(() -> click(root, "手动快照"));
      await(() -> grid.getCount() == 1, "manual snapshot filter");
      check("snapshot".equals(request.get().getQueryParameter("kind")), "snapshot query");
      ZoneId zone = ZoneId.systemDefault();
      LocalDate now = LocalDate.now(zone);
      LocalDate month = now.getDayOfMonth() > 1 ? now : now.minusMonths(1);
      LocalDate start = month.withDayOfMonth(1);
      LocalDate end = start.plusDays(1);
      runOnMainSync(
          () -> {
            click(root, "全部日期 ▾");
            View range = child.get().getWindow().getDecorView();
            if (now.getDayOfMonth() == 1) click(range, "上个月");
            click(range, start.toString());
            check(!find(range, "应用").isEnabled(), "choose both ends before applying");
            click(range, end.toString());
            check(find(range, "应用").isEnabled(), "valid range can be applied");
          });
      if (screenshot) {
        runOnMainSync(() -> page.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE));
        try {
          saveSyntheticScreenshot(child.get(), "backup-date-range-synthetic.png");
        } finally {
          runOnMainSync(() -> page.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
        }
      }
      runOnMainSync(() -> click(child.get().getWindow().getDecorView(), "应用"));
      await(
          () -> request.get().getQueryParameter("from") != null && grid.getCount() == 1,
          "range query");
      check(
          OffsetDateTime.parse(request.get().getQueryParameter("from"))
              .equals(start.atStartOfDay(zone).toOffsetDateTime()),
          "inclusive first local day");
      check(
          OffsetDateTime.parse(request.get().getQueryParameter("until"))
              .equals(end.plusDays(1).atStartOfDay(zone).toOffsetDateTime()),
          "inclusive last local day");

      runOnMainSync(
          () -> {
            click(root, "保留设置");
            AlertDialog editor = (AlertDialog) child.get();
            View form = editor.getWindow().getDecorView();
            Switch automatic = (Switch) find(form, "自动备份");
            check(!automatic.isChecked(), "automatic retention defaults to unlimited");
            automatic.performClick();
            EditText count = (EditText) find(form, "自动备份保留份数");
            count.setText("0");
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            check(count.getError() != null && saved.get() == null, "invalid limit blocks save");
            count.setText("50");
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            AlertDialog confirm = (AlertDialog) child.get();
            check(confirm != editor && saved.get() == null, "finite override needs confirmation");
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          });
      await(() -> saved.get() != null, "confirmed settings saved");
      check(
          saved.get().getInt("automatic") == 50 && saved.get().getInt("snapshots") == 12,
          "both retention classes submitted independently");
    } finally {
      runOnMainSync(
          () -> {
            if (child.get() != null) child.get().dismiss();
            page.dismiss();
          });
    }
  }

  private void saveSyntheticScreenshot(Dialog page, String name) throws Exception {
    runOnMainSync(() -> page.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE));
    waitForIdleSync();
    SystemClock.sleep(350);
    Bitmap image = getUiAutomation().takeScreenshot();
    try {
      check(image != null, "synthetic backup screenshot");
      File file = new File(getTargetContext().getExternalFilesDir(null), name);
      try (FileOutputStream stream = new FileOutputStream(file)) {
        image.compress(Bitmap.CompressFormat.PNG, 100, stream);
      }
    } finally {
      if (image != null) image.recycle();
      runOnMainSync(() -> page.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
    }
  }

  private static String id(int value) {
    return String.format(java.util.Locale.ROOT, "%064x", value);
  }

  private static JSONObject version(int value, String kind) throws Exception {
    return new JSONObject()
        .put("id", id(value))
        .put("kind", kind)
        .put("created_at", "2026-01-02T00:30:00+00:00")
        .put("bytes", 1024);
  }

  private void await(BooleanSupplier condition, String message) {
    AtomicReference<Boolean> ready = new AtomicReference<>(false);
    long deadline = SystemClock.uptimeMillis() + 15000;
    do {
      runOnMainSync(() -> ready.set(condition.getAsBoolean()));
      if (ready.get()) return;
      SystemClock.sleep(50);
    } while (SystemClock.uptimeMillis() < deadline);
    throw new AssertionError(message);
  }

  private static void click(View parent, String label) {
    View value = find(parent, label);
    check(value != null && value.performClick(), "click " + label);
  }

  private static View find(View view, String label) {
    if (label.equals(view.getContentDescription())
        || view instanceof TextView && label.contentEquals(((TextView) view).getText()))
      return view;
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) {
        View found = find(group.getChildAt(i), label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static View findType(View view, Class<?> type) {
    if (type.isInstance(view)) return view;
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) {
        View found = findType(group.getChildAt(i), type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
