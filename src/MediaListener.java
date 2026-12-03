package local.flip6.minipanel;

import android.service.notification.NotificationListenerService;

/**
 * Exists only so Android grants MediaSessionManager access (title, artist, artwork and transport
 * controls of the active player). It never reads, stores or dismisses notifications.
 */
public class MediaListener extends NotificationListenerService {
  @Override
  public void onListenerConnected() {
    Media.get(this).start();
  }
}
