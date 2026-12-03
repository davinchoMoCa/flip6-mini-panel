package local.flip6.minipanel;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;

/** RemoteViews page for Samsung's cover widget host, with live song info when available. */
public class CoverWidget extends AppWidgetProvider {
  public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
    Media.get(context).start();
    for (int id : ids) update(context, manager, id, "");
  }

  static void refreshAll(Context c) {
    refreshAll(c, "");
  }

  static void refreshAll(Context c, String message) {
    AppWidgetManager m = AppWidgetManager.getInstance(c);
    for (int id : m.getAppWidgetIds(new ComponentName(c, CoverWidget.class)))
      update(c, m, id, message);
  }

  static void update(Context c, AppWidgetManager manager, int id, String message) {
    RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.cover_widget);
    Media media = Media.get(c);
    boolean session = media.hasSession();
    String title = session ? media.title() : "";
    String artist = session ? media.artist() : "";
    if (!session || title.isEmpty()) {
      v.setTextViewText(R.id.widget_title, "Nada sonando");
      v.setTextViewText(R.id.widget_artist, "Toca para abrir Spotify");
    } else {
      v.setTextViewText(R.id.widget_title, title);
      v.setTextViewText(R.id.widget_artist, artist.isEmpty() ? media.appLabel() : artist);
    }
    String status = message;
    if (status.isEmpty() && session) status = (media.isPlaying() ? "Sonando · " : "En pausa · ") + media.appLabel();
    if (status.isEmpty() && !media.available()) status = "Activa «Ahora suena» en el panel";
    v.setTextViewText(R.id.widget_status, status);
    Bitmap art = session ? media.art(192) : null;
    if (art != null) {
      v.setImageViewBitmap(R.id.widget_art, art);
      v.setViewVisibility(R.id.widget_art, View.VISIBLE);
      v.setViewVisibility(R.id.widget_art_placeholder, View.GONE);
      if (android.os.Build.VERSION.SDK_INT >= 31)
        v.setViewOutlinePreferredRadius(
            R.id.widget_art, 16, android.util.TypedValue.COMPLEX_UNIT_DIP);
    } else {
      v.setViewVisibility(R.id.widget_art, View.GONE);
      v.setViewVisibility(R.id.widget_art_placeholder, View.VISIBLE);
    }
    boolean playing = media.isPlaying();
    v.setImageViewResource(R.id.widget_play, playing ? R.drawable.ic_pause : R.drawable.ic_play);
    v.setContentDescription(R.id.widget_play, playing ? "Pausar" : "Reproducir");
    bind(c, v, R.id.widget_open, "open");
    bind(c, v, R.id.widget_apps, "apps");
    bind(c, v, R.id.widget_previous, "previous");
    bind(c, v, R.id.widget_play, "play");
    bind(c, v, R.id.widget_next, "next");
    bind(c, v, R.id.widget_lower, "lower");
    bind(c, v, R.id.widget_raise, "raise");
    manager.updateAppWidget(id, v);
  }

  static void bind(Context c, RemoteViews v, int view, String action) {
    Intent i = new Intent(c, CoverWidget.class).setAction(c.getPackageName() + ".widget." + action);
    v.setOnClickPendingIntent(
        view,
        PendingIntent.getBroadcast(
            c, view, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
  }

  @Override
  public void onReceive(Context c, Intent i) {
    super.onReceive(c, i);
    String a = i.getAction(), prefix = c.getPackageName() + ".widget.";
    if (a == null || !a.startsWith(prefix)) return;
    Media media = Media.get(c);
    String key = a.substring(prefix.length());
    // Fast paths that need no root: transport and volume.
    switch (key) {
      case "previous":
      case "play":
      case "next":
        if (media.command(key.equals("play") ? "play-pause" : key)) return;
        break;
      case "lower":
      case "raise":
        Media.adjustVolume(c, key.equals("raise"));
        refreshAll(
            c, "Volumen " + Media.volume(c) + "/" + Media.maxVolume(c));
        return;
    }
    String command;
    switch (key) {
      case "open":
        command =
            "launch " + (media.hasSession() && !media.pkg().isEmpty() ? media.pkg() : "com.spotify.music");
        break;
      case "apps":
        command = "launch local.flip6.minipanel";
        break;
      case "previous":
        command = "media previous";
        break;
      case "play":
        command = "media play-pause";
        break;
      case "next":
        command = "media next";
        break;
      default:
        return;
    }
    final PendingResult pending = goAsync();
    new Thread(
            () -> {
              try {
                RootClient.run(c, command);
              } catch (Exception e) {
                refreshAll(c, e.getMessage() == null ? "No se pudo completar" : e.getMessage());
              } finally {
                pending.finish();
              }
            },
            "CoverWidgetAction")
        .start();
  }
}
