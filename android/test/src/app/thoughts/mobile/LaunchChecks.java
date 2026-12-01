package app.thoughts.mobile;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.shell.NavigationSettings;
import java.util.Arrays;
import java.util.List;

/** Real navigation and persisted cold-launch selection, without touching user data. */
public final class LaunchChecks extends Instrumentation {
  public void onCreate(Bundle args) {
    super.onCreate(args);
    start();
  }

  private void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  private View find(View node, String label) {
    if (label.equals(node.getContentDescription())
        || (node instanceof TextView && label.contentEquals(((TextView) node).getText()))) {
      return node;
    }
    if (node instanceof ViewGroup) {
      ViewGroup parent = (ViewGroup) node;
      for (int i = 0; i < parent.getChildCount(); i++) {
        View found = find(parent.getChildAt(i), label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private void click(View root, String label) {
    View button = find(root, label);
    check(button != null && button.isEnabled(), "available action: " + label);
    check(button.performClick(), "click: " + label);
  }

  private void select(AlertDialog dialog, String label) {
    ListView list = dialog.getListView();
    for (int i = 0; i < list.getCount(); i++) {
      if (label.equals(list.getAdapter().getItem(i))) {
        list.performItemClick(null, i, list.getAdapter().getItemId(i));
        return;
      }
    }
    throw new AssertionError("missing menu option: " + label);
  }

  private NavigationSettings navigation(MainActivity screen) throws Exception {
    java.lang.reflect.Field field = MainActivity.class.getDeclaredField("navigation");
    field.setAccessible(true);
    return (NavigationSettings) field.get(screen);
  }

  private void bar(MainActivity screen, String... expected) {
    View more = find(screen.getWindow().getDecorView(), "模块");
    check(more != null && more.getParent() instanceof LinearLayout, "More in bottom bar");
    LinearLayout bar = (LinearLayout) more.getParent();
    List<String> labels = new java.util.ArrayList<>();
    for (int i = 0; i < bar.getChildCount(); i++) {
      labels.add(((Button) bar.getChildAt(i)).getText().toString());
    }
    check(labels.equals(Arrays.asList(expected)), "bottom bar order: " + labels);
  }

  private MainActivity launch(String explicit) {
    Intent intent =
        new Intent(getTargetContext(), MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    if (explicit != null) intent.putExtra("open_feature", explicit);
    return (MainActivity) startActivitySync(intent);
  }

  public void onStart() {
    Bundle result = new Bundle();
    MainActivity activity = null;
    SharedPreferences prefs = getTargetContext().getSharedPreferences("app_navigation", 0);
    String previous = prefs.getString("startup_page", null);
    String previousPins = prefs.getString("pinned_modules", null);
    try {
      prefs.edit().remove("startup_page").remove("pinned_modules").commit();
      activity = launch(null);
      MainActivity first = activity;
      NavigationSettings navigation = navigation(first);
      java.util.concurrent.atomic.AtomicReference<AlertDialog> sorting =
          new java.util.concurrent.atomic.AtomicReference<>();
      runOnMainSync(
          () -> {
            check(first.activeFeature().equals("authenticator"), "default is authenticator");
            bar(first, "验证器", "服务器", "收件箱", "财务", "想法", "模块");
            Dialog modules = navigation.showModules();
            View sheet = modules.getWindow().getDecorView();
            check(find(sheet, "编辑底栏") != null, "edit action in the module panel");
            check(find(sheet, "财务") != null, "pinned modules also listed in the module panel");
            click(sheet, "报刊");
            check(first.activeFeature().equals("gazette"), "Gazette reachable through More");
            check(
                find(first.getWindow().getDecorView(), "模块").isSelected(),
                "overflow page selected");

            click(navigation.showModules().getWindow().getDecorView(), "设置");
            View settings = first.getWindow().getDecorView();
            check(find(settings, "自定义导航栏") != null, "editor entry visible in settings");
            select(navigation.chooseStartup(), "报刊");
            check(first.startupPage().equals("gazette"), "overflow module allowed on launch");

            AlertDialog editor = navigation.edit();
            sorting.set(editor);
            View rows = editor.getWindow().getDecorView();
            check(!find(rows, "固定报刊").isEnabled(), "bar capacity enforced");
            click(rows, "移除服务器");
            click(rows, "固定报刊");
          });
      View editorRoot = sorting.get().getWindow().getDecorView();
      DragGesture.between(this, find(editorRoot, "拖动排序 报刊"), find(editorRoot, "拖动排序 想法"));
      runOnMainSync(
          () -> {
            sorting.get().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            bar(first, "验证器", "收件箱", "财务", "报刊", "想法", "模块");
          });
      runOnMainSync(first::finish);

      activity = launch(null);
      MainActivity second = activity;
      NavigationSettings secondNavigation = navigation(second);
      runOnMainSync(
          () -> {
            check(second.activeFeature().equals("gazette"), "persisted startup page");
            bar(second, "验证器", "收件箱", "财务", "报刊", "想法", "模块");
            AlertDialog editor = secondNavigation.edit();
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            bar(second, "验证器", "收件箱", "财务", "报刊", "想法", "模块");
            editor = secondNavigation.edit();
            editor.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            bar(second, "验证器", "服务器", "收件箱", "财务", "想法", "模块");
            check(second.activeFeature().equals("gazette"), "unpin keeps current module open");
            click(secondNavigation.showModules().getWindow().getDecorView(), "报刊");
          });
      runOnMainSync(second::finish);

      activity = launch("authenticator");
      MainActivity shortcut = activity;
      runOnMainSync(
          () ->
              check(
                  shortcut.activeFeature().equals("authenticator"), "shortcut overrides default"));
      runOnMainSync(shortcut::finish);
      prefs
          .edit()
          .putString("startup_page", "retired-module")
          .putString("pinned_modules", "[\"retired-module\",\"gazette\",\"gazette\",\"server\"]")
          .commit();
      activity = launch(null);
      MainActivity fallback = activity;
      runOnMainSync(
          () -> {
            check(fallback.activeFeature().equals("authenticator"), "removed page fallback");
            bar(fallback, "报刊", "服务器", "模块");
          });
      result.putString(
          "stream",
          "PASS: startup settings, navigation editing, overflow, Gazette and persisted selection");
    } catch (Throwable error) {
      result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
    } finally {
      if (activity != null) {
        MainActivity screen = activity;
        runOnMainSync(screen::finish);
      }
      SharedPreferences.Editor edit = prefs.edit();
      if (previous == null) edit.remove("startup_page");
      else edit.putString("startup_page", previous);
      if (previousPins == null) edit.remove("pinned_modules");
      else edit.putString("pinned_modules", previousPins);
      edit.commit();
    }
    finish(result.getString("stream", "").startsWith("PASS:") ? -1 : 1, result);
  }
}
