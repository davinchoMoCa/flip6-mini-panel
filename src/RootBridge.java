package local.flip6.minipanel;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.os.Bundle;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;

/** Runs via su + app_process. Only explicit navigation actions; no permission changes. */
public class RootBridge {
  static Object manager;
  static Class<?> iface;

  static Object call(String name, Class<?>[] types, Object... args) throws Exception {
    return iface.getMethod(name, types).invoke(manager, args);
  }

  static int number(Object o, String key) throws Exception {
    return o.getClass().getField(key).getInt(o);
  }

  static Object field(Object o, String key) throws Exception {
    return o.getClass().getField(key).get(o);
  }

  static int type(Object root) throws Exception {
    Object config = field(root, "configuration");
    Object wc = field(config, "windowConfiguration");
    return (Integer) wc.getClass().getMethod("getActivityType").invoke(wc);
  }

  static List<?> roots() throws Exception {
    return (List<?>) call("getAllRootTaskInfos", new Class<?>[] {});
  }

  static String command(String... args) throws Exception {
    Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[4096];
    int n;
    try (InputStream in = p.getInputStream()) {
      while ((n = in.read(b)) != -1) out.write(b, 0, n);
    }
    if (p.waitFor() != 0) throw new IOException("No se pudo ejecutar la accion");
    return out.toString("UTF-8");
  }

  static void closed() throws Exception {
    String s = command("/system/bin/dumpsys", "device_state");
    if (!s.contains("mCommittedState=Optional[DeviceState{identifier=0,"))
      throw new Exception("Cierra el telefono para usar el panel exterior");
  }

  static final String BLOCKED = "Launching from CoverLauncher is blocked, ask to open phone. Package=";
  static final java.util.regex.Pattern COMPONENT =
      java.util.regex.Pattern.compile("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+");

  static String token(String intent, String key) {
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("(?:^|\\s)" + key + "=(\\S+)").matcher(intent);
    return m.find() ? m.group(1) : null;
  }

  /**
   * Long-running: follows ActivityTaskManager's log. When Samsung blocks a cover launch and asks
   * to open the phone, the same intent (action, categories, data, component) is started on the
   * cover instead. Extras are not in the log, so a target that depends only on extras opens at
   * the app's own screen. Prints one JSON line per handled launch; exits when the app stops
   * reading.
   */
  static void watch() throws Exception {
    Process log =
        new ProcessBuilder(
                "/system/bin/logcat", "-b", "main,system", "-T", "1", "-v", "brief",
                "ActivityTaskManager:D", "*:S")
            .redirectErrorStream(true)
            .start();
    Thread ping =
        new Thread(
            () -> {
              while (true) {
                try {
                  Thread.sleep(30000);
                } catch (InterruptedException e) {
                  return;
                }
                System.out.println("{\"event\":\"ping\"}");
                if (System.out.checkError()) {
                  log.destroy();
                  System.exit(0);
                }
              }
            });
    ping.setDaemon(true);
    ping.start();
    System.out.println("{\"event\":\"ready\"}");
    BufferedReader in = new BufferedReader(new InputStreamReader(log.getInputStream()));
    String blocked = null;
    long blockedAt = 0;
    String line;
    while ((line = in.readLine()) != null) {
      int b = line.indexOf(BLOCKED);
      if (b >= 0) {
        blocked = line.substring(b + BLOCKED.length()).trim();
        blockedAt = android.os.SystemClock.uptimeMillis();
        continue;
      }
      if (blocked == null || !line.contains("START u0 {") || !line.contains("result code=102"))
        continue;
      if (android.os.SystemClock.uptimeMillis() - blockedAt > 3000) {
        blocked = null;
        continue;
      }
      String intent = line.substring(line.indexOf("START u0 {") + 10);
      int end = intent.indexOf("} with ");
      if (end > 0) intent = intent.substring(0, end);
      String pkg = blocked;
      blocked = null;
      if (!pkg.matches("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)+")) continue;
      String cmp = token(intent, "cmp");
      ArrayList<String> am = new ArrayList<>();
      Collections.addAll(am, "/system/bin/am", "start", "--user", "0", "--display", "1");
      String act = token(intent, "act");
      if (act != null && act.matches("[A-Za-z0-9_.]+")) Collections.addAll(am, "-a", act);
      java.util.regex.Matcher cats =
          java.util.regex.Pattern.compile("cat=\\[([^\\]]*)\\]").matcher(intent);
      if (cats.find())
        for (String c : cats.group(1).split(","))
          if (c.trim().matches("[A-Za-z0-9_.]+")) Collections.addAll(am, "-c", c.trim());
      String dat = token(intent, "dat");
      if (dat != null && !dat.contains("...")) Collections.addAll(am, "-d", dat);
      String typ = token(intent, "typ");
      if (typ != null && typ.matches("[A-Za-z0-9_.+*/-]+")) Collections.addAll(am, "-t", typ);
      Collections.addAll(am, "-f", "0x10200000");
      if (cmp != null && COMPONENT.matcher(cmp).matches() && cmp.startsWith(pkg + "/"))
        Collections.addAll(am, "-n", cmp);
      else Collections.addAll(am, "-p", pkg);
      JSONObject event = new JSONObject();
      event.put("event", "opened");
      event.put("package", pkg);
      try {
        String out = command(am.toArray(new String[0]));
        event.put("ok", !out.contains("Error"));
      } catch (Exception e) {
        event.put("ok", false);
      }
      System.out.println(event);
      if (System.out.checkError()) break;
    }
    log.destroy();
  }

  public static void main(String[] args) {
    if (args.length > 0 && args[0].equals("watch")) {
      try {
        watch();
      } catch (Exception ignored) {
      }
      System.exit(0);
    }
    JSONObject result = new JSONObject();
    try {
      iface = Class.forName("android.app.IActivityTaskManager");
      manager =
          Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
      String action = args.length == 0 ? "list" : args[0];
      if (action.equals("spotifyplaying")) {
        String dump = command("/system/bin/dumpsys", "media_session");
        boolean playing = false;
        for (String session : dump.split("(?m)^\\s*package=")) {
          if (session.startsWith("com.spotify.music\n")
              || session.startsWith("com.spotify.music\r\n")) {
            playing |=
                java.util.regex.Pattern.compile("(?m)^\\s*active=true\\s*$").matcher(session).find()
                    && java.util.regex.Pattern.compile(
                            "(?m)^\\s*state=PlaybackState \\{state=(?:PLAYING\\(3\\)|3)[,}]")
                        .matcher(session)
                        .find();
          }
        }
        result.put("playing", playing);
      } else if (action.equals("nowplaying")) {
        String dump = command("/system/bin/dumpsys", "media_session");
        java.util.regex.Matcher m =
            java.util.regex.Pattern.compile("metadata: size=\\d+, description=([^\\r\\n]+)")
                .matcher(dump);
        result.put("description", m.find() ? m.group(1) : "");
      } else if (action.equals("list")) {
        JSONArray items = new JSONArray();
        for (Object root : roots()) {
          if (type(root) != 1) continue;
          int id = number(root, "taskId"), display = number(root, "displayId");
          if (display != 0 && display != 1) continue;
          int[] ids = (int[]) field(root, "childTaskIds");
          if (ids.length != 1 || ids[0] != id) continue;
          ComponentName top = (ComponentName) field(root, "topActivity");
          if (top == null || top.getPackageName().equals("local.flip6.minipanel")) continue;
          JSONObject item = new JSONObject();
          item.put("id", id);
          item.put("display", display);
          item.put("package", top.getPackageName());
          items.put(item);
        }
        result.put("items", items);
      } else if (action.equals("rescue")) {
        // Bring apps that became visible on the dark inner screen to the cover. Only while closed.
        JSONArray moved = new JSONArray();
        String state = command("/system/bin/dumpsys", "device_state");
        if (state.contains("mCommittedState=Optional[DeviceState{identifier=0,")) {
          // Root tasks come top to bottom. On the inner display, a standard task above the
          // launcher is what the user would see if that screen worked; older ones sit below.
          boolean belowHome = false;
          for (Object root : roots()) {
            if (number(root, "displayId") != 0) continue;
            int kind = type(root);
            if (kind == 2) belowHome = true;
            if (belowHome || kind != 1) continue;
            int id = number(root, "taskId");
            int[] ids = (int[]) field(root, "childTaskIds");
            if (ids.length != 1 || ids[0] != id) continue;
            ComponentName top = (ComponentName) field(root, "topActivity");
            if (top == null) continue;
            String pkg = top.getPackageName();
            if (pkg.equals("local.flip6.minipanel")
                || pkg.equals("com.android.systemui")
                || pkg.equals("com.sec.android.app.launcher")) continue;
            call(
                "startActivityFromRecents",
                new Class<?>[] {int.class, Bundle.class},
                id,
                ActivityOptions.makeBasic().setLaunchDisplayId(1).toBundle());
            moved.put(pkg);
          }
        }
        result.put("moved", moved);
      } else if (action.equals("usb")) {
        // ADB, when enabled, is kept by the system on top of the chosen function.
        if (args[1].equals("mtp")) command("/system/bin/svc", "usb", "setFunctions", "mtp");
        else if (args[1].equals("none")) command("/system/bin/svc", "usb", "setFunctions");
        else if (!args[1].equals("status")) throw new Exception("Modo USB no valido");
        if (!args[1].equals("status")) Thread.sleep(800);
        result.put("usb", command("/system/bin/getprop", "sys.usb.config").trim());
      } else if (action.equals("grant-media")) {
        // Notification access for Mini Panel's own listener only: needed for song info.
        command(
            "/system/bin/cmd",
            "notification",
            "allow_listener",
            "local.flip6.minipanel/local.flip6.minipanel.MediaListener");
      } else {
        closed();
        if (action.equals("media")) {
          if (!args[1].matches("play-pause|next|previous"))
            throw new Exception("Control no valido");
          String sessions = command("/system/bin/cmd", "media_session", "list-sessions");
          if (!sessions.contains("package="))
            throw new Exception("Abre Spotify y elige una cancion primero");
          command("/system/bin/cmd", "media_session", "dispatch", args[1]);
        } else if (action.equals("controls")
            || action.equals("volume")
            || action.equals("brightness")) {
          if (action.equals("volume")) {
            if (!args[1].matches("raise|lower")) throw new Exception("Volumen no valido");
            command(
                "/system/bin/cmd", "media_session", "volume", "--stream", "3", "--adj", args[1]);
          }
          if (action.equals("brightness")) {
            if (args[1].equals("auto"))
              command("/system/bin/settings", "put", "system", "sub_screen_brightness_mode", "1");
            else {
              if (!args[1].matches("up|down")) throw new Exception("Brillo no valido");
              int old =
                  Integer.parseInt(
                      command("/system/bin/settings", "get", "system", "sub_screen_brightness")
                          .trim());
              int value = Math.max(20, Math.min(255, old + (args[1].equals("up") ? 25 : -25)));
              command("/system/bin/settings", "put", "system", "sub_screen_brightness_mode", "0");
              command(
                  "/system/bin/settings",
                  "put",
                  "system",
                  "sub_screen_brightness",
                  Integer.toString(value));
            }
          }
          result.put(
              "brightness",
              Integer.parseInt(
                  command("/system/bin/settings", "get", "system", "sub_screen_brightness")
                      .trim()));
          result.put(
              "auto",
              command("/system/bin/settings", "get", "system", "sub_screen_brightness_mode")
                  .trim()
                  .equals("1"));
          String volume =
              command("/system/bin/cmd", "media_session", "volume", "--stream", "3", "--get");
          java.util.regex.Matcher match =
              java.util.regex.Pattern.compile("volume is (\\d+) in range \\[\\d+\\.\\.(\\d+)\\]")
                  .matcher(volume);
          if (match.find()) result.put("volume", match.group(1) + "/" + match.group(2));
        } else if (action.equals("type")) {
          // Text typed in Mini Panel's own box, sent to the app that has focus on the cover.
          String text =
              new String(
                  android.util.Base64.decode(
                      args[1], android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP),
                  "UTF-8");
          if (text.length() > 500) throw new Exception("Texto demasiado largo");
          if (!text.isEmpty())
            command("/system/bin/input", "-d", "1", "text", text.replace("%", "\\%").replace(" ", "%s"));
          if (args.length > 2 && args[2].equals("enter"))
            command("/system/bin/input", "-d", "1", "keyevent", "KEYCODE_ENTER");
        } else if (action.equals("back"))
          command("/system/bin/input", "-d", "1", "keyevent", "KEYCODE_BACK");
        else if (action.equals("home")) {
          boolean found = false;
          for (Object root : roots())
            if (number(root, "displayId") == 1 && type(root) == 2) {
              call("setFocusedRootTask", new Class<?>[] {int.class}, number(root, "taskId"));
              found = true;
              break;
            }
          if (!found) throw new Exception("No se encontro el inicio exterior");
        } else if (action.equals("launch")) {
          String pkg = args[1];
          if (!pkg.matches("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)+"))
            throw new Exception("Aplicacion no valida");
          String resolved =
              command(
                      "/system/bin/cmd",
                      "package",
                      "resolve-activity",
                      "--brief",
                      "--user",
                      "0",
                      "-a",
                      "android.intent.action.MAIN",
                      "-c",
                      "android.intent.category.LAUNCHER",
                      pkg)
                  .trim();
          String[] lines = resolved.split("\n");
          String component = lines[lines.length - 1].trim();
          if (!component.startsWith(pkg + "/") || component.contains(" "))
            throw new Exception("La aplicacion no tiene una pantalla de inicio disponible");
          String output =
              command(
                  "/system/bin/am",
                  "start",
                  "-W",
                  "--user",
                  "0",
                  "--display",
                  "1",
                  "-a",
                  "android.intent.action.MAIN",
                  "-c",
                  "android.intent.category.LAUNCHER",
                  "-f",
                  "0x10200000",
                  "-n",
                  component);
          if (output.contains("Error:") || output.contains("Exception"))
            throw new Exception("Android no pudo abrir esta aplicacion en la exterior");
        } else if (action.equals("switch")) {
          int id = Integer.parseInt(args[1]);
          Object selected = null;
          for (Object root : roots())
            if (number(root, "taskId") == id && type(root) == 1) selected = root;
          if (selected == null) throw new Exception("La aplicacion ya no esta abierta");
          int[] ids = (int[]) field(selected, "childTaskIds");
          if (ids.length != 1 || ids[0] != id)
            throw new Exception("Esta ventana no admite traslado simple");
          call(
              "startActivityFromRecents",
              new Class<?>[] {int.class, Bundle.class},
              id,
              ActivityOptions.makeBasic().setLaunchDisplayId(1).toBundle());
        } else if (action.equals("close")) {
          int id = Integer.parseInt(args[1]);
          Object selected = null;
          for (Object root : roots())
            if (number(root, "taskId") == id
                && type(root) == 1
                && (number(root, "displayId") == 0 || number(root, "displayId") == 1))
              selected = root;
          if (selected == null)
            throw new Exception("La ventana ya no esta abierta; actualiza la lista");
          ComponentName top = (ComponentName) field(selected, "topActivity");
          if (top == null
              || top.getPackageName().equals("local.flip6.minipanel")
              || top.getPackageName().equals("com.android.systemui"))
            throw new Exception("Esta ventana no se puede cerrar desde el panel");
          int[] ids = (int[]) field(selected, "childTaskIds");
          if (ids.length != 1 || ids[0] != id)
            throw new Exception("Esta ventana no admite cierre simple");
          boolean removed = (Boolean) call("removeTask", new Class<?>[] {int.class}, id);
          if (!removed) throw new Exception("Android no pudo cerrar esta ventana");
        } else throw new Exception("Accion desconocida");
      }
      result.put("ok", true);
    } catch (Throwable e) {
      Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
      try {
        result.put("ok", false);
        result.put("error", cause.getMessage() == null ? cause.toString() : cause.getMessage());
      } catch (Exception ignored) {
      }
    }
    System.out.println(result.toString());
    System.exit(0);
  }
}
