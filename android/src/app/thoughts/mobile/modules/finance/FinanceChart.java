package app.thoughts.mobile.modules.finance;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import app.thoughts.mobile.core.Ui;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native overview chart with an amount axis and true chronological spacing. */
public final class FinanceChart extends View {
  private final List<JSONObject> records = new ArrayList<>();
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density, fontScale;

  public FinanceChart(Context context, JSONArray snapshots) {
    super(context);
    density = getResources().getDisplayMetrics().density;
    fontScale = Math.min(1.3f, getResources().getConfiguration().fontScale);
    if (snapshots != null)
      for (int i = 0; i < Math.min(8, snapshots.length()); i++)
        records.add(snapshots.optJSONObject(i));
    Collections.sort(records, Comparator.comparing(value -> value.optString("date")));
    StringBuilder description = new StringBuilder("净资产趋势，横轴日期，纵轴人民币金额");
    for (JSONObject value : records)
      description
          .append("；")
          .append(value.optString("date"))
          .append(" ")
          .append(Money.format(FinanceModel.net(value)));
    setContentDescription(description.toString());
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
  }

  protected void onMeasure(int w, int h) {
    setMeasuredDimension(MeasureSpec.getSize(w), Math.round(190 * density * fontScale));
  }

  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    if (records.isEmpty()) return;
    canvas.save();
    canvas.scale(density, density);
    float width = getWidth() / density, height = getHeight() / density;
    paint.setTextSize(10 * fontScale);
    paint.setStrokeWidth(1);
    paint.setStyle(Paint.Style.FILL);
    double[] values = new double[records.size()];
    double greatest = 0;
    for (int i = 0; i < values.length; i++) {
      values[i] = FinanceModel.net(records.get(i));
      greatest = Math.max(greatest, Math.abs(values[i]));
    }
    FinanceChartScale scale = new FinanceChartScale(values);
    double unit = scale.currencyUnit(greatest);
    double axisStep = scale.step / unit;
    int decimals = axisStep >= 1 ? 0 : Math.min(4, (int) Math.ceil(-Math.log10(axisStep)));
    String format = "%." + decimals + "f";
    float labelWidth = 0;
    for (double value = scale.low; value <= scale.high + scale.step / 10; value += scale.step)
      labelWidth =
          Math.max(
              labelWidth, paint.measureText(String.format(Locale.CHINA, format, value / unit)));
    float left = labelWidth + 9,
        right = width - 9,
        top = 27 * fontScale,
        bottom = height - 40 * fontScale;
    paint.setColor(Ui.MUTED);
    canvas.drawText(unit == 100 ? "人民币（元）" : "人民币（万元）", 0, 11 * fontScale, paint);
    for (double value = scale.low; value <= scale.high + scale.step / 10; value += scale.step) {
      float y = bottom - (float) ((value - scale.low) / (scale.high - scale.low)) * (bottom - top);
      paint.setColor(Ui.LINE);
      canvas.drawLine(left, y, right, y, paint);
      paint.setColor(Ui.MUTED);
      paint.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText(String.format(Locale.CHINA, format, value / unit), left - 7, y + 3, paint);
    }
    paint.setColor(0xffb9b3a9);
    canvas.drawLine(left, top, left, bottom, paint);
    canvas.drawLine(left, bottom, right, bottom, paint);
    long first = LocalDate.parse(records.get(0).optString("date")).toEpochDay();
    long last = LocalDate.parse(records.get(records.size() - 1).optString("date")).toEpochDay();
    Path line = new Path();
    for (int i = 0; i < values.length; i++) {
      long day = LocalDate.parse(records.get(i).optString("date")).toEpochDay();
      float x =
          last == first
              ? (left + right) / 2
              : left + (float) (day - first) / (last - first) * (right - left);
      float y =
          bottom - (float) ((values[i] - scale.low) / (scale.high - scale.low)) * (bottom - top);
      if (i == 0) line.moveTo(x, y);
      else line.lineTo(x, y);
      paint.setColor(0xff637f65);
      canvas.drawCircle(x, y, 3, paint);
    }
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(2);
    canvas.drawPath(line, paint);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(Ui.MUTED);
    paint.setTextAlign(Paint.Align.LEFT);
    boolean years =
        !records
            .get(0)
            .optString("date")
            .substring(0, 4)
            .equals(records.get(records.size() - 1).optString("date").substring(0, 4));
    if (last == first) {
      paint.setTextAlign(Paint.Align.CENTER);
      canvas.drawText(
          records.get(0).optString("date").substring(5).replace('-', '/'),
          (left + right) / 2,
          bottom + 18 * fontScale,
          paint);
    } else {
      String a = records.get(0).optString("date"),
          b = records.get(records.size() - 1).optString("date");
      canvas.drawText(
          (years ? a.substring(0, 7) : a.substring(5)).replace('-', '/'),
          left,
          bottom + 18 * fontScale,
          paint);
      paint.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText(
          (years ? b.substring(0, 7) : b.substring(5)).replace('-', '/'),
          right,
          bottom + 18 * fontScale,
          paint);
    }
    paint.setTextAlign(Paint.Align.RIGHT);
    canvas.drawText("日期", right, height - 3, paint);
    canvas.restore();
  }
}
