package local.flip6.minipanel;

import android.app.*;
import android.content.*;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import org.json.*;

public class PanelService extends android.accessibilityservice.AccessibilityService
    implements DisplayManager.DisplayListener {
  Handler main = new Handler(Looper.getMainLooper());
  ExecutorService executor = Executors.newSingleThreadExecutor();
  DisplayManager dm;
  Context cover;
  WindowManager wm;
  View window;
  boolean expanded = false, left = true;
  boolean busy = false;
  boolean catalogMode = false;
  TextView status;

  // Keep only the cover overlay awake; never wake a display the user switched off.
  boolean spotifyPlaying = false, watchStarted = false, destroyed = false;
  final ExecutorService playbackExecutor = Executors.newSingleThreadExecutor();
  final Runnable playbackWatch =
      () -> {
        if (destroyed) return;
        if (!getSharedPreferences("panel", 0).getBoolean("enabled", false)) {
          applyPlaybackAwake(false);
          main.postDelayed(this.playbackWatch, 10000);
          return;
        }
        Media media = Media.get(this);
        if (media.available()) {
          // Pushed by Android: no root call needed.
          applyPlaybackAwake(media.isPlaying() && media.pkg().equals("com.spotify.music"));
          main.postDelayed(this.playbackWatch, 10000);
          return;
        }
        Display coverDisplay = dm == null ? null : dm.getDisplay(1);
        if (coverDisplay == null || coverDisplay.getState() == Display.STATE_OFF) {
          main.postDelayed(this.playbackWatch, 10000);
          return;
        }
        playbackExecutor.execute(
            () -> {
              boolean playing = false;
              try {
                playing = RootClient.run(this, "spotifyplaying").optBoolean("playing", false);
              } catch (Exception ignored) {
              }
              final boolean value = playing;
              main.post(
                  () -> {
                    if (destroyed) return;
                    applyPlaybackAwake(value);
                    main.postDelayed(this.playbackWatch, 10000);
                  });
            });
      };

  void startPlaybackWatch() {
    if (!watchStarted) {
      watchStarted = true;
      main.post(playbackWatch);
    }
  }

  void applyPlaybackAwake(boolean playing) {
    spotifyPlaying = playing;
    if (window == null || wm == null) return;
    WindowManager.LayoutParams p = (WindowManager.LayoutParams) window.getLayoutParams();
    int flags = p.flags;
    if (expanded || playing) p.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
    else p.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
    if (flags != p.flags)
      try {
        wm.updateViewLayout(window, p);
      } catch (Exception ignored) {
      }
  }

  int dp(int n) {
    return Math.round(n * cover.getResources().getDisplayMetrics().density);
  }

  // ---- Automatic rescue: apps that open on the dark inner screen are moved to the cover. ----
  final ExecutorService rescueExecutor = Executors.newSingleThreadExecutor();
  long lastRescue;
  final Runnable rescue =
      () -> {
        lastRescue = SystemClock.uptimeMillis();
        rescueExecutor.execute(
            () -> {
              try {
                JSONArray moved = RootClient.run(this, "rescue").optJSONArray("moved");
                if (moved != null && moved.length() > 0) {
                  String label = appLabel(moved.getString(0));
                  main.post(() -> chip(label + " se abrió en la interna: la traje aquí"));
                }
              } catch (Exception ignored) {
              }
            });
      };

  static java.lang.reflect.Method eventDisplay;

  static {
    try {
      eventDisplay = android.view.accessibility.AccessibilityEvent.class.getMethod("getDisplayId");
    } catch (Exception ignored) {
    }
  }

  public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent e) {
    if (e.getEventType() != android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
      return;
    CharSequence pkg = e.getPackageName();
    if (pkg == null || pkg.toString().equals(getPackageName())) return;
    if (!getSharedPreferences("panel", 0).getBoolean("rescue", true) || dm == null) return;
    if (eventDisplay != null)
      try {
        if ((Integer) eventDisplay.invoke(e) != 0) return;
      } catch (Exception ignored) {
      }
    Display inner = dm.getDisplay(0);
    if (inner == null || inner.getState() != Display.STATE_OFF) return;
    main.removeCallbacks(rescue);
    long wait = Math.max(600, 1500 - (SystemClock.uptimeMillis() - lastRescue));
    main.postDelayed(rescue, wait);
  }

  String appLabel(String pkg) {
    try {
      return getPackageManager()
          .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))
          .toString();
    } catch (Exception e) {
      return pkg;
    }
  }

  // Small transient message at the bottom of the cover screen; it never takes touches.
  View chipView;

  void chip(String message) {
    if (cover == null || wm == null) return;
    if (chipView != null)
      try {
        wm.removeView(chipView);
      } catch (Exception ignored) {
      }
    TextView t = MaterialUi.text(cover, message, false);
    t.setTag("keep");
    t.setTextColor(MaterialUi.color(cover, com.google.android.material.R.attr.colorOnPrimary));
    t.setTextSize(13);
    t.setMaxLines(2);
    t.setGravity(Gravity.CENTER);
    t.setPadding(dp(16), dp(10), dp(16), dp(10));
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(MaterialUi.color(cover, androidx.appcompat.R.attr.colorPrimary));
    bg.setCornerRadius(dp(20));
    t.setBackground(bg);
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(
            cover.getResources().getDisplayMetrics().widthPixels - dp(48),
            -2,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT);
    p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
    p.y = dp(56);
    p.setTitle("Mini Panel aviso");
    try {
      wm.addView(t, p);
      chipView = t;
    } catch (Exception ignored) {
      return;
    }
    t.setAlpha(0f);
    t.animate().alpha(1f).setDuration(150).start();
    final View shown = t;
    main.postDelayed(
        () -> {
          if (chipView != shown) return;
          try {
            wm.removeView(shown);
          } catch (Exception ignored) {
          }
          chipView = null;
        },
        3000);
  }

  public void onInterrupt() {}

  SharedPreferences.OnSharedPreferenceChangeListener listener =
      (prefs, key) -> {
        if ("rescue".equals(key)) {
          if (prefs.getBoolean("rescue", true)) startWatcher();
          else stopWatcher();
        }
        if ("enabled".equals(key)) {
          if (prefs.getBoolean("enabled", false)) attach();
          else remove();
        }
      };

  static PanelService instance;

  // ---- Unblock: when Samsung asks to open the phone, open that same screen on the cover. ----
  volatile java.lang.Process watcher;

  boolean rescueOn() {
    return getSharedPreferences("panel", 0).getBoolean("rescue", true);
  }

  void startWatcher() {
    if (destroyed || !rescueOn() || (watcher != null && watcher.isAlive())) return;
    Thread t =
        new Thread(
            () -> {
              try {
                java.lang.Process p =
                    RootClient.watch(
                        this,
                        event -> {
                          if (!"opened".equals(event.optString("event"))) return;
                          String label = appLabel(event.optString("package"));
                          boolean ok = event.optBoolean("ok", true);
                          main.post(
                              () ->
                                  chip(
                                      ok
                                          ? label + ": Samsung pedía abrir el teléfono, la abrí aquí"
                                          : "No pude abrir " + label + " en esta pantalla"));
                        });
                watcher = p;
                p.waitFor();
              } catch (Exception ignored) {
              }
              watcher = null;
              // Restart unless the service stopped or the user turned it off.
              main.postDelayed(this::startWatcher, 15000);
            },
            "UnblockStarter");
    t.setDaemon(true);
    t.start();
  }

  void stopWatcher() {
    java.lang.Process p = watcher;
    watcher = null;
    if (p != null) p.destroy();
  }

  /** Entry point for the Atajos carousel card. */
  void openScreen(String key) {
    if (cover == null) attach();
    if (cover == null) return;
    switch (key) {
      case "tasks":
        expanded = true;
        tasks(false);
        break;
      case "close":
        closeApps();
        break;
      case "controls":
        controls();
        break;
      case "rescue":
        expanded = true;
        tasks(true);
        break;
      default:
        menu();
    }
  }

  public void onServiceConnected() {
    instance = this;
    if (!getSharedPreferences("panel", 0).contains("enabled"))
      getSharedPreferences("panel", 0).edit().putBoolean("enabled", true).apply();
    dm = getSystemService(DisplayManager.class);
    dm.registerDisplayListener(this, main);
    left = getSharedPreferences("panel", 0).getBoolean("left", true);
    getSharedPreferences("panel", 0).registerOnSharedPreferenceChangeListener(listener);
    if (getSharedPreferences("panel", 0).getBoolean("enabled", false)) attach();
    Media.get(this).listen(mediaChanged);
    startWatcher();
  }

  // Refreshes whichever music views the open panel registered; also drives screen-on.
  Runnable nowPlayingView;
  final Media.Listener mediaChanged =
      () -> {
        Media m = Media.get(this);
        if (m.available())
          applyPlaybackAwake(m.isPlaying() && m.pkg().equals("com.spotify.music"));
        if (nowPlayingView != null) nowPlayingView.run();
      };

  void attach() {
    if (!getSharedPreferences("panel", 0).getBoolean("enabled", false)) return;
    Display d = dm.getDisplay(1);
    if (d == null) return;
    if (cover == null) {
      cover =
          new android.view.ContextThemeWrapper(
              createWindowContext(d, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null),
              R.style.Theme_MiniPanel);
      wm = cover.getSystemService(WindowManager.class);
    }
    if (window == null) bubble();
    startPlaybackWatch();
  }

  void remove() {
    if (window != null) {
      try {
        wm.removeView(window);
      } catch (Exception ignored) {
      }
      window = null;
    }
  }

  void show(View v, int width, int height) {
    nowPlayingView = null;
    remove();
    View host = v;
    if (expanded) {
      MaterialUi.normalize(v);
      v.setClickable(true);
      com.google.android.material.card.MaterialCardView surface =
          new com.google.android.material.card.MaterialCardView(cover);
      surface.setRadius(dp(28));
      surface.setCardBackgroundColor(MaterialUi.color(cover, MaterialUi.CONTAINER));
      surface.setStrokeWidth(0);
      surface.setCardElevation(dp(3));
      surface.setClickable(true);
      int available = cover.getResources().getDisplayMetrics().heightPixels - dp(32);
      if (height < 0) {
        v.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        height = Math.min(v.getMeasuredHeight(), available);
        ScrollView sc = new ScrollView(cover);
        sc.setFillViewport(true);
        sc.addView(v);
        surface.addView(sc);
      } else {
        height = Math.min(height, available);
        surface.addView(v, new FrameLayout.LayoutParams(-1, -1));
      }
      v = surface;
      FrameLayout shade = new FrameLayout(cover);
      shade.setBackgroundColor(0x52000000);
      shade.setOnClickListener(outside -> bubble());
      FrameLayout.LayoutParams inner =
          new FrameLayout.LayoutParams(
              width, height, Gravity.TOP | (left ? Gravity.LEFT : Gravity.RIGHT));
      inner.topMargin = dp(16);
      inner.leftMargin = dp(8);
      inner.rightMargin = dp(8);
      shade.addView(v, inner);
      host = shade;
    }
    window = host;
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(
            expanded ? -1 : width,
            expanded ? -1 : height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (catalogMode ? 0 : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                | ((expanded || spotifyPlaying)
                    ? WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    : 0),
            PixelFormat.TRANSLUCENT);
    p.gravity = Gravity.TOP | (left ? Gravity.LEFT : Gravity.RIGHT);
    p.x = expanded ? 0 : dp(6);
    p.y = expanded ? 0 : dp(80);
    p.softInputMode =
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
    p.setTitle("Mini Panel exterior");
    wm.addView(host, p);
    if (expanded) {
      v.setTranslationX(left ? -width : width);
      v.animate().translationX(0).setDuration(180).start();
    }
  }

  void bubble() {
    catalogMode = false;
    expanded = false;
    FrameLayout b = new FrameLayout(cover);
    b.setContentDescription("Desliza hacia el centro para abrir Mini Panel");
    b.setClickable(true);
    b.setBackgroundColor(0x01000000);
    b.setSystemGestureExclusionRects(
        java.util.Collections.singletonList(new android.graphics.Rect(0, 0, dp(24), dp(104))));
    View bar = new View(cover);
    GradientDrawable pill = new GradientDrawable();
    pill.setColor(MaterialUi.color(cover, MaterialUi.CONTAINER));
    pill.setStroke(dp(1), MaterialUi.color(cover, com.google.android.material.R.attr.colorOutline));
    pill.setCornerRadius(dp(4));
    bar.setBackground(pill);
    FrameLayout.LayoutParams handle =
        new FrameLayout.LayoutParams(
            dp(6), dp(84), Gravity.CENTER_VERTICAL | (left ? Gravity.LEFT : Gravity.RIGHT));
    b.addView(bar, handle);
    show(b, dp(24), dp(104));
    b.setOnClickListener(v -> menu());
    b.setOnLongClickListener(
        v -> {
          left = !left;
          getSharedPreferences("panel", 0).edit().putBoolean("left", left).apply();
          bubble();
          return true;
        });
    b.setOnTouchListener(
        new View.OnTouchListener() {
          float startX, startY;
          boolean moved, swiped, held;
          int pointer;
          final int slop = ViewConfiguration.get(cover).getScaledTouchSlop();
          final Runnable hold =
              () -> {
                if (window == b && !moved) {
                  held = true;
                  b.setPressed(false);
                  b.performLongClick();
                }
              };

          public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
              case MotionEvent.ACTION_DOWN:
                startX = e.getRawX();
                startY = e.getRawY();
                pointer = e.getPointerId(0);
                moved = false;
                swiped = false;
                held = false;
                b.setPressed(true);
                main.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                return true;
              case MotionEvent.ACTION_MOVE:
                if (held || e.getPointerId(0) != pointer) return true;
                float dx = e.getRawX() - startX, dy = e.getRawY() - startY;
                if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
                  moved = true;
                  main.removeCallbacks(hold);
                  b.setPressed(false);
                }
                if ((left ? dx : -dx) >= dp(24) && Math.abs(dx) > Math.abs(dy) * 1.5f)
                  swiped = true;
                return true;
              case MotionEvent.ACTION_UP:
                main.removeCallbacks(hold);
                b.setPressed(false);
                if (!held && window == b) {
                  if (swiped) menu();
                  else if (!moved) b.performClick();
                }
                return true;
              case MotionEvent.ACTION_POINTER_DOWN:
              case MotionEvent.ACTION_CANCEL:
                main.removeCallbacks(hold);
                held = true;
                b.setPressed(false);
                return true;
            }
            return true;
          }
        });
  }

  class EdgeLayout extends LinearLayout {
    float x, y;
    boolean closing;

    EdgeLayout() {
      super(cover);
    }

    public boolean onInterceptTouchEvent(MotionEvent e) {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
        x = e.getX();
        y = e.getY();
        closing = false;
      }
      if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
        float dx = e.getX() - x, dy = e.getY() - y;
        if ((left ? -dx : dx) > dp(24) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
          closing = true;
          return true;
        }
      }
      return super.onInterceptTouchEvent(e);
    }

    public boolean onTouchEvent(MotionEvent e) {
      if (closing) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
          bubble();
        }
        return true;
      }
      return super.onTouchEvent(e);
    }
  }

  LinearLayout layout(String heading) {
    LinearLayout box = new EdgeLayout();
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(16), dp(12), dp(16), dp(12));
    TextView h = MaterialUi.text(cover, "", false);
    h.setText(heading);
    h.setTag("heading");
    h.setPadding(0, 0, 0, dp(8));
    h.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    h.setTextSize(16);
    if (!heading.isEmpty()) box.addView(h);
    return box;
  }

  void button(LinearLayout box, String text, Runnable action) {
    com.google.android.material.button.MaterialButton b =
        MaterialUi.button(
            cover,
            text,
            () -> {
              if (!busy) action.run();
            });
    MaterialUi.tone(b, 0);
    b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(48));
    box.addView(b, lp);
  }

  int panelWidth() {
    return cover.getResources().getDisplayMetrics().widthPixels - dp(16);
  }

  // Square shortcut with an icon over a short label.
  View tile(int icon, String label, Runnable action) {
    LinearLayout t = new LinearLayout(cover);
    t.setOrientation(LinearLayout.VERTICAL);
    t.setGravity(Gravity.CENTER);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(
        MaterialUi.color(cover, com.google.android.material.R.attr.colorSurfaceContainerHigh));
    bg.setCornerRadius(dp(16));
    android.graphics.drawable.RippleDrawable ripple =
        new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), bg, null);
    t.setBackground(ripple);
    ImageView i = new ImageView(cover);
    i.setImageResource(icon);
    i.setColorFilter(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    t.addView(i, new LinearLayout.LayoutParams(dp(22), dp(22)));
    TextView l = MaterialUi.text(cover, label, false);
    l.setTag("keep");
    l.setTextSize(12);
    l.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    l.setSingleLine();
    l.setGravity(Gravity.CENTER);
    l.setPadding(0, dp(4), 0, 0);
    t.addView(l);
    t.setContentDescription(label);
    t.setClickable(true);
    t.setFocusable(true);
    t.setOnClickListener(
        v -> {
          if (busy) return;
          v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
          action.run();
        });
    return t;
  }

  void tileRow(LinearLayout grid, View a, View b) {
    LinearLayout row = new LinearLayout(cover);
    for (View v : new View[] {a, b}) {
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1);
      lp.setMargins(dp(4), dp(4), dp(4), dp(4));
      row.addView(v, lp);
    }
    grid.addView(row);
  }

  com.google.android.material.slider.Slider volumeSlider() {
    com.google.android.material.slider.Slider s =
        new com.google.android.material.slider.Slider(cover);
    int max = Media.maxVolume(this);
    s.setValueFrom(0);
    s.setValueTo(max);
    s.setStepSize(1);
    s.setValue(Math.max(0, Math.min(max, Media.volume(this))));
    s.setLabelBehavior(com.google.android.material.slider.LabelFormatter.LABEL_GONE);
    s.setTickVisible(false);
    s.setContentDescription("Volumen multimedia");
    s.addOnChangeListener(
        (slider, value, fromUser) -> {
          if (fromUser) Media.setVolume(this, Math.round(value));
        });
    // Keep the panel's swipe-to-close from stealing horizontal drags on the slider.
    s.setOnTouchListener(
        (v, e) -> {
          if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
            v.getParent().requestDisallowInterceptTouchEvent(true);
          return false;
        });
    return s;
  }

  // ---- Full-screen sheet with three pages: Música, Apps, Más. One job per page. ----
  static final String[] PAGE_NAMES = {"Música", "Apps", "Más"};
  static final int[] PAGE_ICONS = {R.drawable.ic_music, R.drawable.ic_apps, R.drawable.ic_more};

  int sheetHeight() {
    // Leave the cover navigation bar uncovered.
    return cover.getResources().getDisplayMetrics().heightPixels - dp(24);
  }

  TextView label(String value, float size, int colorAttr, boolean bold) {
    TextView t = MaterialUi.text(cover, value, false);
    t.setTag("keep");
    t.setTextSize(size);
    t.setTextColor(MaterialUi.color(cover, colorAttr));
    if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    return t;
  }

  void menu() {
    catalogMode = false;
    expanded = true;
    LinearLayout sheet = new LinearLayout(cover);
    sheet.setOrientation(LinearLayout.VERTICAL);
    androidx.viewpager2.widget.ViewPager2 pager = new androidx.viewpager2.widget.ViewPager2(cover);
    View[] pages = {musicPage(), appsPage(), morePage()};
    pager.setOffscreenPageLimit(2);
    pager.setAdapter(
        new androidx.recyclerview.widget.RecyclerView.Adapter<
            androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
          public int getItemCount() {
            return pages.length;
          }

          public int getItemViewType(int position) {
            return position;
          }

          public androidx.recyclerview.widget.RecyclerView.ViewHolder onCreateViewHolder(
              ViewGroup parent, int type) {
            View page = pages[type];
            if (page.getParent() != null) ((ViewGroup) page.getParent()).removeView(page);
            page.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));
            return new androidx.recyclerview.widget.RecyclerView.ViewHolder(page) {};
          }

          public void onBindViewHolder(
              androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int position) {}
        });
    sheet.addView(pager, new LinearLayout.LayoutParams(-1, 0, 1));

    // Bottom tabs plus a close button.
    LinearLayout tabs = new LinearLayout(cover);
    tabs.setGravity(Gravity.CENTER_VERTICAL);
    tabs.setPadding(dp(6), 0, dp(6), dp(4));
    sheet.addView(tabs, new LinearLayout.LayoutParams(-1, dp(52)));
    LinearLayout[] tabViews = new LinearLayout[3];
    for (int i = 0; i < 3; i++) {
      final int index = i;
      LinearLayout tab = new LinearLayout(cover);
      tab.setGravity(Gravity.CENTER);
      ImageView icon = new ImageView(cover);
      icon.setImageResource(PAGE_ICONS[i]);
      tab.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
      TextView name = label(PAGE_NAMES[i], 13, MaterialUi.ON_SURFACE, false);
      name.setPadding(dp(6), 0, 0, 0);
      tab.addView(name);
      tab.setContentDescription(PAGE_NAMES[i]);
      tab.setClickable(true);
      tab.setOnClickListener(v -> pager.setCurrentItem(index, true));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
      lp.setMargins(dp(2), 0, dp(2), 0);
      tabs.addView(tab, lp);
      tabViews[i] = tab;
    }
    ImageView close = new ImageView(cover);
    close.setImageResource(R.drawable.ic_close);
    close.setColorFilter(MaterialUi.color(cover, MaterialUi.MUTED));
    close.setPadding(dp(10), dp(10), dp(10), dp(10));
    close.setContentDescription("Cerrar panel");
    MaterialUi.ripple(close);
    close.setOnClickListener(v -> bubble());
    tabs.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));

    Runnable paintTabs =
        () -> {
          for (int i = 0; i < 3; i++) {
            boolean on = pager.getCurrentItem() == i;
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            bg.setColor(
                on
                    ? MaterialUi.color(
                        cover, com.google.android.material.R.attr.colorSecondaryContainer)
                    : 0);
            tabViews[i].setBackground(bg);
            int fg =
                MaterialUi.color(
                    cover,
                    on
                        ? com.google.android.material.R.attr.colorOnSecondaryContainer
                        : MaterialUi.MUTED);
            ((ImageView) tabViews[i].getChildAt(0)).setColorFilter(fg);
            ((TextView) tabViews[i].getChildAt(1)).setTextColor(fg);
          }
        };
    pager.registerOnPageChangeCallback(
        new androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
          @Override
          public void onPageSelected(int position) {
            getSharedPreferences("panel", 0).edit().putInt("page", position).apply();
            paintTabs.run();
          }
        });
    pager.setCurrentItem(
        Math.max(0, Math.min(2, getSharedPreferences("panel", 0).getInt("page", 0))), false);
    paintTabs.run();
    show(sheet, panelWidth(), sheetHeight());
    final View shown = window;
    Runnable music = musicRefresh;
    Runnable refresh =
        () -> {
          if (window == shown && music != null) music.run();
        };
    nowPlayingView = refresh;
    refresh.run();
    sheet.post(refresh);
  }

  Runnable musicRefresh;

  View musicPage() {
    Media media = Media.get(this);
    LinearLayout page = new LinearLayout(cover);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setGravity(Gravity.CENTER_VERTICAL);
    page.setPadding(dp(16), dp(10), dp(16), dp(2));

    LinearLayout now = new LinearLayout(cover);
    now.setGravity(Gravity.CENTER_VERTICAL);
    page.addView(now, new LinearLayout.LayoutParams(-1, -2));
    com.google.android.material.imageview.ShapeableImageView art =
        new com.google.android.material.imageview.ShapeableImageView(cover);
    art.setShapeAppearanceModel(
        art.getShapeAppearanceModel().toBuilder().setAllCornerSizes(dp(16)).build());
    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
    art.setBackgroundColor(
        MaterialUi.color(cover, com.google.android.material.R.attr.colorSurfaceContainerHigh));
    now.addView(art, new LinearLayout.LayoutParams(dp(80), dp(80)));
    LinearLayout texts = new LinearLayout(cover);
    texts.setOrientation(LinearLayout.VERTICAL);
    texts.setPadding(dp(14), 0, 0, 0);
    now.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
    TextView title = label("", 18, MaterialUi.ON_SURFACE, true);
    title.setMaxLines(2);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    texts.addView(title);
    TextView artist = label("", 15, MaterialUi.MUTED, false);
    artist.setSingleLine();
    artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
    artist.setPadding(0, dp(2), 0, 0);
    texts.addView(artist);
    TextView source = label("", 13, androidx.appcompat.R.attr.colorPrimary, false);
    source.setSingleLine();
    source.setPadding(0, dp(4), 0, 0);
    texts.addView(source);
    MaterialUi.ripple(now);
    now.setOnClickListener(
        v -> {
          if (!media.available()) {
            run(
                "grant-media",
                r -> {
                  chip("Listo: ya veo qué suena");
                  main.postDelayed(
                      () -> {
                        Media.get(this).start();
                        if (expanded && !catalogMode) menu();
                      },
                      800);
                },
                e -> error(e));
            return;
          }
          bubble();
          String pkg = media.hasSession() ? media.pkg() : "com.spotify.music";
          run("launch " + pkg, r -> {}, e -> error(e));
        });

    // Transport: big round play between two smaller buttons.
    LinearLayout transport = new LinearLayout(cover);
    transport.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams transportLp = new LinearLayout.LayoutParams(-1, dp(64));
    transportLp.topMargin = dp(10);
    page.addView(transport, transportLp);
    com.google.android.material.button.MaterialButton previous =
        roundButton(transport, R.drawable.ic_previous, "Canción anterior", 52, 1,
            () -> mediaAction("previous", source));
    com.google.android.material.button.MaterialButton play =
        roundButton(transport, R.drawable.ic_play, "Reproducir", 64, 2,
            () -> mediaAction("play-pause", source));
    roundButton(transport, R.drawable.ic_next, "Canción siguiente", 52, 1,
        () -> mediaAction("next", source));
    ((LinearLayout.LayoutParams) play.getLayoutParams()).setMargins(dp(24), 0, dp(24), 0);

    LinearLayout vol = new LinearLayout(cover);
    vol.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(-1, dp(40));
    volLp.topMargin = dp(4);
    page.addView(vol, volLp);
    ImageView speaker = new ImageView(cover);
    speaker.setImageResource(R.drawable.ic_volume);
    speaker.setColorFilter(MaterialUi.color(cover, MaterialUi.MUTED));
    vol.addView(speaker, new LinearLayout.LayoutParams(dp(22), dp(22)));
    com.google.android.material.slider.Slider slider = volumeSlider();
    vol.addView(slider, new LinearLayout.LayoutParams(0, -2, 1));

    musicRefresh =
        () -> {
          boolean ok = media.available();
          if (!ok) {
            title.setText("Ver qué suena");
            artist.setText("Toca aquí para activarlo");
            source.setText("Una sola vez · usa root");
          } else if (!media.hasSession() || media.title().isEmpty()) {
            title.setText("Nada sonando");
            artist.setText("Toca para abrir Spotify");
            source.setText("");
          } else {
            title.setText(media.title());
            artist.setText(media.artist().isEmpty() ? media.appLabel() : media.artist());
            source.setText((media.isPlaying() ? "Sonando · " : "En pausa · ") + media.appLabel());
          }
          android.graphics.Bitmap bitmap = ok ? media.art(320) : null;
          if (bitmap != null) {
            art.setImageBitmap(bitmap);
            art.setPadding(0, 0, 0, 0);
            art.clearColorFilter();
          } else {
            art.setImageResource(R.drawable.ic_music);
            art.setPadding(dp(22), dp(22), dp(22), dp(22));
            art.setColorFilter(MaterialUi.color(cover, MaterialUi.MUTED));
          }
          boolean playing = media.isPlaying();
          play.setIconResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
          play.setContentDescription(playing ? "Pausar" : "Reproducir");
          int v = Media.volume(this);
          if (Math.round(slider.getValue()) != v && v <= slider.getValueTo()) slider.setValue(v);
        };
    return page;
  }

  com.google.android.material.button.MaterialButton roundButton(
      LinearLayout row, int icon, String description, int size, int tone, Runnable action) {
    com.google.android.material.button.MaterialButton b =
        MaterialUi.button(
            cover,
            "",
            () -> {
              if (!busy) action.run();
            });
    MaterialUi.tone(b, tone);
    MaterialUi.icon(b, icon, description);
    b.setIconSize(dp(size >= 64 ? 32 : 26));
    b.setIconGravity(com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START);
    b.setInsetTop(0);
    b.setInsetBottom(0);
    b.setPadding(0, 0, 0, 0);
    b.setIconPadding(0);
    b.setCornerRadius(dp(size / 2));
    b.setMinimumHeight(0);
    b.setMinHeight(0);
    row.addView(b, new LinearLayout.LayoutParams(dp(size), dp(size)));
    // Center the icon in a square button.
    b.setIconGravity(com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START);
    b.setGravity(Gravity.CENTER);
    return b;
  }

  static class AppItem {
    final String pkg, label;
    final android.graphics.drawable.Drawable icon;
    final String header;

    AppItem(String pkg, String label, android.graphics.drawable.Drawable icon, String header) {
      this.pkg = pkg;
      this.label = label;
      this.icon = icon;
      this.header = header;
    }
  }

  // Like the phone's app drawer: 4 columns, favorites first, long-press to toggle favorite.
  View appsPage() {
    androidx.recyclerview.widget.RecyclerView list =
        new androidx.recyclerview.widget.RecyclerView(cover);
    list.setPadding(dp(8), dp(8), dp(8), dp(8));
    list.setClipToPadding(false);
    list.setNestedScrollingEnabled(true);
    androidx.recyclerview.widget.GridLayoutManager grid =
        new androidx.recyclerview.widget.GridLayoutManager(cover, 4);
    list.setLayoutManager(grid);
    java.util.ArrayList<AppItem> items = new java.util.ArrayList<>();
    grid.setSpanSizeLookup(
        new androidx.recyclerview.widget.GridLayoutManager.SpanSizeLookup() {
          @Override
          public int getSpanSize(int position) {
            return items.get(position).header != null ? 4 : 1;
          }
        });
    Runnable[] load = new Runnable[1];
    androidx.recyclerview.widget.RecyclerView.Adapter<
            androidx.recyclerview.widget.RecyclerView.ViewHolder>
        adapter =
            new androidx.recyclerview.widget.RecyclerView.Adapter<
                androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
              public int getItemCount() {
                return items.size();
              }

              public int getItemViewType(int position) {
                return items.get(position).header != null ? 1 : 0;
              }

              public androidx.recyclerview.widget.RecyclerView.ViewHolder onCreateViewHolder(
                  ViewGroup parent, int type) {
                if (type == 1) {
                  TextView h = label("", 12, MaterialUi.MUTED, false);
                  h.setPadding(dp(8), dp(6), 0, dp(4));
                  h.setLayoutParams(new ViewGroup.LayoutParams(-1, -2));
                  return new androidx.recyclerview.widget.RecyclerView.ViewHolder(h) {};
                }
                LinearLayout cell = new LinearLayout(cover);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(2), dp(8), dp(2), dp(8));
                ImageView icon = new ImageView(cover);
                cell.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
                TextView name = label("", 12, MaterialUi.ON_SURFACE, false);
                name.setSingleLine();
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setGravity(Gravity.CENTER);
                name.setPadding(0, dp(6), 0, 0);
                cell.addView(name, new LinearLayout.LayoutParams(-1, -2));
                MaterialUi.ripple(cell);
                cell.setLayoutParams(new ViewGroup.LayoutParams(-1, -2));
                return new androidx.recyclerview.widget.RecyclerView.ViewHolder(cell) {};
              }

              public void onBindViewHolder(
                  androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int position) {
                AppItem item = items.get(position);
                if (item.header != null) {
                  ((TextView) holder.itemView).setText(item.header);
                  return;
                }
                LinearLayout cell = (LinearLayout) holder.itemView;
                ((ImageView) cell.getChildAt(0)).setImageDrawable(item.icon);
                ((TextView) cell.getChildAt(1)).setText(item.label);
                cell.setContentDescription(
                    "Abrir " + item.label + ". Mantén pulsada para favorita");
                cell.setOnClickListener(
                    v -> {
                      if (busy) return;
                      bubble();
                      run("launch " + item.pkg, r -> {}, e -> error(e));
                    });
                cell.setOnLongClickListener(
                    v -> {
                      java.util.Set<String> favorites =
                          new java.util.HashSet<>(
                              getSharedPreferences("panel", 0)
                                  .getStringSet("favorites", java.util.Collections.emptySet()));
                      boolean added = favorites.add(item.pkg);
                      if (!added) favorites.remove(item.pkg);
                      getSharedPreferences("panel", 0)
                          .edit()
                          .putStringSet("favorites", favorites)
                          .apply();
                      v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                      chip(item.label + (added ? " en favoritas" : " fuera de favoritas"));
                      AppsWidget.refreshAll(PanelService.this);
                      load[0].run();
                      return true;
                    });
              }
            };
    list.setAdapter(adapter);
    load[0] =
        () -> {
          android.content.pm.PackageManager pm = getPackageManager();
          java.util.Set<String> favorites =
              getSharedPreferences("panel", 0)
                  .getStringSet("favorites", java.util.Collections.emptySet());
          java.util.ArrayList<AppItem> all = new java.util.ArrayList<>();
          java.util.HashSet<String> seen = new java.util.HashSet<>();
          for (android.content.pm.ResolveInfo ri :
              pm.queryIntentActivities(
                  new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName())) continue;
            if (ri.activityInfo.enabled
                && ri.activityInfo.applicationInfo.enabled
                && seen.add(pkg))
              all.add(new AppItem(pkg, ri.loadLabel(pm).toString(), ri.loadIcon(pm), null));
          }
          java.text.Collator collator = java.text.Collator.getInstance();
          all.sort((a, b) -> collator.compare(a.label, b.label));
          items.clear();
          java.util.ArrayList<AppItem> starred = new java.util.ArrayList<>();
          for (AppItem a : all) if (favorites.contains(a.pkg)) starred.add(a);
          if (!starred.isEmpty()) {
            items.add(new AppItem("", "", null, "Favoritas"));
            items.addAll(starred);
            items.add(new AppItem("", "", null, "Todas"));
          }
          for (AppItem a : all) if (!favorites.contains(a.pkg)) items.add(a);
          adapter.notifyDataSetChanged();
        };
    load[0].run();
    return list;
  }

  View morePage() {
    LinearLayout page = new LinearLayout(cover);
    page.setOrientation(LinearLayout.VERTICAL);
    page.setGravity(Gravity.CENTER_VERTICAL);
    page.setPadding(dp(10), dp(8), dp(10), dp(4));
    tileRow(page,
        tile(R.drawable.ic_recents, "Abiertas", () -> tasks(false)),
        tile(R.drawable.ic_close, "Cerrar apps", this::closeApps));
    tileRow(page,
        tile(R.drawable.ic_tune, "Brillo y USB", this::controls),
        tile(R.drawable.ic_keyboard, "Escribir", this::typeScreen));
    tileRow(page,
        tile(R.drawable.ic_back, "Atrás", () -> navigate("back")),
        tile(R.drawable.ic_home, "Inicio", () -> navigate("home")));
    return page;
  }

  void musicButton(LinearLayout row, String label, String description, Runnable action) {
    com.google.android.material.button.MaterialButton b =
        MaterialUi.button(
            cover,
            label,
            () -> {
              if (!busy) action.run();
            });
    b.setContentDescription(description);
    if (description.equals("Canción anterior"))
      MaterialUi.icon(b, R.drawable.ic_previous, description);
    else if (description.equals("Canción siguiente"))
      MaterialUi.icon(b, R.drawable.ic_next, description);
    else if (description.equals("Reproducir o pausar")) {
      MaterialUi.icon(b, R.drawable.ic_play_pause, description);
      MaterialUi.tone(b, 2);
    }
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
    lp.setMargins(dp(2), 0, dp(2), 0);
    row.addView(b, lp);
  }

  void mediaAction(String key, TextView info) {
    // Direct session control first: instant, no root and works for any player.
    if (Media.get(this).command(key)) return;
    info.setText("Enviando...");
    run(
        "media " + key,
        r -> {
          if (info.isAttachedToWindow()) info.setText("");
        },
        e -> {
          if (info.isAttachedToWindow()) info.setText(e);
        });
  }

  TextView caption(LinearLayout box, String value) {
    TextView t = MaterialUi.text(cover, value, false);
    t.setTag("keep");
    t.setTextSize(12);
    t.setTextColor(MaterialUi.color(cover, MaterialUi.MUTED));
    t.setPadding(dp(4), dp(4), 0, dp(2));
    box.addView(t);
    return t;
  }

  com.google.android.material.button.MaterialButton chipButton(
      LinearLayout row, String label, Runnable action) {
    com.google.android.material.button.MaterialButton b =
        MaterialUi.button(
            cover,
            label,
            () -> {
              if (!busy) action.run();
            });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
    lp.setMargins(dp(2), 0, dp(2), 0);
    row.addView(b, lp);
    return b;
  }

  // For apps whose field never brings up the keyboard on the cover: type here, send there.
  void typeScreen() {
    catalogMode = true;
    expanded = true;
    LinearLayout box = layout("Escribir en la app abierta");
    com.google.android.material.textfield.TextInputLayout field =
        new com.google.android.material.textfield.TextInputLayout(
            cover, null, com.google.android.material.R.attr.textInputOutlinedStyle);
    field.setHint("Texto");
    field.setEndIconMode(
        com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE);
    com.google.android.material.textfield.TextInputEditText input =
        new com.google.android.material.textfield.TextInputEditText(field.getContext());
    input.setSingleLine(true);
    input.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
    field.addView(input, new LinearLayout.LayoutParams(-1, -2));
    box.addView(field, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout actions = new LinearLayout(cover);
    LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
    actionsLp.topMargin = dp(8);
    box.addView(actions, actionsLp);
    Runnable[] send = new Runnable[2];
    for (int i = 0; i < 2; i++) {
      final boolean enter = i == 1;
      send[i] =
          () -> {
            String text = String.valueOf(input.getText());
            if (text.isEmpty()) return;
            ((android.view.inputmethod.InputMethodManager)
                    cover.getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
            bubble();
            String encoded =
                android.util.Base64.encodeToString(
                    text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
            // Let focus return to the app before typing into it.
            main.postDelayed(
                () -> run("type " + encoded + (enter ? " enter" : ""), r -> {}, e -> error(e)),
                450);
          };
    }
    MaterialUi.tone(chipButton(actions, "Cancelar", this::bubble), 0);
    chipButton(actions, "Pegar", send[0]);
    MaterialUi.tone(chipButton(actions, "Pegar + Enter", send[1]), 2);
    input.setOnEditorActionListener(
        (v, id, e) -> {
          send[0].run();
          return true;
        });
    show(box, panelWidth(), -2);
    WindowManager.LayoutParams p = (WindowManager.LayoutParams) window.getLayoutParams();
    p.softInputMode =
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE;
    try {
      wm.updateViewLayout(window, p);
    } catch (Exception ignored) {
    }
    input.requestFocus();
    input.postDelayed(
        () ->
            ((android.view.inputmethod.InputMethodManager)
                    cover.getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT),
        250);
  }

  void controls() {
    catalogMode = false;
    expanded = true;
    LinearLayout box = layout("");
    TextView info = MaterialUi.text(cover, "Consultando…", false);
    info.setTag("keep");
    info.setTextSize(15);
    info.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    info.setSingleLine();
    info.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    box.addView(info);

    caption(box, "Brillo de esta pantalla");
    LinearLayout light = new LinearLayout(cover);
    box.addView(light);
    chipButton(light, "−", () -> adjustControl("brightness down", info))
        .setContentDescription("Menos brillo");
    chipButton(light, "+", () -> adjustControl("brightness up", info))
        .setContentDescription("Más brillo");
    chipButton(light, "Auto", () -> adjustControl("brightness auto", info))
        .setContentDescription("Brillo automático");

    caption(box, "Cable USB");
    LinearLayout usb = new LinearLayout(cover);
    box.addView(usb);
    chipButton(usb, "Archivos", () -> usbMode("mtp", info))
        .setContentDescription("USB en modo transferir archivos");
    chipButton(usb, "Solo carga", () -> usbMode("none", info))
        .setContentDescription("USB solo para cargar");

    LinearLayout rescueRow = new LinearLayout(cover);
    rescueRow.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams rescueLp = new LinearLayout.LayoutParams(-1, dp(44));
    rescueLp.topMargin = dp(2);
    box.addView(rescueRow, rescueLp);
    TextView rescueText =
        MaterialUi.text(cover, "Abrir aquí lo que pida abrir el teléfono", false);
    rescueText.setTag("keep");
    rescueText.setTextSize(13);
    rescueText.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    rescueText.setPadding(dp(4), 0, dp(8), 0);
    rescueRow.addView(rescueText, new LinearLayout.LayoutParams(0, -2, 1));
    com.google.android.material.materialswitch.MaterialSwitch toggle =
        new com.google.android.material.materialswitch.MaterialSwitch(cover);
    toggle.setChecked(getSharedPreferences("panel", 0).getBoolean("rescue", true));
    toggle.setContentDescription("Rescate automático de la pantalla interna");
    toggle.setOnCheckedChangeListener(
        (b, on) -> getSharedPreferences("panel", 0).edit().putBoolean("rescue", on).apply());
    rescueRow.addView(toggle);

    LinearLayout bottom = new LinearLayout(cover);
    LinearLayout.LayoutParams bottomLp = new LinearLayout.LayoutParams(-1, -2);
    box.addView(bottom, bottomLp);
    MaterialUi.tone(chipButton(bottom, "Traer de la interna", () -> tasks(true)), 0);
    MaterialUi.tone(chipButton(bottom, "Volver", this::menu), 0);
    show(box, panelWidth(), -2);
    adjustControl("controls", info);
  }

  void usbMode(String mode, TextView info) {
    info.setText("Cambiando USB…");
    run(
        "usb " + mode,
        r -> {
          if (info.isAttachedToWindow()) info.setText("USB: " + usbLabel(r.optString("usb")));
        },
        e -> {
          if (info.isAttachedToWindow()) info.setText("No se pudo: " + e);
        });
  }

  static String usbLabel(String config) {
    if (config.contains("mtp")) return "archivos";
    if (config.contains("ptp")) return "fotos (PTP)";
    if (config.equals("adb")) return "solo carga";
    return "solo carga";
  }

  void adjustControl(String action, TextView info) {
    info.setText("Aplicando…");
    run(
        action,
        r -> {
          if (!info.isAttachedToWindow()) return;
          String light =
              "Brillo "
                  + (r.optBoolean("auto")
                      ? "automático"
                      : Math.round(r.optInt("brightness") * 100f / 255) + "%");
          info.setText(light);
          if (action.equals("controls"))
            run(
                "usb status",
                u -> {
                  if (info.isAttachedToWindow())
                    info.setText(light + " · USB: " + usbLabel(u.optString("usb")));
                },
                e -> {});
        },
        e -> {
          if (info.isAttachedToWindow()) info.setText("No se pudo: " + e);
        });
  }

  void navigate(String action) {
    bubble();
    run(action, r -> {}, e -> error(e));
  }

  interface Done {
    void call(JSONObject r);
  }

  interface Error {
    void call(String s);
  }

  void run(String command, Done done, Error error) {
    if (busy) return;
    busy = true;
    executor.execute(
        () -> {
          try {
            JSONObject r = RootClient.run(this, command);
            main.post(
                () -> {
                  busy = false;
                  done.call(r);
                });
          } catch (Exception e) {
            main.post(
                () -> {
                  busy = false;
                  error.call(e.getMessage());
                });
          }
        });
  }

  void error(String text) {
    expanded = true;
    LinearLayout box = layout("No se pudo completar");
    TextView t = MaterialUi.text(cover, "", false);
    t.setText(text);
    t.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    t.setTextSize(14);
    box.addView(t);
    button(box, "Volver", () -> menu());
    show(box, panelWidth(), -2);
  }

  void closeApps() {
    catalogMode = false;
    expanded = true;
    LinearLayout loading = layout("Cerrar apps");
    TextView hint = MaterialUi.text(cover, "Consultando ventanas...", false);
    loading.addView(hint);
    show(loading, panelWidth(), -2);
    final View origin = window;
    run(
        "list",
        r -> {
          if (window != origin) return;
          try {
            LinearLayout box = layout("Cerrar apps");
            TextView info =
                MaterialUi.text(
                    cover,
                    "Cierra ventanas como en Recientes. La música puede seguir en segundo plano.",
                    false);
            info.setTextSize(12);
            box.addView(info);
            ScrollView scroll = new ScrollView(cover);
            LinearLayout list = new LinearLayout(cover);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            JSONArray items = r.getJSONArray("items");
            int count = 0;
            for (int i = 0; i < items.length(); i++) {
              JSONObject item = items.getJSONObject(i);
              String pkg = item.getString("package");
              if (pkg.equals("com.android.systemui")) continue;
              final int id = item.getInt("id");
              String label = pkg;
              try {
                label =
                    getPackageManager()
                        .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))
                        .toString();
              } catch (Exception ignored) {
              }
              LinearLayout row = new LinearLayout(cover);
              row.setGravity(Gravity.CENTER_VERTICAL);
              list.addView(row, new LinearLayout.LayoutParams(-1, dp(64)));
              TextView title =
                  MaterialUi.text(
                      cover,
                      label + (item.getInt("display") == 1 ? "\nExterna" : "\nInterna"),
                      false);
              title.setTextSize(14);
              title.setMaxLines(2);
              title.setEllipsize(android.text.TextUtils.TruncateAt.END);
              row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
              com.google.android.material.button.MaterialButton close =
                  MaterialUi.button(cover, "Cerrar", () -> {});
              MaterialUi.tone(close, 0);
              close.setContentDescription("Cerrar " + label);
              row.addView(close, new LinearLayout.LayoutParams(dp(88), dp(48)));
              close.setOnClickListener(
                  v -> {
                    if (busy) return;
                    final View view = window;
                    close.setEnabled(false);
                    run(
                        "close " + id,
                        x -> {
                          if (window == view) closeApps();
                        },
                        e -> {
                          if (window == view) {
                            close.setEnabled(true);
                            info.setText(e);
                          }
                        });
                  });
              count++;
            }
            if (count == 0)
              list.addView(MaterialUi.text(cover, "No hay ventanas de apps para cerrar.", false));
            button(box, "Actualizar", () -> closeApps());
            button(box, "Volver", () -> menu());
            show(box, panelWidth(), cover.getResources().getDisplayMetrics().heightPixels - dp(32));
          } catch (Exception e) {
            error(e.getMessage());
          }
        },
        e -> {
          if (window == origin) error(e);
        });
  }

  void tasks(boolean internalOnly) {
    final View origin = window;
    run(
        "list",
        r -> {
          if (window != origin || !expanded) return;
          try {
            LinearLayout box =
                layout(internalOnly ? "Traer desde la interna" : "Aplicaciones abiertas");
            ScrollView scroll = new ScrollView(cover);
            LinearLayout list = new LinearLayout(cover);
            list.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(list);
            box.addView(scroll, new LinearLayout.LayoutParams(-1, dp(176)));
            JSONArray items = r.getJSONArray("items");
            int count = 0;
            java.util.HashSet<String> shownPkgs = new java.util.HashSet<>();
            for (int i = 0; i < items.length(); i++) {
              JSONObject item = items.getJSONObject(i);
              int display = item.getInt("display"), id = item.getInt("id");
              if (internalOnly && display != 0) continue;
              String pkg = item.getString("package"), label = pkg;
              try {
                label =
                    getPackageManager()
                        .getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))
                        .toString();
              } catch (Exception ignored) {
              }
              final int task = id;
              if (!shownPkgs.add(pkg)) continue;
              list.addView(taskRow(pkg, label, display == 0, () -> {
                bubble();
                run("switch " + task, x -> {}, e -> error(e));
              }));
              count++;
            }
            if (count == 0) {
              TextView empty = MaterialUi.text(cover, "", false);
              empty.setText(
                  internalOnly
                      ? "No hay aplicaciones que traer."
                      : "No hay aplicaciones abiertas.");
              empty.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
              list.addView(empty);
            }
            button(box, "Volver", () -> menu());
            show(box, panelWidth(), -2);
          } catch (Exception e) {
            error(e.getMessage());
          }
        },
        e -> error(e));
  }

  // One open app: icon, name and, when it is stuck on the inner screen, a hint.
  View taskRow(String pkg, String label, boolean inner, Runnable action) {
    LinearLayout row = new LinearLayout(cover);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(8), 0, dp(8), 0);
    row.setMinimumHeight(dp(52));
    ImageView icon = new ImageView(cover);
    try {
      icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg));
    } catch (Exception ignored) {
    }
    row.addView(icon, new LinearLayout.LayoutParams(dp(30), dp(30)));
    TextView name = MaterialUi.text(cover, inner ? label + "\nEn la interna · toca para traerla" : label, false);
    name.setTag("keep");
    name.setTextSize(14);
    name.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
    name.setPadding(dp(12), 0, 0, 0);
    name.setMaxLines(2);
    row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    MaterialUi.ripple(row);
    row.setContentDescription((inner ? "Traer " : "Abrir ") + label);
    row.setOnClickListener(
        v -> {
          if (!busy) action.run();
        });
    return row;
  }

  public void onDisplayAdded(int id) {
    if (id == 1) attach();
  }

  public void onDisplayRemoved(int id) {
    if (id == 1) {
      remove();
      cover = null;
      wm = null;
    }
  }

  public void onDisplayChanged(int id) {
    if (id == 1
        && dm.getDisplay(1) != null
        && dm.getDisplay(1).getState() == Display.STATE_OFF
        && expanded) bubble();
  }

  public void onDestroy() {
    if (instance == this) instance = null;
    destroyed = true;
    stopWatcher();
    main.removeCallbacks(playbackWatch);
    playbackExecutor.shutdownNow();
    getSharedPreferences("panel", 0).unregisterOnSharedPreferenceChangeListener(listener);
    if (dm != null) dm.unregisterDisplayListener(this);
    remove();
    executor.shutdownNow();
    rescueExecutor.shutdownNow();
    Media.get(this).unlisten(mediaChanged);
    super.onDestroy();
  }
}
