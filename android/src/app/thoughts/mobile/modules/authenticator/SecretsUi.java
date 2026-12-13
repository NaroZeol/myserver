package app.thoughts.mobile.modules.authenticator;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Ui;
import java.util.*;

/** 1A compact UI for general-purpose recovery credentials inside AuthenticatorFeature. */
final class SecretsUi {

  interface Host {
    Ui ui();

    Context context();

    void showDialog(Dialog dialog, Runnable onDismiss);

    void copySensitive(String label, String value);

    void status(String message);

    void redrawHeader();

    void renderBody();

    void pickKeyFile();

    boolean saveEntry(SecretEntry previous, SecretEntry updated);

    void toggleChecklistUsed(SecretEntry entry, SecretEntry.CheckItem item);

    void requestDelete(SecretEntry entry);
  }

  static final class Preset {
    final String id, title, kind;

    Preset(String id, String title, String kind) {
      this.id = id;
      this.title = title;
      this.kind = kind;
    }
  }

  static final Preset[] PRESETS = {
    new Preset("codes", "恢复码", "checklist"),
    new Preset("words", "助记词", "words"),
    new Preset("login", "账号", "kv"),
    new Preset("key", "私钥", "block"),
    new Preset("secret", "密文", "secret")
  };

  private static final class DraftKv {
    String key, value, hint;
    boolean mask;
    final boolean customKey;

    DraftKv(String key, String value, boolean mask, String hint) {
      this(key, value, mask, hint, false);
    }

    DraftKv(String key, String value, boolean mask, String hint, boolean customKey) {
      this.key = key;
      this.value = value;
      this.mask = mask;
      this.hint = hint;
      this.customKey = customKey;
    }
  }

  private static final class DraftField {
    final String presetId, kind;
    String label, text = "", pendingCode = "";
    int wordCount = 12;
    final List<String> words = new ArrayList<>();
    final List<String> codes = new ArrayList<>();
    final Map<String, Boolean> preservedUsed = new HashMap<>();
    final List<DraftKv> rows = new ArrayList<>();

    DraftField(String presetId, String kind, String label) {
      this.presetId = presetId;
      this.kind = kind;
      this.label = label;
      for (int i = 0; i < 12; i++) words.add("");
    }

    void setWordCount(int count) {
      wordCount = count;
      while (words.size() < count) words.add("");
      while (words.size() > count) words.remove(words.size() - 1);
    }

    boolean hasContent() {
      if (!text.trim().isEmpty()) return true;
      if (!pendingCode.trim().isEmpty() || !codes.isEmpty()) return true;
      for (String w : words) if (!w.trim().isEmpty()) return true;
      for (DraftKv r : rows) if (!r.value.trim().isEmpty()) return true;
      return false;
    }
  }

  private static final class Draft {
    String icon = "", title = "", note = "", targetId;
    boolean dirty;
    final List<DraftField> fields = new ArrayList<>();

    static Draft empty() {
      return new Draft();
    }

    static Draft forPreset(Preset preset) {
      Draft d = new Draft();
      d.icon = preset.id;
      d.fields.add(defaultField(preset));
      return d;
    }

    private static boolean isPresetKey(String k) {
      return "卡号".equals(k)
          || "有效期".equals(k)
          || "安全码".equals(k)
          || "PIN".equals(k)
          || "手机".equals(k)
          || "账号".equals(k)
          || "密码".equals(k)
          || "密保".equals(k);
    }

    static Draft fromEntry(SecretEntry entry) {
      Draft d = new Draft();
      d.targetId = entry.id;
      d.icon = entry.icon;
      d.title = entry.title;
      d.note = entry.note;
      for (SecretEntry.Field f : entry.fields) {
        String presetId;
        if ("checklist".equals(f.kind)) presetId = "codes";
        else if ("words".equals(f.kind)) presetId = "words";
        else if ("block".equals(f.kind)) presetId = "key";
        else if ("kv".equals(f.kind)) {
          presetId = "login";
        } else {
          presetId = "secret";
        }
        DraftField df = new DraftField(presetId, f.kind, f.label);
        if ("secret".equals(f.kind) || "block".equals(f.kind)) {
          df.text = f.secretText();
        } else if ("checklist".equals(f.kind)) {
          for (SecretEntry.CheckItem item : f.items) {
            String val = item.text();
            df.codes.add(val);
            if (item.used) df.preservedUsed.put(val, true);
          }
        } else if ("words".equals(f.kind)) {
          int count = f.wordCount() > 12 ? 24 : 12;
          df.setWordCount(Math.max(count, f.wordCount()));
          for (int i = 0; i < f.wordCount(); i++) df.words.set(i, f.word(i));
        } else if ("kv".equals(f.kind)) {
          for (SecretEntry.KvRow r : f.rows)
            df.rows.add(new DraftKv(r.key, r.text(), r.mask, "输入内容", !isPresetKey(r.key)));
        }
        d.fields.add(df);
      }
      return d;
    }

    static DraftField defaultField(Preset preset) {
      DraftField df = new DraftField(preset.id, preset.kind, preset.title);
      if ("login".equals(preset.id)) {
        df.rows.add(new DraftKv("账号", "", false, "邮箱 / 用户名"));
        df.rows.add(new DraftKv("密码", "", true, "主密码"));
        df.rows.add(new DraftKv("密保", "", true, "问答 / 线索"));
      }
      return df;
    }
  }

  private final Host host;
  private final Ui ui;
  private final Set<String> revealedFields = new HashSet<>();
  private final Set<String> revealedCells = new HashSet<>();
  private final Set<String> expandedBlocks = new HashSet<>();
  private final List<EditText> activeInputs = new ArrayList<>();
  private final List<TextView> sensitiveTexts = new ArrayList<>();
  String mode = "list"; // "list" | "create" | "detail"
  String activeId;
  boolean editing;
  private Draft draft;
  private DraftField pendingBlockTarget;
  private EditText activeTitleInput;
  private LinearLayout activeFieldsContainer;
  private View activeAddFieldBtn;
  private boolean clearingViews;

  SecretsUi(Host host) {
    this.host = host;
    this.ui = host.ui();
  }

  void clearAll() {
    clearViews();
    mode = "list";
    activeId = null;
    editing = false;
    draft = null;
    pendingBlockTarget = null;
    revealedFields.clear();
    revealedCells.clear();
    expandedBlocks.clear();
  }

  void clearViews() {
    clearingViews = true;
    try {
      for (EditText et : activeInputs) et.setText("");
      activeInputs.clear();
      for (TextView tv : sensitiveTexts) tv.setText("");
      sensitiveTexts.clear();
      activeTitleInput = null;
      activeFieldsContainer = null;
      activeAddFieldBtn = null;
    } finally {
      clearingViews = false;
    }
  }

  private void clearSubtreeViews(View view) {
    clearingViews = true;
    try {
      clearSubtreeRecursive(view);
    } finally {
      clearingViews = false;
    }
  }

  private void clearSubtreeRecursive(View view) {
    if (view == null) return;
    if (view instanceof EditText) {
      EditText et = (EditText) view;
      et.setText("");
      activeInputs.remove(et);
    } else if (view instanceof TextView) {
      TextView tv = (TextView) view;
      tv.setText("");
      sensitiveTexts.remove(tv);
    } else if (view instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) view;
      for (int i = 0; i < g.getChildCount(); i++) clearSubtreeRecursive(g.getChildAt(i));
    }
  }

  boolean isEditing() {
    return draft != null && ("create".equals(mode) || ("detail".equals(mode) && editing));
  }

  void openCreate() {
    draft = Draft.empty();
    editing = false;
    activeId = null;
    mode = "create";
    host.redrawHeader();
  }

  String pageTitle(List<SecretEntry> secrets) {
    if ("create".equals(mode)) return "添加凭据";
    if ("detail".equals(mode) && activeId != null) {
      SecretEntry e = findEntry(secrets, activeId);
      if (e != null) return e.title;
    }
    return "凭据";
  }

  String headerAction() {
    if ("list".equals(mode)) return "添加凭据";
    if ("create".equals(mode)) return "保存";
    if ("detail".equals(mode)) return editing ? "完成" : "编辑";
    return "";
  }

  String headerIcon() {
    return "list".equals(mode) ? "add" : "";
  }

  void performHeaderAction(List<SecretEntry> secrets) {
    if ("list".equals(mode)) {
      openCreate();
    } else if ("create".equals(mode)) {
      saveDraft(null);
    } else if ("detail".equals(mode)) {
      SecretEntry current = findEntry(secrets, activeId);
      if (current == null) return;
      if (!editing) {
        draft = Draft.fromEntry(current);
        editing = true;
        host.redrawHeader();
      } else {
        saveDraft(current);
      }
    }
  }

  boolean handleBack() {
    if ("create".equals(mode)) {
      if (draft != null && draft.dirty) {
        confirmDiscard(() -> {
          draft = null;
          mode = "list";
          host.redrawHeader();
        });
        return true;
      }
      draft = null;
      mode = "list";
      host.redrawHeader();
      return true;
    }
    if ("detail".equals(mode)) {
      if (editing) {
        if (draft != null && draft.dirty) {
          confirmDiscard(() -> {
            draft = null;
            editing = false;
            host.redrawHeader();
          });
          return true;
        }
        draft = null;
        editing = false;
        host.redrawHeader();
        return true;
      }
      activeId = null;
      revealedFields.clear();
      revealedCells.clear();
      expandedBlocks.clear();
      mode = "list";
      host.redrawHeader();
      return true;
    }
    return false;
  }

  private void confirmDiscard(Runnable discardAction) {
    Dialog dialog =
        new AlertDialog.Builder(host.context())
            .setTitle("放弃修改？")
            .setNegativeButton("继续编辑", null)
            .setPositiveButton("放弃", (d, w) -> discardAction.run())
            .create();
    host.showDialog(dialog, null);
  }

  String draftTargetId() {
    return draft == null ? null : draft.targetId;
  }

  String draftIcon() {
    return draft == null ? "key" : draft.icon;
  }

  int draftPendingFieldIndex() {
    if (draft == null || pendingBlockTarget == null) return 0;
    int idx = draft.fields.indexOf(pendingBlockTarget);
    return idx >= 0 ? idx : 0;
  }

  void applyKeyFileToDraft(int fieldIndex, String content) {
    if (draft == null) return;
    String normalized = content == null ? "" : content.trim();
    if (fieldIndex >= 0 && fieldIndex < draft.fields.size()) {
      draft.fields.get(fieldIndex).text = normalized;
    } else {
      for (DraftField df : draft.fields) {
        if ("block".equals(df.kind)) {
          df.text = normalized;
          break;
        }
      }
    }
    draft.dirty = true;
    pendingBlockTarget = null;
  }

  void openWithKeyFile(
      String targetId, String icon, int fieldIndex, List<SecretEntry> all, String content) {
    SecretEntry current = targetId == null ? null : findEntry(all, targetId);
    if (current != null) {
      draft = Draft.fromEntry(current);
      editing = true;
      mode = "detail";
      activeId = current.id;
    } else {
      Preset p = findPreset(icon == null || icon.isEmpty() ? "key" : icon);
      draft = Draft.forPreset(p == null ? PRESETS[3] : p);
      editing = false;
      mode = "create";
      activeId = null;
    }
    applyKeyFileToDraft(fieldIndex, content);
  }

  void onKeyFileLoaded(String content) {
    if (pendingBlockTarget != null && content != null) {
      pendingBlockTarget.text = content.trim();
      pendingBlockTarget = null;
      host.renderBody();
    }
  }

  void showFieldTypePicker() {
    Context ctx = host.context();
    Dialog sheet = new Dialog(ctx);
    sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

    LinearLayout root = ui.column();
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Ui.PAPER);
    float r = ui.dp(20);
    bg.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    root.setBackground(bg);
    root.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(22));

    View handle = new View(ctx);
    handle.setBackground(ui.flatBackground(0xffd5cfc4, 2));
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(3));
    hp.gravity = Gravity.CENTER_HORIZONTAL;
    hp.bottomMargin = ui.dp(16);
    root.addView(handle, hp);

    for (int rowStart = 0; rowStart < PRESETS.length; rowStart += 3) {
      LinearLayout row = new LinearLayout(ctx);
      for (int col = 0; col < 3; col++) {
        int idx = rowStart + col;
        if (idx >= PRESETS.length) {
          row.addView(new View(ctx), new LinearLayout.LayoutParams(0, -2, 1));
          continue;
        }
        Preset p = PRESETS[idx];
        LinearLayout tile = presetTile(p, () -> {
          sheet.dismiss();
          if (draft == null || draft.fields.size() >= SecretEntry.MAX_FIELDS) return;
          DraftField newDf = Draft.defaultField(p);
          draft.fields.add(newDf);
          draft.dirty = true;
          if (draft.icon == null || draft.icon.isEmpty()) draft.icon = p.id;
          if (activeFieldsContainer != null) {
            View blockCard = buildFieldBlockCard(newDf, true);
            activeFieldsContainer.addView(blockCard);
            blockCard.post(
                () ->
                    blockCard.requestRectangleOnScreen(
                        new Rect(0, 0, blockCard.getWidth(), blockCard.getHeight()), false));
            if (activeAddFieldBtn != null)
              activeAddFieldBtn.setVisibility(
                  draft.fields.size() < SecretEntry.MAX_FIELDS ? View.VISIBLE : View.GONE);
          } else {
            host.renderBody();
          }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        if (col < 2) lp.setMarginEnd(ui.dp(8));
        row.addView(tile, lp);
      }
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      if (rowStart == 0) rp.bottomMargin = ui.dp(8);
      root.addView(row, rp);
    }

    sheet.setContentView(root);
    Window win = sheet.getWindow();
    if (win != null) {
      win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
      win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      win.setGravity(Gravity.BOTTOM);
    }
    host.showDialog(sheet, null);
  }

  private LinearLayout presetTile(Preset p, Runnable action) {
    Context ctx = host.context();
    LinearLayout tile = ui.column();
    tile.setGravity(Gravity.CENTER_HORIZONTAL);
    tile.setPadding(ui.dp(6), ui.dp(13), ui.dp(6), ui.dp(12));
    tile.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x189b5a43),
            cardDrawable(0xfff7f4ee, Ui.LINE, 12),
            null));

    LinearLayout badge = iconBadge(p.id, 34, 0xfff2eee6, Ui.BLUE);
    tile.addView(badge);
    ui.space(tile, 7);
    TextView label = ui.text(p.title, 12, Ui.INK);
    label.setTypeface(null, Typeface.BOLD);
    tile.addView(label, new LinearLayout.LayoutParams(-2, -2));

    tile.setFocusable(true);
    tile.setOnClickListener(v -> action.run());
    return tile;
  }

  void renderList(LinearLayout list, List<SecretEntry> all, String query) {
    clearViews();
    Context ctx = host.context();
    int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
    if (all.isEmpty()) {
      renderEmptyState(list, "key", "暂无凭据", Math.max(ui.dp(280), (int) (screenH * 0.50f)));
      return;
    }
    List<SecretEntry> visible = new ArrayList<>();
    for (SecretEntry entry : all) if (entry.matches(query)) visible.add(entry);
    if (visible.isEmpty()) {
      LinearLayout none = ui.column();
      none.setGravity(Gravity.CENTER);
      none.setMinimumHeight(Math.max(ui.dp(200), (int) (screenH * 0.34f)));
      TextView empty = ui.text("无匹配凭据", 14, Ui.MUTED);
      empty.setGravity(Gravity.CENTER);
      none.addView(empty);
      list.addView(none, new LinearLayout.LayoutParams(-1, -2));
      return;
    }
    for (int i = 0; i < visible.size(); i++) {
      if (i > 0) ui.space(list, 10);
      list.addView(compactRowCard(visible.get(i)));
    }
  }

  private void renderEmptyState(LinearLayout list, String iconId, String text, int minHeightPx) {
    Context ctx = host.context();
    LinearLayout empty = ui.column();
    empty.setGravity(Gravity.CENTER);
    empty.setMinimumHeight(minHeightPx);
    empty.setPadding(0, 0, 0, ui.dp(40));

    LinearLayout badge = new LinearLayout(ctx);
    badge.setGravity(Gravity.CENTER);
    badge.setBackground(ui.flatBackground(0xfff4f1ea, 28));
    ImageView icon = new ImageView(ctx);
    icon.setImageDrawable(SecretIcons.get(iconId, 0x9979746b));
    icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    badge.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
    empty.addView(badge, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));

    ui.space(empty, 14);
    TextView label = ui.text(text, 14, Ui.MUTED);
    label.setGravity(Gravity.CENTER);
    empty.addView(label);
    list.addView(empty, new LinearLayout.LayoutParams(-1, -2));
  }

  private LinearLayout compactRowCard(SecretEntry entry) {
    Context ctx = host.context();
    LinearLayout card = new LinearLayout(ctx);
    card.setGravity(Gravity.CENTER_VERTICAL);
    card.setMinimumHeight(ui.dp(66));
    card.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
    card.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x10000000),
            cardDrawable(Ui.PAPER, Ui.LINE, 14),
            null));
    card.setSaveEnabled(false);

    LinearLayout badge = iconBadge(entry.icon, 40, 0xfff2eee6, Ui.BLUE);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
    bp.setMarginEnd(ui.dp(13));
    card.addView(badge, bp);

    LinearLayout mid = ui.column();
    TextView title = ui.text(entry.title, 16, Ui.INK);
    title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    title.setMaxLines(1);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    mid.addView(title);
    if (!entry.note.isEmpty()) {
      TextView note = ui.text(entry.note, 13, Ui.MUTED);
      note.setMaxLines(1);
      note.setEllipsize(android.text.TextUtils.TruncateAt.END);
      note.setPadding(0, ui.dp(3), 0, 0);
      mid.addView(note);
    }
    card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));

    String stat = entry.stat();
    if (!stat.isEmpty()) {
      TextView right = ui.text(stat, 12, Ui.MUTED);
      right.setTypeface(Typeface.MONOSPACE);
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-2, -2);
      rp.setMarginStart(ui.dp(8));
      card.addView(right, rp);
    }

    card.setFocusable(true);
    card.setContentDescription(entry.title + (stat.isEmpty() ? "" : " " + stat));
    card.setOnClickListener(v -> {
      activeId = entry.id;
      editing = false;
      draft = null;
      mode = "detail";
      host.redrawHeader();
    });
    return card;
  }

  void renderPage(LinearLayout container, List<SecretEntry> all) {
    clearViews();
    if ("create".equals(mode)) {
      if (draft == null) {
        mode = "list";
        host.redrawHeader();
        return;
      }
      renderForm(container, null);
      return;
    }
    SecretEntry entry = findEntry(all, activeId);
    if (entry == null) {
      mode = "list";
      editing = false;
      host.redrawHeader();
      return;
    }
    if (editing) {
      if (draft == null) draft = Draft.fromEntry(entry);
      renderForm(container, entry);
      return;
    }
    renderDetail(container, entry);
  }

  private void renderDetail(LinearLayout container, SecretEntry entry) {
    Context ctx = host.context();
    if (!entry.note.isEmpty()) {
      container.addView(ui.text(entry.note, 13, Ui.MUTED));
      ui.space(container, 10);
    }
    for (int i = 0; i < entry.fields.size(); i++) {
      if (i > 0) ui.space(container, 4);
      ui.divider(container);
      ui.space(container, 12);
      renderDetailField(container, entry, entry.fields.get(i), i);
    }
  }

  private void renderDetailField(
      LinearLayout parent, SecretEntry entry, SecretEntry.Field field, int fieldIndex) {
    Context ctx = host.context();
    boolean rev = revealedFields.contains(field.id);

    LinearLayout header = new LinearLayout(ctx);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView label = ui.text(field.label, 12, Ui.MUTED);
    label.setTypeface(null, Typeface.BOLD);
    header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

    ImageButton eyeBtn = smallSecretIcon(
        rev ? "eye" : "eye_off",
        rev ? "隐藏" : "显示",
        rev ? Ui.MUTED : Ui.BLUE,
        !rev ? 0x1c9b5a43 : 0,
        () -> {
          if (rev) revealedFields.remove(field.id);
          else revealedFields.add(field.id);
          host.renderBody();
        });
    header.addView(eyeBtn);
    header.addView(horizSpace(4));

    ImageButton copyBtn = smallUiIcon(
        "copy",
        "复制",
        Ui.MUTED,
        () -> host.copySensitive(field.label, field.copyValue()));
    header.addView(copyBtn);
    parent.addView(header);
    ui.space(parent, 8);

    if ("secret".equals(field.kind)) {
      TextView val = ui.text(rev ? field.secretText() : "••••••••••••••••", 13, Ui.INK);
      val.setTypeface(Typeface.MONOSPACE);
      val.setTextIsSelectable(rev);
      val.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
      val.setBackground(ui.flatBackground(0xfff7f4ee, 10));
      sensitiveTexts.add(val);
      parent.addView(val, new LinearLayout.LayoutParams(-1, -2));
      return;
    }

    if ("block".equals(field.kind)) {
      boolean open = rev || expandedBlocks.contains(field.id);
      TextView val = ui.text(
          open ? field.secretText() : field.lineCount() + " 行",
          12,
          Ui.INK);
      val.setTypeface(Typeface.MONOSPACE);
      val.setTextIsSelectable(open);
      val.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
      val.setBackground(ui.flatBackground(0xfff7f4ee, 10));
      sensitiveTexts.add(val);
      val.setOnClickListener(v -> {
        if (expandedBlocks.contains(field.id)) expandedBlocks.remove(field.id);
        else expandedBlocks.add(field.id);
        host.renderBody();
      });
      parent.addView(val, new LinearLayout.LayoutParams(-1, -2));
      return;
    }

    if ("kv".equals(field.kind)) {
      for (int idx = 0; idx < field.rows.size(); idx++) {
        SecretEntry.KvRow r = field.rows.get(idx);
        String cellKey = field.id + ":" + idx;
        boolean showVal = !r.mask || rev || revealedCells.contains(cellKey);

        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(11), ui.dp(9), ui.dp(8), ui.dp(9));
        row.setBackground(ui.flatBackground(0xfff7f4ee, 10));

        TextView kView = ui.text(r.key, 12, Ui.MUTED);
        row.addView(kView);
        row.addView(horizSpace(10));

        TextView vView = ui.text(showVal ? r.text() : "••••••••", 13, Ui.INK);
        vView.setTypeface(Typeface.MONOSPACE);
        vView.setGravity(Gravity.END);
        vView.setSingleLine(true);
        vView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        sensitiveTexts.add(vView);
        row.addView(vView, new LinearLayout.LayoutParams(0, -2, 1));

        if (r.mask) {
          row.addView(horizSpace(4));
          row.addView(smallSecretIcon(
              showVal ? "eye" : "eye_off",
              showVal ? "隐藏" : "显示",
              showVal ? Ui.MUTED : Ui.BLUE,
              !showVal ? 0x1c9b5a43 : 0,
              () -> {
                if (revealedCells.contains(cellKey)) revealedCells.remove(cellKey);
                else revealedCells.add(cellKey);
                host.renderBody();
              }));
        }
        row.setOnClickListener(v -> host.copySensitive(r.key, r.text()));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = ui.dp(6);
        parent.addView(row, rp);
      }
      return;
    }

    if ("checklist".equals(field.kind)) {
      for (int start = 0; start < field.items.size(); start += 2) {
        LinearLayout row = new LinearLayout(ctx);
        for (int c = 0; c < 2; c++) {
          int idx = start + c;
          if (idx >= field.items.size()) {
            row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
            continue;
          }
          SecretEntry.CheckItem item = field.items.get(idx);
          LinearLayout chip = new LinearLayout(ctx);
          chip.setGravity(Gravity.CENTER_VERTICAL);
          chip.setPadding(ui.dp(10), ui.dp(9), ui.dp(8), ui.dp(9));
          chip.setBackground(cardDrawable(0xfff7f4ee, Ui.LINE, 9));

          TextView code = ui.text(rev ? item.text() : "••••-••••", 12, item.used ? Ui.MUTED : Ui.INK);
          code.setTypeface(Typeface.MONOSPACE);
          code.setSingleLine(true);
          code.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
          if (item.used) code.setPaintFlags(code.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
          sensitiveTexts.add(code);
          chip.addView(code, new LinearLayout.LayoutParams(0, -2, 1));

          TextView dot = ui.text(item.used ? "✓" : "", 10, item.used ? Ui.PAPER : Ui.MUTED);
          dot.setGravity(Gravity.CENTER);
          dot.setBackground(
              item.used
                  ? ui.flatBackground(Ui.BLUE, 8)
                  : cardDrawable(Color.TRANSPARENT, Ui.MUTED, 8));
          dot.setOnClickListener(v -> host.toggleChecklistUsed(entry, item));
          chip.addView(dot, new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
          chip.setOnClickListener(v -> host.copySensitive(field.label, item.text()));

          LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
          if (c == 0) cp.setMarginEnd(ui.dp(7));
          row.addView(chip, cp);
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = ui.dp(7);
        parent.addView(row, rp);
      }
      return;
    }

    // "words": 3-column numbered grid, tap cell to peek a single word
    int cols = 3;
    for (int start = 0; start < field.wordCount(); start += cols) {
      LinearLayout row = new LinearLayout(ctx);
      for (int c = 0; c < cols; c++) {
        int idx = start + c;
        if (idx >= field.wordCount()) {
          row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
          continue;
        }
        String cellKey = field.id + ":" + idx;
        boolean open = rev || revealedCells.contains(cellKey);
        LinearLayout cell = new LinearLayout(ctx);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        cell.setBackground(ui.flatBackground(open ? 0x1c9b5a43 : 0xfff7f4ee, 8));

        TextView num = ui.text(String.valueOf(idx + 1), 10, Ui.MUTED);
        num.setTypeface(Typeface.MONOSPACE);
        cell.addView(num, new LinearLayout.LayoutParams(ui.dp(18), -2));

        TextView word = ui.text(open ? field.word(idx) : "••••", 12, Ui.INK);
        word.setTypeface(Typeface.MONOSPACE);
        word.setSingleLine(true);
        word.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (open) word.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        sensitiveTexts.add(word);
        cell.addView(word, new LinearLayout.LayoutParams(0, -2, 1));

        cell.setOnClickListener(v -> {
          if (revealedCells.contains(cellKey)) revealedCells.remove(cellKey);
          else revealedCells.add(cellKey);
          host.renderBody();
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        if (c + 1 < cols) cp.setMarginEnd(ui.dp(6));
        row.addView(cell, cp);
      }
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      rp.bottomMargin = ui.dp(6);
      parent.addView(row, rp);
    }
  }

  private void renderForm(LinearLayout container, SecretEntry editingEntry) {
    Context ctx = host.context();

    // Card 1: Unified Basic Info Card (名称 + 备注)
    LinearLayout basicCard = ui.column();
    basicCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));

    EditText titleInput = bareInput("输入名称", 15);
    titleInput.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    titleInput.setText(draft.title);
    titleInput.addTextChangedListener(
        textWatcher(
            s -> {
              draft.title = s;
              draft.dirty = true;
            }));
    activeTitleInput = titleInput;
    basicCard.addView(groupedInputRow("名称", Ui.INK, true, titleInput, 50));

    View basicSep = new View(ctx);
    basicSep.setBackgroundColor(Ui.LINE);
    LinearLayout.LayoutParams bsp = new LinearLayout.LayoutParams(-1, ui.dp(1));
    bsp.setMarginStart(ui.dp(14));
    bsp.setMarginEnd(ui.dp(14));
    basicCard.addView(basicSep, bsp);

    EditText noteInput = bareInput("选填", 14);
    noteInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    noteInput.setText(draft.note);
    noteInput.addTextChangedListener(
        textWatcher(
            s -> {
              draft.note = s;
              draft.dirty = true;
            }));
    titleInput.setOnEditorActionListener(
        (v, actionId, event) -> {
          focusAndShowKeyboard(noteInput);
          return true;
        });
    basicCard.addView(groupedInputRow("备注", Ui.MUTED, false, noteInput, 46));
    container.addView(basicCard);
    ui.space(container, 14);

    // Cards 2..N: Self-contained Grouped Cards
    activeFieldsContainer = ui.column();
    container.addView(activeFieldsContainer);
    for (int fi = 0; fi < draft.fields.size(); fi++) {
      DraftField df = draft.fields.get(fi);
      activeFieldsContainer.addView(buildFieldBlockCard(df, false));
    }

    TextView addFieldBtn = ui.text("＋ 添加内容", 14, Ui.BLUE);
    addFieldBtn.setTypeface(null, Typeface.BOLD);
    addFieldBtn.setGravity(Gravity.CENTER);
    addFieldBtn.setMinHeight(ui.dp(48));
    addFieldBtn.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
    addFieldBtn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x189b5a43),
            cardDrawable(0x0d9b5a43, 0x359b5a43, 14),
            null));
    addFieldBtn.setFocusable(true);
    addFieldBtn.setOnClickListener(v -> showFieldTypePicker());
    addFieldBtn.setVisibility(
        draft.fields.size() < SecretEntry.MAX_FIELDS ? View.VISIBLE : View.GONE);
    activeAddFieldBtn = addFieldBtn;
    container.addView(addFieldBtn, new LinearLayout.LayoutParams(-1, -2));

    if (editingEntry != null) {
      ui.space(container, 18);
      Button del = ui.button("验证后删除", () -> host.requestDelete(editingEntry), false);
      del.setTextColor(Ui.ALERT);
      container.addView(del);
    }
  }

  private LinearLayout groupedInputRow(
      String labelText, int labelColor, boolean boldLabel, EditText input, int minHeightDp) {
    Context ctx = host.context();
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(ui.dp(minHeightDp));
    row.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));

    TextView label = ui.text(labelText, 13, labelColor);
    if (boldLabel) label.setTypeface(null, Typeface.BOLD);
    row.addView(label, new LinearLayout.LayoutParams(ui.dp(54), -2));
    row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    row.setOnClickListener(v -> focusAndShowKeyboard(input));
    return row;
  }

  private LinearLayout buildFieldBlockCard(DraftField df, boolean focusFirst) {
    Context ctx = host.context();
    LinearLayout card = ui.column();
    card.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    int inset = Math.max(1, ui.dp(1));
    card.setPadding(inset, inset, inset, inset);
    LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
    cardLp.bottomMargin = ui.dp(14);
    card.setLayoutParams(cardLp);

    LinearLayout header = new LinearLayout(ctx);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setMinimumHeight(ui.dp(44));
    header.setPadding(ui.dp(13), ui.dp(8), ui.dp(6), ui.dp(8));
    header.setBackground(topRoundedDrawable(0xfff7f4ee, 13));

    ImageView fIcon = new ImageView(ctx);
    fIcon.setImageDrawable(SecretIcons.get(df.presetId, Ui.BLUE));
    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
    ip.setMarginEnd(ui.dp(8));
    header.addView(fIcon, ip);

    TextView titleTv = ui.text(df.label, 14, Ui.INK);
    titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleTv.setSingleLine(true);
    titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    titleTv.setOnClickListener(v -> promptRenameField(df, titleTv));
    header.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));

    LinearLayout bodyContainer = ui.column();

    if ("words".equals(df.kind)) {
      LinearLayout capsule = new LinearLayout(ctx);
      capsule.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
      capsule.setBackground(ui.flatBackground(0xffebe6dd, 999));
      TextView b12 = ui.text("12 词", 11, Ui.INK);
      TextView b24 = ui.text("24 词", 11, Ui.INK);
      b12.setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
      b24.setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
      Runnable syncPills = () -> {
        boolean is12 = df.wordCount == 12;
        b12.setTextColor(is12 ? Ui.INK : Ui.MUTED);
        b12.setTypeface(null, is12 ? Typeface.BOLD : Typeface.NORMAL);
        b12.setBackground(is12 ? ui.flatBackground(Ui.PAPER, 999) : null);
        b24.setTextColor(!is12 ? Ui.INK : Ui.MUTED);
        b24.setTypeface(null, !is12 ? Typeface.BOLD : Typeface.NORMAL);
        b24.setBackground(!is12 ? ui.flatBackground(Ui.PAPER, 999) : null);
      };
      syncPills.run();
      b12.setOnClickListener(v -> {
        if (df.wordCount == 12) return;
        df.setWordCount(12);
        draft.dirty = true;
        syncPills.run();
        populateFieldBody(bodyContainer, df, false, syncPills);
      });
      b24.setOnClickListener(v -> {
        if (df.wordCount == 24) return;
        df.setWordCount(24);
        draft.dirty = true;
        syncPills.run();
        populateFieldBody(bodyContainer, df, false, syncPills);
      });
      capsule.addView(b12);
      capsule.addView(b24);
      LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(-2, -2);
      capLp.setMarginEnd(ui.dp(4));
      header.addView(capsule, capLp);
    } else if ("block".equals(df.kind)) {
      TextView importBtn = chipButton("导入文件", Ui.BLUE, 0x189b5a43);
      importBtn.setOnClickListener(v -> {
        pendingBlockTarget = df;
        host.pickKeyFile();
      });
      LinearLayout.LayoutParams impLp = new LinearLayout.LayoutParams(-2, -2);
      impLp.setMarginEnd(ui.dp(4));
      header.addView(importBtn, impLp);
    }

    TextView rmBtn = ui.text("×", 16, Ui.MUTED);
    rmBtn.setGravity(Gravity.CENTER);
    rmBtn.setContentDescription("移除");
    rmBtn.setFocusable(true);
    rmBtn.setOnClickListener(v -> {
      Runnable removeBlock = () -> {
        if (draft == null) return;
        draft.fields.remove(df);
        draft.dirty = true;
        clearSubtreeViews(card);
        if (activeFieldsContainer != null) activeFieldsContainer.removeView(card);
        if (activeAddFieldBtn != null)
          activeAddFieldBtn.setVisibility(
              draft.fields.size() < SecretEntry.MAX_FIELDS ? View.VISIBLE : View.GONE);
      };
      if (df.hasContent()) {
        Dialog confirm =
            new AlertDialog.Builder(ctx)
                .setTitle("移除「" + df.label + "」？")
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (d, w) -> removeBlock.run())
                .create();
        host.showDialog(confirm, null);
      } else {
        removeBlock.run();
      }
    });
    header.addView(rmBtn, new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));

    card.addView(header);
    View headerLine = new View(ctx);
    headerLine.setBackgroundColor(Ui.LINE);
    card.addView(headerLine, new LinearLayout.LayoutParams(-1, ui.dp(1)));

    Runnable syncWordPills = null;
    if ("words".equals(df.kind)) {
      LinearLayout cap = (LinearLayout) header.getChildAt(2);
      TextView b12 = (TextView) cap.getChildAt(0);
      TextView b24 = (TextView) cap.getChildAt(1);
      syncWordPills = () -> {
        boolean is12 = df.wordCount == 12;
        b12.setTextColor(is12 ? Ui.INK : Ui.MUTED);
        b12.setTypeface(null, is12 ? Typeface.BOLD : Typeface.NORMAL);
        b12.setBackground(is12 ? ui.flatBackground(Ui.PAPER, 999) : null);
        b24.setTextColor(!is12 ? Ui.INK : Ui.MUTED);
        b24.setTypeface(null, !is12 ? Typeface.BOLD : Typeface.NORMAL);
        b24.setBackground(!is12 ? ui.flatBackground(Ui.PAPER, 999) : null);
      };
    }
    populateFieldBody(bodyContainer, df, focusFirst, syncWordPills);
    card.addView(bodyContainer);
    return card;
  }

  private void promptRenameField(DraftField df, TextView titleTv) {
    Context ctx = host.context();
    EditText et = new EditText(ctx);
    et.setText(df.label);
    et.setSingleLine(true);
    et.setTextSize(15);
    et.setTextColor(Ui.INK);
    et.setSelection(et.getText().length());
    LinearLayout wrap = ui.column();
    wrap.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
    wrap.addView(et);
    Dialog dialog =
        new AlertDialog.Builder(ctx)
            .setTitle("重命名分组")
            .setView(wrap)
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "确定",
                (d, w) -> {
                  String next = et.getText().toString().trim();
                  if (!next.isEmpty() && !next.equals(df.label)) {
                    df.label = next;
                    if (draft != null) draft.dirty = true;
                    titleTv.setText(next);
                  }
                })
            .create();
    host.showDialog(dialog, null);
  }

  private void populateFieldBody(
      LinearLayout bodyContainer,
      DraftField df,
      boolean focusFirst,
      Runnable syncWordPills) {
    clearSubtreeViews(bodyContainer);
    bodyContainer.removeAllViews();
    Context ctx = host.context();

    if ("words".equals(df.kind)) {
      LinearLayout gridWrap = ui.column();
      gridWrap.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(6));
      List<EditText> slotInputs = new ArrayList<>();
      for (int start = 0; start < df.wordCount; start += 3) {
        LinearLayout row = new LinearLayout(ctx);
        for (int c = 0; c < 3; c++) {
          int idx = start + c;
          if (idx >= df.wordCount) {
            row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
            continue;
          }
          LinearLayout cell = new LinearLayout(ctx);
          cell.setGravity(Gravity.CENTER_VERTICAL);
          cell.setMinimumHeight(ui.dp(38));
          cell.setPadding(ui.dp(8), ui.dp(5), ui.dp(8), ui.dp(5));
          cell.setBackground(cardDrawable(0xfff7f4ee, Ui.LINE, 8));

          TextView num = ui.text(String.valueOf(idx + 1), 10, Ui.MUTED);
          num.setTypeface(Typeface.MONOSPACE);
          cell.addView(num, new LinearLayout.LayoutParams(ui.dp(17), -2));

          EditText slot = bareInput("", 12);
          slot.setTypeface(Typeface.MONOSPACE);
          slot.setImeOptions(
              idx + 1 < df.wordCount
                  ? android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                  : android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
          slot.setText(df.words.get(idx));
          slotInputs.add(slot);
          final int wordIndex = idx;
          slot.setOnEditorActionListener(
              (v, actionId, event) -> {
                if (wordIndex + 1 < slotInputs.size()) {
                  focusAndShowKeyboard(slotInputs.get(wordIndex + 1));
                  return true;
                }
                return false;
              });
          slot.addTextChangedListener(
              new TextWatcher() {
                boolean internal;

                public void beforeTextChanged(CharSequence s, int st, int cnt, int a) {}

                public void onTextChanged(CharSequence s, int st, int b, int cnt) {}

                public void afterTextChanged(Editable e) {
                  if (clearingViews || internal) return;
                  if (draft != null) draft.dirty = true;
                  String raw = e.toString();
                  String[] parts = raw.trim().split("\\s+");
                  if (parts.length > 1) {
                    boolean expanded = parts.length > 12 && df.wordCount < 24;
                    if (expanded) df.setWordCount(24);
                    for (int j = 0; j < parts.length && wordIndex + j < df.wordCount; j++)
                      df.words.set(wordIndex + j, parts[j]);
                    if (expanded) {
                      if (syncWordPills != null) syncWordPills.run();
                      populateFieldBody(bodyContainer, df, false, syncWordPills);
                    } else {
                      internal = true;
                      clearingViews = true;
                      try {
                        for (int j = 0; j < parts.length && wordIndex + j < slotInputs.size(); j++)
                          slotInputs.get(wordIndex + j).setText(parts[j]);
                      } finally {
                        clearingViews = false;
                        internal = false;
                      }
                      int nextIdx = Math.min(wordIndex + parts.length, slotInputs.size() - 1);
                      focusAndShowKeyboard(slotInputs.get(nextIdx));
                    }
                    return;
                  }
                  if (raw.endsWith(" ") && !raw.trim().isEmpty()) {
                    String clean = raw.trim();
                    df.words.set(wordIndex, clean);
                    internal = true;
                    e.replace(0, e.length(), clean);
                    internal = false;
                    if (wordIndex + 1 < slotInputs.size()) slotInputs.get(wordIndex + 1).requestFocus();
                    return;
                  }
                  df.words.set(wordIndex, raw.trim());
                }
              });
          cell.addView(slot, new LinearLayout.LayoutParams(0, -2, 1));
          cell.setOnClickListener(v -> focusAndShowKeyboard(slot));
          LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
          if (c < 2) cp.setMarginEnd(ui.dp(6));
          row.addView(cell, cp);
        }
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = ui.dp(6);
        gridWrap.addView(row, rp);
      }
      bodyContainer.addView(gridWrap);
      if (focusFirst && !slotInputs.isEmpty()) focusAndShowKeyboard(slotInputs.get(0));
      return;
    }

    if ("checklist".equals(df.kind)) {
      LinearLayout wrap = ui.column();
      wrap.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));

      LinearLayout inputRow = new LinearLayout(ctx);
      inputRow.setGravity(Gravity.CENTER_VERTICAL);
      inputRow.setMinimumHeight(ui.dp(44));
      inputRow.setPadding(ui.dp(12), ui.dp(4), ui.dp(6), ui.dp(4));
      inputRow.setBackground(ui.flatBackground(0xfff7f4ee, 10));

      EditText codeInput = bareInput("输入或粘贴恢复码", 14);
      codeInput.setTypeface(Typeface.MONOSPACE);
      codeInput.setText(df.pendingCode);
      codeInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);

      LinearLayout chipsBox = ui.column();

      Runnable commitCode = () -> {
        String val = df.pendingCode.trim();
        if (val.isEmpty()) return;
        for (String part : val.split("[\\r\\n,;\\s]+")) {
          String t = part.trim();
          if (!t.isEmpty()) df.codes.add(t);
        }
        df.pendingCode = "";
        if (draft != null) draft.dirty = true;
        clearingViews = true;
        try {
          codeInput.setText("");
        } finally {
          clearingViews = false;
        }
        rebuildChecklistChips(chipsBox, df);
        focusAndShowKeyboard(codeInput);
      };

      codeInput.addTextChangedListener(
          new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

            public void onTextChanged(CharSequence s, int st, int b, int c) {}

            public void afterTextChanged(Editable e) {
              if (clearingViews) return;
              if (draft != null) draft.dirty = true;
              String raw = e.toString();
              if (raw.indexOf('\n') >= 0) {
                for (String line : raw.split("[\\r\\n,;\\s]+")) {
                  String t = line.trim();
                  if (!t.isEmpty()) df.codes.add(t);
                }
                df.pendingCode = "";
                clearingViews = true;
                try {
                  e.clear();
                } finally {
                  clearingViews = false;
                }
                rebuildChecklistChips(chipsBox, df);
              } else {
                df.pendingCode = raw;
              }
            }
          });
      codeInput.setOnEditorActionListener((v, actionId, event) -> {
        commitCode.run();
        return true;
      });
      inputRow.addView(codeInput, new LinearLayout.LayoutParams(0, -2, 1));
      TextView addBtn = chipButton("添加", Ui.BLUE, 0x1a9b5a43);
      addBtn.setOnClickListener(v -> commitCode.run());
      inputRow.addView(addBtn);
      wrap.addView(inputRow);
      wrap.addView(chipsBox);
      rebuildChecklistChips(chipsBox, df);
      bodyContainer.addView(wrap);
      if (focusFirst) focusAndShowKeyboard(codeInput);
      return;
    }

    if ("kv".equals(df.kind)) {
      List<EditText> valueInputs = new ArrayList<>();
      EditText firstKeyInput = null;
      for (int ri = 0; ri < df.rows.size(); ri++) {
        DraftKv r = df.rows.get(ri);
        if (ri > 0) {
          View sep = new View(ctx);
          sep.setBackgroundColor(Ui.LINE);
          LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, ui.dp(1));
          sp.setMarginStart(ui.dp(14));
          sp.setMarginEnd(ui.dp(14));
          bodyContainer.addView(sep, sp);
        }

        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(ui.dp(46));
        row.setPadding(ui.dp(14), ui.dp(4), ui.dp(8), ui.dp(4));

        EditText vEt = bareInput(r.hint.isEmpty() ? "输入内容" : r.hint, 14);
        vEt.setInputType(kvInputType(r.key));
        applyMaskToInput(vEt, r.mask);
        vEt.setText(r.value);
        valueInputs.add(vEt);

        if (r.customKey) {
          EditText kEt = bareInput("字段名", 13);
          kEt.setTypeface(null, Typeface.BOLD);
          kEt.setTextColor(Ui.MUTED);
          kEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
          kEt.setText(r.key);
          kEt.addTextChangedListener(
              textWatcher(
                  s -> {
                    r.key = s;
                    if (draft != null) draft.dirty = true;
                  }));
          kEt.setOnEditorActionListener((v, a, ev) -> {
            focusAndShowKeyboard(vEt);
            return true;
          });
          row.addView(kEt, new LinearLayout.LayoutParams(ui.dp(62), -2));
          if (ri == df.rows.size() - 1) firstKeyInput = kEt;
        } else {
          TextView kTv = ui.text(r.key, 13, Ui.MUTED);
          kTv.setTypeface(null, Typeface.BOLD);
          row.addView(kTv, new LinearLayout.LayoutParams(ui.dp(62), -2));
        }

        final int rowIdx = ri;
        vEt.addTextChangedListener(
            textWatcher(
                s -> {
                  r.value = s;
                  if (draft != null) draft.dirty = true;
                }));
        row.addView(vEt, new LinearLayout.LayoutParams(0, -2, 1));
        if (!r.customKey) row.setOnClickListener(v -> focusAndShowKeyboard(vEt));

        ImageButton eye = new ImageButton(ctx);
        int eyeSize = ui.dp(32), eyePad = ui.dp(7);
        eye.setLayoutParams(new LinearLayout.LayoutParams(eyeSize, eyeSize));
        eye.setPadding(eyePad, eyePad, eyePad, eyePad);
        eye.setScaleType(ImageView.ScaleType.FIT_CENTER);
        eye.setBackground(new ColorDrawable(Color.TRANSPARENT));
        Runnable syncEye = () -> {
          eye.setImageDrawable(SecretIcons.get(r.mask ? "eye_off" : "eye", r.mask ? Ui.BLUE : Ui.MUTED));
          eye.setContentDescription(r.mask ? "隐藏内容" : "显示内容");
        };
        syncEye.run();
        eye.setOnClickListener(v -> {
          r.mask = !r.mask;
          if (draft != null) draft.dirty = true;
          applyMaskToInput(vEt, r.mask);
          syncEye.run();
        });
        row.addView(eye);

        if (df.rows.size() > 1) {
          TextView rm = ui.text("×", 15, Ui.MUTED);
          rm.setGravity(Gravity.CENTER);
          rm.setOnClickListener(v -> {
            df.rows.remove(rowIdx);
            if (draft != null) draft.dirty = true;
            populateFieldBody(bodyContainer, df, false, syncWordPills);
          });
          row.addView(rm, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(32)));
        }
        bodyContainer.addView(row);
      }

      for (int i = 0; i < valueInputs.size(); i++) {
        final int idx = i;
        EditText cur = valueInputs.get(i);
        cur.setImeOptions(
            i + 1 < valueInputs.size()
                ? android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
                : android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        if (i + 1 < valueInputs.size()) {
          cur.setOnEditorActionListener((v, a, ev) -> {
            focusAndShowKeyboard(valueInputs.get(idx + 1));
            return true;
          });
        }
      }

      View footSep = new View(ctx);
      footSep.setBackgroundColor(Ui.LINE);
      LinearLayout.LayoutParams fsp = new LinearLayout.LayoutParams(-1, ui.dp(1));
      fsp.setMarginStart(ui.dp(14));
      fsp.setMarginEnd(ui.dp(14));
      bodyContainer.addView(footSep, fsp);

      TextView addRow = ui.text("＋ 添加自定义字段", 13, Ui.BLUE);
      addRow.setTypeface(null, Typeface.BOLD);
      addRow.setGravity(Gravity.CENTER_VERTICAL);
      addRow.setMinHeight(ui.dp(42));
      addRow.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
      addRow.setFocusable(true);
      addRow.setOnClickListener(v -> {
        df.rows.add(new DraftKv("", "", true, "输入内容", true));
        if (draft != null) draft.dirty = true;
        populateFieldBody(bodyContainer, df, true, syncWordPills);
      });
      bodyContainer.addView(addRow, new LinearLayout.LayoutParams(-1, -2));

      if (focusFirst) {
        if (firstKeyInput != null && firstKeyInput.getText().length() == 0) {
          focusAndShowKeyboard(firstKeyInput);
        } else if (valueInputs.size() > 2
            && !valueInputs.get(0).getText().toString().trim().isEmpty()
            && valueInputs.get(2).getText().toString().trim().isEmpty()) {
          focusAndShowKeyboard(valueInputs.get(2));
        } else if (!valueInputs.isEmpty()) {
          focusAndShowKeyboard(valueInputs.get(0));
        }
      }
      return;
    }

    // "secret" or "block": clean borderless multiline inside the grouped card
    EditText box =
        bareInput(
            "block".equals(df.kind)
                ? "-----BEGIN PRIVATE KEY-----"
                : "输入内容",
            "block".equals(df.kind) ? 13 : 14);
    box.setSingleLine(false);
    box.setMinLines("block".equals(df.kind) ? 6 : 4);
    box.setGravity(Gravity.TOP | Gravity.START);
    if ("block".equals(df.kind)) box.setTypeface(Typeface.MONOSPACE);
    box.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(14));
    box.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    box.setText(df.text);
    box.addTextChangedListener(
        textWatcher(
            s -> {
              df.text = s;
              if (draft != null) draft.dirty = true;
            }));
    bodyContainer.addView(box, new LinearLayout.LayoutParams(-1, -2));
    if (focusFirst) focusAndShowKeyboard(box);
  }

  private void rebuildChecklistChips(LinearLayout chipsBox, DraftField df) {
    clearSubtreeViews(chipsBox);
    chipsBox.removeAllViews();
    if (df.codes.isEmpty()) return;
    Context ctx = host.context();
    ui.space(chipsBox, 10);
    for (int start = 0; start < df.codes.size(); start += 2) {
      LinearLayout row = new LinearLayout(ctx);
      for (int c = 0; c < 2; c++) {
        int idx = start + c;
        if (idx >= df.codes.size()) {
          row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
          continue;
        }
        LinearLayout chip = new LinearLayout(ctx);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(ui.dp(10), ui.dp(7), ui.dp(8), ui.dp(7));
        chip.setBackground(cardDrawable(0xfff7f4ee, Ui.LINE, 8));
        TextView tv = ui.text(df.codes.get(idx), 12, Ui.INK);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        sensitiveTexts.add(tv);
        chip.addView(tv, new LinearLayout.LayoutParams(0, -2, 1));
        TextView rm = ui.text("×", 14, Ui.MUTED);
        rm.setPadding(ui.dp(6), 0, ui.dp(2), 0);
        rm.setOnClickListener(v -> {
          df.codes.remove(idx);
          if (draft != null) draft.dirty = true;
          rebuildChecklistChips(chipsBox, df);
        });
        chip.addView(rm);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -2, 1);
        if (c == 0) cp.setMarginEnd(ui.dp(6));
        row.addView(chip, cp);
      }
      LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
      if (start + 2 < df.codes.size()) rp.bottomMargin = ui.dp(6);
      chipsBox.addView(row, rp);
    }
  }

  private static int kvInputType(String key) {
    if ("安全码".equals(key) || "PIN".equals(key)) return InputType.TYPE_CLASS_NUMBER;
    if ("手机".equals(key) || "有效期".equals(key)) return InputType.TYPE_CLASS_PHONE;
    if ("密码".equals(key)) {
      return InputType.TYPE_CLASS_TEXT
          | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
          | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    }
    return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
  }

  private void focusAndShowKeyboard(EditText et) {
    et.requestFocus();
    et.post(
        () -> {
          android.view.inputmethod.InputMethodManager imm =
              (android.view.inputmethod.InputMethodManager)
                  host.context().getSystemService(Context.INPUT_METHOD_SERVICE);
          if (imm != null)
            imm.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
  }

  private GradientDrawable topRoundedDrawable(int fill, int radiusDp) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    float r = ui.dp(radiusDp);
    d.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    return d;
  }

  private void saveDraft(SecretEntry replacing) {
    if (draft == null) return;
    if (draft.title.trim().isEmpty()) {
      if (activeTitleInput != null) focusAndShowKeyboard(activeTitleInput);
      host.status("请先填写名称");
      return;
    }
    List<SecretEntry.Field> built = new ArrayList<>();
    try {
      for (DraftField df : draft.fields) {
        if ("secret".equals(df.kind) || "block".equals(df.kind)) {
          char[] chars = df.text.trim().toCharArray();
          try {
            if (chars.length > 0)
              built.add(
                  "block".equals(df.kind)
                      ? SecretEntry.Field.block(df.label, chars)
                      : SecretEntry.Field.secret(df.label, chars));
          } finally {
            Arrays.fill(chars, '\0');
          }
        } else if ("checklist".equals(df.kind)) {
          List<SecretEntry.CheckItem> parsed = new ArrayList<>();
          try {
            for (String code : df.codes) {
              char[] chars = code.trim().toCharArray();
              try {
                if (chars.length > 0)
                  parsed.add(
                      new SecretEntry.CheckItem(
                          chars, Boolean.TRUE.equals(df.preservedUsed.get(code.trim()))));
              } finally {
                Arrays.fill(chars, '\0');
              }
            }
            if (!df.pendingCode.trim().isEmpty()) {
              for (String part : df.pendingCode.trim().split("[\\r\\n,;\\s]+")) {
                String t = part.trim();
                if (t.isEmpty()) continue;
                char[] chars = t.toCharArray();
                try {
                  parsed.add(
                      new SecretEntry.CheckItem(
                          chars, Boolean.TRUE.equals(df.preservedUsed.get(t))));
                } finally {
                  Arrays.fill(chars, '\0');
                }
              }
            }
            if (!parsed.isEmpty()) built.add(SecretEntry.Field.checklist(df.label, parsed));
          } finally {
            for (SecretEntry.CheckItem item : parsed) item.destroy();
          }
        } else if ("words".equals(df.kind)) {
          List<char[]> parsed = new ArrayList<>();
          try {
            for (String w : df.words) {
              String t = w.trim();
              if (!t.isEmpty()) parsed.add(t.toCharArray());
            }
            if (!parsed.isEmpty()) built.add(SecretEntry.Field.words(df.label, parsed));
          } finally {
            for (char[] w : parsed) Arrays.fill(w, '\0');
          }
        } else if ("kv".equals(df.kind)) {
          List<SecretEntry.KvRow> parsed = new ArrayList<>();
          try {
            for (DraftKv r : df.rows) {
              if (r.value.trim().isEmpty()) continue;
              char[] chars = r.value.trim().toCharArray();
              try {
                parsed.add(
                    new SecretEntry.KvRow(
                        r.key.trim().isEmpty() ? "字段" : r.key, chars, r.mask));
              } finally {
                Arrays.fill(chars, '\0');
              }
            }
            if (!parsed.isEmpty()) built.add(SecretEntry.Field.kv(df.label, parsed));
          } finally {
            for (SecretEntry.KvRow r : parsed) r.destroy();
          }
        }
      }
      if (built.isEmpty()) throw new IllegalArgumentException("请添加内容");
      String resolvedIcon =
          !draft.fields.isEmpty()
              ? draft.fields.get(0).presetId
              : (draft.icon == null || draft.icon.isEmpty() ? "secret" : draft.icon);
      SecretEntry result =
          replacing == null
              ? SecretEntry.create(resolvedIcon, draft.title, draft.note, built)
              : replacing.updated(draft.title, draft.note, built);
      if (host.saveEntry(replacing, result)) {
        draft = null;
        editing = false;
        activeId = result.id;
        mode = "detail";
        host.redrawHeader();
      } else {
        result.destroy();
      }
    } catch (Exception e) {
      host.status(e.getMessage() == null ? "请检查输入内容" : e.getMessage());
    } finally {
      for (SecretEntry.Field f : built) f.destroy();
    }
  }

  private static void applyMaskToInput(EditText et, boolean mask) {
    int start = et.getSelectionStart();
    int end = et.getSelectionEnd();
    et.setTransformationMethod(
        mask ? android.text.method.PasswordTransformationMethod.getInstance() : null);
    if (start >= 0 && end >= 0) {
      int len = et.length();
      et.setSelection(Math.min(start, len), Math.min(end, len));
    }
  }

  static String formatCardNum(String raw, boolean masked) {
    return CardBrand.formatPan(raw, masked);
  }

  private static SecretEntry findEntry(List<SecretEntry> list, String id) {
    if (id == null) return null;
    for (SecretEntry e : list) if (e.id.equals(id)) return e;
    return null;
  }

  private static Preset findPreset(String id) {
    for (Preset p : PRESETS) if (p.id.equals(id)) return p;
    return null;
  }

  private LinearLayout iconBadge(String iconId, int sizeDp, int bgColor, int fgColor) {
    Context ctx = host.context();
    LinearLayout box = new LinearLayout(ctx);
    box.setGravity(Gravity.CENTER);
    box.setBackground(ui.flatBackground(bgColor, 9));
    ImageView iv = new ImageView(ctx);
    iv.setImageDrawable(SecretIcons.get(iconId, fgColor));
    iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    box.addView(iv, new LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)));
    box.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp)));
    return box;
  }

  private ImageButton smallSecretIcon(
      String iconId, String desc, int color, int bgColor, Runnable action) {
    return smallIconDrawable(SecretIcons.get(iconId, color), desc, bgColor, action);
  }

  private ImageButton smallUiIcon(String iconId, String desc, int color, Runnable action) {
    return smallIconDrawable(Ui.icon(iconId, color), desc, 0, action);
  }

  private ImageButton smallIconDrawable(
      android.graphics.drawable.Drawable drawable, String desc, int bgColor, Runnable action) {
    ImageButton btn = new ImageButton(host.context());
    int size = ui.dp(30), pad = ui.dp(7);
    btn.setLayoutParams(new LinearLayout.LayoutParams(size, size));
    btn.setPadding(pad, pad, pad, pad);
    btn.setScaleType(ImageView.ScaleType.FIT_CENTER);
    btn.setImageDrawable(drawable);
    btn.setContentDescription(desc);
    btn.setBackground(bgColor != 0 ? ui.flatBackground(bgColor, 8) : new ColorDrawable(Color.TRANSPARENT));
    btn.setOnClickListener(v -> action.run());
    return btn;
  }

  private TextView chipButton(String text, int fg, int bg) {
    TextView tv = ui.text(text, 12, fg);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
    if (bg != 0) tv.setBackground(ui.flatBackground(bg, 999));
    tv.setFocusable(true);
    return tv;
  }

  private EditText hairlineInput(String hint, boolean multiline, int sizeSp) {
    EditText et = bareInput(hint, sizeSp);
    et.setSingleLine(!multiline);
    et.setPadding(0, ui.dp(9), 0, ui.dp(9));
    return et;
  }

  private EditText bareInput(String hint, int sizeSp) {
    EditText et = new EditText(host.context());
    et.setHint(hint);
    et.setHintTextColor(Ui.MUTED);
    et.setTextColor(Ui.INK);
    et.setTextSize(sizeSp);
    et.setSingleLine(true);
    et.setBackground(null);
    et.setSaveEnabled(false);
    et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    if (Build.VERSION.SDK_INT >= 26)
      et.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    activeInputs.add(et);
    return et;
  }

  private EditText multilineBox(String hint, int minLines) {
    EditText et = bareInput(hint, 13);
    et.setSingleLine(false);
    et.setMinLines(minLines);
    et.setGravity(Gravity.TOP | Gravity.START);
    et.setTypeface(Typeface.MONOSPACE);
    et.setPadding(ui.dp(11), ui.dp(10), ui.dp(11), ui.dp(10));
    et.setBackground(cardDrawable(0xfff7f4ee, Ui.LINE, 10));
    et.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    return et;
  }

  private GradientDrawable cardDrawable(int fill, int stroke, int radiusDp) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(ui.dp(radiusDp));
    d.setStroke(Math.max(1, ui.dp(1)), stroke);
    return d;
  }

  private View horizSpace(int dpWidth) {
    View v = new View(host.context());
    v.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(dpWidth), 1));
    return v;
  }

  private TextWatcher textWatcher(java.util.function.Consumer<String> fn) {
    return new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

      public void onTextChanged(CharSequence s, int st, int b, int c) {}

      public void afterTextChanged(Editable e) {
        if (clearingViews) return;
        fn.accept(e.toString());
      }
    };
  }
}
