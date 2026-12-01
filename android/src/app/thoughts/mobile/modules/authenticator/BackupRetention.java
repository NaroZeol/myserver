package app.thoughts.mobile.modules.authenticator;

import android.app.AlertDialog;
import android.app.Dialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import app.thoughts.mobile.core.Feature;
import app.thoughts.mobile.core.Ui;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

final class BackupRetention extends Ui {
  private final Consumer<Dialog> show;

  BackupRetention(Feature.Host host, Consumer<Dialog> show) {
    super(host);
    this.show = show;
  }

  void edit(JSONObject initial, BiConsumer<AlertDialog, JSONObject> save) {
    LinearLayout form = column();
    form.setPadding(dp(24), dp(6), dp(24), dp(12));
    LimitField automatic = new LimitField(form, "自动备份", initial.optInt("automatic", 0));
    divider(form);
    LimitField snapshots = new LimitField(form, "手动快照", initial.optInt("snapshots", 0));
    ScrollView scroll = new ScrollView(activity);
    scroll.setSaveFromParentEnabled(false);
    scroll.addView(form);
    AlertDialog editor =
        new AlertDialog.Builder(activity)
            .setTitle("备份保留设置")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create();
    editor
        .getWindow()
        .setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    show.accept(editor);
    editor
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              try {
                int autoLimit = automatic.value(), snapshotLimit = snapshots.value();
                int oldAuto = initial.optInt("automatic", 0),
                    oldSnapshot = initial.optInt("snapshots", 0);
                if (autoLimit == oldAuto && snapshotLimit == oldSnapshot) {
                  editor.dismiss();
                  return;
                }
                JSONObject values =
                    new JSONObject()
                        .put("automatic", autoLimit == 0 ? JSONObject.NULL : autoLimit)
                        .put("snapshots", snapshotLimit == 0 ? JSONObject.NULL : snapshotLimit);
                if (reduces(oldAuto, autoLimit) || reduces(oldSnapshot, snapshotLimit)) {
                  show.accept(
                      new AlertDialog.Builder(activity)
                          .setTitle("确认调整保留数量？")
                          .setMessage("保存后会立即清理各类超出新上限的最旧版本。")
                          .setNegativeButton("返回", null)
                          .setPositiveButton("确认保存", (d, w) -> save.accept(editor, values))
                          .create());
                } else save.accept(editor, values);
              } catch (NumberFormatException ignored) {
                // The input that failed validation displays its own error.
              } catch (JSONException impossible) {
                status("无法保存设置");
              }
            });
  }

  private static boolean reduces(int original, int limit) {
    return limit > 0 && (original == 0 || limit < original);
  }

  private final class LimitField {
    final Switch toggle;
    final EditText count;

    LimitField(LinearLayout form, String title, int initial) {
      toggle = new Switch(activity);
      toggle.setPadding(0, dp(12), 0, dp(12));
      toggle.setText(title);
      toggle.setTextColor(INK);
      toggle.setTextSize(16);
      toggle.setChecked(initial > 0);
      form.addView(toggle, new LinearLayout.LayoutParams(-1, -2));

      LinearLayout setting = new LinearLayout(activity);
      setting.setGravity(Gravity.CENTER_VERTICAL);
      setting.setPadding(0, 0, 0, dp(12));
      TextView unlimited = text("不限数量", 14, MUTED);
      form.addView(unlimited, new LinearLayout.LayoutParams(-1, dp(32)));
      setting.addView(text("保留最近", 14, MUTED), new LinearLayout.LayoutParams(0, -2, 1));
      count = new EditText(activity);
      count.setSaveEnabled(false);
      count.setSingleLine(true);
      count.setInputType(InputType.TYPE_CLASS_NUMBER);
      count.setText(Integer.toString(initial == 0 ? 500 : initial));
      count.setTextSize(16);
      count.setContentDescription(title + "保留份数");
      setting.addView(count, new LinearLayout.LayoutParams(dp(106), -2));
      setting.addView(text("份", 14, MUTED));
      form.addView(setting);
      Consumer<Boolean> display =
          limited -> {
            setting.setVisibility(limited ? View.VISIBLE : View.GONE);
            unlimited.setVisibility(limited ? View.GONE : View.VISIBLE);
            toggle.setContentDescription(title + (limited ? "，设置保留上限" : "，不限数量"));
          };
      toggle.setOnCheckedChangeListener((view, checked) -> display.accept(checked));
      display.accept(initial > 0);
    }

    int value() {
      if (!toggle.isChecked()) return 0;
      try {
        int limit = Integer.parseInt(count.getText().toString());
        if (limit < 1) throw new NumberFormatException();
        return limit;
      } catch (NumberFormatException error) {
        count.setError("请输入有效的正整数");
        count.requestFocus();
        throw error;
      }
    }
  }
}
