package app.thoughts.mobile.modules.authenticator;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ScrollView;
import java.util.function.BooleanSupplier;

/** Keeps slots fixed during a gesture so cards can animate out of the dragged card's way. */
final class AccountGrid extends ViewGroup {
  interface MoveListener {
    void moved(int from, int to);
  }

  private final int columns;
  private final int gap;
  private final int lift;
  private final int edge;
  private final BooleanSupplier beginEditing;
  private final MoveListener moved;
  private final int[] location = new int[2];
  private final Runnable edgeScroll = this::scrollAtEdge;
  private View pressedCard;
  private View draggedCard;
  private ScrollView scroll;
  private int source = -1, destination = -1;
  private float fingerX, fingerY, grabX, grabY;

  AccountGrid(
      Context context, int columns, int gap, BooleanSupplier beginEditing, MoveListener moved) {
    super(context);
    this.columns = columns;
    this.gap = gap;
    this.beginEditing = beginEditing;
    this.moved = moved;
    float density = getResources().getDisplayMetrics().density;
    this.lift = Math.round(6 * density);
    this.edge = Math.round(48 * density);
    setClipChildren(false);
    setClipToPadding(false);
    setSaveEnabled(false);
    setSaveFromParentEnabled(false);
  }

  void addCard(View card) {
    addView(card);
    card.setOnLongClickListener(
        view -> {
          if (!beginEditing.getAsBoolean()) return false;
          // Accessibility and keyboard long-clicks open edit mode without a pointer to drag.
          if (pressedCard == view && getChildCount() > 1) startDrag(view);
          return true;
        });
  }

  @Override
  protected LayoutParams generateDefaultLayoutParams() {
    return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
  }

  @Override
  protected void onMeasure(int widthSpec, int heightSpec) {
    int padL = getPaddingLeft();
    int padT = getPaddingTop();
    int padR = getPaddingRight();
    int padB = getPaddingBottom();
    int width = MeasureSpec.getSize(widthSpec);
    int innerWidth = Math.max(0, width - padL - padR);
    int height = padT;
    int count = getChildCount();
    for (int start = 0; start < count; start += columns) {
      int end = Math.min(count, start + columns);
      int rowHeight = 0;
      for (int i = start; i < end; i++) {
        View child = getChildAt(i);
        int w = MeasureSpec.makeMeasureSpec(cellWidth(innerWidth, i % columns), MeasureSpec.EXACTLY);
        child.measure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
      }
      for (int i = start; i < end; i++) {
        View child = getChildAt(i);
        if (child.getMeasuredHeight() != rowHeight)
          child.measure(
              MeasureSpec.makeMeasureSpec(child.getMeasuredWidth(), MeasureSpec.EXACTLY),
              MeasureSpec.makeMeasureSpec(rowHeight, MeasureSpec.EXACTLY));
      }
      height += rowHeight + gap;
    }
    height += padB;
    setMeasuredDimension(width, resolveSize(height, heightSpec));
  }

  private int cellWidth(int width, int column) {
    int available = Math.max(0, width - (columns - 1) * gap);
    return available * (column + 1) / columns - available * column / columns;
  }

  @Override
  protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
    int padL = getPaddingLeft();
    int padR = getPaddingRight();
    int y = getPaddingTop();
    for (int start = 0; start < getChildCount(); start += columns) {
      int x = padL;
      int end = Math.min(start + columns, getChildCount());
      for (int i = start; i < end; i++) {
        View child = getChildAt(i);
        int w = child.getMeasuredWidth();
        int h = child.getMeasuredHeight();
        int childLeft =
            getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - padR - (x - padL) - w : x;
        child.layout(childLeft, y, childLeft + w, y + h);
        x += w + gap;
      }
      y += getChildAt(start).getMeasuredHeight() + gap;
    }
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      pressedCard = findCardAt(event.getX(), event.getY());
      fingerX = event.getRawX();
      fingerY = event.getRawY();
    } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
      pressedCard = null;
      if (draggedCard != null) finishDrag(false);
    }
    boolean handled = super.dispatchTouchEvent(event);
    if (action == MotionEvent.ACTION_UP) pressedCard = null;
    return handled;
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent event) {
    return draggedCard != null;
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    if (draggedCard == null) return super.onTouchEvent(event);
    int action = event.getActionMasked();
    if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
      fingerX = event.getRawX();
      fingerY = event.getRawY();
      placeCards();
      if (action == MotionEvent.ACTION_UP) finishDrag(true);
      else scheduleEdgeScroll();
      return true;
    }
    if (action == MotionEvent.ACTION_CANCEL) {
      finishDrag(false);
      return true;
    }
    return true;
  }

  private View findCardAt(float x, float y) {
    for (int i = getChildCount() - 1; i >= 0; i--) {
      View child = getChildAt(i);
      if (x >= child.getLeft()
          && x < child.getRight()
          && y >= child.getTop()
          && y < child.getBottom()) {
        return child;
      }
    }
    return null;
  }

  private void startDrag(View card) {
    draggedCard = card;
    source = destination = indexOfChild(card);
    getLocationOnScreen(location);
    grabX = fingerX - location[0] - card.getLeft();
    grabY = fingerY - location[1] - card.getTop();
    getParent().requestDisallowInterceptTouchEvent(true);
    for (ViewParent parent = getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof ScrollView) {
        scroll = (ScrollView) parent;
        break;
      }
    }
    card.setPressed(false);
    card.setTranslationZ(lift);
    card.animate().scaleX(1.018f).scaleY(1.018f).setDuration(130).start();
  }

  private void placeCards() {
    View card = draggedCard;
    if (card == null) return;
    getLocationOnScreen(location);
    float left = fingerX - location[0] - grabX;
    float top = fingerY - location[1] - grabY;
    float x = left + card.getWidth() / 2f;
    float y = top + card.getHeight() / 2f;
    card.setTranslationX(columns == 1 ? 0 : left - card.getLeft());
    card.setTranslationY(top - card.getTop());
    int closest = source;
    float distance = Float.POSITIVE_INFINITY;
    for (int i = 0; i < getChildCount(); i++) {
      View slot = getChildAt(i);
      float dx = columns == 1 ? 0 : x - (slot.getLeft() + slot.getWidth() / 2f);
      float dy = y - (slot.getTop() + slot.getHeight() / 2f);
      float squared = dx * dx + dy * dy;
      if (squared < distance) {
        closest = i;
        distance = squared;
      }
    }
    if (closest == destination) return;
    destination = closest;
    for (int i = 0; i < getChildCount(); i++) {
      if (i == source) continue;
      int slot = i;
      if (source < i && i <= destination) slot = i - 1;
      if (destination <= i && i < source) slot = i + 1;
      View child = getChildAt(i);
      View target = getChildAt(slot);
      child
          .animate()
          .translationX(target.getLeft() - child.getLeft())
          .translationY(target.getTop() - child.getTop())
          .setDuration(165)
          .start();
    }
  }

  private void scheduleEdgeScroll() {
    removeCallbacks(edgeScroll);
    postOnAnimation(edgeScroll);
  }

  private void scrollAtEdge() {
    if (draggedCard == null || scroll == null) return;
    scroll.getLocationOnScreen(location);
    int top = location[1], bottom = top + scroll.getHeight();
    float depth =
        fingerY < top + edge
            ? fingerY - top - edge
            : fingerY > bottom - edge ? fingerY - bottom + edge : 0;
    int offset = (int) Math.max(-edge, Math.min(edge, depth)) / 4;
    if (offset == 0) return;
    int before = scroll.getScrollY();
    scroll.scrollBy(0, offset);
    if (before != scroll.getScrollY()) {
      placeCards();
      scheduleEdgeScroll();
    }
  }

  private void finishDrag(boolean apply) {
    View card = draggedCard;
    if (card == null) return;
    removeCallbacks(edgeScroll);
    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    int from = source, to = destination;
    draggedCard = null;
    scroll = null;
    boolean changed = apply && from != to;
    if (changed) {
      // Keep the moved views at their final positions while the owner saves the account order.
      moved.moved(from, to);
      if (!isAttachedToWindow()) return;
    }
    for (int i = 0; i < getChildCount(); i++) {
      View child = getChildAt(i);
      child.animate().translationX(0).translationY(0).scaleX(1).scaleY(1).setDuration(160).start();
    }
    card.setTranslationZ(0);
  }

  @Override
  protected void onDetachedFromWindow() {
    pressedCard = null;
    draggedCard = null;
    scroll = null;
    removeCallbacks(edgeScroll);
    for (int i = 0; i < getChildCount(); i++) getChildAt(i).animate().cancel();
    super.onDetachedFromWindow();
  }
}
