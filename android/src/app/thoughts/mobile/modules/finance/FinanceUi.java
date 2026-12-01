package app.thoughts.mobile.modules.finance;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.widget.*;
import app.thoughts.mobile.core.*;

/** Local financial presentation primitives; other app modules keep their existing theme. */
class FinanceUi extends Ui {
  static final int SURFACE = 0xfff5f4f1, SOFT = 0xfff9f8f6, SELECTED = 0xfff1e9e3;

  FinanceUi(Feature.Host host) {
    super(host);
  }

  @Override
  public TextView text(String value, int size, int color) {
    TextView result = super.text(value, size, color);
    result.setFontFeatureSettings("tnum");
    return result;
  }

  @Override
  public Button button(String label, Runnable action, boolean primary) {
    Button result = super.button(label, action, primary);
    result.setTextSize(13);
    result.setTypeface(Typeface.create("sans-serif-medium", 0));
    result.setTextColor(primary ? PAPER : INK);
    result.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x18000000),
            flatBackground(primary ? INK : 0x00000000, 12),
            flatBackground(PAPER, 12)));
    return result;
  }

  @Override
  public EditText input(String hint, boolean multiline) {
    EditText result = super.input(hint, multiline);
    result.setTextSize(15);
    result.setMinimumHeight(dp(48));
    result.setPadding(dp(14), dp(12), dp(14), dp(12));
    result.setBackground(background(PAPER, 10));
    return result;
  }

  LinearLayout panel(LinearLayout parent, int padding, int fill) {
    LinearLayout result = column();
    result.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
    result.setBackground(flatBackground(fill, 16));
    parent.addView(result, new LinearLayout.LayoutParams(-1, -2));
    return result;
  }

  void touchSurface(View view, boolean selected) {
    view.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(0x18000000),
            flatBackground(selected ? SELECTED : SOFT, 14),
            flatBackground(PAPER, 14)));
  }
}
