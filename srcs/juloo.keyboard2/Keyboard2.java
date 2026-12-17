package juloo.keyboard2;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build.VERSION;
import android.os.Handler;
import android.os.IBinder;
import android.text.InputType;
import android.util.Log;
import android.util.LogPrinter;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import juloo.cdict.Cdict;
import juloo.keyboard2.dict.Dictionaries;
import juloo.keyboard2.dict.DictionariesActivity;
import juloo.keyboard2.dict.DictionarySwitcher;
import juloo.keyboard2.dict.SupportedDictionaries;
import juloo.keyboard2.prefs.LayoutsPreference;
import juloo.keyboard2.studio.ClipKeeper;
import juloo.keyboard2.studio.Quicksbar;
import juloo.keyboard2.studio.EditStrip;
import juloo.keyboard2.studio.MemoryPane;
import juloo.keyboard2.studio.SelectionBar;
import juloo.keyboard2.studio.StudioActivity;
import juloo.keyboard2.studio.TextScope;
import juloo.keyboard2.studio.UserWords;
import juloo.keyboard2.suggestions.CandidatesView;
import juloo.keyboard2.suggestions.Suggestions;

public class Keyboard2 extends InputMethodService
  implements SharedPreferences.OnSharedPreferenceChangeListener
{
  /** The view containing the keyboard and candidates view. */
  private ViewGroup _keyboard_container_view;
  private Keyboard2View _keyboard_layout_view;
  private CandidatesView _candidates_view;
  private Quicksbar _quicksbar;
  private ClipKeeper _clip_keeper;
  /** Studio: words learned from typing; [null] when off or the phone is
      still locked (direct boot). */
  private UserWords _user_words;
  private boolean _studio_password_field = false;
  /** Where the last learned word ended, not to count it twice. */
  private int _studio_learned_at = -1;
  private final Runnable _studio_flush_words = new Runnable() {
    public void run() { if (_user_words != null) _user_words.flush(); }
  };
  private EditStrip _edit_strip;
  private SelectionBar _selection_bar;
  /** Studio: the Clipboard / Memory pane is open, in the suggestions' place. */
  private boolean _studio_memory_open = false;
  /** Studio: the item being edited with the keyboard, [null] when none. */
  private juloo.keyboard2.studio.ItemEditor _studio_edit = null;
  /** Bottom system inset (navigation bar) on Android 15+. */
  private int _studio_bottom_inset = 0;
  /** Studio: selection as last reported by the editor, for the edit strip. */
  private int _studio_sel_start = 0, _studio_sel_end = 0;
  /** The app's selection while an item is edited, given back after. */
  private int _studio_app_sel_start = 0, _studio_app_sel_end = 0;
  private Suggestions _suggestions;
  private KeyEventHandler _keyeventhandler;
  /** If not 'null', the layout to use instead of [_config.current_layout]. */
  private KeyboardData _currentSpecialLayout;
  /** Layout associated with the currently selected locale. Not 'null'. */
  private KeyboardData _localeTextLayout;
  /** Installed and current locales. */
  private Dictionaries _dictionaries;
  private ViewGroup _emojiPane = null;
  private ViewGroup _clipboard_pane = null;
  private Handler _handler;

  private Config _config;

  private FoldStateTracker _foldStateTracker;

  /** Layout currently visible before it has been modified. */
  KeyboardData current_layout_unmodified()
  {
    if (_currentSpecialLayout != null)
      return _currentSpecialLayout;
    KeyboardData layout = null;
    int layout_i = _config.get_current_layout();
    if (layout_i >= _config.layouts.size())
      layout_i = 0;
    if (layout_i < _config.layouts.size())
      layout = _config.layouts.get(layout_i);
    if (layout == null)
      layout = _localeTextLayout;
    return layout;
  }

  /** Layout currently visible. */
  KeyboardData current_layout()
  {
    if (_currentSpecialLayout != null)
      return _currentSpecialLayout;
    return LayoutModifier.modify_layout(current_layout_unmodified());
  }

  void setTextLayout(int l)
  {
    _config.set_current_layout(l);
    _currentSpecialLayout = null;
    // The active dictionary depends on the current layout.
    refresh_current_dictionary();
    refresh_candidates_view();
    _keyboard_layout_view.setKeyboard(current_layout());
  }

  void incrTextLayout(int delta)
  {
    int s = _config.layouts.size();
    setTextLayout((_config.get_current_layout() + delta + s) % s);
  }

  void setSpecialLayout(KeyboardData l)
  {
    _currentSpecialLayout = l;
    _keyboard_layout_view.setKeyboard(l);
  }

  KeyboardData loadLayout(int layout_id)
  {
    return KeyboardData.load(getResources(), layout_id);
  }

  /** Load a layout that contains a numpad. */
  KeyboardData loadNumpad(int layout_id)
  {
    return LayoutModifier.modify_numpad(KeyboardData.load(getResources(), layout_id),
        current_layout_unmodified());
  }

  KeyboardData loadNumericLayout()
  {
    return loadNumpad(_config.orientation_landscape ?
        R.xml.numeric_landscape : R.xml.numeric);
  }

  KeyboardData loadPinentry(int layout_id)
  {
    return LayoutModifier.modify_pinentry(KeyboardData.load(getResources(), layout_id),
        current_layout_unmodified());
  }

  @Override
  public void onCreate()
  {
    super.onCreate();
    // Studio: crashes are kept, to be copied from Studio.
    juloo.keyboard2.studio.CrashLog.install(this);
    SharedPreferences prefs = DirectBootAwarePreferences.get_shared_preferences(this);
    juloo.keyboard2.studio.Renames.migrate(prefs); // il-007, before anything reads them
    _handler = new Handler(getMainLooper());
    _behaviours = new juloo.keyboard2.studio.Behaviours(new juloo.keyboard2.studio.Behaviours.Host() {
      public void revert(String sw, Object prior) { switch_back(sw, prior); }
      public Object state(String sw) { return switch_state(sw); }
      public Object later(Runnable r, long ms) { _handler.postDelayed(r, ms); return r; }
      public void cancel(Object h) { _handler.removeCallbacks((Runnable)h); }
    });
    _foldStateTracker = new FoldStateTracker(this);
    _dictionaries = Dictionaries.instance(this);
    // Studio: heights out of range (build 61's endless growth) are repaired
    // before they are read, keeping everything else.
    try { juloo.keyboard2.studio.Heights.check(prefs); }
    catch (Throwable e) { Log.e("Keyboard2", "Heights.check", e); }
    Config.initGlobalConfig(prefs, getResources(),
        _foldStateTracker.isUnfolded(), _dictionaries);
    _config = Config.globalConfig();
    Receiver recvr = this.new Receiver();
    _suggestions = new Suggestions(recvr, _config);
    _keyeventhandler = new KeyEventHandler(recvr, _suggestions);
    KeyValue.Stateful._handler = recvr;
    _config.handler = _keyeventhandler;
    prefs.registerOnSharedPreferenceChangeListener(this);
    Logs.set_debug_logs(getResources().getBoolean(R.bool.debug_logs));
    refreshSubtypeImm();
    create_keyboard_view();
    ClipboardHistoryService.on_startup(this, _keyeventhandler);
    _clip_keeper = ClipKeeper.start(this, prefs);
    _suggestions.prev_word = new Suggestions.PrevWord() {
      public String prev_word() { return studio_word_before_cursor(); }
    };
    _foldStateTracker.setChangedCallback(() -> { refresh_config(); });
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    if (_user_words != null)
      _user_words.flush();

    _foldStateTracker.close();
  }

  private void create_keyboard_view()
  {
    _keyboard_container_view = (ViewGroup)inflate_view(R.layout.keyboard);
    _keyboard_layout_view = (Keyboard2View)_keyboard_container_view.findViewById(R.id.keyboard_view);
    _candidates_view = (CandidatesView)_keyboard_container_view.findViewById(R.id.candidates_view);
    _quicksbar = (Quicksbar)_keyboard_container_view.findViewById(R.id.quicksbar);
    // The quickedit's focus: taps on the parts select them.
    ((juloo.keyboard2.studio.FocusLayout)_keyboard_container_view).set_catcher(
        new juloo.keyboard2.studio.FocusLayout.Catcher() {
          public boolean catches(MotionEvent ev)
          {
            return _quicksbar.focusing() && !on_view(_quicksbar.quick_edit_view(), ev);
          }
          public void tapped(float x, float y) { focus_tapped(x, y); }
          // Pulling what was grabbed resizes it (il-013).
          public void drag_started(float x, float y)
          {
            focus_tapped(x, y);
            _quicksbar.drag_started();
          }
          public void dragged(float dx, float dy)
          {
            _quicksbar.dragged(dx, dy, _keyboard_layout_view.studio_key_unit());
          }
        });
    _keyboard_container_view.findViewById(R.id.corner_clipboard)
      .setOnClickListener(new View.OnClickListener() {
        public void onClick(View _v) { open_memory_pane(false); }
      });
    setup_corner_icon_label(R.id.corner_clipboard, "switch_clipboard");
    _edit_strip = (EditStrip)_keyboard_container_view.findViewById(R.id.edit_strip);
    _edit_strip.setup(new EditStrip.Listener() {
      public InputConnection input() { return getCurrentInputConnection(); }
      public String app()
      {
        EditorInfo info = getCurrentInputEditorInfo();
        return (info == null) ? null : info.packageName;
      }
      public int sel_start() { return _studio_sel_start; }
      public int sel_end() { return _studio_sel_end; }
      public void open_studio() { start_activity(StudioActivity.class); }
      public void open_editor(String type, String name)
      {
        Intent i = new Intent(Keyboard2.this, StudioActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        i.putExtra(StudioActivity.EXTRA_EDIT_TYPE, type);
        if (name != null)
          i.putExtra(StudioActivity.EXTRA_EDIT_NAME, name);
        startActivity(i);
      }
      public void pinned(String text)
      {
        _selection_bar.set_pinned(text);
        apply_bottom_inset();
      }
      public void relayout() { _keyboard_layout_view.setKeyboard(current_layout()); }
      public void written(String text) { studio_learn_written(text); }
      public void preview(String text)
      {
        _selection_bar.set_preview(text);
        apply_bottom_inset();
      }
    }, Config.globalPrefs());
    _selection_bar = (SelectionBar)_keyboard_container_view.findViewById(R.id.selection_bar);
    _selection_bar.setup(new SelectionBar.Listener() {
      public void select_pinned() { _edit_strip.select_pinned(); }
      public void unpin() { _edit_strip.unpin(); }
    });
    memory_pane().set_listener(new MemoryPane.Listener() {
      public void close() { close_memory_pane(); }
      public void edit_started(juloo.keyboard2.studio.ItemEditor e)
      {
        // The app's selection is set aside; the keyboard follows the item.
        _studio_app_sel_start = _studio_sel_start;
        _studio_app_sel_end = _studio_sel_end;
        _studio_edit = e;
        studio_selection_changed(e.sel_start(), e.sel_end());
      }
      public void edit_ended()
      {
        _studio_edit = null;
        studio_selection_changed(_studio_app_sel_start, _studio_app_sel_end);
      }
      public void edit_changed(int sel_start, int sel_end)
      {
        studio_selection_changed(sel_start, sel_end);
      }
    });
    _keyboard_container_view.findViewById(R.id.corner_memory)
      .setOnClickListener(new View.OnClickListener() {
        public void onClick(View _v) { open_memory_pane(true); }
      });
    _quicksbar.setup(new Quicksbar.Listener() {
      public void quick_key(KeyValue kv)
      {
        _keyeventhandler.key_down(kv, false);
        _keyeventhandler.key_up(kv, Pointers.Modifiers.EMPTY);
      }
      public void open_studio() { start_activity(StudioActivity.class); }
      public void open_dictionaries() { launch_dictionaries_activity(); }
      public void behave(String base, juloo.keyboard2.studio.Behaviours.Spec spec) { Keyboard2.this.behave(base, spec); }
      public void highlight(int target) { highlight_container(target); }
      public int keyboard_rows() { return _keyboard_layout_view.studio_row_count(); }
      public List<KeyboardData> layouts()
      {
        // "System" shows as the layout it picks.
        List<KeyboardData> l = new ArrayList<KeyboardData>();
        for (KeyboardData k : _config.layouts)
          l.add((k == null) ? _localeTextLayout : k);
        return l;
      }
      public int current_layout() { return _config.get_current_layout(); }
      public void select_layout(int i) { setTextLayout(i); }
      public KeyboardData shown_keyboard() { return _keyboard_layout_view.studio_keyboard(); }
      public void focus_changed() { draw_focus(); }
      public void open_add_key(String layout, List<List<String>> rows, int row, int pos)
      {
        Intent i = new Intent(Keyboard2.this, StudioActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        org.json.JSONArray a = new org.json.JSONArray();
        for (List<String> r : rows)
          a.put(new org.json.JSONArray(r));
        i.putExtra(StudioActivity.EXTRA_ADD_LAYOUT, layout);
        i.putExtra(StudioActivity.EXTRA_ADD_ROWS, a.toString());
        i.putExtra(StudioActivity.EXTRA_ADD_ROW, row);
        i.putExtra(StudioActivity.EXTRA_ADD_POS, pos);
        startActivity(i);
      }
      public void open_key_editor_at(int row, int pos)
      {
        KeyboardData kw = _keyboard_layout_view.studio_keyboard();
        if (kw != null && row >= 0 && row < kw.rows.size()
            && pos >= 0 && pos < kw.rows.get(row).keys.size())
          open_key_editor(kw, kw.rows.get(row).keys.get(pos));
      }
      public void toggle_layout_mode() { set_layout_mode(!_layout_mode); }
      public boolean layout_mode() { return _layout_mode; }
    }, Config.globalPrefs());
    _keyboard_layout_view.studio_hold = new Keyboard2View.KeyPicker() {
      public void key_picked(KeyboardData kw, KeyboardData.Key k) { open_key_editor(kw, k); }
    };
    _keyboard_layout_view.studio_bottom = new Keyboard2View.BottomInsetTaker() {
      public boolean takes_bottom_inset() { return bottom_container() != _keyboard_layout_view; }
      public void set_bottom_inset(int px)
      {
        _studio_bottom_inset = px;
        apply_bottom_inset();
      }
    };
  }

  /** Studio: load the learned words, when learning is on and the phone is
      unlocked (credential storage). */
  private void studio_load_words()
  {
    boolean on = Config.globalPrefs().getBoolean(UserWords.KEY_LEARN, true);
    if (!on)
      _user_words = null;
    else if (_user_words == null)
    {
      try
      {
        _user_words = new UserWords(new java.io.File(getFilesDir(), "user_words.json"));
      }
      catch (Exception _e) { _user_words = null; }
    }
    _suggestions.user_words = _user_words;
  }

  /** Studio: a word was just finished (a separator typed after it): learn
      it, with the word before it. */
  private void studio_learn(int cursor)
  {
    if (_user_words == null || _studio_password_field)
      return;
    InputConnection ic = getCurrentInputConnection();
    if (ic == null)
      return;
    CharSequence cs = ic.getTextBeforeCursor(96, 0);
    if (cs == null || cs.length() < 3)
      return;
    String t = cs.toString();
    java.util.regex.Matcher m = STUDIO_FINISHED_WORD.matcher(t);
    if (!m.find())
      return;
    // The word's end, absolute, so a word is counted once.
    int end = cursor - (t.length() - m.end(2));
    if (end == _studio_learned_at)
      return;
    _studio_learned_at = end;
    String prev = (m.group(1) == null) ? null : m.group(1);
    _user_words.learn(m.group(2), prev);
    _handler.removeCallbacks(_studio_flush_words);
    _handler.postDelayed(_studio_flush_words, 3000);
  }

  /** "prev word" + separators at the end; separators: spaces and
      punctuation. */
  private static final java.util.regex.Pattern STUDIO_FINISHED_WORD =
    java.util.regex.Pattern.compile(
        "(?:([\\p{L}\\p{M}\\p{N}'’_]+)[^\\p{L}\\p{M}\\p{N}'’_\\n]+)?([\\p{L}\\p{M}\\p{N}'’_]+)[\\s.,!?;:)\\]}\"]+$");

  /** Studio: the last whole word before the cursor, [null] if none. */
  private String studio_word_before_cursor()
  {
    InputConnection ic = getCurrentInputConnection();
    CharSequence cs = (ic == null) ? null : ic.getTextBeforeCursor(64, 0);
    if (cs == null)
      return null;
    java.util.regex.Matcher m = STUDIO_PREV_WORD.matcher(cs);
    return m.find() ? m.group(1) : null;
  }

  private static final java.util.regex.Pattern STUDIO_PREV_WORD =
    java.util.regex.Pattern.compile("([\\p{L}\\p{M}\\p{N}'’_]+)[^\\p{L}\\p{M}\\p{N}'’_]+$");

  /** Studio: words written in typing in format, kept as written. */
  private void studio_learn_written(String text)
  {
    if (_user_words == null || _studio_password_field || text == null)
      return;
    int[] u = TextScope.WORD.next_unit(text, 0);
    while (u != null)
    {
      _user_words.learn_written(text.substring(u[0], u[1]));
      u = TextScope.WORD.next_unit(text, u[1]);
    }
    _handler.removeCallbacks(_studio_flush_words);
    _handler.postDelayed(_studio_flush_words, 3000);
  }

  /** Studio: [code] with Ctrl (and Shift), e.g. Ctrl+Z to undo. */
  private void send_ctrl_key(int code, boolean shift)
  {
    InputConnection ic = getCurrentInputConnection();
    if (ic == null)
      return;
    int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
      | (shift ? KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0);
    long now = android.os.SystemClock.uptimeMillis();
    ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
    ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
  }

  /** Studio: the containers, by their name in [StudioConfig.order]. */
  private View container(String name)
  {
    switch (name)
    {
      case "quicksbar": return _quicksbar;
      case "selection": return _selection_bar;
      case "suggestions": return _keyboard_container_view.findViewById(R.id.candidates_frame);
      case "keyboard": return _keyboard_layout_view;
      default: return _edit_strip;
    }
  }

  /** Studio: stack the containers in the order the quickedit gave them. */
  private void apply_container_order()
  {
    ViewGroup c = _keyboard_container_view;
    boolean same = true;
    int i = 0;
    for (String n : _config.studio.order)
      if (c.getChildAt(i++) != container(n))
        same = false;
    if (same)
    {
      apply_bottom_inset(); // Visibilities may have changed.
      return;
    }
    for (String n : _config.studio.order)
    {
      View v = container(n);
      c.removeView(v);
      c.addView(v);
    }
    apply_bottom_inset();
  }

  /** Studio: the lowest visible container, which gets the navigation bar's
      space below it. */
  private View bottom_container()
  {
    ViewGroup c = _keyboard_container_view;
    for (int i = c.getChildCount() - 1; i >= 0; i--)
      if (c.getChildAt(i).getVisibility() == View.VISIBLE)
        return c.getChildAt(i);
    return _keyboard_layout_view;
  }

  private void apply_bottom_inset()
  {
    View bottom = bottom_container();
    boolean strip = (bottom == _edit_strip);
    _edit_strip.set_bottom_inset(strip ? _studio_bottom_inset : 0);
    int pad = (bottom == _keyboard_layout_view || strip) ? 0 : _studio_bottom_inset;
    _keyboard_container_view.setPadding(0, 0, 0, pad);
  }

  /** Studio: a see-through shortcut on the suggestion bar, showing the icon
      of key [key_name]. */
  private void setup_corner_icon_label(int id, String key_name)
  {
    final KeyValue kv = KeyValue.getKeyByName(key_name);
    TextView v = (TextView)_keyboard_container_view.findViewById(id);
    v.setText(kv.getString());
    if (kv.hasFlagsAny(KeyValue.FLAG_KEY_FONT))
      v.setTypeface(Theme.getKeyFont(this));
  }

  /** Studio: the Clipboard / Memory pane replaces upstream's clipboard pane.
      Opens on the Memory tab if [memory]. */
  private void open_memory_pane(boolean memory)
  {
    MemoryPane p = memory_pane();
    // The icon of the tab already open closes it.
    if (_studio_memory_open && p.memory_tab() == memory)
    {
      close_memory_pane();
      return;
    }
    p.show(memory);
    _studio_memory_open = true;
    refresh_candidates_view();
  }

  /** Corner icons' see-through, as in the studio_corner_icon style. */
  private static final float STUDIO_CORNER_ALPHA = 0.55f;

  /** Studio: the icon of the open tab lights up (a blue highlight behind
      it, fully drawn); the other stays see-through. */
  private void light_corner_icon(int id, boolean lit)
  {
    View v = _keyboard_container_view.findViewById(id);
    v.setAlpha(lit ? 1f : STUDIO_CORNER_ALPHA);
    if (!lit)
    {
      v.setBackground(null);
      return;
    }
    GradientDrawable d = new GradientDrawable();
    d.setColor(0x663399ff);
    d.setStroke((int)(1.5f * getResources().getDisplayMetrics().density), 0xcc3399ff);
    d.setCornerRadius(6 * getResources().getDisplayMetrics().density);
    v.setBackground(d);
  }

  private MemoryPane memory_pane()
  {
    return (MemoryPane)_keyboard_container_view.findViewById(R.id.memory_pane_inline);
  }

  private void close_memory_pane()
  {
    // An edit in progress is cancelled, the bar's item forgotten.
    memory_pane().closed();
    _studio_memory_open = false;
    refresh_candidates_view();
  }

  /** Studio: while editing a Memory or clipboard item, the keyboard types
      into it instead of the app. */
  @Override
  public InputConnection getCurrentInputConnection()
  {
    if (_studio_edit != null)
      return _studio_edit;
    return super.getCurrentInputConnection();
  }

  /** Studio: layout mode, from the quicksbar. Tapping a key opens it in
      Studio's key editor instead of typing. */
  private boolean _layout_mode = false;

  private void set_layout_mode(boolean on)
  {
    _layout_mode = on;
    if (!on && _behaviours != null)
      _behaviours.cancel("layout_mode"); // left it: nothing to switch back
    _keyboard_layout_view.studio_key_picker = !on ? null :
      new Keyboard2View.KeyPicker() {
        public void key_picked(KeyboardData kw, KeyboardData.Key k)
        {
          open_key_editor(kw, k);
        }
      };
    if (VERSION.SDK_INT >= 23)
    {
      GradientDrawable d = null;
      if (on)
      {
        d = new GradientDrawable();
        d.setColor(0x1833cc66);
        d.setStroke((int)(2 * getResources().getDisplayMetrics().density), 0xcc33cc66);
      }
      _keyboard_layout_view.setForeground(d);
    }
    _quicksbar.refresh(_config);
  }

  private void open_key_editor(KeyboardData kw, KeyboardData.Key k)
  {
    _behaviours.edited(); // il-005: one key edit is one use of edit mode / repeat off
    String layout = juloo.keyboard2.studio.KeyMap.layout_key(kw);
    juloo.keyboard2.studio.KeyMap km = (_config.studio.keymap != null)
      ? _config.studio.keymap : juloo.keyboard2.studio.KeyMap.of_json(null);
    Intent i = new Intent(this, StudioActivity.class);
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    i.putExtra(StudioActivity.EXTRA_KEY_LAYOUT, layout);
    i.putExtra(StudioActivity.EXTRA_KEY_ID, km.id_of(layout, k));
    i.putExtra(StudioActivity.EXTRA_KEY_NAMES, juloo.keyboard2.studio.KeyMap.names_of(k));
    // Every key of the layout, for "Swap with another key".
    ArrayList<String> ids = new ArrayList<String>();
    ArrayList<String> names = new ArrayList<String>();
    for (KeyboardData.Row r : kw.rows)
      for (KeyboardData.Key o : r.keys)
        if (o != k && o.keys[0] != null)
        {
          ids.add(km.id_of(layout, o));
          names.addAll(Arrays.asList(juloo.keyboard2.studio.KeyMap.names_of(o)));
        }
    float row_width = 0;
    for (KeyboardData.Row r : kw.rows)
      if (r.keys.contains(k))
        row_width = r.keysWidth;
    i.putExtra(StudioActivity.EXTRA_KEY_WIDTH, k.width);
    i.putExtra(StudioActivity.EXTRA_ROW_WIDTH, row_width);
    i.putExtra(StudioActivity.EXTRA_KEYBOARD_WIDTH, kw.keysWidth);
    i.putExtra(StudioActivity.EXTRA_KEY_ALL_IDS, ids.toArray(new String[0]));
    i.putExtra(StudioActivity.EXTRA_KEY_ALL_NAMES, names.toArray(new String[0]));
    startActivity(i);
  }

  /** il-005: switching keys and how they switch back (Studio → Keys). */
  private juloo.keyboard2.studio.Behaviours _behaviours;

  /** il-005: a switching key fired ([spec] null: its default from Studio →
      Keys): switch, then let [_behaviours] arm the way back. */
  void behave(String base, juloo.keyboard2.studio.Behaviours.Spec spec)
  {
    if (spec == null)
      spec = juloo.keyboard2.studio.Behaviours.default_of(juloo.keyboard2.studio.Behaviours
          .parse_defaults(Config.globalPrefs().getString(juloo.keyboard2.studio.Behaviours.PREF, "{}")), base);
    juloo.keyboard2.studio.Behaviours.Capable cap = juloo.keyboard2.studio.Behaviours.capable(base);
    // A page's key pressed while that page shows: the way back.
    if (cap != null && cap.page && base.equals(_special_switch))
    {
      do_switch(base, true);
      _behaviours.left_page();
      return;
    }
    Object prior = switch_state(base);
    do_switch(base, false);
    _behaviours.switched(base, spec, prior);
  }

  /** The page shown by do_switch, by its switch name; null for the letters
      or a page shown another way. */
  private String _special_switch = null;

  /** What a toggle is at now, so a behaviour can switch back to it. */
  Object switch_state(String sw)
  {
    switch (sw)
    {
      case "studio_toggle_repeat": case "toggle_repeat": return _config.keyrepeat_enabled;
      case "studio_backspace_toggle": return EditStrip.forward_delete;
      case "split_backspace": return _config.studio.split_backspace;
      case "layout_mode": return _layout_mode;
      default: return null;
    }
  }

  /** Back to [prior] (a toggle), or to the letters (a page). Nothing
      happens when the state is already [prior]: the owner may have switched
      back by hand meanwhile. */
  void switch_back(String sw, Object prior)
  {
    Object now = switch_state(sw);
    if (now != null && now.equals(prior))
      return;
    do_switch(sw, true);
  }

  /** The switches themselves. [back]: switching back; a page goes back to
      the letters, a toggle toggles. */
  void do_switch(String sw, boolean back)
  {
    switch (sw)
    {
      case "studio_toggle_repeat": case "toggle_repeat":
      {
        boolean on = !_config.keyrepeat_enabled;
        Config.globalPrefs().edit().putBoolean("keyrepeat_enabled", on).apply();
        android.widget.Toast.makeText(this, on ? "Key repeat on"
            : "Key repeat off: hold a key to edit it", android.widget.Toast.LENGTH_SHORT).show();
        break;
      }
      case "studio_backspace_toggle":
        EditStrip.forward_delete = !EditStrip.forward_delete;
        _keyboard_layout_view.setKeyboard(current_layout());
        break;
      case "split_backspace":
      {
        boolean on = !_config.studio.split_backspace;
        Config.globalPrefs().edit().putBoolean(juloo.keyboard2.studio.StudioConfig.KEY_SPLIT_BACKSPACE, on).apply();
        android.widget.Toast.makeText(this, on ? "Backspace split: ⌫ ⌦" : "Backspace whole",
            android.widget.Toast.LENGTH_SHORT).show();
        break;
      }
      case "layout_mode":
        set_layout_mode(!_layout_mode);
        break;
      case "switch_numeric": case "il_symbols": case "il_symbols_more": case "switch_greekmath":
        _special_switch = back ? null : sw;
        if (back)
        {
          _currentSpecialLayout = null;
          _keyboard_layout_view.setKeyboard(current_layout());
        }
        else if (sw.equals("switch_numeric"))
          setSpecialLayout(loadNumericLayout());
        else if (sw.equals("il_symbols"))
          setSpecialLayout(LayoutModifier.modify_symbols(loadLayout(R.xml.il_symbols)));
        else if (sw.equals("il_symbols_more"))
          setSpecialLayout(LayoutModifier.modify_symbols(loadLayout(R.xml.il_symbols_more)));
        else
          setSpecialLayout(loadNumpad(R.xml.greekmath));
        break;
      default:
        if (sw.startsWith(juloo.keyboard2.studio.Behaviours.LAYOUT_PREFIX))
        {
          // il-006: a layout from the layout editor, shown as drawn.
          _special_switch = back ? null : sw;
          if (back)
          {
            _currentSpecialLayout = null;
            _keyboard_layout_view.setKeyboard(current_layout());
            break;
          }
          String n = sw.substring(juloo.keyboard2.studio.Behaviours.LAYOUT_PREFIX.length());
          KeyboardData kd = load_saved_layout(n);
          if (kd != null)
            setSpecialLayout(kd);
          else
          {
            _special_switch = null;
            android.widget.Toast.makeText(this, "No layout \"" + n + "\" (Studio → Layout editor)",
                android.widget.Toast.LENGTH_SHORT).show();
          }
        }
        break;
    }
  }

  /** il-006: a saved layout as the keyboard loads it; null if none or broken. */
  KeyboardData load_saved_layout(String name)
  {
    try
    {
      juloo.keyboard2.studio.Module m = new juloo.keyboard2.studio.ModuleStore(Config.globalPrefs()).get("layout", name);
      if (m == null)
        return null;
      return KeyboardData.load_string(juloo.keyboard2.studio.LayoutDoc.of_json(name, m.json).xml());
    }
    catch (Exception e)
    {
      Logs.exn("Saved layout " + name, e);
      return null;
    }
  }

  /** il-006: what the keyboard shows, for the layout editor's "start from the
      keyboard as you use it" (written when it changes). */
  private KeyboardData _snapshot_of = null;

  void snapshot_layout()
  {
    try
    {
      KeyboardData kw = current_layout();
      if (kw == null || kw == _snapshot_of)
        return;
      _snapshot_of = kw;
      String j = juloo.keyboard2.studio.LayoutDoc.of_keyboard(kw, "snapshot").json().toString();
      SharedPreferences p = Config.globalPrefs();
      if (!j.equals(p.getString(SNAPSHOT_PREF, "")))
        p.edit().putString(SNAPSHOT_PREF, j).apply();
    }
    catch (Throwable e)
    {
      Logs.exn("Layout snapshot", e instanceof Exception ? (Exception)e : new Exception(e));
    }
  }

  public static final String SNAPSHOT_PREF = "studio_layout_snapshot";

  /** il-004: the app an app key just opened, until when the keyboard
      brings itself back up there. */
  private String _reshow_pkg = null;
  private long _reshow_until = 0;
  static final long RESHOW_MS = 5000;

  /** il-004: open [app] the way the launcher does, so a running app comes
      back to the front as it was (its own task), with the key's extras.
      The keyboard stays open (owner, 2026-11-06): Android hides it when
      the other app takes focus, so when that app's window connects to the
      keyboard, the keyboard asks to be shown again (onStartInput). The
      keyboard never sends anything to the app beyond the extras. */
  void open_app(KeyValue.App app)
  {
    Intent i = getPackageManager().getLaunchIntentForPackage(app.package_name());
    if (i == null)
    {
      android.widget.Toast.makeText(this, app.package_name() + " is not installed",
          android.widget.Toast.LENGTH_SHORT).show();
      return;
    }
    for (java.util.Map.Entry<String, String> e : app.extras().entrySet())
      i.putExtra(e.getKey(), e.getValue());
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    try
    {
      _reshow_pkg = app.package_name();
      _reshow_until = android.os.SystemClock.uptimeMillis() + RESHOW_MS;
      startActivity(i);
    }
    catch (RuntimeException e)
    {
      android.widget.Toast.makeText(this, "Can't open " + app.package_name() + ": " + e.getMessage(),
          android.widget.Toast.LENGTH_SHORT).show();
    }
  }

  /** Studio: whether [ev] is on [v]. */
  static boolean on_view(View v, MotionEvent ev)
  {
    if (v == null)
      return false;
    int[] p = new int[2];
    v.getLocationOnScreen(p);
    float x = ev.getRawX(), y = ev.getRawY();
    return x >= p[0] && x < p[0] + v.getWidth() && y >= p[1] && y < p[1] + v.getHeight();
  }

  /** Studio: a tap while the quickedit focuses: which part, row and key. */
  private void focus_tapped(float x, float y)
  {
    ViewGroup c = _keyboard_container_view;
    View[] parts = {
      _quicksbar,
      c.findViewById(R.id.candidates_frame),
      _keyboard_layout_view,
      _edit_strip,
      _selection_bar };
    for (int t = 0; t < parts.length; t++)
    {
      View v = parts[t];
      if (v.getVisibility() != View.VISIBLE || y < v.getTop() || y >= v.getBottom())
        continue;
      int row = -1, pos = -1;
      if (v == _keyboard_layout_view)
      {
        row = _keyboard_layout_view.studio_row_at(y - v.getTop());
        pos = _keyboard_layout_view.studio_key_at(row, x - v.getLeft());
      }
      _quicksbar.tapped(t, row, pos);
      return;
    }
  }

  /** Studio: outlines for the quickedit's focus. */
  private void draw_focus()
  {
    int layer = _quicksbar.layer();
    if (VERSION.SDK_INT >= 23)
    {
      GradientDrawable d = null;
      if (layer == Quicksbar.LAYER_WHOLE)
      {
        d = new GradientDrawable();
        d.setColor(0x143399ff);
        d.setStroke((int)(2 * getResources().getDisplayMetrics().density), 0xcc3399ff);
      }
      _keyboard_container_view.setForeground(d);
    }
    int row = -1, pos = -1;
    boolean all = false;
    if (layer == Quicksbar.LAYER_COMPONENTS || layer == Quicksbar.LAYER_ITEMS)
    {
      row = _quicksbar.sel_row();
      pos = (layer == Quicksbar.LAYER_ITEMS) ? _quicksbar.sel_pos() : -1;
      all = (row < 0);
    }
    _keyboard_layout_view.studio_focus(row, pos, all);
  }

  /** Studio: outline the container the quicksbar's quickedit resizes. */
  private void highlight_container(int target)
  {
    if (VERSION.SDK_INT < 23)
      return;
    // The selection bar shows while it is being placed, even if empty.
    _selection_bar.set_placing(target == Quicksbar.TARGET_SELECTION_BAR);
    // Rows are outlined inside the keyboard.
    _keyboard_layout_view.studio_highlight_row(
        (target >= Quicksbar.TARGET_ROWS) ? target - Quicksbar.TARGET_ROWS : -1);
    View[] views = {
      _quicksbar,
      _keyboard_container_view.findViewById(R.id.candidates_frame),
      _keyboard_layout_view,
      _edit_strip,
      _selection_bar };
    for (int i = 0; i < views.length; i++)
    {
      Drawable fg = null;
      if (i == target)
      {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x223399ff);
        d.setStroke((int)(2 * getResources().getDisplayMetrics().density), 0xcc3399ff);
        fg = d;
      }
      views[i].setForeground(fg);
    }
  }

  InputMethodManager get_imm()
  {
    return (InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
  }

  private void refreshSubtypeImm()
  {
    _config.shouldOfferVoiceTyping = true;
    KeyboardData default_layout = null;
    _config.device_locales = DeviceLocales.load(this);
    if (_config.device_locales.default_ != null)
    {
      String layout_name = Config.own_layout(_config.device_locales.default_.lang_tag,
          _config.device_locales.default_.default_layout);
      if (layout_name != null)
        default_layout = LayoutsPreference.layout_of_string(getResources(), layout_name);
    }
    _config.extra_keys_subtype = _config.device_locales.extra_keys();
    if (default_layout == null)
      default_layout = loadLayout(R.xml.il_qwerty);
    _localeTextLayout = default_layout;
  }

  private void refresh_current_dictionary()
  {
    _config.should_show_dictionary_switch =
      (_config.device_locales.installed.size() > 0);
    String dict_name = _dictionaries.get_selected(_config);
    if (dict_name == null)
      dict_name = (_config.device_locales.default_ != null) ?
        _config.device_locales.default_.dictionary : null;
    _dictionaries.set_current_dictionary(_config, dict_name);
    _config.current_dictionary_name =
      SupportedDictionaries.get(getResources()).get_display_name(dict_name);
  }

  /** Remember and apply the dictionary chosen by the user for the current
      context. */
  private void select_dictionary(String dict_name)
  {
    _dictionaries.set_selected(_config, dict_name);
    refresh_current_dictionary();
    refresh_candidates_view();
  }

  private void refresh_candidates_view()
  {
    boolean should_show =
      _config.suggestions_enabled
      && _config.editor_config.should_show_candidates_view
      && !_config.split_layout;
    if (should_show)
    {
      _candidates_view.refresh_config(_config);
      _keyeventhandler.dictionary_changed();
    }
    // Studio: the Clipboard / Memory pane takes the suggestions' place.
    boolean pane = _studio_memory_open;
    _candidates_view.setVisibility(should_show && !pane ? View.VISIBLE : View.GONE);
    _keyboard_container_view.findViewById(R.id.candidates_frame)
      .setVisibility(should_show || pane ? View.VISIBLE : View.GONE);
    // The corner icons stay, over the pane: the open tab's icon closes it,
    // the other switches tabs. The open tab's icon is fully drawn.
    memory_pane().setVisibility(pane ? View.VISIBLE : View.GONE);
    boolean mem = pane && memory_pane().memory_tab();
    light_corner_icon(R.id.corner_clipboard, pane && !mem);
    light_corner_icon(R.id.corner_memory, mem);
    _quicksbar.refresh(_config);
    _edit_strip.refresh(_config);
    _selection_bar.refresh(_config);
    apply_container_order();
  }

  /** Might re-create the keyboard view. [_keyboard_layout_view.setKeyboard()] and
      [setInputView()] must be called soon after. */
  private void refresh_config()
  {
    int prev_theme = _config.theme;
    _config.refresh(getResources(), _foldStateTracker.isUnfolded(), _dictionaries);
    refresh_current_dictionary();
    // Refreshing the theme config requires re-creating the views
    if (prev_theme != _config.theme)
    {
      create_keyboard_view();
      _emojiPane = null;
      _clipboard_pane = null;
      setInputView(_keyboard_container_view);
    }
    // Set keyboard background opacity
    Drawable bg = _keyboard_container_view.getBackground().mutate();
    bg.setAlpha(_config.keyboardOpacity);
    _keyboard_container_view.setBackground(bg);
    _keyboard_layout_view.reset();
    refresh_candidates_view();
  }

  private KeyboardData refresh_special_layout()
  {
    if (_config.editor_config.numeric_layout)
    {
      switch (_config.selected_number_layout)
      {
        case PIN:
          return loadPinentry(_config.orientation_landscape ?
              R.xml.pin_landscape : R.xml.pin);
        case NUMBER:
          return loadNumericLayout();
      }
    }
    return null;
  }

  /** il-004: the app opened by an app key connected: bring the keyboard
      back up in it, once. */
  @Override
  public void onStartInput(EditorInfo attr, boolean restarting)
  {
    super.onStartInput(attr, restarting);
    String pkg = _reshow_pkg;
    if (pkg == null || attr == null || !pkg.equals(attr.packageName))
      return;
    _reshow_pkg = null;
    if (android.os.SystemClock.uptimeMillis() > _reshow_until || VERSION.SDK_INT < 28)
      return;
    // Posted: the new client is bound once onStartInput returns.
    _handler.post(new Runnable() {
      public void run() { requestShowSelf(0); }
    });
  }

  @Override
  public void onStartInputView(EditorInfo info, boolean restarting)
  {
    _config.editor_config.refresh(info, getResources());
    refresh_config();
    _behaviours.left_page(); // a new field: pages waiting to switch back are moot
    _special_switch = null;
    _currentSpecialLayout = refresh_special_layout();
    _keyboard_layout_view.setKeyboard(current_layout());
    _keyeventhandler.started(_config);
    _quicksbar.reset_target();
    // A new field: no pane, no item being edited.
    memory_pane().closed();
    _studio_memory_open = false;
    _clip_keeper.editor_started(info);
    studio_load_words();
    _studio_password_field = ClipKeeper.is_password_field(info);
    _studio_learned_at = -1;
    _studio_sel_start = info.initialSelStart;
    _studio_sel_end = info.initialSelEnd;
    setInputView(_keyboard_container_view);
    Logs.debug_startup_input_view(info, _config);
    _handler.post(new Runnable() { public void run() { snapshot_layout(); } }); // il-006
  }

  @Override
  public void setInputView(View v)
  {
    ViewParent parent = v.getParent();
    if (parent != null && parent instanceof ViewGroup)
      ((ViewGroup)parent).removeView(v);
    super.setInputView(v);
    updateSoftInputWindowLayoutParams();
    v.requestApplyInsets();
  }

  @Override
  public void updateFullscreenMode() {
    super.updateFullscreenMode();
    updateSoftInputWindowLayoutParams();
  }

  private void updateSoftInputWindowLayoutParams() {
    final Window window = getWindow().getWindow();
    // On API >= 35, Keyboard2View behaves as edge-to-edge
    // APIs 30 to 34 have visual artifact when edge-to-edge is enabled
    if (VERSION.SDK_INT >= 35)
    {
      WindowManager.LayoutParams wattrs = window.getAttributes();
      wattrs.layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      // Allow to draw behind system bars
      wattrs.setFitInsetsTypes(0);
      window.setDecorFitsSystemWindows(false);
    }
    updateLayoutHeightOf(window, ViewGroup.LayoutParams.MATCH_PARENT);
    final View inputArea = window.findViewById(android.R.id.inputArea);

    updateLayoutHeightOf(
            (View) inputArea.getParent(),
            isFullscreenMode()
                    ? ViewGroup.LayoutParams.MATCH_PARENT
                    : ViewGroup.LayoutParams.WRAP_CONTENT);
    updateLayoutGravityOf((View) inputArea.getParent(), Gravity.BOTTOM);

  }

  private static void updateLayoutHeightOf(final Window window, final int layoutHeight) {
    final WindowManager.LayoutParams params = window.getAttributes();
    if (params != null && params.height != layoutHeight) {
      params.height = layoutHeight;
      window.setAttributes(params);
    }
  }

  private static void updateLayoutHeightOf(final View view, final int layoutHeight) {
    final ViewGroup.LayoutParams params = view.getLayoutParams();
    if (params != null && params.height != layoutHeight) {
      params.height = layoutHeight;
      view.setLayoutParams(params);
    }
  }

  private static void updateLayoutGravityOf(final View view, final int layoutGravity) {
    final ViewGroup.LayoutParams lp = view.getLayoutParams();
    if (lp instanceof LinearLayout.LayoutParams) {
      final LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) lp;
      if (params.gravity != layoutGravity) {
        params.gravity = layoutGravity;
        view.setLayoutParams(params);
      }
    } else if (lp instanceof FrameLayout.LayoutParams) {
      final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) lp;
      if (params.gravity != layoutGravity) {
        params.gravity = layoutGravity;
        view.setLayoutParams(params);
      }
    }
  }

  @Override
  public void onCurrentInputMethodSubtypeChanged(InputMethodSubtype subtype)
  {
    refreshSubtypeImm();
    refresh_current_dictionary();
    refresh_candidates_view();
    _keyboard_layout_view.setKeyboard(current_layout());
  }

  /** Studio: the selection of the item being edited changed, or the
      keyboard goes back to the app's: told to everything that follows the
      cursor, as Android's [onUpdateSelection] does for the app's field. */
  private void studio_selection_changed(int sel_start, int sel_end)
  {
    int old_start = _studio_sel_start, old_end = _studio_sel_end;
    _studio_sel_start = sel_start;
    _studio_sel_end = sel_end;
    _edit_strip.selection_updated(sel_start, sel_end);
    _keyeventhandler.selection_updated(old_start, sel_start, sel_end);
    if ((old_start == old_end) != (sel_start == sel_end))
      _keyboard_layout_view.set_selection_state(sel_start != sel_end);
  }

  @Override
  public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd, int candidatesStart, int candidatesEnd)
  {
    super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
    // While an item is edited, the keyboard follows it, not the app.
    if (_studio_edit != null)
    {
      _studio_app_sel_start = newSelStart;
      _studio_app_sel_end = newSelEnd;
      return;
    }
    _studio_sel_start = newSelStart;
    _studio_sel_end = newSelEnd;
    _edit_strip.selection_updated(newSelStart, newSelEnd);
    if (newSelStart == newSelEnd)
      studio_learn(newSelStart);
    _keyeventhandler.selection_updated(oldSelStart, newSelStart, newSelEnd);
    if ((oldSelStart == oldSelEnd) != (newSelStart == newSelEnd))
      _keyboard_layout_view.set_selection_state(newSelStart != newSelEnd);
  }

  @Override
  public void onFinishInputView(boolean finishingInput)
  {
    super.onFinishInputView(finishingInput);
    if (_user_words != null)
      _user_words.flush();
    // Height changes are kept; their sane values become the ones to fall
    // back to.
    _quicksbar.commit();
    if (_layout_mode)
      set_layout_mode(false);
    try
    {
      juloo.keyboard2.studio.Heights.check(
          DirectBootAwarePreferences.get_shared_preferences(this));
    }
    catch (Throwable e) { Log.e("Keyboard2", "Heights.check", e); }
    _keyboard_layout_view.reset();
  }

  /** Studio: Back leaves layout mode, undoes the last height change (long
      Back: all since the keyboard was shown), then leaves the container
      selection, before it hides the keyboard. */
  private boolean _back_ours = false;

  @Override
  public boolean onKeyDown(int keyCode, KeyEvent event)
  {
    if (keyCode == KeyEvent.KEYCODE_BACK && event.getRepeatCount() == 0
        && isInputViewShown() && (_layout_mode || _quicksbar.wants_back()))
    {
      _back_ours = true;
      event.startTracking();
      return true;
    }
    if (keyCode == KeyEvent.KEYCODE_BACK && _back_ours)
      return true;
    return super.onKeyDown(keyCode, event);
  }

  @Override
  public boolean onKeyLongPress(int keyCode, KeyEvent event)
  {
    if (keyCode == KeyEvent.KEYCODE_BACK && _back_ours)
    {
      _quicksbar.revert_all();
      return true;
    }
    return super.onKeyLongPress(keyCode, event);
  }

  @Override
  public boolean onKeyUp(int keyCode, KeyEvent event)
  {
    if (keyCode == KeyEvent.KEYCODE_BACK && _back_ours)
    {
      _back_ours = false;
      // Canceled after a long press, already handled.
      if (!event.isCanceled() && _layout_mode)
        set_layout_mode(false);
      else if (!event.isCanceled())
        _quicksbar.back();
      return true;
    }
    return super.onKeyUp(keyCode, event);
  }

  @Override
  public void onSharedPreferenceChanged(SharedPreferences _prefs, String _key)
  {
    refresh_config();
    _keyboard_layout_view.setKeyboard(current_layout());
  }

  @Override
  public boolean onEvaluateFullscreenMode()
  {
    /* Entirely disable fullscreen mode. */
    return false;
  }

  @Override
  public boolean onEvaluateInputViewShown()
  {
    // Since Android 16, this method returns [false] for unknown reasons.
    if (super.onEvaluateInputViewShown())
      return true;
    if (getResources().getConfiguration().hardKeyboardHidden
        == Configuration.HARDKEYBOARDHIDDEN_NO
        && _config.physical_keyboard_hide)
    {
      Logs.debug("Physical keyboard is present");
      return false;
    }
    return true;
  }

  public void launch_dictionaries_activity()
  {
    start_activity(DictionariesActivity.class);
  }

  /** Called from [onClick] attributes. */
  public void launch_dictionaries_activity(View v)
  {
    launch_dictionaries_activity();
  }

  void start_activity(Class cls)
  {
    Intent intent = new Intent(this, cls);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    startActivity(intent);
  }

  /** Not static */
  public class Receiver implements KeyEventHandler.IReceiver,
         KeyValue.Stateful.Symbol_provider, DictionarySwitcher.Callback
  {
    public void open_app(KeyValue.App app) { Keyboard2.this.open_app(app); }

    public void behave(String base, juloo.keyboard2.studio.Behaviours.Spec spec) { Keyboard2.this.behave(base, spec); }

    public void typed(KeyValue key)
    {
      boolean del = false, word = false;
      if (key.getKind() == KeyValue.Kind.Keyevent)
      {
        int c = key.getKeyevent();
        del = c == KeyEvent.KEYCODE_DEL || c == KeyEvent.KEYCODE_FORWARD_DEL;
        word = c == KeyEvent.KEYCODE_ENTER || c == KeyEvent.KEYCODE_TAB;
      }
      else if (key.getKind() == KeyValue.Kind.Char)
        word = juloo.keyboard2.studio.Behaviours.ends_word(String.valueOf(key.getChar()));
      else if (key.getKind() == KeyValue.Kind.String)
        word = juloo.keyboard2.studio.Behaviours.ends_word(key.getString());
      _behaviours.typed(del, word);
    }

    public void handle_event_key(KeyValue.Event ev)
    {
      switch (ev)
      {
        case CONFIG:
          start_activity(SettingsActivity.class);
          break;

        case SWITCH_TEXT:
          _currentSpecialLayout = null;
          _special_switch = null;
          _keyboard_layout_view.setKeyboard(current_layout());
          _behaviours.left_page();
          break;

        case SWITCH_NUMERIC:
          behave("switch_numeric", null);
          break;

        case SWITCH_EMOJI:
          if (_emojiPane == null)
            _emojiPane = (ViewGroup)inflate_view(R.layout.emoji_pane);
          setInputView(_emojiPane);
          break;

        case SWITCH_CLIPBOARD:
          open_memory_pane(false);
          break;

        case SWITCH_BACK_EMOJI:
        case SWITCH_BACK_CLIPBOARD:
          setInputView(_keyboard_container_view);
          break;

        case CHANGE_METHOD_PICKER:
          get_imm().showInputMethodPicker();
          break;

        case CHANGE_METHOD_PREV:
          if (VERSION.SDK_INT < 28)
            get_imm().switchToLastInputMethod(getConnectionToken());
          else
            switchToPreviousInputMethod();
          break;

        case CHANGE_METHOD_NEXT:
          if (VERSION.SDK_INT < 28)
            get_imm().switchToNextInputMethod(getConnectionToken(), false);
          else
            switchToNextInputMethod(false);
          break;

        case ACTION:
          InputConnection conn = getCurrentInputConnection();
          if (conn != null)
            conn.performEditorAction(_config.editor_config.actionId);
          break;

        case SWITCH_FORWARD:
          incrTextLayout(1);
          break;

        case SWITCH_BACKWARD:
          incrTextLayout(-1);
          break;

        case SWITCH_GREEKMATH:
          behave("switch_greekmath", null);
          break;

        case CAPS_LOCK:
          set_shift_state(true, true);
          break;

        case SWITCH_VOICE_TYPING:
          if (!VoiceImeSwitcher.switch_to_voice_ime(Keyboard2.this, get_imm(),
                Config.globalPrefs()))
            _config.shouldOfferVoiceTyping = false;
          break;

        case SWITCH_VOICE_TYPING_CHOOSER:
          VoiceImeSwitcher.choose_voice_ime(Keyboard2.this, get_imm(),
              Config.globalPrefs());
          break;

        case HIDE_SELF:
          Keyboard2.this.requestHideSelf(0);
          break;

        case CHANGE_DICTIONARY:
          new DictionarySwitcher(Keyboard2.this, _dictionaries, this).choose();
          break;

        case STUDIO_NESTS_RESET:
          _edit_strip.reset_nests();
          break;

        case STUDIO_NESTS_NEXT:
          _edit_strip.next_nest_config();
          break;

        case STUDIO_NESTS_SAVE:
          _edit_strip.save_nest_config();
          break;

        case STUDIO_UNDO:
          send_ctrl_key(KeyEvent.KEYCODE_Z, false);
          break;

        case STUDIO_REDO:
          send_ctrl_key(KeyEvent.KEYCODE_Z, true);
          break;

        case STUDIO_BACKSPACE_TOGGLE:
          behave("studio_backspace_toggle", null);
          break;

        case STUDIO_OPEN: start_activity(StudioActivity.class); break;
        case STUDIO_OPEN_LAYOUT_EDITOR: start_activity(juloo.keyboard2.studio.LayoutEditorActivity.class); break;
        case STUDIO_OPEN_KEYS: start_activity(juloo.keyboard2.studio.KeysActivity.class); break;

        case STUDIO_TOGGLE_REPEAT:
          behave("studio_toggle_repeat", null);
          break;

        case STUDIO_SECTOR_STEP:
          _edit_strip.sector_step();
          break;

        case STUDIO_SYMBOLS:
          behave("il_symbols", null);
          break;

        case STUDIO_SYMBOLS_MORE:
          behave("il_symbols_more", null);
          break;

        case STUDIO_APPLY_LOOK:
          _edit_strip.apply_look();
          break;

        case STUDIO_APPLY_FORMAT:
          _edit_strip.apply_format();
          break;

        case STUDIO_CUT:
          if (!_edit_strip.cut_pinned())
          {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null)
              ic.performContextMenuAction(android.R.id.cut);
          }
          break;
      }
    }

    public void set_shift_state(boolean state, boolean lock)
    {
      _keyboard_layout_view.set_shift_state(state, lock);
    }

    public void set_compose_pending(boolean pending)
    {
      _keyboard_layout_view.set_compose_pending(pending);
    }

    public void selection_state_changed(boolean selection_is_ongoing)
    {
      _keyboard_layout_view.set_selection_state(selection_is_ongoing);
    }

    public InputConnection getCurrentInputConnection()
    {
      return Keyboard2.this.getCurrentInputConnection();
    }

    public Handler getHandler()
    {
      return _handler;
    }

    public void set_suggestions(Suggestions suggestions)
    {
      _candidates_view.set_candidates(suggestions);
    }

    public String provide_stateful_key_symbol(KeyValue.Stateful q)
    {
      switch (q)
      {
        case Complete_first: return _suggestions.suggestions[0];
        case Complete_second: return _suggestions.suggestions[1];
        case Complete_third: return _suggestions.suggestions[2];
        case Complete_emoji: return _suggestions.emoji_suggestion;
      }
      return "";
    }

    public void on_change_dictionary(String dict_name)
    {
      select_dictionary(dict_name);
    }

    public void launch_dictionaries_activity()
    {
      Keyboard2.this.launch_dictionaries_activity();
    }
  }

  private IBinder getConnectionToken()
  {
    return getWindow().getWindow().getAttributes().token;
  }

  private View inflate_view(int layout)
  {
    return View.inflate(new ContextThemeWrapper(this, _config.theme), layout, null);
  }
}
