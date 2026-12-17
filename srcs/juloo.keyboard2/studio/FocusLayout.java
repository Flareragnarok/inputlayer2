package juloo.keyboard2.studio;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.LinearLayout;

/** The keyboard's stack of parts. While the quickedit is focusing, it takes
    the taps meant for the parts (they select instead of typing), except on
    the quickedit itself, and the drags that resize them (il-013). */
public class FocusLayout extends LinearLayout
{
  public interface Catcher
  {
    /** Whether touches starting at [ev] are taken. */
    boolean catches(MotionEvent ev);
    /** A tap at [x], [y] (this view's coordinates). */
    void tapped(float x, float y);
    /** A drag starts at [x], [y]: what is there is selected. */
    void drag_started(float x, float y);
    /** The drag has gone [dx], [dy] pixels from where it started. */
    void dragged(float dx, float dy);
  }

  Catcher _catcher = null;
  boolean _caught = false;
  boolean _dragging = false;
  float _down_x, _down_y;

  public FocusLayout(Context ctx, AttributeSet attrs)
  {
    super(ctx, attrs);
  }

  public void set_catcher(Catcher c) { _catcher = c; }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent ev)
  {
    if (ev.getActionMasked() == MotionEvent.ACTION_DOWN)
      _caught = _catcher != null && _catcher.catches(ev);
    return _caught;
  }

  @Override
  public boolean onTouchEvent(MotionEvent ev)
  {
    if (!_caught)
      return super.onTouchEvent(ev);
    switch (ev.getActionMasked())
    {
      case MotionEvent.ACTION_DOWN:
        _dragging = false;
        _down_x = ev.getX();
        _down_y = ev.getY();
        break;
      case MotionEvent.ACTION_MOVE:
        float dx = ev.getX() - _down_x, dy = ev.getY() - _down_y;
        if (!_dragging)
        {
          int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
          if (dx * dx + dy * dy < slop * slop)
            break;
          _dragging = true;
          _catcher.drag_started(_down_x, _down_y);
        }
        _catcher.dragged(dx, dy);
        break;
      case MotionEvent.ACTION_UP:
        _caught = false;
        if (!_dragging)
          _catcher.tapped(ev.getX(), ev.getY());
        _dragging = false;
        break;
      case MotionEvent.ACTION_CANCEL:
        _caught = false;
        _dragging = false;
        break;
    }
    return true;
  }
}
