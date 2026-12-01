package app.thoughts.mobile;

import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

/** Injects a vertical finger gesture between visible handles in instrumentation. */
public final class DragGesture {
  private DragGesture() {}

  public static void between(Instrumentation test, View from, View to) {
    test.waitForIdleSync();
    SystemClock.sleep(250); // Allow the editor window to finish its opening animation.
    Rect start = new Rect(), end = new Rect();
    test.runOnMainSync(
        () -> {
          if (from == null
              || to == null
              || !from.getGlobalVisibleRect(start)
              || !to.getGlobalVisibleRect(end))
            throw new AssertionError("Drag handles must be visible");
          int[] onScreen = new int[2];
          from.getLocationOnScreen(onScreen);
          start.set(
              onScreen[0],
              onScreen[1],
              onScreen[0] + from.getWidth(),
              onScreen[1] + from.getHeight());
          to.getLocationOnScreen(onScreen);
          end.set(
              onScreen[0], onScreen[1], onScreen[0] + to.getWidth(), onScreen[1] + to.getHeight());
        });
    int y = end.centerY() + (end.centerY() > start.centerY() ? 12 : -12);
    long down = SystemClock.uptimeMillis();
    send(test, down, MotionEvent.ACTION_DOWN, start.centerX(), start.centerY());
    for (int step = 1; step <= 12; step++) {
      SystemClock.sleep(16);
      send(
          test,
          down,
          MotionEvent.ACTION_MOVE,
          start.centerX(),
          start.centerY() + (y - start.centerY()) * step / 12f);
    }
    send(test, down, MotionEvent.ACTION_UP, start.centerX(), y);
    test.waitForIdleSync();
  }

  private static void send(Instrumentation test, long down, int action, float x, float y) {
    MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    try {
      test.sendPointerSync(event);
    } finally {
      event.recycle();
    }
  }
}
