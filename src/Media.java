package local.flip6.minipanel;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tracks the active media session through MediaSessionManager. Updates are pushed by Android, so
 * nothing polls root while music plays. Needs the MediaListener notification access; without it
 * {@link #available()} is false and callers fall back to the root bridge.
 */
final class Media {
  interface Listener {
    void changed();
  }

  private static Media instance;

  static synchronized Media get(Context c) {
    if (instance == null) instance = new Media(c.getApplicationContext());
    return instance;
  }

  final Context app;
  final Handler main = new Handler(Looper.getMainLooper());
  final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
  final ComponentName component;
  final MediaSessionManager sessions;
  MediaController current;
  boolean started;
  String lastKey = "";

  private Media(Context c) {
    app = c;
    component = new ComponentName(c, MediaListener.class);
    sessions = c.getSystemService(MediaSessionManager.class);
  }

  final MediaController.Callback callback =
      new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
          // Another player may have started; re-pick only when this one stopped.
          if (!isPlaying()) pick();
          else changed();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
          changed();
        }

        @Override
        public void onSessionDestroyed() {
          pick();
        }
      };

  final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = list -> pick();

  /** True once Android allows reading media sessions. */
  boolean available() {
    try {
      sessions.getActiveSessions(component);
      return true;
    } catch (SecurityException e) {
      return false;
    }
  }

  void start() {
    main.post(
        () -> {
          if (started) {
            pick();
            return;
          }
          try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, component, main);
            started = true;
          } catch (SecurityException ignored) {
            return;
          }
          pick();
        });
  }

  void pick() {
    List<MediaController> list;
    try {
      list = sessions.getActiveSessions(component);
    } catch (SecurityException e) {
      list = java.util.Collections.emptyList();
    }
    MediaController chosen = null;
    for (MediaController c : list)
      if (playing(c)) {
        chosen = c;
        break;
      }
    if (chosen == null && !list.isEmpty()) chosen = list.get(0);
    if (current != null
        && chosen != null
        && current.getSessionToken().equals(chosen.getSessionToken())) {
      changed();
      return;
    }
    if (current != null) current.unregisterCallback(callback);
    current = chosen;
    if (current != null) current.registerCallback(callback, main);
    changed();
  }

  void changed() {
    String key = pkg() + "|" + title() + "|" + artist() + "|" + isPlaying();
    boolean differs = !key.equals(lastKey);
    lastKey = key;
    for (Listener l : listeners) l.changed();
    if (differs) CoverWidget.refreshAll(app);
  }

  void listen(Listener l) {
    if (!listeners.contains(l)) listeners.add(l);
    start();
  }

  void unlisten(Listener l) {
    listeners.remove(l);
  }

  static boolean playing(MediaController c) {
    PlaybackState s = c == null ? null : c.getPlaybackState();
    return s != null
        && (s.getState() == PlaybackState.STATE_PLAYING
            || s.getState() == PlaybackState.STATE_BUFFERING);
  }

  boolean isPlaying() {
    return playing(current);
  }

  boolean hasSession() {
    return current != null;
  }

  String pkg() {
    return current == null ? "" : current.getPackageName();
  }

  String text(String key) {
    MediaMetadata m = current == null ? null : current.getMetadata();
    CharSequence s = m == null ? null : m.getText(key);
    return s == null ? "" : s.toString();
  }

  String title() {
    String t = text(MediaMetadata.METADATA_KEY_TITLE);
    return t.isEmpty() ? text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) : t;
  }

  String artist() {
    String a = text(MediaMetadata.METADATA_KEY_ARTIST);
    if (a.isEmpty()) a = text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
    return a.isEmpty() ? text(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) : a;
  }

  /** Label of the player app, e.g. "Spotify". */
  String appLabel() {
    try {
      return app.getPackageManager()
          .getApplicationLabel(app.getPackageManager().getApplicationInfo(pkg(), 0))
          .toString();
    } catch (Exception e) {
      return "";
    }
  }

  Bitmap art(int maxPx) {
    MediaMetadata m = current == null ? null : current.getMetadata();
    if (m == null) return null;
    Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
    if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
    if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
    if (b == null || b.isRecycled()) return null;
    int side = Math.max(b.getWidth(), b.getHeight());
    if (side <= maxPx) return b;
    float k = maxPx / (float) side;
    return Bitmap.createScaledBitmap(
        b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
  }

  /** Sends a transport command to the active session. False when there is none. */
  boolean command(String key) {
    if (current == null) return false;
    MediaController.TransportControls t = current.getTransportControls();
    switch (key) {
      case "play-pause":
        if (isPlaying()) t.pause();
        else t.play();
        return true;
      case "next":
        t.skipToNext();
        return true;
      case "previous":
        t.skipToPrevious();
        return true;
      default:
        return false;
    }
  }

  // Media volume does not need root.
  static int volume(Context c) {
    return c.getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC);
  }

  static int maxVolume(Context c) {
    return c.getSystemService(AudioManager.class).getStreamMaxVolume(AudioManager.STREAM_MUSIC);
  }

  static void setVolume(Context c, int value) {
    c.getSystemService(AudioManager.class)
        .setStreamVolume(
            AudioManager.STREAM_MUSIC, Math.max(0, Math.min(maxVolume(c), value)), 0);
  }

  static void adjustVolume(Context c, boolean up) {
    c.getSystemService(AudioManager.class)
        .adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
            0);
  }
}
