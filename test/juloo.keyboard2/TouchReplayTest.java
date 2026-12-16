package juloo.keyboard2;

import static org.junit.Assert.*;

import java.io.File;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.kxml2.io.KXmlParser;
import org.xmlpull.v1.XmlPullParser;

/** il-011: scripted touches replayed through the touch handling, and what it
    reports written down line by line. The lines of build 89's core are kept
    in [touch_replay.txt]; any core must give the same lines for the same
    touches. Which key is under a finger (the view's geometry) is not part of
    this: the script names the key.

    To write the file again from the core under test (only when a difference
    is wanted and named in a build's notes):
    [TOUCH_REPLAY_RECORD=1 ./gradlew test --tests '*TouchReplayTest*'] */
public class TouchReplayTest
{
  static final String GOLDEN = "test/juloo.keyboard2/touch_replay.txt";
  static final String LAYOUT = "srcs/layouts/il_qwerty.xml";
  /** A key with an anticircle value, which Input Layer's layouts don't have. */
  static final String EXTRA_LAYOUT =
    "<keyboard name=\"t\" bottom_row=\"false\"><row>"
    + "<key c=\"a\" anticircle=\"b\" ne=\"1\" sw=\"2\"/>"
    + "<key c=\"ctrl\"/><key c=\"space\" e=\"cursor_right\" w=\"cursor_left\""
    + " n=\"cursor_up\" s=\"cursor_down\"/>"
    + "<key c=\"change_method\" ne=\"voice_typing\"/>"
    + "</row></keyboard>";

  /** Distances in pixels, as [Config] would compute them. */
  static final float SWIPE_DIST = 30f;
  static final float SLIDE_STEP = 10f;
  /** How far the script's swipes go from where the finger went down. */
  static final float REACH = 60f;

  static KeyboardData load(String xml) throws Exception
  {
    XmlPullParser p = new KXmlParser();
    p.setInput(new StringReader(xml));
    Method m = KeyboardData.class.getDeclaredMethod("parse_keyboard", XmlPullParser.class);
    m.setAccessible(true);
    return (KeyboardData)m.invoke(null, p);
  }

  static String read(String path) throws Exception
  {
    return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);
  }

  /** The settings a script runs with; a script may change them. */
  static final class Knobs implements Pointers.Settings
  {
    boolean keyrepeat = true;
    boolean double_tap_lock = true;
    int circle = 2;
    public float swipe_dist_px() { return SWIPE_DIST; }
    public float slide_step_px() { return SLIDE_STEP; }
    public long longPressTimeout() { return 600; }
    public long longPressInterval() { return 65; }
    public boolean keyrepeat_enabled() { return keyrepeat; }
    public boolean double_tap_lock_shift() { return double_tap_lock; }
    public int circle_sensitivity() { return circle; }
  }

  /** One replay: a fresh touch handler, a clock that only moves when the
      script says so, and the log of everything reported. */
  static final class Replay
    implements Pointers.IPointerEventHandler, Pointers.Timers
  {
    final StringBuilder log;
    final KeyboardData layout;
    final Knobs knobs = new Knobs();
    final Pointers pointers;
    /** What [onPointerLongHold] answers: whether the key editor opened. */
    boolean editor_opens = true;
    long now = 1000000;
    long seq = 0;
    /** Pending timers: { what, due, order started }. */
    final List<long[]> timers = new ArrayList<long[]>();

    Replay(StringBuilder log_, KeyboardData layout_, String title)
    {
      log = log_;
      layout = layout_;
      pointers = new Pointers(this, knobs, this);
      log.append("\n== ").append(title).append("\n");
    }

    // The script

    KeyboardData.Key key(String name)
    {
      KeyValue kv = KeyValue.getKeyByName(name);
      for (KeyboardData.Row r : layout.rows)
        for (KeyboardData.Key k : r.keys)
          if (k.keys[0] != null && k.keys[0].equals(kv))
            return k;
      throw new IllegalArgumentException("no key " + name);
    }

    final float[] down_x = new float[8];
    final float[] down_y = new float[8];

    Replay down(int id, String name)
    {
      down_x[id] = 200f + 100f * id;
      down_y[id] = 300f;
      log.append("> down ").append(id).append(" ").append(name).append("\n");
      pointers.onTouchDown(down_x[id], down_y[id], id, key(name));
      return mods();
    }

    /** Move to [reach] pixels from the down point, in the middle of one of
        the 16 directions (0 is up, clockwise). */
    Replay to(int id, int dir16, float reach)
    {
      double a = (dir16 + 0.5) * Math.PI / 8;
      // [reach] is measured like the core does: |dx| + |dy|.
      double n = Math.abs(Math.sin(a)) + Math.abs(Math.cos(a));
      return by(id, (float)(reach * Math.sin(a) / n), (float)(-reach * Math.cos(a) / n));
    }

    Replay to(int id, int dir16) { return to(id, dir16, REACH); }

    /** Move to an offset from the down point. */
    Replay by(int id, float dx, float dy)
    {
      log.append("> move ").append(id).append(" ")
        .append(Math.round(dx)).append(",").append(Math.round(dy)).append("\n");
      pointers.onTouchMove(down_x[id] + dx, down_y[id] + dy, id);
      return this;
    }

    Replay center(int id) { return by(id, 0f, 0f); }

    Replay up(int id)
    {
      log.append("> up ").append(id).append("\n");
      pointers.onTouchUp(id);
      return mods();
    }

    Replay cancel()
    {
      log.append("> cancel\n");
      pointers.onTouchCancel();
      return mods();
    }

    Replay tap(String name) { return down(0, name).up(0); }

    Replay swipe(String name, int dir16) { return down(0, name).to(0, dir16).up(0); }

    /** Let time pass; timers that come due fire in order. */
    Replay pass(long ms)
    {
      log.append("> wait ").append(ms).append("\n");
      long until = now + ms;
      while (true)
      {
        long[] next = null;
        for (long[] t : timers)
          if (t[1] <= until && (next == null || t[1] < next[1]
                || (t[1] == next[1] && t[2] < next[2])))
            next = t;
        if (next == null)
          break;
        timers.remove(next);
        now = next[1];
        pointers.on_timer((int)next[0]);
      }
      now = until;
      return this;
    }

    Replay fake(String key_name, boolean latched, boolean lock)
    {
      log.append("> fake ").append(key_name).append(" latched=").append(latched)
        .append(" lock=").append(lock).append("\n");
      pointers.set_fake_pointer_state(key(key_name), KeyValue.getKeyByName(key_name),
          latched, lock);
      return mods();
    }

    /** Write down the active modifiers and the pending timers. */
    Replay mods()
    {
      log.append("  = mods ").append(str(pointers.getModifiers()))
        .append(" timers ").append(timers.size()).append("\n");
      return this;
    }

    /** A key value as its kind, what it means, and its flags: the symbol
        drawn on the key is not what reaches the app. */
    static String str(KeyValue k)
    {
      if (k == null)
        return "null";
      String what;
      switch (k.getKind())
      {
        case Keyevent: what = String.valueOf(k.getKeyevent()); break;
        case Event: what = k.getEvent().name(); break;
        case Modifier: what = k.getModifier().name(); break;
        case Editing: what = k.getEditing().name(); break;
        case Placeholder: what = k.getPlaceholder().name(); break;
        case Slider: what = k.getSlider().name(); break;
        case Compose_pending: what = String.valueOf(k.getPendingCompose()); break;
        default: what = k.getString(); break;
      }
      return k.getKind().name() + ":" + what + "/" + Integer.toHexString(k.getFlags());
    }

    static String str(Pointers.Modifiers m)
    {
      StringBuilder b = new StringBuilder("[");
      for (int i = 0; i < m.size(); i++)
        b.append(i == 0 ? "" : " ").append(str(m.get(i)));
      return b.append("]").toString();
    }

    // What the core reports

    public KeyValue modifyKey(KeyValue k, Pointers.Modifiers mods)
    {
      return KeyModifier.modify(k, mods);
    }

    public void onPointerDown(KeyValue k, boolean isSwipe)
    {
      log.append("  down ").append(str(k)).append(isSwipe ? " swipe" : "").append("\n");
    }

    public void onPointerUp(KeyValue k, Pointers.Modifiers mods)
    {
      log.append("  up ").append(str(k)).append(" ").append(str(mods)).append("\n");
    }

    public void onPointerFlagsChanged(boolean shouldVibrate)
    {
      log.append("  flags").append(shouldVibrate ? " vibrate" : "").append("\n");
    }

    public void onPointerHold(KeyValue k, Pointers.Modifiers mods)
    {
      log.append("  hold ").append(str(k));
      if (k.getKind() == KeyValue.Kind.Slider)
        log.append(" by ").append(k.getSliderRepeat());
      log.append(" ").append(str(mods)).append("\n");
    }

    public boolean onPointerLongHold(KeyboardData.Key key)
    {
      log.append("  longhold ").append(str(key.keys[0]))
        .append(editor_opens ? " editor" : " ignored").append("\n");
      return editor_opens;
    }

    // The clock

    public void start(int what, long delay_ms)
    {
      timers.add(new long[]{ what, now + delay_ms, seq++ });
    }

    public void stop(int what)
    {
      for (int i = timers.size() - 1; i >= 0; i--)
        if (timers.get(i)[0] == what)
          timers.remove(i);
    }

    public long now_ms() { return now; }
  }

  static String replay_all() throws Exception
  {
    StringBuilder log = new StringBuilder();
    KeyboardData il = load(read(LAYOUT));
    KeyboardData extra = load(EXTRA_LAYOUT);
    log.append("Touch replay on ").append(LAYOUT)
      .append(": '>' is a touch, '=' the state after it, the rest is what the core reports.\n");

    new Replay(log, il, "tap").tap("e").tap("space").tap("enter").tap("backspace");

    new Replay(log, il, "a move shorter than the swipe distance is a tap")
      .down(0, "e").to(0, 2, SWIPE_DIST - 2).up(0);

    for (String k : new String[]{ "e", ".", "q", "s", "il_symbols", "studio_sector_step" })
    {
      Replay r = new Replay(log, il, "swipe " + k + " in the 16 directions");
      for (int d = 0; d < 16; d++)
        r.swipe(k, d);
    }

    new Replay(log, il, "swipe out and stay, then lift")
      .down(0, "e").to(0, 2).to(0, 2, REACH * 2).up(0);

    new Replay(log, il, "hold repeats the key")
      .down(0, "e").pass(599).pass(1).pass(65).pass(130).up(0).pass(1000);

    new Replay(log, il, "hold backspace, lifted between two repeats")
      .down(0, "backspace").pass(700).up(0).pass(200);

    new Replay(log, il, "swipe then hold repeats the swiped key")
      .down(0, "e").to(0, 2).pass(600).pass(65).up(0);

    Replay r = new Replay(log, il, "key repeat off: hold opens the key editor");
    r.knobs.keyrepeat = false;
    r.down(0, "e").pass(600).up(0).pass(1000);

    r = new Replay(log, il, "key repeat off, editor not opening: nothing repeats");
    r.knobs.keyrepeat = false;
    r.editor_opens = false;
    r.down(0, "e").pass(600).pass(200).up(0);

    r = new Replay(log, il, "key repeat off: a swiped key is not edited");
    r.knobs.keyrepeat = false;
    r.down(0, "e").to(0, 2).pass(800).up(0);

    new Replay(log, il, "shift latches for one letter")
      .tap("shift").tap("e").tap("e");

    new Replay(log, il, "shift latched: swipes are shifted too")
      .tap("shift").swipe("e", 2).tap("shift").swipe(".", 0);

    new Replay(log, il, "shift tapped twice locks, a third tap unlocks")
      .tap("shift").tap("shift").tap("e").tap("e").tap("shift").tap("e");

    r = new Replay(log, il, "double-tap lock off: the second tap unlatches");
    r.knobs.double_tap_lock = false;
    r.tap("shift").tap("shift").tap("e");

    new Replay(log, il, "holding shift locks it")
      .down(0, "shift").pass(600).up(0).tap("e").tap("e").tap("shift").tap("e");

    new Replay(log, il, "shift held while another finger types")
      .down(0, "shift").down(1, "e").up(1).down(1, "s").up(1).up(0).tap("e");

    new Replay(log, il, "two fingers rolling over two letters")
      .down(0, "e").down(1, "s").up(0).up(1);

    new Replay(log, il, "shift latched, two letters rolled")
      .tap("shift").down(0, "e").down(1, "s").up(0).up(1).tap("e");

    new Replay(log, il, "symbols key swipes (undo, redo) and tap")
      .swipe("il_symbols", 14).swipe("il_symbols", 2).tap("il_symbols");

    new Replay(log, il, "auto-capitalisation: a shift nobody pressed")
      .fake("shift", true, false).tap("e").tap("e")
      .fake("shift", true, false).tap("shift").tap("e")
      .fake("shift", true, true).tap("e").fake("shift", false, true).tap("e")
      .tap("shift").fake("shift", false, false).tap("e");

    new Replay(log, il, "slide on space")
      .down(0, "space").to(0, 4, 31).by(0, 45, 0).pass(20).by(0, 60, 0).pass(20)
      .by(0, 90, 0).pass(20).by(0, 150, 0).pass(5).by(0, 300, 0).pass(100)
      .by(0, 280, 0).pass(20).by(0, 200, 0).down(1, "e").up(1).pass(700).up(0).tap("e");

    new Replay(log, il, "slide on space keeps a latched shift")
      .tap("shift").down(0, "space").to(0, 4, 31).by(0, 80, 0).pass(20)
      .by(0, 120, 0).up(0).tap("e");

    new Replay(log, extra, "sliders: left, up, down, and with ctrl held")
      .down(0, "space").to(0, 12, 31).by(0, -80, 0).pass(20).by(0, -140, 0).up(0)
      .down(0, "space").to(0, 0, 31).by(0, 0, -80).pass(20).by(0, 0, -200).up(0)
      .down(0, "space").to(0, 8, 31).by(0, 0, 80).pass(20).by(0, 0, 200).up(0)
      .tap("ctrl").down(0, "space").to(0, 4, 31).by(0, 80, 0).pass(20)
      .by(0, 300, 0).up(0);

    new Replay(log, il, "a slider is taken only near its direction")
      .swipe("space", 0).swipe("space", 1).swipe("space", 2).swipe("space", 5)
      .swipe("space", 6).swipe("space", 7).swipe("space", 12);

    new Replay(log, il, "round trip: out and back to the middle")
      .down(0, "e").to(0, 2).center(0).up(0)
      .down(0, ".").to(0, 0).center(0).up(0)
      .down(0, "s").to(0, 2).center(0).up(0);

    new Replay(log, il, "circle, clockwise")
      .down(0, "e").to(0, 0).to(0, 1).to(0, 2).to(0, 4).to(0, 8).to(0, 12).up(0);

    new Replay(log, il, "circle ending in the middle")
      .down(0, "e").to(0, 0).to(0, 3).to(0, 6).center(0).up(0);

    new Replay(log, il, "circle that turns back keeps the circle's key")
      .down(0, "e").to(0, 0).to(0, 3).to(0, 6).to(0, 4).to(0, 8).up(0);

    new Replay(log, extra, "anticircle")
      .down(0, "a").to(0, 0).to(0, 14).to(0, 11).to(0, 8).up(0)
      .down(0, "a").to(0, 0).to(0, 3).to(0, 6).up(0);

    r = new Replay(log, il, "circle sensitivity 4: a small turn stays a swipe");
    r.knobs.circle = 4;
    r.down(0, "e").to(0, 2).to(0, 5).up(0).down(0, "e").to(0, 2).to(0, 6).up(0);

    new Replay(log, il, "circle then hold: repeats, the timer restarted by the turn")
      .down(0, "e").pass(400).to(0, 0).pass(100).to(0, 3).pass(599).pass(1).pass(65).up(0);

    new Replay(log, extra, "hold changes the key: input method and voice choosers")
      .down(0, "change_method").pass(600).pass(600).up(0)
      .down(0, "change_method").to(0, 2).pass(600).up(0);

    new Replay(log, il, "cancel drops everything, latched keys too")
      .tap("shift").down(0, "e").pass(100).cancel().pass(1000).tap("e");

    new Replay(log, il, "a finger nobody saw going down")
      .up(3).by(3, 50, 0).down(0, "e").up(0);

    return log.toString();
  }

  @Test
  public void same_touches_same_reports() throws Exception
  {
    String got = replay_all();
    File golden = new File(GOLDEN);
    if (System.getenv("TOUCH_REPLAY_RECORD") != null)
      Files.write(golden.toPath(), got.getBytes(StandardCharsets.UTF_8));
    assertTrue(GOLDEN + " is missing", golden.exists());
    String[] want = read(GOLDEN).split("\n", -1);
    String[] have = got.split("\n", -1);
    String title = "";
    for (int i = 0; i < Math.min(want.length, have.length); i++)
    {
      if (want[i].startsWith("== "))
        title = want[i];
      assertEquals("line " + (i + 1) + ", under " + title, want[i], have[i]);
    }
    assertEquals("number of lines", want.length, have.length);
  }

  /** The file is only worth comparing with if it says what the keyboard is
      known to do; these are read from it by hand. */
  @Test
  public void known_answers() throws Exception
  {
    String log = replay_all();
    assertTrue(log.contains("== tap\n> down 0 e\n  down Char:e/0\n"));
    assertTrue(log.contains("> up 0\n  up Char:e/0 []\n"));
    assertTrue("top-right of e is 3", section(log, "swipe e in the 16 directions")
        .contains("> move 0 " + move(2) + "\n  down Char:3/0 swipe\n> up 0\n  up Char:3/0 []\n"));
    assertTrue("a latched shift gives one capital",
        section(log, "shift latches for one letter").contains("  up Char:E/0 [Modifier:SHIFT/"));
    assertEquals(1, count(section(log, "shift latches for one letter"), "  up Char:E/0"));
    String rep = section(log, "hold repeats the key");
    assertEquals("one repeat at 600 ms, then one every 65 ms", 4, count(rep, "  hold Char:e/0"));
    assertTrue("with key repeat off a held key opens its editor and isn't typed",
        !section(log, "key repeat off: hold opens the key editor").contains("  up "));
    assertTrue(section(log, "slide on space").contains("  hold Slider:Cursor_right/"));
    String unseen = section(log, "a finger nobody saw going down").split("> down")[0];
    assertEquals("nothing is reported for a finger that never went down", 0,
        count(unseen, "\n  up ") + count(unseen, "\n  flags") + count(unseen, "\n  hold "));
  }

  static String move(int dir16)
  {
    double a = (dir16 + 0.5) * Math.PI / 8;
    double n = Math.abs(Math.sin(a)) + Math.abs(Math.cos(a));
    return Math.round((float)(REACH * Math.sin(a) / n)) + ","
      + Math.round((float)(-REACH * Math.cos(a) / n));
  }

  static String section(String log, String title)
  {
    int a = log.indexOf("== " + title + "\n");
    assertTrue("no section " + title, a >= 0);
    int b = log.indexOf("\n== ", a + 1);
    return log.substring(a, b < 0 ? log.length() : b);
  }

  static int count(String s, String sub)
  {
    int n = 0;
    for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1))
      n++;
    return n;
  }
}
