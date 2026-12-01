package app.thoughts.mobile.core;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;

/** Reorders rows by their handles and scrolls while a dragged row approaches an edge. */
public final class ReorderRows extends LinearLayout {
  public interface MoveListener {
    void moved(int from, int to);
  }

  private final ScrollView scroll;
  private final MoveListener listener;
  private final int touchSlop;
  private final int edge;
  private final int[] location = new int[2], viewport = new int[2];
  private final Runnable nextFrame = this::scrollDuringDrag;
  private View dragged;
  private float downY, fingerY, grabOffset;
  private int destination;
  private boolean moving;

  public ReorderRows(Context context, ScrollView scroll, MoveListener listener) {
    super(context);
    this.scroll = scroll;
    this.listener = listener;
    touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    edge = Math.round(40 * getResources().getDisplayMetrics().density);
    setOrientation(VERTICAL);
    setSaveFromParentEnabled(false);
  }

  public void addRow(View row, View handle) {
    addView(row, new LayoutParams(-1, -2));
    handle.setOnClickListener(v -> moveMenu(row, handle));
    handle.setOnTouchListener((view, event) -> handleTouch(row, view, event));
  }

  private boolean handleTouch(View row, View handle, MotionEvent event) {
    switch (event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        if (dragged != null) return false;
        dragged = row;
        destination = indexOfChild(row);
        downY = event.getRawY();
        row.getLocationOnScreen(location);
        grabOffset = downY - location[1];
        getParent().requestDisallowInterceptTouchEvent(true);
        handle.setPressed(true);
        return true;
      case MotionEvent.ACTION_MOVE:
        if (dragged != row) return true;
        fingerY = event.getRawY();
        if (!moving && getChildCount() > 1 && Math.abs(fingerY - downY) > touchSlop) {
          moving = true;
          row.setTranslationZ(edge / 5f);
          handle.setPressed(false);
        }
        if (moving) {
          positionRows();
          removeCallbacks(nextFrame);
          postOnAnimation(nextFrame);
        }
        return true;
      case MotionEvent.ACTION_UP:
        if (dragged == row) {
          boolean wasMoving = moving;
          if (moving) {
            fingerY = event.getRawY();
            positionRows();
          }
          endDrag(true);
          handle.setPressed(false);
          if (!wasMoving) handle.performClick();
        }
        return true;
      case MotionEvent.ACTION_POINTER_DOWN:
      case MotionEvent.ACTION_CANCEL:
        if (dragged == row) endDrag(false);
        handle.setPressed(false);
        return true;
      default:
        return true;
    }
  }

  private void positionRows() {
    if (!moving || dragged == null) return;
    getLocationOnScreen(location);
    int from = indexOfChild(dragged);
    int height = dragged.getHeight();
    float top = Math.max(0, Math.min(getHeight() - height, fingerY - location[1] - grabOffset));
    float center = top + height / 2f;
    destination = 0;
    for (int i = 0; i < getChildCount(); i++) {
      View sibling = getChildAt(i);
      if (sibling == dragged) continue;
      float midpoint = sibling.getTop() + sibling.getHeight() / 2f;
      // At either end the dragged row can be clamped exactly to the adjacent row.
      if (center > midpoint || (center == midpoint && i > from)) destination++;
    }
    for (int i = 0; i < getChildCount(); i++) {
      float shift = 0;
      if (i == from) shift = top - dragged.getTop();
      else if (i > from && i <= destination) shift = -height;
      else if (i < from && i >= destination) shift = height;
      getChildAt(i).setTranslationY(shift);
    }
  }

  private void scrollDuringDrag() {
    if (!moving) return;
    scroll.getLocationOnScreen(viewport);
    float top = fingerY - viewport[1], bottom = scroll.getHeight() - top;
    int direction = top < edge ? -1 : bottom < edge ? 1 : 0;
    if (direction == 0 || !scroll.canScrollVertically(direction)) return;
    float proximity = direction < 0 ? top : bottom;
    int delta = Math.max(1, Math.round((edge - Math.max(0, proximity)) / 4));
    scroll.scrollBy(0, direction * delta);
    positionRows();
    postOnAnimation(nextFrame);
  }

  private void endDrag(boolean commit) {
    if (dragged == null) return;
    removeCallbacks(nextFrame);
    View row = dragged;
    int target = destination;
    boolean drop = commit && moving;
    dragged = null;
    moving = false;
    row.setTranslationZ(0);
    for (int i = 0; i < getChildCount(); i++) getChildAt(i).setTranslationY(0);
    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    if (drop) move(row, target);
  }

  private void move(View row, int to) {
    int from = indexOfChild(row);
    if (from < 0 || from == to || to < 0 || to >= getChildCount()) return;
    removeViewAt(from);
    addView(row, to);
    listener.moved(from, to);
  }

  private void moveMenu(View row, View handle) {
    int index = indexOfChild(row);
    if (getChildCount() < 2 || index < 0) return;
    // A normal click, including TalkBack activation, offers the same ordering without a gesture.
    PopupMenu menu = new PopupMenu(getContext(), handle);
    if (index > 0)
      menu.getMenu()
          .add("上移")
          .setOnMenuItemClickListener(
              item -> {
                move(row, index - 1);
                return true;
              });
    if (index + 1 < getChildCount())
      menu.getMenu()
          .add("下移")
          .setOnMenuItemClickListener(
              item -> {
                move(row, index + 1);
                return true;
              });
    menu.show();
  }

  @Override
  protected void onDetachedFromWindow() {
    endDrag(false);
    super.onDetachedFromWindow();
  }
}
