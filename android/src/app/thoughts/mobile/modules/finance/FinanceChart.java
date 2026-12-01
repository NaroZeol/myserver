package app.thoughts.mobile.modules.finance;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import app.thoughts.mobile.core.Ui;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import org.json.JSONArray;

/** A chronological amount chart. Unknown balances leave a gap in the line. */
public final class FinanceChart extends View {
  private static final int TRACE = 0xff637f65;
  private final List<FinanceTrendPoint> points;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final DashPathEffect dash = new DashPathEffect(new float[] {4, 4}, 0);
  private final float density, fontScale, slop;
  private final IntConsumer select;
  private final String title;
  private float left, right, top, bottom, downX, downY;
  private boolean scrubbing;
  private int current = -1, baseline = -1;

  public FinanceChart(Context context, JSONArray snapshots) {
    this(context, recent(snapshots), "净资产趋势", null);
  }

  FinanceChart(Context context, List<FinanceTrendPoint> points, String title, IntConsumer select) {
    super(context);
    this.points = points;
    this.select = select;
    this.title = title;
    density = getResources().getDisplayMetrics().density;
    fontScale = Math.min(1.3f, getResources().getConfiguration().fontScale);
    slop = ViewConfiguration.get(context).getScaledTouchSlop();
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    selection(-1, -1);
  }

  private static List<FinanceTrendPoint> recent(JSONArray snapshots) {
    List<FinanceTrendPoint> values = new ArrayList<>();
    for (int i = 0; snapshots != null && i < Math.min(8, snapshots.length()); i++)
      values.add(new FinanceTrendPoint(snapshots.optJSONObject(i), true));
    values.sort(Comparator.comparing(point -> point.date));
    return values;
  }

  void selection(int current, int baseline) {
    this.current = current;
    this.baseline = baseline;
    StringBuilder description = new StringBuilder(title + "，横轴日期，纵轴人民币金额");
    if (select == null) {
      for (FinanceTrendPoint point : points)
        description.append("；").append(point.date).append(" ").append(Money.format(point.amount));
    } else if (current >= 0) {
      FinanceTrendPoint point = points.get(current);
      description.append("；").append(point.date).append(" ").append(Money.format(point.amount));
    }
    setContentDescription(description.toString());
    invalidate();
  }

  @Override
  protected void onMeasure(int w, int h) {
    setMeasuredDimension(MeasureSpec.getSize(w), Math.round(172 * density * fontScale));
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    double[] amounts = new double[points.size()];
    double greatest = 0;
    int count = 0;
    for (FinanceTrendPoint point : points) {
      if (point.amount == null) continue;
      amounts[count++] = point.amount;
      greatest = Math.max(greatest, Math.abs(point.amount));
    }
    if (count == 0) return;
    FinanceChartScale scale = new FinanceChartScale(java.util.Arrays.copyOf(amounts, count));
    double unit = scale.currencyUnit(greatest);
    double axisStep = scale.step / unit;
    int decimals = axisStep >= 1 ? 0 : Math.min(4, (int) Math.ceil(-Math.log10(axisStep)));
    String format = "%." + decimals + "f";
    canvas.save();
    canvas.scale(density, density);
    paint.setTextAlign(Paint.Align.LEFT);
    paint.setTextSize(10 * fontScale);
    paint.setStrokeWidth(1);
    paint.setStyle(Paint.Style.FILL);
    float labelWidth = 0;
    for (double value = scale.low; value <= scale.high + scale.step / 10; value += scale.step)
      labelWidth = Math.max(labelWidth, paint.measureText(axisLabel(format, value / unit)));
    left = labelWidth + 9;
    right = getWidth() / density - 8;
    top = 23 * fontScale;
    bottom = getHeight() / density - 24 * fontScale;
    paint.setColor(Ui.MUTED);
    canvas.drawText(unit == 100 ? "人民币（元）" : "人民币（万元）", 0, 11 * fontScale, paint);
    for (double value = scale.low; value <= scale.high + scale.step / 10; value += scale.step) {
      float y = y(value, scale);
      paint.setColor(Ui.LINE);
      canvas.drawLine(left, y, right, y, paint);
      paint.setColor(Ui.MUTED);
      paint.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText(axisLabel(format, value / unit), left - 7, y + 3, paint);
    }
    paint.setColor(0xffb9b3a9);
    canvas.drawLine(left, top, left, bottom, paint);
    canvas.drawLine(left, bottom, right, bottom, paint);

    if (current >= 0) {
      paint.setColor(0xffc1cbbc);
      canvas.drawLine(x(points.get(current)), top, x(points.get(current)), bottom, paint);
    }

    Path line = new Path(), gaps = new Path();
    FinanceTrendPoint previous = null;
    boolean connected = false;
    paint.setColor(TRACE);
    for (FinanceTrendPoint point : points) {
      if (point.amount == null) {
        connected = false;
        continue;
      }
      float x = x(point), y = y(point.amount, scale);
      if (connected) line.lineTo(x, y);
      else {
        line.moveTo(x, y);
        if (previous != null) {
          gaps.moveTo(x(previous), y(previous.amount, scale));
          gaps.lineTo(x, y);
        }
      }
      previous = point;
      connected = true;
      canvas.drawCircle(x, y, count <= 80 ? 3 : 1.5f, paint);
    }
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(2);
    canvas.drawPath(line, paint);
    paint.setColor(0xffa4b2a1);
    paint.setPathEffect(dash);
    canvas.drawPath(gaps, paint);
    paint.setPathEffect(null);
    marker(canvas, scale, baseline, Ui.BLUE);
    if (current != baseline) marker(canvas, scale, current, TRACE);

    paint.setStyle(Paint.Style.FILL);
    paint.setColor(Ui.MUTED);
    FinanceTrendPoint first = points.get(0), last = points.get(points.size() - 1);
    boolean years = first.date.getYear() != last.date.getYear();
    if (first.day() == last.day()) {
      paint.setTextAlign(Paint.Align.CENTER);
      canvas.drawText(dateLabel(first, false), (left + right) / 2, bottom + 17 * fontScale, paint);
    } else {
      paint.setTextAlign(Paint.Align.LEFT);
      canvas.drawText(dateLabel(first, years), left, bottom + 17 * fontScale, paint);
      paint.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText(dateLabel(last, years), right, bottom + 17 * fontScale, paint);
    }
    canvas.restore();
  }

  private static String axisLabel(String format, double value) {
    return String.format(Locale.CHINA, format, value);
  }

  private static String dateLabel(FinanceTrendPoint point, boolean years) {
    String date = point.date.toString();
    return (years ? date.substring(0, 7) : date.substring(5)).replace('-', '/');
  }

  private float x(FinanceTrendPoint point) {
    long first = points.get(0).day(), last = points.get(points.size() - 1).day();
    return last == first
        ? (left + right) / 2
        : left + (float) (point.day() - first) / (last - first) * (right - left);
  }

  private float y(double value, FinanceChartScale scale) {
    return bottom - (float) ((value - scale.low) / (scale.high - scale.low)) * (bottom - top);
  }

  private void marker(Canvas canvas, FinanceChartScale scale, int index, int color) {
    if (index < 0) return;
    FinanceTrendPoint point = points.get(index);
    if (point.amount == null) return;
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(Ui.PAPER);
    canvas.drawCircle(x(point), y(point.amount, scale), 6, paint);
    paint.setColor(color);
    paint.setStyle(Paint.Style.STROKE);
    canvas.drawCircle(x(point), y(point.amount, scale), 5, paint);
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (select == null) return super.onTouchEvent(event);
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = event.getX();
        downY = event.getY();
        scrubbing = false;
        return true;
      case MotionEvent.ACTION_MOVE:
        float dx = Math.abs(event.getX() - downX), dy = Math.abs(event.getY() - downY);
        if (!scrubbing && dx > slop && dx > dy) {
          scrubbing = true;
          getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (scrubbing) selectAt(event.getX() / density);
        return true;
      case MotionEvent.ACTION_UP:
        if (scrubbing || Math.abs(event.getY() - downY) <= slop) {
          selectAt(event.getX() / density);
          performClick();
        }
      case MotionEvent.ACTION_CANCEL:
        getParent().requestDisallowInterceptTouchEvent(false);
        scrubbing = false;
        return true;
      default:
        return true;
    }
  }

  @Override
  public boolean performClick() {
    super.performClick();
    return true;
  }

  private void selectAt(float x) {
    int nearest = -1;
    float distance = Float.MAX_VALUE;
    for (int i = 0; i < points.size(); i++) {
      FinanceTrendPoint point = points.get(i);
      if (point.amount == null) continue;
      float delta = Math.abs(x - x(point));
      if (delta < distance) {
        distance = delta;
        nearest = i;
      }
    }
    if (nearest >= 0 && nearest != current) select.accept(nearest);
  }
}
