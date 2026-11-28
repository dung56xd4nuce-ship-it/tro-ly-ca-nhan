package vn.troly.app;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final String ORIGIN = "https://troly.localapp/";
    private static final int REQ_WEB_MIC = 7, REQ_PERMS = 8;

    /** true khi đang nói chuyện với trợ lý, để dịch vụ ghi cuộc gọi không ghi nhầm buổi nói chuyện này. */
    static volatile boolean live;
    private static volatile MainActivity current;

    private WebView web;
    private PermissionRequest pending;

    /** Báo cho giao diện biết dữ liệu vừa đổi ("records", "rec", "perms"). */
    static void notifyJs(final String what) {
        final MainActivity a = current;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (a.web != null) a.web.evaluateJavascript("window.onNative && window.onNative('" + what + "')", null);
            }
        });
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(20, 22, 26));
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(20, 22, 26));
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return in;
            }
        });
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith(ORIGIN)) return false;
                openExternal(url);
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (!url.startsWith(ORIGIN)) return null;
                try {
                    if (url.equals(ORIGIN) || url.startsWith(ORIGIN + "index.html")) {
                        InputStream in = getAssets().open("index.html");
                        return new WebResourceResponse("text/html", "utf-8", in);
                    }
                    if (url.startsWith(ORIGIN + "audio/")) {
                        String idStr = url.substring((ORIGIN + "audio/").length()).replaceAll("[^0-9].*$", "");
                        String path = Db.get(MainActivity.this).audioPath(Long.parseLong(idStr));
                        if (path != null && !path.isEmpty() && new File(path).exists()) {
                            return new WebResourceResponse("audio/aac", null, new FileInputStream(path));
                        }
                    }
                } catch (Exception e) {
                    // rơi xuống phản hồi rỗng
                }
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
                        } else {
                            pending = request;
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_WEB_MIC);
                        }
                    }
                });
            }
        });

        current = this;
        Daily.schedule(this);
        Brain.kick(this);
        web.loadUrl(ORIGIN + "index.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = this;
        notifyJs("perms");
        notifyJs("records");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WEB_MIC && pending != null) {
            PermissionRequest request = pending;
            pending = null;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            } else {
                request.deny();
            }
        }
        notifyJs("perms");
    }

    @Override
    protected void onDestroy() {
        live = false;
        if (current == this) current = null;
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private void openExternal(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            // không có trình duyệt
        }
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            finish();
            return;
        }
        web.evaluateJavascript("(window.onAndroidBack && window.onAndroidBack()) ? '1' : '0'",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (value == null || !value.contains("1")) moveTaskToBack(true);
                    }
                });
    }

    // ---------- trạng thái quyền ----------

    private boolean has(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean a11yOn() {
        if (CallService.inst != null) return true;
        String v = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return v != null && v.contains(new ComponentName(this, CallService.class).flattenToString());
    }

    private boolean notifOn() {
        String v = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return v != null && v.contains(getPackageName() + "/");
    }

    private void open(String what) {
        Intent[] tries;
        Uri pkg = Uri.parse("package:" + getPackageName());
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg);
        if ("a11y".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)};
        } else if ("notif".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)};
        } else if ("battery".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details};
        } else if ("autostart".equals(what)) {
            Intent mi = new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            tries = new Intent[]{mi, details};
        } else {
            tries = new Intent[]{details};
        }
        for (Intent i : tries) {
            try {
                startActivity(i);
                return;
            } catch (Exception e) {
                // thử cái kế tiếp
            }
        }
    }

    // ---------- cầu nối với giao diện ----------

    final class Bridge {
        @JavascriptInterface
        public String call(String method, String argsJson) {
            try {
                JSONObject a = argsJson == null || argsJson.isEmpty() ? new JSONObject() : new JSONObject(argsJson);
                Object r = handle(method, a);
                return r == null ? "null" : r.toString();
            } catch (Exception e) {
                try {
                    return new JSONObject().put("error", String.valueOf(e.getMessage())).toString();
                } catch (Exception e2) {
                    return "{\"error\":\"loi\"}";
                }
            }
        }
    }

    private Object handle(String m, final JSONObject a) throws Exception {
        final Db db = Db.get(this);
        switch (m) {
            case "config.get": {
                JSONObject o = new JSONObject();
                o.put("key", Cfg.key(this)); o.put("name", Cfg.name(this));
                o.put("liveModel", Cfg.liveModel(this)); o.put("textModel", Cfg.textModel(this));
                o.put("autoRecord", Cfg.autoRecord(this)); o.put("voip", Cfg.voip(this));
                o.put("daily", Cfg.daily(this)); o.put("dailyTime", Cfg.dailyTime(this));
                o.put("silence", Cfg.silence(this));
                return o;
            }
            case "config.set": {
                SharedPreferences.Editor e = Cfg.sp(this).edit();
                if (a.has("key")) e.putString("key", a.getString("key").replaceAll("\\s+", ""));
                if (a.has("name")) e.putString("name", a.getString("name").trim());
                if (a.has("liveModel")) e.putString("liveModel", a.getString("liveModel").trim());
                if (a.has("textModel")) e.putString("textModel", a.getString("textModel").trim());
                if (a.has("autoRecord")) e.putBoolean("autoRecord", a.getBoolean("autoRecord"));
                if (a.has("voip")) e.putBoolean("voip", a.getBoolean("voip"));
                if (a.has("daily")) e.putBoolean("daily", a.getBoolean("daily"));
                if (a.has("dailyTime")) e.putString("dailyTime", a.getString("dailyTime"));
                if (a.has("silence")) e.putInt("silence", a.getInt("silence"));
                e.commit();
                Daily.schedule(this);
                Brain.kick(this);
                return "{\"ok\":true}";
            }
            case "perms.get": {
                JSONObject o = new JSONObject();
                o.put("mic", has(Manifest.permission.RECORD_AUDIO));
                o.put("callLog", has(Manifest.permission.READ_CALL_LOG));
                o.put("calendar", has(Manifest.permission.READ_CALENDAR));
                o.put("post", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS));
                o.put("a11y", a11yOn());
                o.put("notif", notifOn());
                return o;
            }
            case "perms.request": {
                final List<String> need = new ArrayList<>();
                String[] all = {Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CALL_LOG,
                        Manifest.permission.READ_CALENDAR, Manifest.permission.POST_NOTIFICATIONS};
                for (String p : all) {
                    if (p.equals(Manifest.permission.POST_NOTIFICATIONS) && Build.VERSION.SDK_INT < 33) continue;
                    if (!has(p)) need.add(p);
                }
                if (!need.isEmpty()) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() { requestPermissions(need.toArray(new String[0]), REQ_PERMS); }
                    });
                }
                return "{\"asked\":" + need.size() + "}";
            }
            case "open": {
                final String what = a.optString("what");
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() { open(what); }
                });
                return "{\"ok\":true}";
            }
            case "digest": return db.digest();
            case "search": return db.search(a.optString("q"), a.optInt("days", 0));
            case "records": return db.records(a.optString("kind"), a.optInt("limit", 100));
            case "record": return db.record(a.getLong("id"));
            case "record.del": db.deleteRecord(a.getLong("id")); return "{\"ok\":true}";
            case "record.retry": Brain.retry(this, a.getLong("id")); return "{\"ok\":true}";
            case "items": return db.items(a.optString("kind"), a.optBoolean("open", false), a.optInt("limit", 200));
            case "item.add": {
                long id = db.addItem(0, a.optString("kind", "info"), a.optString("text"), a.optString("person"),
                        a.optString("due"), System.currentTimeMillis());
                return "{\"id\":" + id + "}";
            }
            case "item.done": db.setDone(a.getLong("id"), a.optBoolean("done", true)); return "{\"ok\":true}";
            case "item.del": db.deleteItem(a.getLong("id")); return "{\"ok\":true}";
            case "messages":
                return db.messages(System.currentTimeMillis() - Math.max(1, a.optInt("hours", 24)) * 3600000L,
                        a.optString("person"), a.optInt("limit", 40));
            case "rec.state": {
                JSONObject o = new JSONObject();
                o.put("active", Rec.active()); o.put("kind", Rec.kind()); o.put("since", Rec.startedAt());
                return o;
            }
            case "note.start": {
                final boolean[] ok = {false};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        ok[0] = Rec.start(MainActivity.this, "note", null);
                        latch.countDown();
                    }
                });
                latch.await(4, java.util.concurrent.TimeUnit.SECONDS);
                return "{\"ok\":" + ok[0] + "}";
            }
            case "note.stop":
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() { Rec.stop(MainActivity.this); }
                });
                return "{\"ok\":true}";
            case "daily.run": Brain.runDaily(this, true); return "{\"ok\":true}";
            case "live": live = a.optBoolean("on"); return "{\"ok\":true}";
            case "wipe": db.wipe(this); return "{\"ok\":true}";
            case "openUrl": {
                final String url = a.optString("url");
                if (url.startsWith("https://")) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() { openExternal(url); }
                    });
                }
                return "{\"ok\":true}";
            }
            default:
                throw new IllegalArgumentException("Không có lệnh " + m);
        }
    }
}
