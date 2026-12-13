package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import app.thoughts.mobile.core.Ui;

/** Renders the simulated front face of an identity document inside the Card Wallet. */
final class DocCardVisual {

  static final class Holder {
    ImageView glyph, watermark;
    TextView title, kindBadge, number, holder, expiry, scanCount, expiryAlert;
    ImageButton eyeBtn, menuBtn;
  }

  static LinearLayout createCardFace(
      Context ctx,
      Ui ui,
      IdDocument doc,
      boolean masked,
      boolean showHeaderControls,
      boolean dual) {
    Holder h = new Holder();
    LinearLayout card = ui.column();
    card.setClipChildren(true);
    card.setTag(h);

    FrameLayout shell = new FrameLayout(ctx);
    shell.setClipChildren(true);

    ImageView wm = new ImageView(ctx);
    wm.setScaleType(ImageView.ScaleType.FIT_CENTER);
    wm.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    h.watermark = wm;
    int wmSize = ui.dp(dual ? 78 : 112);
    FrameLayout.LayoutParams wmp =
        new FrameLayout.LayoutParams(wmSize, wmSize, Gravity.END | Gravity.BOTTOM);
    wmp.setMarginEnd(ui.dp(dual ? -14 : -16));
    wmp.bottomMargin = ui.dp(dual ? -16 : -20);
    shell.addView(wm, wmp);

    LinearLayout inner = ui.column();
    inner.setPadding(
        ui.dp(dual ? 11 : 16), ui.dp(dual ? 10 : 14), ui.dp(dual ? 11 : 16), ui.dp(dual ? 10 : 14));

    // Top row: type icon + title + kind pill + eye/menu controls
    LinearLayout top = new LinearLayout(ctx);
    top.setGravity(Gravity.CENTER_VERTICAL);

    ImageView glyph = new ImageView(ctx);
    glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
    glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    h.glyph = glyph;
    LinearLayout.LayoutParams gp =
        new LinearLayout.LayoutParams(ui.dp(dual ? 17 : 20), ui.dp(dual ? 17 : 20));
    gp.setMarginEnd(ui.dp(dual ? 6 : 8));
    top.addView(glyph, gp);

    LinearLayout titleCol = ui.column();
    TextView titleTv = ui.text("", dual ? 13 : 15, 0xffffffff);
    titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    titleTv.setSingleLine(true);
    titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    h.title = titleTv;
    titleCol.addView(titleTv);

    TextView kindTv = ui.text("", dual ? 10 : 11, 0xccffffff);
    kindTv.setSingleLine(true);
    h.kindBadge = kindTv;
    titleCol.addView(kindTv);

    top.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1));

    int btnSize = ui.dp(dual ? 28 : 32);
    int btnPad = ui.dp(dual ? 6 : 7);

    ImageButton eyeBtn = new ImageButton(ctx);
    eyeBtn.setPadding(btnPad, btnPad, btnPad, btnPad);
    eyeBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
    eyeBtn.setBackgroundColor(Color.TRANSPARENT);
    eyeBtn.setVisibility(showHeaderControls ? View.VISIBLE : View.GONE);
    h.eyeBtn = eyeBtn;
    top.addView(eyeBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

    ImageButton menuBtn = new ImageButton(ctx);
    menuBtn.setPadding(btnPad, btnPad, btnPad, btnPad);
    menuBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
    menuBtn.setBackgroundColor(Color.TRANSPARENT);
    menuBtn.setImageDrawable(menuDotsDrawable(0xe6ffffff));
    menuBtn.setVisibility(View.GONE);
    h.menuBtn = menuBtn;
    top.addView(menuBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

    inner.addView(top);
    ui.space(inner, dual ? 10 : 14);

    // Middle ID number row
    TextView numTv = ui.text("", dual ? 13 : 17, 0xffffffff);
    numTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
    numTv.setSingleLine(true);
    numTv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    numTv.setPadding(0, ui.dp(2), 0, ui.dp(2));
    h.number = numTv;
    inner.addView(numTv, new LinearLayout.LayoutParams(-2, -2));

    ui.space(inner, dual ? 10 : 14);

    // Bottom metadata row: holder + expiry + scan count badge
    LinearLayout bottom = new LinearLayout(ctx);
    bottom.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout metaCol = ui.column();
    TextView holderTv = ui.text("", dual ? 11 : 12, 0xe8ffffff);
    holderTv.setSingleLine(true);
    holderTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    h.holder = holderTv;
    metaCol.addView(holderTv);

    LinearLayout expRow = new LinearLayout(ctx);
    expRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView expTv = ui.text("", dual ? 10 : 11, 0xb8ffffff);
    expTv.setSingleLine(true);
    h.expiry = expTv;
    expRow.addView(expTv);

    TextView alertTv = ui.text("", dual ? 9 : 10, 0xffffe0a3);
    alertTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    alertTv.setPadding(ui.dp(6), 0, 0, 0);
    h.expiryAlert = alertTv;
    expRow.addView(alertTv);
    metaCol.addView(expRow);

    bottom.addView(metaCol, new LinearLayout.LayoutParams(0, -2, 1));

    TextView scanBadge = ui.text("", dual ? 10 : 11, 0xffffffff);
    scanBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    scanBadge.setPadding(ui.dp(dual ? 7 : 9), ui.dp(3), ui.dp(dual ? 7 : 9), ui.dp(3));
    GradientDrawable badgeBg = new GradientDrawable();
    badgeBg.setColor(0x28ffffff);
    badgeBg.setCornerRadius(ui.dp(999));
    scanBadge.setBackground(badgeBg);
    h.scanCount = scanBadge;
    bottom.addView(scanBadge, new LinearLayout.LayoutParams(-2, -2));

    inner.addView(bottom);
    shell.addView(inner, new FrameLayout.LayoutParams(-1, -2));
    card.addView(shell, new LinearLayout.LayoutParams(-1, -2));
    card.setElevation(ui.dp(2));

    updateCardFace(card, ui, doc.kind, doc.title, doc.number(), doc.holder, doc.holderEn, doc.expiry, doc.scans.size(), masked, doc.expiryBadge(System.currentTimeMillis()), dual);
    return card;
  }

  static void updateCardFace(
      View card,
      Ui ui,
      String kind,
      String title,
      String number,
      String holderName,
      String holderEn,
      String expiry,
      int scanCount,
      boolean masked,
      String expiryBadge,
      boolean dual) {
    Holder h = (Holder) card.getTag();
    IdDocument.Style style = IdDocument.styleFor(kind);

    GradientDrawable bg =
        new GradientDrawable(
            GradientDrawable.Orientation.TL_BR, new int[] {style.startColor, style.endColor});
    bg.setCornerRadius(ui.dp(dual ? 13 : 16));
    bg.setStroke(Math.max(1, ui.dp(1)), 0x24ffffff);
    card.setBackground(bg);

    h.glyph.setImageDrawable(SecretIcons.get(style.iconId, style.accentColor));
    h.watermark.setImageDrawable(SecretIcons.get(style.iconId, 0x1effffff));
    h.title.setText(title == null || title.trim().isEmpty() ? style.kindLabel : title.trim());
    h.kindBadge.setText(style.kindLabel);

    h.number.setText(IdDocument.formatNumber(number, masked));

    String rawHolder =
        holderName != null && !holderName.trim().isEmpty()
            ? holderName.trim()
            : holderEn != null ? holderEn.trim() : "";
    if (rawHolder.isEmpty()) {
      h.holder.setVisibility(View.GONE);
    } else {
      h.holder.setVisibility(View.VISIBLE);
      h.holder.setText(IdDocument.maskHolder(rawHolder, masked));
    }

    String cleanExp = expiry == null ? "" : expiry.trim();
    if (cleanExp.isEmpty()) {
      h.expiry.setText("未填有效期");
      h.expiry.setTextColor(0x88ffffff);
    } else {
      h.expiry.setText("有效期 " + cleanExp);
      h.expiry.setTextColor(0xb8ffffff);
    }

    if (expiryBadge != null && !expiryBadge.isEmpty()) {
      h.expiryAlert.setVisibility(View.VISIBLE);
      h.expiryAlert.setText("· " + expiryBadge);
    } else {
      h.expiryAlert.setVisibility(View.GONE);
    }

    if (scanCount > 0) {
      h.scanCount.setVisibility(View.VISIBLE);
      h.scanCount.setText(scanCount + " 页原件");
    } else {
      h.scanCount.setVisibility(View.GONE);
    }
  }

  private static Drawable menuDotsDrawable(int color) {
    return new Drawable() {
      final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

      public void draw(Canvas c) {
        p.setColor(color);
        float w = getBounds().width();
        float h = getBounds().height();
        float r = Math.max(1.5f, w * 0.085f);
        float cy = getBounds().top + h * 0.5f;
        float cx = getBounds().left + w * 0.5f;
        float step = w * 0.25f;
        c.drawCircle(cx - step, cy, r, p);
        c.drawCircle(cx, cy, r, p);
        c.drawCircle(cx + step, cy, r, p);
      }

      public void setAlpha(int a) {
        p.setAlpha(a);
      }

      public void setColorFilter(ColorFilter cf) {
        p.setColorFilter(cf);
      }

      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }
}
