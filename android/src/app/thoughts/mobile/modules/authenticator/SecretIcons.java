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
        } else if ("passport".equals(id)) {
          c.drawRoundRect(5, 3, 19, 21, 2, 2, p);
          c.drawCircle(12, 10.5f, 3.6f, p);
          c.drawLine(8.4f, 10.5f, 15.6f, 10.5f, p);
          c.drawOval(10.3f, 6.9f, 13.7f, 14.1f, p);
          c.drawLine(9, 17, 15, 17, p);
        } else if ("id_card".equals(id) || "travel_permit".equals(id)) {
          c.drawRoundRect(2.5f, 5, 21.5f, 19, 2.2f, 2.2f, p);
          c.drawCircle(8, 10.5f, 1.8f, p);
          c.drawLine(5.8f, 15.2f, 10.2f, 15.2f, p);
          c.drawLine(13.5f, 9.5f, 18.5f, 9.5f, p);
          c.drawLine(13.5f, 13, 18.5f, 13, p);
          c.drawLine(13.5f, 16, 16.5f, 16, p);
        } else if ("driver_license".equals(id)) {
          c.drawRoundRect(2.5f, 5.5f, 21.5f, 18.5f, 2.2f, 2.2f, p);
          c.drawCircle(8.5f, 12, 3, p);
          c.drawCircle(8.5f, 12, 0.7f, p);
          c.drawLine(14, 9.5f, 18.5f, 9.5f, p);
          c.drawLine(14, 13, 18.5f, 13, p);
        } else if ("doc_badge".equals(id)) {
          c.drawRoundRect(4, 3.5f, 20, 20.5f, 2.2f, 2.2f, p);
          c.drawLine(8, 8.5f, 16, 8.5f, p);
          c.drawLine(8, 12.2f, 16, 12.2f, p);
          c.drawLine(8, 15.9f, 13, 15.9f, p);
        } else if ("rotate".equals(id)) {
          c.drawArc(4.5f, 4.5f, 19.5f, 19.5f, -45, 270, false, p);
          c.drawLine(16.5f, 4.5f, 19.5f, 7.5f, p);
          c.drawLine(19.5f, 7.5f, 16, 8.5f, p);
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
