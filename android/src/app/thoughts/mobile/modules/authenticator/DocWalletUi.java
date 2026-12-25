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
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Ui;
import java.util.*;
import java.util.function.Consumer;

/** Detail view, editor form, MRZ parser dialog, and interactive scan cropper for identity documents. */
final class DocWalletUi {

  static final class ExtraDraft {
    String key, value;
    boolean mask;

    ExtraDraft(String key, String value, boolean mask) {
      this.key = key;
      this.value = value;
      this.mask = mask;
    }
  }

  static final class DocDraft {
    String targetId;
    String kind = IdDocument.KIND_ID_CARD;
    String title = "居民身份证";
    String autoTitle = "居民身份证";
    String holder = "";
    String holderEn = "";
    String number = "";
    String issued = "";
    String expiry = "";
    String authority = "";
    String birthDate = "";
    String note = "";
    boolean dirty, numberMasked = false;
    final List<ExtraDraft> extras = new ArrayList<>();
    final List<IdDocument.ScanAttachment> scans = new ArrayList<>();

    static DocDraft empty() {
      return new DocDraft();
    }

    static DocDraft fromDocument(IdDocument doc) {
      DocDraft d = new DocDraft();
      d.targetId = doc.id;
      d.kind = doc.kind;
      d.title = doc.title;
      d.autoTitle = "";
      d.holder = doc.holder;
      d.holderEn = doc.holderEn;
      d.number = doc.number();
      d.issued = doc.issued;
      d.expiry = doc.expiry;
      d.authority = doc.authority;
      d.birthDate = doc.birthDate;
      d.note = doc.note;
      for (SecretEntry.KvRow r : doc.extras) d.extras.add(new ExtraDraft(r.key, r.text(), r.mask));
      for (IdDocument.ScanAttachment s : doc.scans) d.scans.add(s.copy());
      return d;
    }

    void destroy() {
      number = "";
      for (IdDocument.ScanAttachment s : scans) s.destroy();
      scans.clear();
    }
  }

  private final CardsUi.Host host;
  private final Ui ui;
  private final Set<String> revealedDocs;
  private final List<EditText> activeInputs;
  private final List<TextView> sensitiveTexts;
  private final Map<String, Bitmap> thumbCache = new HashMap<>();

  DocDraft draft;
  private boolean clearingViews;
  private View activeCardFace;
  private EditText activeTitleInput, activeNumberInput, activeHolderInput, activeHolderEnInput, activeBirthInput, activeIssuedInput, activeExpiryInput, activeAuthorityInput;
  private LinearLayout activeKindPills, activeScanGrid, activeMrzRow, activeExtrasCard;
  private TextView activeAddExtraBtn;

  DocWalletUi(
      CardsUi.Host host,
      Ui ui,
      Set<String> revealedDocs,
      List<EditText> activeInputs,
      List<TextView> sensitiveTexts) {
    this.host = host;
    this.ui = ui;
    this.revealedDocs = revealedDocs;
    this.activeInputs = activeInputs;
    this.sensitiveTexts = sensitiveTexts;
  }

  void clearDraft() {
    if (draft != null) draft.destroy();
    draft = null;
    clearThumbCache();
  }

  void clearViews() {
    clearingViews = true;
    try {
      activeCardFace = null;
      activeTitleInput = null;
      activeNumberInput = null;
      activeHolderInput = null;
      activeHolderEnInput = null;
      activeBirthInput = null;
      activeIssuedInput = null;
      activeExpiryInput = null;
      activeAuthorityInput = null;
      activeKindPills = null;
      activeScanGrid = null;
      activeMrzRow = null;
      activeExtrasCard = null;
      activeAddExtraBtn = null;
    } finally {
      clearingViews = false;
    }
  }

  void clearThumbCache() {
    for (Bitmap b : thumbCache.values()) {
      if (b != null && !b.isRecycled()) b.recycle();
    }
    thumbCache.clear();
  }

  LinearLayout walletDocView(
      IdDocument doc,
      boolean dual,
      boolean listEditing,
      List<View> eyes,
      List<View> menus,
      Runnable onOpenDetail,
      Runnable onOpenEditMenu) {
    Context ctx = host.context();
    boolean rev = revealedDocs.contains(doc.id);

    LinearLayout card =
        DocCardVisual.createCardFace(ctx, ui, doc, !rev, true, dual);
    DocCardVisual.Holder h = (DocCardVisual.Holder) card.getTag();
    eyes.add(h.eyeBtn);
    menus.add(h.menuBtn);
    sensitiveTexts.add(h.number);
    sensitiveTexts.add(h.holder);

    Runnable syncReveal =
        () -> {
          boolean nowRev = revealedDocs.contains(doc.id);
          DocCardVisual.updateCardFace(
              card,
              ui,
              doc.kind,
              doc.title,
              doc.number(),
              doc.holder,
              doc.holderEn,
              doc.expiry,
              doc.scans.size(),
              !nowRev,
              doc.expiryBadge(System.currentTimeMillis()),
              dual);
          h.eyeBtn.setImageDrawable(SecretIcons.get(nowRev ? "eye" : "eye_off", 0xd8ffffff));
          h.eyeBtn.setContentDescription((nowRev ? "隐藏 " : "显示 ") + doc.title);
        };
    syncReveal.run();

    h.eyeBtn.setOnClickListener(
        v -> {
          if (revealedDocs.contains(doc.id)) revealedDocs.remove(doc.id);
          else revealedDocs.add(doc.id);
          syncReveal.run();
        });
    h.menuBtn.setContentDescription("管理 " + doc.title);
    h.menuBtn.setOnClickListener(v -> onOpenEditMenu.run());

    h.number.setFocusable(true);
    h.number.setContentDescription(doc.title + " 证件号，点按复制");
    h.number.setOnClickListener(
        v -> {
          if (listEditing) onOpenEditMenu.run();
          else host.copySensitive("证件号", doc.cleanNumber());
        });
    h.number.setOnLongClickListener(v -> card.performLongClick());

    card.setClickable(true);
    card.setFocusable(true);
    card.setOnClickListener(
        v -> {
          if (listEditing) onOpenEditMenu.run();
          else onOpenDetail.run();
        });
    card.setContentDescription(doc.title + " 证件，点按查看原件，长按调整顺序");
    return card;
  }

  void renderDetail(
      LinearLayout container,
      IdDocument doc,
      Runnable onEdit,
      Runnable onDelete) {
    clearViews();
    if (doc == null) return;
    Context ctx = host.context();
    boolean rev = revealedDocs.contains(doc.id);

    LinearLayout face = DocCardVisual.createCardFace(ctx, ui, doc, !rev, true, false);
    DocCardVisual.Holder h = (DocCardVisual.Holder) face.getTag();
    h.menuBtn.setVisibility(View.GONE);
    sensitiveTexts.add(h.number);
    sensitiveTexts.add(h.holder);

    Runnable syncFace =
        () -> {
          boolean nowRev = revealedDocs.contains(doc.id);
          DocCardVisual.updateCardFace(
              face,
              ui,
              doc.kind,
              doc.title,
              doc.number(),
              doc.holder,
              doc.holderEn,
              doc.expiry,
              doc.scans.size(),
              !nowRev,
              doc.expiryBadge(System.currentTimeMillis()),
              false);
          h.eyeBtn.setImageDrawable(SecretIcons.get(nowRev ? "eye" : "eye_off", 0xd8ffffff));
        };
    syncFace.run();
    h.eyeBtn.setOnClickListener(
        v -> {
          if (revealedDocs.contains(doc.id)) revealedDocs.remove(doc.id);
          else revealedDocs.add(doc.id);
          host.renderBody();
        });
    h.number.setOnClickListener(v -> host.copySensitive("证件号", doc.cleanNumber()));
    container.addView(face);
    ui.space(container, 14);

    // Structured copyable info card
    LinearLayout infoCard = ui.column();
    infoCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    List<Runnable> rowBuilders = new ArrayList<>();
    addCopyField(rowBuilders, infoCard, "证件号码", doc.cleanNumber(), rev ? doc.formattedNumber(false) : doc.formattedNumber(true), true);
    if (!doc.holder.isEmpty()) addCopyField(rowBuilders, infoCard, "姓名", doc.holder, rev ? doc.holder : IdDocument.maskHolder(doc.holder, true), true);
    if (!doc.holderEn.isEmpty()) addCopyField(rowBuilders, infoCard, "英文/拼音", doc.holderEn, doc.holderEn, false);
    if (!doc.birthDate.isEmpty()) addCopyField(rowBuilders, infoCard, "出生日期", doc.birthDate, doc.birthDate, false);
    if (!doc.issued.isEmpty()) addCopyField(rowBuilders, infoCard, "签发日期", doc.issued, doc.issued, false);
    if (!doc.expiry.isEmpty()) addCopyField(rowBuilders, infoCard, "有效期", doc.expiry, doc.expiry, false);
    if (!doc.authority.isEmpty()) addCopyField(rowBuilders, infoCard, "签发地/机关", doc.authority, doc.authority, false);
    if (!doc.note.isEmpty()) addCopyField(rowBuilders, infoCard, "备注", doc.note, doc.note, false);
    for (SecretEntry.KvRow row : doc.extras) {
      String rawVal = row.text();
      String shown = !row.mask || rev ? rawVal : "••••";
      addCopyField(rowBuilders, infoCard, row.key, rawVal, shown, row.mask);
    }
    container.addView(infoCard);
    ui.space(container, 16);

    // Encrypted original scans gallery
    LinearLayout scanHead = new LinearLayout(ctx);
    scanHead.setGravity(Gravity.CENTER_VERTICAL);
    TextView scanTitle = ui.text("原件扫描件", 14, Ui.INK);
    scanTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    scanHead.addView(scanTitle, new LinearLayout.LayoutParams(0, -2, 1));
    TextView addScanChip = chipButton("+ 补充原件", Ui.BLUE, 0x169b5a43);
    addScanChip.setOnClickListener(v -> onEdit.run());
    scanHead.addView(addScanChip);
    container.addView(scanHead);
    ui.space(container, 10);

    if (doc.scans.isEmpty()) {
      LinearLayout emptyScans = ui.column();
      emptyScans.setGravity(Gravity.CENTER);
      emptyScans.setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(20));
      emptyScans.setBackground(cardDrawable(0xfff5f3ee, Ui.LINE, 14));
      emptyScans.addView(ui.text("暂无原件扫描，编辑证件可拍照或导入正反面", 13, Ui.MUTED));
      emptyScans.setOnClickListener(v -> onEdit.run());
      container.addView(emptyScans);
    } else {
      for (IdDocument.ScanAttachment scan : doc.scans) {
        container.addView(buildDetailScanRow(doc, scan));
        ui.space(container, 10);
      }
    }

    ui.space(container, 8);
    Button del = ui.button("验证后删除此证件", onDelete, false);
    del.setTextColor(Ui.ALERT);
    container.addView(del);
  }

  private void addCopyField(
      List<Runnable> trackers,
      LinearLayout card,
      String label,
      String rawValue,
      String displayValue,
      boolean mono) {
    if (!trackers.isEmpty()) addDivider(card);
    trackers.add(() -> {});
    Context ctx = host.context();
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(ui.dp(46));
    row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
    row.setClickable(true);
    row.setFocusable(true);
    row.setBackground(
        new RippleDrawable(ColorStateList.valueOf(0x14000000), null, null));

    TextView k = ui.text(label, 13, Ui.MUTED);
    row.addView(k, new LinearLayout.LayoutParams(ui.dp(88), -2));

    TextView v = ui.text(displayValue, 14, Ui.INK);
    if (mono) v.setTypeface(Typeface.MONOSPACE);
    v.setGravity(Gravity.END);
    sensitiveTexts.add(v);
    row.addView(v, new LinearLayout.LayoutParams(0, -2, 1));

    row.setOnClickListener(view -> host.copySensitive(label, rawValue));
    card.addView(row);
  }

  private LinearLayout buildDetailScanRow(IdDocument doc, IdDocument.ScanAttachment scan) {
    Context ctx = host.context();
    LinearLayout card = ui.column();
    card.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));

    FrameLayout previewBox = new FrameLayout(ctx);
    previewBox.setBackground(ui.flatBackground(0xffece9e2, 10));
    int previewH = ui.dp(168);
    ImageView img = new ImageView(ctx);
    img.setScaleType(ImageView.ScaleType.FIT_CENTER);
    img.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    previewBox.addView(img, new FrameLayout.LayoutParams(-1, -1));

    TextView statusTv = ui.text("正在解密...", 12, Ui.MUTED);
    statusTv.setGravity(Gravity.CENTER);
    previewBox.addView(statusTv, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

    card.addView(previewBox, new LinearLayout.LayoutParams(-1, previewH));

    Bitmap cached = thumbCache.get(scan.cipherSha256);
    if (cached != null && !cached.isRecycled()) {
      img.setImageBitmap(cached);
      statusTv.setVisibility(View.GONE);
    } else {
      host.loadScanBitmap(
          scan,
          960,
          bmp -> {
            if (bmp != null) {
              thumbCache.put(scan.cipherSha256, bmp);
              img.setImageBitmap(bmp);
              statusTv.setVisibility(View.GONE);
            } else {
              statusTv.setText(
                  host.scanFileExists(scan) ? "无法解密扫描件" : "本机未缓存，联网后点按拉取");
            }
          });
    }

    ui.space(card, 10);
    LinearLayout footer = new LinearLayout(ctx);
    footer.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout meta = ui.column();
    TextView lbl = ui.text(scan.label, 14, Ui.INK);
    lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    meta.addView(lbl);
    meta.addView(
        ui.text(
            scan.width + "×" + scan.height + " · " + Math.max(1, scan.plainBytes / 1024) + " KB",
            11,
            Ui.MUTED));
    footer.addView(meta, new LinearLayout.LayoutParams(0, -2, 1));

    TextView viewBtn = chipButton("全屏查看", Ui.INK, 0xfff2eee6);
    LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
    vp.setMarginEnd(ui.dp(8));
    footer.addView(viewBtn, vp);

    TextView wmBtn = chipButton("水印分享", Ui.BLUE, 0x189b5a43);
    footer.addView(wmBtn);

    Runnable openFullScreen =
        () ->
            host.loadScanBitmap(
                scan,
                1600,
                fullBmp -> {
                  if (fullBmp == null) {
                    host.status("无法加载原件，请检查网络或备份");
                    return;
                  }
                  DocViewerDialog.show(
                      ctx,
                      ui,
                      doc.title + " · " + scan.label,
                      fullBmp,
                      () -> promptWatermarkShare(doc, scan),
                      d -> host.showDialog(d, null));
                });

    previewBox.setOnClickListener(v -> openFullScreen.run());
    viewBtn.setOnClickListener(v -> openFullScreen.run());
    wmBtn.setOnClickListener(v -> promptWatermarkShare(doc, scan));

    card.addView(footer);
    return card;
  }

  private void promptWatermarkShare(IdDocument doc, IdDocument.ScanAttachment scan) {
    Context ctx = host.context();
    LinearLayout box = ui.column();
    box.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(6));

    EditText usageInput = bareInput("例如：仅限办理入职核验使用", 14);
    usageInput.setSingleLine(false);
    usageInput.setMaxLines(2);
    usageInput.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    usageInput.setBackground(cardDrawable(0xfff5f4f1, Ui.LINE, 10));
    usageInput.setText("仅供本次业务核验使用");
    box.addView(usageInput);
    ui.space(box, 10);

    HorizontalScrollView chipsScroll = new HorizontalScrollView(ctx);
    chipsScroll.setHorizontalScrollBarEnabled(false);
    LinearLayout chips = new LinearLayout(ctx);
    String[] presets = {"仅供入职核验", "仅供租房签约", "仅供开户审核", "仅限本人办理"};
    for (String p : presets) {
      TextView c = chipButton(p, Ui.INK, 0xfff2eee6);
      c.setOnClickListener(
          v -> {
            usageInput.setText(p);
            usageInput.setSelection(p.length());
          });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.setMarginEnd(ui.dp(6));
      chips.addView(c, lp);
    }
    chipsScroll.addView(chips);
    box.addView(chipsScroll);

    AlertDialog dialog =
        new AlertDialog.Builder(ctx)
            .setTitle("添加防盗水印并分享")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "生成并分享",
                (d, w) -> {
                  String text = usageInput.getText().toString().trim();
                  host.shareWatermarkedScan(doc, scan, text);
                })
            .create();
    if (dialog.getWindow() != null) {
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(ctx, dialog.getWindow());
    }
    host.showDialog(dialog, null);
  }

  void renderForm(
      LinearLayout container,
      List<IdDocument> documents,
      Runnable onSaved,
      Consumer<IdDocument> onDelete) {
    clearViews();
    if (draft == null) return;
    IdDocument editingDoc = findDoc(documents, draft.targetId);
    Context ctx = host.context();

    // 1. Live Document Card Face Preview
    IdDocument previewDoc = previewFromDraft();
    View face = DocCardVisual.createCardFace(ctx, ui, previewDoc, draft.numberMasked, false, false);
    previewDoc.destroy();
    activeCardFace = face;
    container.addView(face);
    ui.space(container, 12);

    // 2. Document Kind Selector Pills
    HorizontalScrollView kindScroll = new HorizontalScrollView(ctx);
    kindScroll.setHorizontalScrollBarEnabled(false);
    LinearLayout kindPills = new LinearLayout(ctx);
    activeKindPills = kindPills;
    rebuildKindPills();
    kindScroll.addView(kindPills);
    container.addView(kindScroll);
    ui.space(container, 10);

    // 3. Action Pills: MRZ Parse + Camera Scan + Gallery Pick
    LinearLayout actionRow = new LinearLayout(ctx);
    actionRow.setGravity(Gravity.CENTER_VERTICAL);
    activeMrzRow = actionRow;

    TextView camBtn = chipButton("拍照扫描", Ui.BLUE, 0x189b5a43);
    camBtn.setOnClickListener(v -> startAddScan(true));
    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
    cp.setMarginEnd(ui.dp(8));
    actionRow.addView(camBtn, cp);

    TextView pickBtn = chipButton("相册导入", Ui.INK, 0xfff2eee6);
    pickBtn.setOnClickListener(v -> startAddScan(false));
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-2, -2);
    pp.setMarginEnd(ui.dp(8));
    actionRow.addView(pickBtn, pp);

    TextView mrzBtn = chipButton("解析 MRZ", Ui.INK, 0xfff2eee6);
    mrzBtn.setOnClickListener(v -> showMrzDialog());
    actionRow.addView(mrzBtn, new LinearLayout.LayoutParams(-2, -2));

    container.addView(actionRow);
    ui.space(container, 14);

    // 4. Grouped Input Form
    LinearLayout formCard = ui.column();
    formCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));

    EditText titleEt = bareInput("证件名称（如：中国护照、身份证）", 14);
    titleEt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleEt.setText(draft.title);
    activeTitleInput = titleEt;

    EditText numEt = bareInput("证件号码", 15);
    numEt.setTypeface(Typeface.MONOSPACE);
    numEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(64)});
    applyMaskToInput(numEt, draft.numberMasked);
    numEt.setText(draft.number);
    activeNumberInput = numEt;

    EditText holderEt = bareInput("持证人姓名", 14);
    holderEt.setText(draft.holder);
    activeHolderInput = holderEt;

    EditText holderEnEt = bareInput("英文 / 拼音（如 ZHANG SAN）", 14);
    holderEnEt.setText(draft.holderEn);
    activeHolderEnInput = holderEnEt;

    EditText expEt = bareInput("YYYY-MM-DD 或 长期", 14);
    expEt.setTypeface(Typeface.MONOSPACE);
    expEt.setText(draft.expiry);
    activeExpiryInput = expEt;

    EditText birthEt = bareInput("YYYY-MM-DD（选填）", 14);
    birthEt.setTypeface(Typeface.MONOSPACE);
    birthEt.setText(draft.birthDate);
    activeBirthInput = birthEt;

    EditText issuedEt = bareInput("YYYY-MM-DD（选填）", 14);
    issuedEt.setTypeface(Typeface.MONOSPACE);
    issuedEt.setText(draft.issued);
    activeIssuedInput = issuedEt;

    EditText authEt = bareInput("签发机关 / 签发地 / 国籍", 14);
    authEt.setText(draft.authority);
    activeAuthorityInput = authEt;

    EditText noteEt = bareInput("备注（选填）", 14);
    noteEt.setText(draft.note);

    titleEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.title = s; draft.dirty = true; refreshPreview(); } }));
    numEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.number = s; draft.dirty = true; refreshPreview(); } }));
    holderEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.holder = s; draft.dirty = true; refreshPreview(); } }));
    holderEnEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.holderEn = s; draft.dirty = true; refreshPreview(); } }));
    expEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.expiry = s; draft.dirty = true; refreshPreview(); } }));
    birthEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.birthDate = s; draft.dirty = true; } }));
    issuedEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.issued = s; draft.dirty = true; } }));
    authEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.authority = s; draft.dirty = true; } }));
    noteEt.addTextChangedListener(textWatcher(s -> { if (draft != null) { draft.note = s; draft.dirty = true; } }));

    formCard.addView(docInputRow("名称", false, titleEt, null));
    addDivider(formCard);
    formCard.addView(
        docInputRow(
            "证号",
            true,
            numEt,
            eyeButton(
                () -> draft != null && draft.numberMasked,
                m -> {
                  if (draft == null) return;
                  draft.numberMasked = m;
                  applyMaskToInput(numEt, m);
                  refreshPreview();
                })));
    addDivider(formCard);
    formCard.addView(docInputRow("姓名", false, holderEt, null));
    addDivider(formCard);
    formCard.addView(docInputRow("英文名", false, holderEnEt, null));
    addDivider(formCard);

    TextView longTermBtn = chipButton("长期", Ui.INK, 0xfff2eee6);
    longTermBtn.setOnClickListener(
        v -> {
          expEt.setText("长期");
          expEt.setSelection(2);
        });
    formCard.addView(docInputRow("有效期", false, expEt, longTermBtn));
    addDivider(formCard);
    formCard.addView(docInputRow("出生", false, birthEt, null));
    addDivider(formCard);
    formCard.addView(docInputRow("签发日", false, issuedEt, null));
    addDivider(formCard);
    formCard.addView(docInputRow("签发地", false, authEt, null));
    addDivider(formCard);
    formCard.addView(docInputRow("备注", false, noteEt, null));

    container.addView(formCard);
    ui.space(container, 14);

    // 5. Attached Encrypted Scans Section
    LinearLayout scansCard = ui.column();
    scansCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    scansCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
    activeScanGrid = scansCard;
    rebuildScanGrid();
    container.addView(scansCard);
    ui.space(container, 14);

    // 6. Optional Extras
    LinearLayout extrasCard = ui.column();
    extrasCard.setBackground(cardDrawable(Ui.PAPER, Ui.LINE, 14));
    LinearLayout.LayoutParams ecp = new LinearLayout.LayoutParams(-1, -2);
    ecp.bottomMargin = ui.dp(12);
    container.addView(extrasCard, ecp);
    activeExtrasCard = extrasCard;

    TextView addExtraBtn = ui.text("＋ 添加补充字段", 13, Ui.BLUE);
    activeAddExtraBtn = addExtraBtn;
    addExtraBtn.setTypeface(null, Typeface.BOLD);
    addExtraBtn.setGravity(Gravity.CENTER);
    addExtraBtn.setMinHeight(ui.dp(44));
    addExtraBtn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
    addExtraBtn.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x189b5a43),
            cardDrawable(0x0d9b5a43, 0x359b5a43, 14),
            null));
    addExtraBtn.setOnClickListener(
        v -> {
          if (draft == null || draft.extras.size() >= IdDocument.MAX_EXTRAS) return;
          draft.extras.add(new ExtraDraft("", "", false));
          draft.dirty = true;
          rebuildExtrasCard(extrasCard, addExtraBtn, true);
        });
    container.addView(addExtraBtn, new LinearLayout.LayoutParams(-1, -2));
    rebuildExtrasCard(extrasCard, addExtraBtn, false);

    if (editingDoc != null) {
      ui.space(container, 18);
      Button del = ui.button("验证后删除此证件", () -> onDelete.accept(editingDoc), false);
      del.setTextColor(Ui.ALERT);
      container.addView(del);
    }
  }

  private void rebuildKindPills() {
    if (activeKindPills == null || draft == null) return;
    activeKindPills.removeAllViews();
    String[] kinds = {
      IdDocument.KIND_ID_CARD,
      IdDocument.KIND_PASSPORT,
      IdDocument.KIND_TRAVEL_PERMIT,
      IdDocument.KIND_DRIVER_LICENSE,
      IdDocument.KIND_OTHER
    };
    for (String k : kinds) {
      IdDocument.Style s = IdDocument.styleFor(k);
      boolean active = k.equals(draft.kind);
      TextView pill = chipButton(s.kindLabel, active ? 0xffffffff : Ui.INK, active ? s.startColor : 0xfff2eee6);
      pill.setOnClickListener(
          v -> {
            if (draft == null) return;
            String oldDefault = IdDocument.styleFor(draft.kind).kindLabel;
            draft.kind = k;
            if (draft.title.trim().isEmpty() || draft.title.trim().equals(oldDefault) || draft.title.trim().equals(draft.autoTitle)) {
              draft.title = s.kindLabel;
              draft.autoTitle = s.kindLabel;
              if (activeTitleInput != null) activeTitleInput.setText(draft.title);
            }
            draft.dirty = true;
            rebuildKindPills();
            refreshPreview();
          });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
      lp.setMarginEnd(ui.dp(8));
      activeKindPills.addView(pill, lp);
    }
  }

  private void rebuildScanGrid() {
    if (activeScanGrid == null || draft == null) return;
    activeScanGrid.removeAllViews();
    Context ctx = host.context();

    LinearLayout header = new LinearLayout(ctx);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = ui.text("原件扫描件（" + draft.scans.size() + " / " + IdDocument.MAX_SCANS + "）", 13, Ui.INK);
    title.setTypeface(null, Typeface.BOLD);
    header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    activeScanGrid.addView(header);

    if (draft.scans.isEmpty()) {
      ui.space(activeScanGrid, 6);
      activeScanGrid.addView(ui.text("可拍下正反面/资料页，裁剪拉正后端到端加密保存。", 12, Ui.MUTED));
      return;
    }

    for (int i = 0; i < draft.scans.size(); i++) {
      final int idx = i;
      IdDocument.ScanAttachment scan = draft.scans.get(i);
      ui.space(activeScanGrid, 10);
      LinearLayout row = new LinearLayout(ctx);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
      row.setBackground(cardDrawable(0xfff7f5f0, Ui.LINE, 10));

      ImageView thumb = new ImageView(ctx);
      thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
      thumb.setBackground(ui.flatBackground(0xffe9e5dc, 6));
      thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      Bitmap cached = thumbCache.get(scan.cipherSha256);
      if (cached != null && !cached.isRecycled()) {
        thumb.setImageBitmap(cached);
      } else {
        host.loadScanBitmap(
            scan,
            320,
            bmp -> {
              if (bmp != null) {
                thumbCache.put(scan.cipherSha256, bmp);
                thumb.setImageBitmap(bmp);
              }
            });
      }
      LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ui.dp(56), ui.dp(40));
      tp.setMarginEnd(ui.dp(10));
      row.addView(thumb, tp);

      LinearLayout meta = ui.column();
      TextView lbl = ui.text(scan.label + " ✎", 13, Ui.INK);
      lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      meta.addView(lbl);
      meta.addView(
          ui.text(scan.width + "×" + scan.height + " · " + Math.max(1, scan.plainBytes / 1024) + " KB", 11, Ui.MUTED));
      meta.setOnClickListener(v -> renameScanLabel(idx));
      row.addView(meta, new LinearLayout.LayoutParams(0, -2, 1));

      if (host.canAutoRecognizeDoc()) {
        TextView ocrBtn = chipButton("识别", Ui.BLUE, 0x169b5a43);
        ocrBtn.setOnClickListener(
            v -> {
              host.status("正在识别证件信息...");
              host.recognizeExistingScan(
                  scan,
                  parsed -> {
                    if (parsed != null) applyRecognizedFields(parsed);
                  });
            });
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-2, -2);
        op.setMarginEnd(ui.dp(6));
        row.addView(ocrBtn, op);
      }

      TextView rm = ui.text("×", 18, Ui.MUTED);
      rm.setGravity(Gravity.CENTER);
      rm.setOnClickListener(
          v -> {
            if (draft == null || idx >= draft.scans.size()) return;
            IdDocument.ScanAttachment removed = draft.scans.remove(idx);
            removed.destroy();
            draft.dirty = true;
            rebuildScanGrid();
            refreshPreview();
          });
      row.addView(rm, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
      activeScanGrid.addView(row);
    }
  }

  private void renameScanLabel(int index) {
    if (draft == null || index < 0 || index >= draft.scans.size()) return;
    Context ctx = host.context();
    IdDocument.ScanAttachment cur = draft.scans.get(index);
    LinearLayout box = ui.column();
    box.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(4));
    EditText input = bareInput("扫描件名称", 14);
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(40)});
    input.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    input.setBackground(cardDrawable(0xfff5f4f1, Ui.LINE, 10));
    input.setText(cur.label);
    box.addView(input);

    Dialog d =
        new AlertDialog.Builder(ctx)
            .setTitle("修改页名称")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton(
                "确定",
                (dlg, w) -> {
                  if (draft == null || index >= draft.scans.size()) return;
                  String next = input.getText().toString().trim();
                  if (!next.isEmpty()) {
                    draft.scans.set(index, draft.scans.get(index).withLabel(next));
                    draft.dirty = true;
                    rebuildScanGrid();
                  }
                })
            .create();
    host.showDialog(d, null);
  }

  private void startAddScan(boolean camera) {
    if (draft == null) return;
    if (draft.scans.size() >= IdDocument.MAX_SCANS) {
      host.status("每份证件最多添加 12 张扫描件");
      return;
    }
    if (camera) host.captureDocScan();
    else host.pickDocScan();
  }

  void openCropDialog(Bitmap sourceBitmap) {
    if (draft == null || sourceBitmap == null) return;
    Context ctx = host.context();
    Dialog dialog = new Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    if (dialog.getWindow() != null) {
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(ctx, dialog.getWindow());
    }

    LinearLayout root = new LinearLayout(ctx);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(0xff14161a);

    LinearLayout topBar = new LinearLayout(ctx);
    topBar.setGravity(Gravity.CENTER_VERTICAL);
    topBar.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    topBar.setBackgroundColor(0xff1a1d24);

    TextView cancelBtn = ui.text("取消", 14, 0xffffffff);
    cancelBtn.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
    cancelBtn.setOnClickListener(v -> dialog.dismiss());
    topBar.addView(cancelBtn);

    TextView titleTv = ui.text("裁剪扫描件", 15, 0xffffffff);
    titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleTv.setGravity(Gravity.CENTER);
    topBar.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1));

    TextView saveBtn = ui.text("完成", 15, 0xff7ee0b4);
    saveBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    saveBtn.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
    topBar.addView(saveBtn);
    root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

    DocCropView cropView = new DocCropView(ctx);
    cropView.setBitmap(sourceBitmap);
    root.addView(cropView, new LinearLayout.LayoutParams(-1, 0, 1));

    // Bottom tools: Label selector + Rotate + Reset + Enhance modes + OCR toggle
    LinearLayout bottom = new LinearLayout(ctx);
    bottom.setOrientation(LinearLayout.VERTICAL);
    bottom.setBackgroundColor(0xff1a1d24);
    bottom.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(14));

    String[] suggestedLabels = IdDocument.defaultScanLabels(draft.kind);
    String initialLabel = suggestedLabels[Math.min(draft.scans.size(), suggestedLabels.length - 1)];
    final String[] chosenLabel = {initialLabel};

    HorizontalScrollView labelScroll = new HorizontalScrollView(ctx);
    labelScroll.setHorizontalScrollBarEnabled(false);
    LinearLayout labelRow = new LinearLayout(ctx);
    labelScroll.addView(labelRow);
    Runnable[] syncLabels = new Runnable[1];
    syncLabels[0] =
        () -> {
          labelRow.removeAllViews();
          for (String lbl : suggestedLabels) {
            boolean active = lbl.equals(chosenLabel[0]);
            TextView b = chipButton(lbl, active ? 0xff14161a : 0xd8ffffff, active ? 0xffffffff : 0x24ffffff);
            b.setOnClickListener(
                v -> {
                  chosenLabel[0] = lbl;
                  syncLabels[0].run();
                });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginEnd(ui.dp(8));
            labelRow.addView(b, lp);
          }
        };
    syncLabels[0].run();
    bottom.addView(labelScroll);
    ui.space(bottom, 10);

    HorizontalScrollView toolsScroll = new HorizontalScrollView(ctx);
    toolsScroll.setHorizontalScrollBarEnabled(false);
    LinearLayout tools = new LinearLayout(ctx);
    tools.setGravity(Gravity.CENTER_VERTICAL);

    TextView rotBtn = chipButton("旋转 90°", 0xffffffff, 0x24ffffff);
    rotBtn.setOnClickListener(v -> cropView.rotate90());
    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-2, -2);
    rp.setMarginEnd(ui.dp(6));
    tools.addView(rotBtn, rp);

    String[] modeNames = {"原图", "增亮", "黑白扫描"};
    Runnable[] syncModes = new Runnable[1];

    TextView resetBtn = chipButton("重置", 0xffffffff, 0x24ffffff);
    resetBtn.setOnClickListener(
        v -> {
          cropView.resetAll();
          syncModes[0].run();
        });
    LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(-2, -2);
    rbp.setMarginEnd(ui.dp(8));
    tools.addView(resetBtn, rbp);

    LinearLayout modeBox = new LinearLayout(ctx);
    syncModes[0] =
        () -> {
          modeBox.removeAllViews();
          for (int m = 0; m < modeNames.length; m++) {
            final int mode = m;
            boolean active = cropView.enhanceMode() == mode;
            TextView btn =
                chipButton(modeNames[m], active ? 0xff14161a : 0xd8ffffff, active ? 0xff7ee0b4 : 0x24ffffff);
            btn.setOnClickListener(
                v -> {
                  cropView.setEnhanceMode(mode);
                  syncModes[0].run();
                });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginEnd(ui.dp(6));
            modeBox.addView(btn, lp);
          }
        };
    syncModes[0].run();
    tools.addView(modeBox);
    toolsScroll.addView(tools);
    bottom.addView(toolsScroll);

    final boolean[] autoOcr = {host.canAutoRecognizeDoc()};
    if (host.canAutoRecognizeDoc()) {
      ui.space(bottom, 10);
      LinearLayout ocrRow = new LinearLayout(ctx);
      ocrRow.setGravity(Gravity.CENTER_VERTICAL);
      TextView ocrToggle = chipButton("", 0xffffffff, 0x24ffffff);
      Runnable syncOcr =
          () -> {
            ocrToggle.setText((autoOcr[0] ? "✓ " : "") + "保存时自动识别证件信息（ECS OCR）");
            ocrToggle.setTextColor(autoOcr[0] ? 0xff14161a : 0xd8ffffff);
            ocrToggle.setBackground(
                ui.flatBackground(autoOcr[0] ? 0xff7ee0b4 : 0x24ffffff, 999));
          };
      syncOcr.run();
      ocrToggle.setOnClickListener(
          v -> {
            autoOcr[0] = !autoOcr[0];
            syncOcr.run();
          });
      ocrRow.addView(ocrToggle);
      bottom.addView(ocrRow);
    }

    root.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
    dialog.setContentView(root);

    final boolean[] saving = {false};
    saveBtn.setOnClickListener(
        v -> {
          if (saving[0]) return;
          saving[0] = true;
          saveBtn.setText(autoOcr[0] ? "加密并识别中..." : "加密保存中...");
          RectF rect = cropView.normalizedRect();
          int turns = cropView.rotationTurns();
          int mode = cropView.enhanceMode();
          String lbl = chosenLabel[0];
          host.saveCroppedScan(
              sourceBitmap,
              rect,
              turns,
              mode,
              lbl,
              autoOcr[0],
              (att, parsed) -> {
                if (att != null && draft != null) {
                  draft.scans.add(att);
                  draft.dirty = true;
                  rebuildScanGrid();
                  if (parsed != null) applyRecognizedFields(parsed);
                  else refreshPreview();
                }
                dialog.dismiss();
              });
        });

    dialog.setOnDismissListener(
        d -> {
          cropView.releaseBitmaps();
          if (!sourceBitmap.isRecycled()) sourceBitmap.recycle();
        });
    host.showDialog(dialog, null);
  }

  private void applyRecognizedFields(org.json.JSONObject parsed) {
    if (draft == null || parsed == null) return;
    String recKind = IdDocument.normalizeKind(parsed.optString("kind", draft.kind));
    String recTitle = parsed.optString("title", "").trim();
    if (draft.targetId == null
        && draft.number.trim().isEmpty()
        && draft.holder.trim().isEmpty()
        && !recKind.equals(draft.kind)) {
      draft.kind = recKind;
    }
    String defaultLabel = IdDocument.styleFor(draft.kind).kindLabel;
    if ((draft.title.trim().isEmpty()
            || draft.title.trim().equals(draft.autoTitle)
            || draft.title.trim().equals("居民身份证")
            || draft.title.trim().equals("身份证"))
        && !recTitle.isEmpty()) {
      draft.title = recTitle;
      draft.autoTitle = recTitle;
    } else if (draft.title.trim().isEmpty()) {
      draft.title = defaultLabel;
    }

    int filled = 0;
    String holder = parsed.optString("holder", "").trim();
    if (draft.holder.trim().isEmpty() && !holder.isEmpty()) {
      draft.holder = holder;
      filled++;
    }
    String holderEn = parsed.optString("holder_en", "").trim();
    if (draft.holderEn.trim().isEmpty() && !holderEn.isEmpty()) {
      draft.holderEn = holderEn;
      filled++;
    }
    String number = parsed.optString("number", "").trim();
    if (draft.number.trim().isEmpty() && !number.isEmpty()) {
      draft.number = number;
      filled++;
    }
    String birth = parsed.optString("birth_date", "").trim();
    if (draft.birthDate.trim().isEmpty() && !birth.isEmpty()) {
      draft.birthDate = birth;
      filled++;
    }
    String issued = parsed.optString("issued", "").trim();
    if (draft.issued.trim().isEmpty() && !issued.isEmpty()) {
      draft.issued = issued;
      filled++;
    }
    String expiry = parsed.optString("expiry", "").trim();
    if (draft.expiry.trim().isEmpty() && !expiry.isEmpty()) {
      draft.expiry = expiry;
      filled++;
    }
    String auth = parsed.optString("authority", "").trim();
    if (draft.authority.trim().isEmpty() && !auth.isEmpty()) {
      draft.authority = auth;
      filled++;
    }

    org.json.JSONArray exArr = parsed.optJSONArray("extras");
    if (exArr != null) {
      for (int i = 0; i < exArr.length() && draft.extras.size() < IdDocument.MAX_EXTRAS; i++) {
        org.json.JSONObject row = exArr.optJSONObject(i);
        if (row == null) continue;
        String k = row.optString("k", "").trim();
        String v = row.optString("v", "").trim();
        boolean mask = row.optBoolean("mask", false);
        if (k.isEmpty() || v.isEmpty()) continue;
        boolean exists = false;
        for (ExtraDraft cur : draft.extras) {
          if (cur.key.trim().equals(k)) {
            exists = true;
            break;
          }
        }
        if (!exists) {
          draft.extras.add(new ExtraDraft(k, v, mask));
          filled++;
        }
      }
    }

    draft.dirty = true;
    clearingViews = true;
    try {
      if (activeTitleInput != null) activeTitleInput.setText(draft.title);
      if (activeNumberInput != null) activeNumberInput.setText(draft.number);
      if (activeHolderInput != null) activeHolderInput.setText(draft.holder);
      if (activeHolderEnInput != null) activeHolderEnInput.setText(draft.holderEn);
      if (activeBirthInput != null) activeBirthInput.setText(draft.birthDate);
      if (activeIssuedInput != null) activeIssuedInput.setText(draft.issued);
      if (activeExpiryInput != null) activeExpiryInput.setText(draft.expiry);
      if (activeAuthorityInput != null) activeAuthorityInput.setText(draft.authority);
    } finally {
      clearingViews = false;
    }
    rebuildKindPills();
    if (activeExtrasCard != null && activeAddExtraBtn != null) {
      rebuildExtrasCard(activeExtrasCard, activeAddExtraBtn, false);
    }
    refreshPreview();
    if (filled > 0) host.status("已自动识别并填入 " + filled + " 项信息");
    else host.status("扫描件已保存，未检测到新字段");
  }

  private void showMrzDialog() {
    Context ctx = host.context();
    LinearLayout box = ui.column();
    box.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(6));

    TextView hint = ui.text("粘贴护照底部 2 行（每行 44 位）或通行证背面 3 行（每行 30 位）机读码：", 12, Ui.MUTED);
    box.addView(hint);
    ui.space(box, 8);

    EditText input = bareInput("P<CHNZHANG<<SAN<<<<<<<<<<<<<<<<<<<<<<<<<<<<<\n...", 12);
    input.setTypeface(Typeface.MONOSPACE);
    input.setSingleLine(false);
    input.setMinLines(3);
    input.setMaxLines(5);
    input.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
    input.setBackground(cardDrawable(0xfff5f4f1, Ui.LINE, 10));
    box.addView(input);

    AlertDialog dialog =
        new AlertDialog.Builder(ctx)
            .setTitle("解析 MRZ 机读码")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("解析填入", null)
            .create();
    if (dialog.getWindow() != null) {
      app.thoughts.mobile.core.PrivacySettings.applySecureFlag(ctx, dialog.getWindow());
    }
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      try {
                        MrzParser.Result r = MrzParser.parse(input.getText().toString());
                        if (draft == null) {
                          dialog.dismiss();
                          return;
                        }
                        draft.kind = r.kind;
                        if (draft.title.trim().isEmpty() || draft.title.equals(draft.autoTitle)) {
                          draft.title = IdDocument.styleFor(r.kind).kindLabel;
                          draft.autoTitle = draft.title;
                        }
                        draft.number = r.documentNumber;
                        draft.holderEn = r.fullNameEn;
                        draft.birthDate = r.birthDate;
                        draft.expiry = r.expiryDate;
                        if (!r.issuingCountry.isEmpty()) draft.authority = r.issuingCountry;
                        draft.dirty = true;
                        clearingViews = true;
                        try {
                          if (activeTitleInput != null) activeTitleInput.setText(draft.title);
                          if (activeNumberInput != null) activeNumberInput.setText(draft.number);
                          if (activeHolderEnInput != null) activeHolderEnInput.setText(draft.holderEn);
                          if (activeBirthInput != null) activeBirthInput.setText(draft.birthDate);
                          if (activeExpiryInput != null) activeExpiryInput.setText(draft.expiry);
                          if (activeAuthorityInput != null) activeAuthorityInput.setText(draft.authority);
                        } finally {
                          clearingViews = false;
                        }
                        rebuildKindPills();
                        refreshPreview();
                        dialog.dismiss();
                        host.status("已从 MRZ 填入证件信息");
                      } catch (Exception e) {
                        input.setError(e.getMessage() == null ? "机读码格式或校验有误" : e.getMessage());
                      }
                    }));
    host.showDialog(dialog, null);
  }

  boolean saveDraft(IdDocument replacing) {
    if (draft == null) return false;
    String cleanNum = draft.number.trim();
    if (cleanNum.isEmpty()) {
      if (activeNumberInput != null) activeNumberInput.requestFocus();
      host.status("请填写证件号码");
      return false;
    }
    String title = draft.title.trim();
    if (title.isEmpty()) title = IdDocument.styleFor(draft.kind).kindLabel;

    char[] numChars = cleanNum.toCharArray();
    List<SecretEntry.KvRow> extraRows = new ArrayList<>();
    try {
      for (ExtraDraft ex : draft.extras) {
        if (ex.value.trim().isEmpty()) continue;
        char[] vc = ex.value.trim().toCharArray();
        try {
          extraRows.add(new SecretEntry.KvRow(ex.key.trim().isEmpty() ? "补充" : ex.key, vc, ex.mask));
        } finally {
          Arrays.fill(vc, '\0');
        }
      }
      IdDocument result =
          replacing == null
              ? IdDocument.create(
                  draft.kind,
                  title,
                  draft.holder,
                  draft.holderEn,
                  draft.issued,
                  draft.expiry,
                  draft.authority,
                  draft.birthDate,
                  draft.note,
                  numChars,
                  extraRows,
                  draft.scans)
              : replacing.updated(
                  draft.kind,
                  title,
                  draft.holder,
                  draft.holderEn,
                  draft.issued,
                  draft.expiry,
                  draft.authority,
                  draft.birthDate,
                  draft.note,
                  numChars,
                  extraRows,
                  draft.scans);
      if (host.saveDocument(replacing, result)) {
        clearDraft();
        return true;
      }
      result.destroy();
      return false;
    } catch (Exception e) {
      host.status(e.getMessage() == null ? "请检查证件信息" : e.getMessage());
      return false;
    } finally {
      Arrays.fill(numChars, '\0');
      for (SecretEntry.KvRow r : extraRows) r.destroy();
    }
  }

  private void rebuildExtrasCard(LinearLayout extrasCard, View addExtraBtn, boolean focusLast) {
    extrasCard.removeAllViews();
    if (draft == null) return;
    extrasCard.setVisibility(draft.extras.isEmpty() ? View.GONE : View.VISIBLE);
    addExtraBtn.setVisibility(draft.extras.size() >= IdDocument.MAX_EXTRAS ? View.GONE : View.VISIBLE);
    Context ctx = host.context();
    EditText focusKey = null;
    for (int i = 0; i < draft.extras.size(); i++) {
      if (i > 0) addDivider(extrasCard);
      ExtraDraft ex = draft.extras.get(i);
      LinearLayout row = new LinearLayout(ctx);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setMinimumHeight(ui.dp(46));
      row.setPadding(ui.dp(14), ui.dp(4), ui.dp(8), ui.dp(4));

      EditText kEt = bareInput("字段名", 13);
      kEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(40)});
      kEt.setText(ex.key);
      kEt.addTextChangedListener(textWatcher(s -> { ex.key = s; if (draft != null) draft.dirty = true; }));
      focusKey = kEt;

      EditText vEt = bareInput("内容", 14);
      vEt.setFilters(new InputFilter[] {new InputFilter.LengthFilter(300)});
      applyMaskToInput(vEt, ex.mask);
      vEt.setText(ex.value);
      vEt.addTextChangedListener(textWatcher(s -> { ex.value = s; if (draft != null) draft.dirty = true; }));

      row.addView(kEt, new LinearLayout.LayoutParams(ui.dp(72), -2));
      row.addView(vEt, new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(
          eyeButton(
              () -> ex.mask,
              m -> {
                ex.mask = m;
                if (draft != null) draft.dirty = true;
                applyMaskToInput(vEt, m);
              }));

      int idx = i;
      TextView rm = ui.text("×", 16, Ui.MUTED);
      rm.setGravity(Gravity.CENTER);
      rm.setOnClickListener(
          v -> {
            if (draft == null) return;
            draft.extras.remove(idx);
            draft.dirty = true;
            rebuildExtrasCard(extrasCard, addExtraBtn, false);
          });
      row.addView(rm, new LinearLayout.LayoutParams(ui.dp(28), ui.dp(32)));
      extrasCard.addView(row);
    }
    if (focusLast && focusKey != null) focusKey.requestFocus();
  }

  private void refreshPreview() {
    if (activeCardFace == null || draft == null) return;
    IdDocument p = previewFromDraft();
    DocCardVisual.updateCardFace(
        activeCardFace,
        ui,
        p.kind,
        p.title,
        p.number(),
        p.holder,
        p.holderEn,
        p.expiry,
        p.scans.size(),
        draft.numberMasked,
        p.expiryBadge(System.currentTimeMillis()),
        false);
    p.destroy();
  }

  private IdDocument previewFromDraft() {
    String num = draft.number.trim().isEmpty() ? "证件号码" : draft.number;
    char[] numChars = num.toCharArray();
    try {
      String title =
          draft.title.trim().isEmpty() ? IdDocument.styleFor(draft.kind).kindLabel : draft.title;
      return IdDocument.create(
          draft.kind,
          title,
          draft.holder,
          draft.holderEn,
          draft.issued,
          draft.expiry,
          draft.authority,
          draft.birthDate,
          draft.note,
          numChars,
          null,
          draft.scans);
    } catch (Exception e) {
      return IdDocument.create(
          draft.kind,
          IdDocument.styleFor(draft.kind).kindLabel,
          "",
          "",
          "",
          "",
          "",
          "",
          "",
          "----".toCharArray(),
          null,
          null);
    } finally {
      Arrays.fill(numChars, '\0');
    }
  }

  static IdDocument findDoc(List<IdDocument> docs, String id) {
    if (id == null || docs == null) return null;
    for (IdDocument d : docs) if (d.id.equals(id)) return d;
    return null;
  }

  private LinearLayout docInputRow(
      String labelText, boolean boldLabel, EditText input, View trailing) {
    Context ctx = host.context();
    LinearLayout row = new LinearLayout(ctx);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(ui.dp(48));
    row.setPadding(ui.dp(14), ui.dp(4), ui.dp(trailing != null ? 8 : 14), ui.dp(4));

    TextView label = ui.text(labelText, 13, boldLabel ? Ui.INK : Ui.MUTED);
    if (boldLabel) label.setTypeface(null, Typeface.BOLD);
    row.addView(label, new LinearLayout.LayoutParams(ui.dp(64), -2));
    row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    if (trailing != null) row.addView(trailing);
    row.setOnClickListener(v -> input.requestFocus());
    return row;
  }

  private ImageButton eyeButton(
      java.util.function.BooleanSupplier getMask,
      java.util.function.Consumer<Boolean> onToggleMask) {
    ImageButton eye = new ImageButton(host.context());
    int eyeSize = ui.dp(32), eyePad = ui.dp(7);
    eye.setLayoutParams(new LinearLayout.LayoutParams(eyeSize, eyeSize));
    eye.setPadding(eyePad, eyePad, eyePad, eyePad);
    eye.setScaleType(ImageView.ScaleType.FIT_CENTER);
    eye.setBackground(new ColorDrawable(Color.TRANSPARENT));
    Runnable syncEye =
        () -> {
          boolean m = getMask.getAsBoolean();
          eye.setImageDrawable(SecretIcons.get(m ? "eye_off" : "eye", m ? Ui.BLUE : Ui.MUTED));
          eye.setContentDescription(m ? "隐藏内容" : "显示内容");
        };
    syncEye.run();
    eye.setOnClickListener(
        v -> {
          onToggleMask.accept(!getMask.getAsBoolean());
          syncEye.run();
        });
    return eye;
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

  private void addDivider(LinearLayout parent) {
    View sep = new View(host.context());
    sep.setBackgroundColor(Ui.LINE);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ui.dp(1));
    lp.setMarginStart(ui.dp(14));
    lp.setMarginEnd(ui.dp(14));
    parent.addView(sep, lp);
  }

  private TextView chipButton(String text, int fg, int bg) {
    TextView tv = ui.text(text, 12, fg);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
    if (bg != 0) tv.setBackground(ui.flatBackground(bg, 999));
    tv.setFocusable(true);
    return tv;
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

  private GradientDrawable cardDrawable(int fill, int stroke, int radiusDp) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(ui.dp(radiusDp));
    d.setStroke(Math.max(1, ui.dp(1)), stroke);
    return d;
  }

  private TextWatcher textWatcher(Consumer<String> fn) {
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
