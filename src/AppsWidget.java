package local.flip6.minipanel;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Icon;
import android.view.View;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Cover carousel card: the app drawer, favorites first. Taps open the app on the cover. */
public class AppsWidget extends AppWidgetProvider {
  static final String OPEN = ".apps.open";

  @Override
  public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
    for (int id : ids) update(c, m, id);
  }

  static void refreshAll(Context c) {
    AppWidgetManager m = AppWidgetManager.getInstance(c);
    for (int id : m.getAppWidgetIds(new ComponentName(c, AppsWidget.class))) update(c, m, id);
  }

  static final class Entry {
    final String pkg, label;
    final ApplicationInfo info;

    Entry(String pkg, String label, ApplicationInfo info) {
      this.pkg = pkg;
      this.label = label;
      this.info = info;
    }
  }

  static void update(Context c, AppWidgetManager m, int id) {
    PackageManager pm = c.getPackageManager();
    Set<String> favorites =
        c.getSharedPreferences("panel", 0).getStringSet("favorites", Collections.emptySet());
    ArrayList<Entry> starred = new ArrayList<>(), rest = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    for (ResolveInfo ri :
        pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
      String pkg = ri.activityInfo.packageName;
      if (!ri.activityInfo.enabled || !ri.activityInfo.applicationInfo.enabled || !seen.add(pkg))
        continue;
      Entry e = new Entry(pkg, ri.loadLabel(pm).toString(), ri.activityInfo.applicationInfo);
      (favorites.contains(pkg) ? starred : rest).add(e);
    }
    java.text.Collator collator = java.text.Collator.getInstance();
    starred.sort((a, b) -> collator.compare(a.label, b.label));
    rest.sort((a, b) -> collator.compare(a.label, b.label));
    starred.addAll(rest);

    RemoteViews.RemoteCollectionItems.Builder items =
        new RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1).setHasStableIds(true);
    int index = 0;
    for (Entry e : starred) {
      RemoteViews cell = new RemoteViews(c.getPackageName(), R.layout.widget_apps_item);
      // Icons are loaded by the host from each app's own resources: no bitmaps in the parcel.
      Icon icon =
          e.info.icon != 0
              ? Icon.createWithResource(e.pkg, e.info.icon)
              : Icon.createWithResource(c, R.drawable.ic_apps);
      cell.setImageViewIcon(R.id.app_icon, icon);
      cell.setTextViewText(R.id.app_label, (favorites.contains(e.pkg) ? "★ " : "") + e.label);
      cell.setContentDescription(R.id.app_cell, "Abrir " + e.label);
      cell.setOnClickFillInIntent(R.id.app_cell, new Intent().putExtra("pkg", e.pkg));
      items.addItem(index++, cell);
    }
    RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_apps);
    v.setRemoteAdapter(R.id.apps_grid, items.build());
    v.setViewVisibility(R.id.apps_empty, index == 0 ? View.VISIBLE : View.GONE);
    v.setViewVisibility(R.id.apps_grid, index == 0 ? View.GONE : View.VISIBLE);
    Intent template =
        new Intent(c, AppsWidget.class).setAction(c.getPackageName() + OPEN);
    v.setPendingIntentTemplate(
        R.id.apps_grid,
        PendingIntent.getBroadcast(
            c, 1, template, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE));
    m.updateAppWidget(id, v);
  }

  @Override
  public void onReceive(Context c, Intent i) {
    super.onReceive(c, i);
    if (!(c.getPackageName() + OPEN).equals(i.getAction())) return;
    String pkg = i.getStringExtra("pkg");
    if (pkg == null || !pkg.matches("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)+")) return;
    final PendingResult pending = goAsync();
    new Thread(
            () -> {
              try {
                RootClient.run(c, "launch " + pkg);
              } catch (Exception ignored) {
              } finally {
                pending.finish();
              }
            },
            "AppsWidgetOpen")
        .start();
  }
}
