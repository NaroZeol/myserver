package app.thoughts.mobile.modules.authenticator;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Lightweight vector glyphs matching Ui.icon stroke geometry. */
final class SecretIcons {

  static Drawable get(String id, int color) {
    return new Drawable() {
      final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

      public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        p.setColor(color);
        p.setStrokeWidth(1.75f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);

        if ("codes".equals(id)) {
          c.drawLine(9, 11, 12, 14, p);
          c.drawLine(12, 14, 21, 5, p);
          Path box = new Path();
          box.moveTo(20, 12);
          box.lineTo(20, 19);
          box.quadTo(20, 20.5f, 18.5f, 20.5f);
          box.lineTo(5.5f, 20.5f);
          box.quadTo(4, 20.5f, 4, 19);
          box.lineTo(4, 5.5f);
          box.quadTo(4, 4, 5.5f, 4);
          box.lineTo(15.5f, 4);
          c.drawPath(box, p);
        } else if ("words".equals(id)) {
          c.drawRoundRect(3.5f, 3.5f, 10, 10, 1.5f, 1.5f, p);
          c.drawRoundRect(14, 3.5f, 20.5f, 10, 1.5f, 1.5f, p);
          c.drawRoundRect(3.5f, 14, 10, 20.5f, 1.5f, 1.5f, p);
          c.drawRoundRect(14, 14, 20.5f, 20.5f, 1.5f, 1.5f, p);
        } else if ("card".equals(id)) {
          c.drawRoundRect(2.5f, 5.5f, 21.5f, 18.5f, 2.5f, 2.5f, p);
          c.drawLine(2.5f, 10, 21.5f, 10, p);
          c.drawLine(6.5f, 14.5f, 10.5f, 14.5f, p);
        } else if ("login".equals(id)) {
          c.drawCircle(12, 8.5f, 3.8f, p);
          Path arc = new Path();
          arc.moveTo(4.5f, 20);
          arc.quadTo(6.5f, 14.8f, 12, 14.8f);
          arc.quadTo(17.5f, 14.8f, 19.5f, 20);
          c.drawPath(arc, p);
        } else if ("key".equals(id)) {
          c.drawCircle(8, 15.5f, 4.2f, p);
          c.drawLine(11, 12.5f, 20.5f, 3, p);
          c.drawLine(16, 7.5f, 19, 10.5f, p);
          c.drawLine(18.5f, 5, 20.5f, 7, p);
        } else if ("eye".equals(id) || "eye_off".equals(id)) {
          Path eye = new Path();
          eye.moveTo(2.5f, 12);
          eye.quadTo(7, 5.5f, 12, 5.5f);
          eye.quadTo(17, 5.5f, 21.5f, 12);
          eye.quadTo(17, 18.5f, 12, 18.5f);
          eye.quadTo(7, 18.5f, 2.5f, 12);
          c.drawPath(eye, p);
          c.drawCircle(12, 12, 2.8f, p);
          if ("eye_off".equals(id)) c.drawLine(4, 4, 20, 20, p);
        } else if ("file".equals(id)) {
          Path doc = new Path();
          doc.moveTo(14, 3);
          doc.lineTo(6, 3);
          doc.lineTo(6, 21);
          doc.lineTo(18, 21);
          doc.lineTo(18, 8);
          doc.close();
          c.drawPath(doc, p);
          c.drawLine(14, 3, 14, 8, p);
          c.drawLine(14, 8, 18, 8, p);
        } else {
          // "lock" / "secret"
          c.drawRoundRect(4.5f, 11, 19.5f, 20.5f, 2, 2, p);
          c.drawArc(8, 3.5f, 16, 11.5f, 180, 180, false, p);
          c.drawLine(8, 7.5f, 8, 11, p);
          c.drawLine(16, 7.5f, 16, 11, p);
        }
        c.restore();
      }

      public void setAlpha(int alpha) {
        p.setAlpha(alpha);
      }

      public void setColorFilter(ColorFilter colorFilter) {
        p.setColorFilter(colorFilter);
      }

      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }
}
