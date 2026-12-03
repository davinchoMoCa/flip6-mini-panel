package local.flip6.minipanel;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.Toast;

/** Cover carousel card: big shortcuts into the edge panel's tools. */
public class ShortcutsWidget extends AppWidgetProvider {
  static final int[] IDS = {
    R.id.sc_open, R.id.sc_tasks, R.id.sc_close, R.id.sc_controls, R.id.sc_rescue, R.id.sc_search
  };
  static final String[] KEYS = {"open", "tasks", "close", "controls", "rescue", "search"};

  @Override
  public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
    for (int id : ids) {
      RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_shortcuts);
      for (int i = 0; i < IDS.length; i++) {
        Intent intent =
            new Intent(c, ShortcutsWidget.class)
                .setAction(c.getPackageName() + ".shortcut." + KEYS[i]);
        v.setOnClickPendingIntent(
            IDS[i],
            PendingIntent.getBroadcast(
                c, 100 + i, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
      }
      m.updateAppWidget(id, v);
    }
  }

  @Override
  public void onReceive(Context c, Intent i) {
    super.onReceive(c, i);
    String a = i.getAction(), prefix = c.getPackageName() + ".shortcut.";
    if (a == null || !a.startsWith(prefix)) return;
    String key = a.substring(prefix.length());
    if (key.equals("search")) {
      final PendingResult pending = goAsync();
      new Thread(
              () -> {
                try {
                  RootClient.run(c, "launch " + c.getPackageName());
                } catch (Exception ignored) {
                } finally {
                  pending.finish();
                }
              })
          .start();
      return;
    }
    PanelService panel = PanelService.instance;
    if (panel == null) {
      Toast.makeText(c, "Activa Mini Panel en Accesibilidad", Toast.LENGTH_LONG).show();
      return;
    }
    panel.openScreen(key);
  }
}
