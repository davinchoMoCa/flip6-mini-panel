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
        if ("enabled".equals(key)) {
          if (prefs.getBoolean("enabled", false)) attach();
          else remove();
        }
      };

  public void onServiceConnected() {
    if (!getSharedPreferences("panel", 0).contains("enabled"))
      getSharedPreferences("panel", 0).edit().putBoolean("enabled", true).apply();
    dm = getSystemService(DisplayManager.class);
    dm.registerDisplayListener(this, main);
    left = getSharedPreferences("panel", 0).getBoolean("left", true);
    getSharedPreferences("panel", 0).registerOnSharedPreferenceChangeListener(listener);
    if (getSharedPreferences("panel", 0).getBoolean("enabled", false)) attach();
    Media.get(this).listen(mediaChanged);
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
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1);
      lp.setMargins(dp(3), dp(3), dp(3), dp(3));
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

  void menu() {
    catalogMode = false;
    expanded = true;
    Media media = Media.get(this);
    LinearLayout box = layout("");
    LinearLayout columns = new LinearLayout(cover);
    box.addView(columns, new LinearLayout.LayoutParams(-1, -2));

    // Left: now playing, transport and volume.
    LinearLayout music = new LinearLayout(cover);
    music.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams musicLp = new LinearLayout.LayoutParams(0, -2, 1.35f);
    musicLp.rightMargin = dp(8);
    columns.addView(music, musicLp);

    LinearLayout now = new LinearLayout(cover);
    now.setGravity(Gravity.CENTER_VERTICAL);
    music.addView(now, new LinearLayout.LayoutParams(-1, dp(64)));
    com.google.android.material.imageview.ShapeableImageView art =
        new com.google.android.material.imageview.ShapeableImageView(cover);
    art.setShapeAppearanceModel(
        art.getShapeAppearanceModel().toBuilder().setAllCornerSizes(dp(12)).build());
    art.setScaleType(ImageView.ScaleType.CENTER_CROP);
    art.setBackgroundColor(
        MaterialUi.color(cover, com.google.android.material.R.attr.colorSurfaceContainerHigh));
    now.addView(art, new LinearLayout.LayoutParams(dp(56), dp(56)));
    LinearLayout texts = new LinearLayout(cover);
    texts.setOrientation(LinearLayout.VERTICAL);
    texts.setPadding(dp(10), 0, 0, 0);
    now.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
    TextView title = MaterialUi.text(cover, "", true);
    title.setTag("keep");
    title.setTextSize(15);
    title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    title.setSingleLine();
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    texts.addView(title);
    TextView artist = MaterialUi.text(cover, "", false);
    artist.setTag("keep");
    artist.setTextSize(13);
    artist.setSingleLine();
    artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
    texts.addView(artist);
    TextView source = MaterialUi.text(cover, "", false);
    source.setTag("keep");
    source.setTextSize(12);
    source.setTextColor(MaterialUi.color(cover, androidx.appcompat.R.attr.colorPrimary));
    source.setSingleLine();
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

    LinearLayout transport = new LinearLayout(cover);
    LinearLayout.LayoutParams transportLp = new LinearLayout.LayoutParams(-1, -2);
    transportLp.topMargin = dp(8);
    music.addView(transport, transportLp);
    musicButton(transport, "", "Canción anterior", () -> mediaAction("previous", source));
    musicButton(transport, "", "Reproducir o pausar", () -> mediaAction("play-pause", source));
    musicButton(transport, "", "Canción siguiente", () -> mediaAction("next", source));
    com.google.android.material.button.MaterialButton play =
        (com.google.android.material.button.MaterialButton) transport.getChildAt(1);

    LinearLayout vol = new LinearLayout(cover);
    vol.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(-1, dp(44));
    volLp.topMargin = dp(4);
    music.addView(vol, volLp);
    ImageView speaker = new ImageView(cover);
    speaker.setImageResource(R.drawable.ic_volume);
    speaker.setColorFilter(MaterialUi.color(cover, MaterialUi.MUTED));
    vol.addView(speaker, new LinearLayout.LayoutParams(dp(20), dp(20)));
    com.google.android.material.slider.Slider slider = volumeSlider();
    vol.addView(slider, new LinearLayout.LayoutParams(0, -2, 1));

    // Right: shortcuts.
    LinearLayout grid = new LinearLayout(cover);
    grid.setOrientation(LinearLayout.VERTICAL);
    columns.addView(grid, new LinearLayout.LayoutParams(0, -2, 1));
    tileRow(grid, tile(R.drawable.ic_apps, "Apps", this::allApps), tile(R.drawable.ic_recents, "Abiertas", () -> tasks(false)));
    tileRow(grid, tile(R.drawable.ic_close, "Cerrar", this::closeApps), tile(R.drawable.ic_tune, "Ajustes", this::controls));
    tileRow(grid, tile(R.drawable.ic_back, "Atrás", () -> navigate("back")), tile(R.drawable.ic_home, "Inicio", () -> navigate("home")));

    show(box, panelWidth(), -2);
    final View shown = window;
    Runnable refresh =
        () -> {
          if (window != shown) return;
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
          android.graphics.Bitmap bitmap = ok ? media.art(256) : null;
          if (bitmap != null) {
            art.setImageBitmap(bitmap);
            art.setPadding(0, 0, 0, 0);
            art.clearColorFilter();
          } else {
            art.setImageResource(R.drawable.ic_music);
            art.setPadding(dp(14), dp(14), dp(14), dp(14));
            art.setColorFilter(MaterialUi.color(cover, MaterialUi.MUTED));
          }
          MaterialUi.icon(
              play,
              media.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play,
              media.isPlaying() ? "Pausar" : "Reproducir");
          int v = Media.volume(this);
          if (Math.round(slider.getValue()) != v && v <= slider.getValueTo()) slider.setValue(v);
        };
    nowPlayingView = refresh;
    refresh.run();
    title.post(refresh);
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
        MaterialUi.text(cover, "Traer aquí lo que se abra en la interna", false);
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

  static class AppEntry {
    String pkg, label;
    android.graphics.drawable.Drawable icon;

    AppEntry(String p, String l, android.graphics.drawable.Drawable i) {
      pkg = p;
      label = l;
      icon = i;
    }
  }

  void allApps() {
    expanded = true;
    catalogMode = true;
    android.content.pm.PackageManager pm = getPackageManager();
    java.util.ArrayList<AppEntry> apps = new java.util.ArrayList<>();
    java.util.HashSet<String> seen = new java.util.HashSet<>();
    Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(query, 0)) {
      String pkg = ri.activityInfo.packageName;
      if (ri.activityInfo.enabled && ri.activityInfo.applicationInfo.enabled && seen.add(pkg))
        apps.add(new AppEntry(pkg, ri.loadLabel(pm).toString(), ri.loadIcon(pm)));
    }
    apps.sort((a, b) -> java.text.Collator.getInstance().compare(a.label, b.label));
    LinearLayout box = layout("");
    com.google.android.material.textfield.TextInputLayout searchBox =
        new com.google.android.material.textfield.TextInputLayout(
            cover, null, com.google.android.material.R.attr.textInputOutlinedStyle);
    searchBox.setHint("Buscar apps");
    searchBox.setEndIconMode(
        com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT);
    com.google.android.material.textfield.TextInputEditText search =
        new com.google.android.material.textfield.TextInputEditText(searchBox.getContext());
    search.setSingleLine(true);
    search.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
    searchBox.addView(search, new LinearLayout.LayoutParams(-1, -2));
    box.addView(searchBox, new LinearLayout.LayoutParams(-1, -2));
    com.google.android.material.button.MaterialButtonToggleGroup tabs =
        new com.google.android.material.button.MaterialButtonToggleGroup(cover);
    tabs.setSingleSelection(true);
    tabs.setSelectionRequired(true);
    LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(-1, dp(48));
    tabLp.topMargin = dp(8);
    tabLp.bottomMargin = dp(8);
    box.addView(tabs, tabLp);
    com.google.android.material.button.MaterialButton
        all = MaterialUi.button(cover, "Todas", () -> {}),
        stars = MaterialUi.button(cover, "Favoritas", () -> {});
    all.setId(View.generateViewId());
    stars.setId(View.generateViewId());
    for (com.google.android.material.button.MaterialButton tab :
        new com.google.android.material.button.MaterialButton[] {all, stars}) {
      tab.setCheckable(true);
      tab.setStrokeWidth(dp(1));
      tab.setStrokeColor(
          android.content.res.ColorStateList.valueOf(
              MaterialUi.color(cover, com.google.android.material.R.attr.colorOutline)));
      tabs.addView(tab, new LinearLayout.LayoutParams(0, -1, 1));
    }
    tabs.check(all.getId());
    ScrollView scroll = new ScrollView(cover);
    LinearLayout list = new LinearLayout(cover);
    list.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(list);
    box.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    java.util.Set<String> favorites =
        new java.util.HashSet<>(
            getSharedPreferences("panel", 0)
                .getStringSet("favorites", java.util.Collections.emptySet()));
    boolean[] onlyFavorites = {false};
    Runnable[] render = new Runnable[1];
    render[0] =
        () -> {
          list.removeAllViews();
          String term = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
          MaterialUi.tone(all, onlyFavorites[0] ? 0 : 1);
          MaterialUi.tone(stars, onlyFavorites[0] ? 1 : 0);
          int count = 0;
          for (AppEntry app : apps) {
            if (onlyFavorites[0] && !favorites.contains(app.pkg)) continue;
            if (!app.label.toLowerCase(java.util.Locale.ROOT).contains(term)
                && !app.pkg.toLowerCase(java.util.Locale.ROOT).contains(term)) continue;
            count++;
            LinearLayout row = new LinearLayout(cover);
            row.setGravity(Gravity.CENTER_VERTICAL);
            list.addView(row, new LinearLayout.LayoutParams(-1, dp(56)));
            LinearLayout open = new LinearLayout(cover);
            open.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(open, new LinearLayout.LayoutParams(0, -1, 1));
            ImageView icon = new ImageView(cover);
            icon.setImageDrawable(app.icon);
            open.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView label = MaterialUi.text(cover, "", false);
            label.setText(app.label);
            label.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
            label.setTextSize(14);
            label.setMaxLines(2);
            label.setPadding(dp(8), 0, 0, 0);
            open.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialUi.ripple(open);
            open.setContentDescription("Abrir " + app.label);
            open.setOnClickListener(
                v -> {
                  if (busy) return;
                  ((android.view.inputmethod.InputMethodManager)
                          cover.getSystemService(INPUT_METHOD_SERVICE))
                      .hideSoftInputFromWindow(search.getWindowToken(), 0);
                  bubble();
                  run("launch " + app.pkg, r -> {}, e -> error(e));
                });
            com.google.android.material.button.MaterialButton star =
                MaterialUi.button(cover, "", () -> {});
            MaterialUi.tone(star, 0);
            star.setText(favorites.contains(app.pkg) ? "★" : "☆");
            star.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
            star.setTextSize(22);
            star.setPadding(0, 0, 0, 0);
            star.setTextColor(MaterialUi.color(cover, androidx.appcompat.R.attr.colorPrimary));
            star.setContentDescription(
                (favorites.contains(app.pkg) ? "Quitar favorito " : "Marcar favorito ")
                    + app.label);
            row.addView(star, new LinearLayout.LayoutParams(dp(48), -1));
            star.setOnClickListener(
                v -> {
                  if (!favorites.remove(app.pkg)) favorites.add(app.pkg);
                  getSharedPreferences("panel", 0)
                      .edit()
                      .putStringSet("favorites", new java.util.HashSet<>(favorites))
                      .apply();
                  render[0].run();
                });
          }
          MaterialUi.normalize(list);
          if (count == 0) {
            TextView empty = MaterialUi.text(cover, "", false);
            empty.setText(
                onlyFavorites[0]
                    ? "Marca ☆ en Todas para guardar favoritas."
                    : "No se encontraron apps.");
            empty.setTextColor(MaterialUi.color(cover, MaterialUi.ON_SURFACE));
            list.addView(empty);
          }
        };
    search.addTextChangedListener(
        new android.text.TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int before, int count) {
            render[0].run();
          }

          public void afterTextChanged(android.text.Editable e) {}
        });
    tabs.addOnButtonCheckedListener(
        (group, id, checked) -> {
          if (checked) {
            onlyFavorites[0] = id == stars.getId();
            render[0].run();
          }
        });
    button(box, "Volver", () -> menu());
    render[0].run();
    show(box, panelWidth(), cover.getResources().getDisplayMetrics().heightPixels - dp(32));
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
    destroyed = true;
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
