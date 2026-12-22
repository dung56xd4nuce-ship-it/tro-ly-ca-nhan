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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    static final String DEF_STYLE = "Giọng nữ miền Bắc (Hà Nội), trẻ trung, dễ thương, ngọt ngào; nói nhẹ nhàng, tươi vui, nhịp vừa phải, phát âm chuẩn Hà Nội.";
    private static final String ORIGIN = "https://troly.localapp/";
    private static final int REQ_WEB_MIC = 7, REQ_PERMS = 8, REQ_FILE = 9;
    private ValueCallback<Uri[]> fileCb;

    /** true khi đang nói chuyện với trợ lý, để dịch vụ ghi cuộc gọi không ghi nhầm buổi nói chuyện này. */
    static volatile boolean live;
    private static volatile MainActivity current;

    private WebView web;
    private boolean pageReady, wakePending, wokeUp;
    /** Cảm biến tiệm cận báo máy đang bị che (trong túi, úp xuống). */
    static volatile boolean near;
    private android.hardware.SensorManager sm;
    private final android.hardware.SensorEventListener prox = new android.hardware.SensorEventListener() {
        @Override
        public void onSensorChanged(android.hardware.SensorEvent e) {
            near = e.values.length > 0 && e.values[0] < Math.min(5f, e.sensor.getMaximumRange());
        }
        @Override
        public void onAccuracyChanged(android.hardware.Sensor s, int a) {}
    };
    private PermissionRequest pending;

    /** Đưa app về nền (dùng khi không tắt được màn hình). */
    static void toBack() {
        final MainActivity a = current;
        if (a == null) return;
        a.runOnUiThread(() -> {
            a.setShowWhenLocked(false);
            a.moveTaskToBack(true);
        });
    }

    /** Kết thúc buổi nói chuyện với trợ lý (có cuộc gọi đến, hoặc bấm Kết thúc trên thông báo). */
    static void endLive() {
        final MainActivity a = current;
        if (a == null) return;
        a.runOnUiThread(() -> {
            if (a.web != null) a.web.evaluateJavascript("window.endLive && window.endLive()", null);
        });
    }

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
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (wakePending) { wakePending = false; fireWake(); }
            }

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
                runOnUiThread(() -> {
                    List<String> wantRes = new ArrayList<>(), needPerm = new ArrayList<>();
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                            wantRes.add(r);
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) needPerm.add(Manifest.permission.RECORD_AUDIO);
                        } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                            wantRes.add(r);
                            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) needPerm.add(Manifest.permission.CAMERA);
                        }
                    }
                    if (wantRes.isEmpty()) { request.deny(); return; }
                    if (needPerm.isEmpty()) { request.grant(wantRes.toArray(new String[0])); return; }
                    pending = request;
                    requestPermissions(needPerm.toArray(new String[0]), REQ_WEB_MIC);
                });
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    Intent i = params.createIntent();
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf", "text/plain",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"});
                    i.setType("*/*");
                    startActivityForResult(i, REQ_FILE);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        current = this;
        handleWake(getIntent());
        Daily.schedule(this);
        Reminders.rescheduleAll(this);
        Brain.kick(this);
        web.loadUrl(ORIGIN + "index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleWake(intent);
    }

    /** Được gọi bằng từ khóa: bật màn hình (kể cả khi khóa) và vào chế độ nói chuyện. */
    static final String WAKE = "vn.troly.app.WAKE";

    /** Mở bằng: biểu tượng "Gọi Trợ Lý" (Hey Google, mở Gọi Trợ Lý), giữ nút nguồn (ứng dụng trợ lý), ô gạt nhanh. */
    private static boolean isWake(Intent i) {
        if (i == null || i.getBooleanExtra("wakeDone", false)) return false;
        String a = i.getAction();
        if (WAKE.equals(a) || Intent.ACTION_ASSIST.equals(a) || Intent.ACTION_VOICE_COMMAND.equals(a)
                || "android.intent.action.SEARCH_LONG_PRESS".equals(a)) return true;
        android.content.ComponentName cn = i.getComponent();
        return cn != null && cn.getClassName().endsWith(".Talk");
    }

    private void handleWake(Intent i) {
        if (!isWake(i)) return;
        i.putExtra("wakeDone", true);
        if (Rec.active() && "note".equals(Rec.kind())) {
            // Đang ghi âm lặng lẽ: gọi trợ lý = dừng và lưu.
            Rec.stop(this);
            Rec.buzz(this, new long[]{0, 60, 80, 60});
            if (web != null) web.evaluateJavascript("window.onWakeStop && window.onWakeStop()", null);
            return;
        }
        if (Pause.paused(this)) return;
        wokeUp = true;
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        if (pageReady) fireWake(); else wakePending = true;
    }

    private void fireWake() {
        if (web != null) web.evaluateJavascript("window.onWake && window.onWake()", null);
    }

    /** Kết thúc buổi nói chuyện do từ khóa gọi: thôi hiện trên màn hình khóa và trả lại màn hình trước đó. */
    private void wakeDone() {
        if (!wokeUp) return;
        wokeUp = false;
        setShowWhenLocked(false);
        setTurnScreenOn(false);
        moveTaskToBack(true);
    }

    @Override
    protected void onPause() {
        try { if (sm != null) sm.unregisterListener(prox); } catch (Exception ignored) { }
        near = false;
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
            android.hardware.Sensor ps = sm.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY);
            if (ps != null) sm.registerListener(prox, ps, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        } catch (Exception ignored) { }
        current = this;
        Inbox.checkAsync(this, false);
        MatBang.checkAsync(this, false);
        notifyJs("perms");
        notifyJs("records");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WEB_MIC && pending != null) {
            PermissionRequest request = pending;
            pending = null;
            List<String> ok = new ArrayList<>();
            for (String r : request.getResources()) {
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ok.add(r);
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) ok.add(r);
            }
            if (ok.isEmpty()) request.deny(); else request.grant(ok.toArray(new String[0]));
        }
        notifyJs("perms");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCb = null;
        }
    }

    @Override
    protected void onDestroy() {
        live = false;
        LiveService.stop(this);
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
        } else if ("overlay".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg), details};
        } else if ("exact".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg), details};
        } else if ("fullscreen".equals(what)) {
            tries = new Intent[]{new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", pkg), details};
        } else if ("miui".equals(what)) {
            Intent mi = new Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                    .putExtra("extra_pkgname", getPackageName());
            Intent mi2 = new Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
                    .putExtra("extra_pkgname", getPackageName());
            tries = new Intent[]{mi, mi2, details};
        } else if ("assist".equals(what)) {
            tries = new Intent[]{new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
                    new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), details};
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
                o.put("autoRemind", Cfg.autoRemind(this)); o.put("clockBackup", Cfg.clockBackup(this));
                o.put("remindInSilent", Cfg.remindInSilent(this));
                o.put("hotword", Cfg.hotword(this)); o.put("kwStart", Cfg.kwStart(this));
                o.put("kwStop", Cfg.kwStop(this)); o.put("kwVibrate", Cfg.kwVibrate(this));
                o.put("kwWake", Cfg.kwWake(this)); o.put("kwSens", Cfg.kwSensitivity(this)); o.put("kwOwner", Cfg.kwOwnerOnly(this));
                o.put("voice", Cfg.sp(this).getString("voice", "Leda"));
                o.put("dict", Cfg.sp(this).getString("dict", "")); o.put("hiAcc", Cfg.sp(this).getBoolean("hiAcc", false));
                o.put("voiceStyle", Cfg.sp(this).getString("voiceStyle", DEF_STYLE));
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
                if (a.has("autoRemind")) e.putBoolean("autoRemind", a.getBoolean("autoRemind"));
                if (a.has("clockBackup")) e.putBoolean("clockBackup", a.getBoolean("clockBackup"));
                if (a.has("remindInSilent")) e.putBoolean("remindInSilent", a.getBoolean("remindInSilent"));
                if (a.has("kwStart") && a.getString("kwStart").trim().length() > 0) e.putString("kwStart", a.getString("kwStart").trim());
                if (a.has("kwStop") && a.getString("kwStop").trim().length() > 0) e.putString("kwStop", a.getString("kwStop").trim());
                if (a.has("kwVibrate")) e.putBoolean("kwVibrate", a.getBoolean("kwVibrate"));
                if (a.has("kwWake") && a.getString("kwWake").trim().length() > 0) e.putString("kwWake", a.getString("kwWake").trim());
                if (a.has("kwSens")) e.putString("kwSens", a.getString("kwSens"));
                if (a.has("kwOwner")) e.putBoolean("kwOwner", a.getBoolean("kwOwner"));
                if (a.has("voice")) e.putString("voice", a.getString("voice"));
                if (a.has("dict")) e.putString("dict", a.getString("dict"));
                if (a.has("hiAcc")) e.putBoolean("hiAcc", a.getBoolean("hiAcc"));
                if (a.has("voiceStyle")) e.putString("voiceStyle", a.getString("voiceStyle").trim());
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
                o.put("exact", Reminders.canExact(this));
                o.put("overlay", Settings.canDrawOverlays(this));
                o.put("contacts", Phone.canContacts(this));
                o.put("callPhone", Phone.canCall(this));
                o.put("fullscreen", Build.VERSION.SDK_INT < 34
                        || ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).canUseFullScreenIntent());
                return o;
            }
            case "perms.request": {
                final List<String> need = new ArrayList<>();
                String[] all = {Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CALL_LOG,
                        Manifest.permission.READ_CALENDAR, Manifest.permission.POST_NOTIFICATIONS,
                        Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE};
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
                String due = a.optString("due");
                long at = a.has("remind") ? Reminders.parse(a.optString("remind")) : 0;
                long now = System.currentTimeMillis();
                JSONObject o = new JSONObject();
                if (a.has("remind") && !a.optString("remind").trim().isEmpty() && at <= 0) {
                    o.put("warn", "Giờ nhắc không đúng dạng YYYY-MM-DD HH:mm nên chưa đặt nhắc.");
                } else if (at > 0 && at <= now) {
                    o.put("warn", "Giờ nhắc đã qua nên chưa đặt nhắc.");
                    at = 0;
                }
                long id = db.addItem(0, a.optString("kind", "info"), a.optString("text"), a.optString("person"), due, now, at,
                        a.optString("st"), a.optBoolean("prio"), "", a.optString("area"));
                o.put("id", id);
                if (id > 0 && a.optBoolean("loud")) db.setLoud(id, true);
                if (id > 0 && at > 0) {
                    Reminders.schedule(this, id, at);
                    o.put("remind_at", at);
                    if (Cfg.clockBackup(this)) o.put("clock", Reminders.clockBackup(this, at, a.optString("text")));
                }
                return o;
            }
            case "item.remind": {
                long id = a.getLong("id");
                if (db.item(id).length() == 0) return "{\"error\":\"Không có mục này\"}";
                long at = Reminders.parse(a.optString("remind"));
                if (at > 0 && at <= System.currentTimeMillis()) return "{\"error\":\"Giờ nhắc đã qua\"}";
                if (a.has("loud")) db.setLoud(id, a.optBoolean("loud"));
                Reminders.set(this, id, at);
                if (at > 0 && Cfg.clockBackup(this)) Reminders.clockBackup(this, at, db.item(id).optString("text"));
                return new JSONObject().put("ok", true).put("remind_at", at);
            }
            case "item.done": {
                long id = a.getLong("id");
                boolean done = a.optBoolean("done", true);
                db.setDone(id, done);
                if (done) Reminders.cancel(this, id);
                else {
                    JSONObject it = db.item(id);
                    long at = it.optLong("remind_at");
                    if (at > System.currentTimeMillis()) Reminders.set(this, id, at);
                }
                return "{\"ok\":true}";
            }
            case "item.del": Reminders.cancel(this, a.getLong("id")); db.deleteItem(a.getLong("id")); return "{\"ok\":true}";
            case "item.update": db.updateItem(a.getLong("id"), a); return "{\"ok\":true}";
            case "remind.test": Reminders.schedule(this, Reminders.TEST_ID, System.currentTimeMillis() + 10000); return "{\"ok\":true}";
            case "messages":
                return db.messages(System.currentTimeMillis() - Math.max(1, a.optInt("hours", 24)) * 3600000L,
                        a.optString("person"), a.optInt("limit", 40));
            case "rec.state": {
                JSONObject o = new JSONObject();
                o.put("active", Rec.active()); o.put("kind", Rec.kind()); o.put("since", Rec.startedAt());
                return o;
            }
            case "kw.captureStart": {
                // Lệnh ghi âm trong hội thoại: ghi lặng lẽ, rung 1 lần, tắt màn hình.
                final boolean[] ok = {false};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(() -> { ok[0] = Rec.start(MainActivity.this, "note", null); latch.countDown(); });
                latch.await(4, java.util.concurrent.TimeUnit.SECONDS);
                if (ok[0]) {
                    Rec.buzz(this, new long[]{0, 90});
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(CallService::lockScreen, 700);
                }
                return new JSONObject().put("ok", ok[0]);
            }
            case "audio.save": {
                // Lưu đoạn nghe thử (PCM 16-bit, 24 kHz, mono) thành file WAV trong thư mục Tải xuống.
                byte[] pcm = android.util.Base64.decode(a.optString("pcm"), android.util.Base64.DEFAULT);
                java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                h.put("RIFF".getBytes()).putInt(36 + pcm.length).put("WAVE".getBytes()).put("fmt ".getBytes())
                        .putInt(16).putShort((short) 1).putShort((short) 1).putInt(24000).putInt(48000)
                        .putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(pcm.length);
                String name = "TroLy-giong-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".wav";
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
                v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) return "{\"error\":\"Không tạo được file\"}";
                java.io.OutputStream os = getContentResolver().openOutputStream(u);
                try { os.write(h.array()); os.write(pcm); } finally { os.close(); }
                return new JSONObject().put("ok", true).put("name", name);
            }
            case "dict.auto": {
                java.util.LinkedHashSet<String> w = new java.util.LinkedHashSet<>(Phone.topNames(this, 40));
                org.json.JSONArray it = db.items("", false, 300);
                for (int i = 0; i < it.length() && w.size() < 80; i++) {
                    String p = it.optJSONObject(i).optString("person").trim();
                    if (!p.isEmpty() && p.length() < 40) w.add(p);
                }
                return new JSONObject().put("words", new org.json.JSONArray(w));
            }
            case "web.save": {
                String q = a.optString("q");
                StringBuilder sum = new StringBuilder(a.optString("text"));
                org.json.JSONArray src = a.optJSONArray("sources");
                if (src != null && src.length() > 0) {
                    sum.append("\n\nNguồn: ");
                    for (int i = 0; i < src.length(); i++) sum.append(i > 0 ? ", " : "").append(src.optString(i));
                }
                db.addRecord("web", System.currentTimeMillis(), 0, "", "Tra cứu: " + (q.length() > 70 ? q.substring(0, 70) + "…" : q),
                        sum.toString(), "", "done", "");
                Notif.show(this, Notif.ID_SAVED, "Đã có kết quả tra cứu", q, false);
                notifyJs("records");
                return "{\"ok\":true}";
            }
            case "docx.text": {
                // Lấy chữ từ file Word (.docx): đọc word/document.xml trong file nén.
                byte[] b = android.util.Base64.decode(a.optString("b64"), android.util.Base64.DEFAULT);
                java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(b));
                String xml = null;
                java.util.zip.ZipEntry en;
                while ((en = z.getNextEntry()) != null) {
                    if ("word/document.xml".equals(en.getName())) {
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = z.read(buf)) > 0) bo.write(buf, 0, n);
                        xml = bo.toString("UTF-8");
                        break;
                    }
                }
                z.close();
                if (xml == null) return "{\"error\":\"Không đọc được file Word\"}";
                String t = xml.replaceAll("</w:p>", "\n").replaceAll("<w:tab/>", "\t").replaceAll("<w:br/>", "\n")
                        .replaceAll("<[^>]+>", "").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                        .replace("&quot;", "\"").replace("&apos;", "'").replaceAll("\n{3,}", "\n\n").trim();
                return new JSONObject().put("text", t);
            }
            case "doc.save": {
                db.addRecord("doc", System.currentTimeMillis(), 0, "", "Tài liệu: " + a.optString("name"),
                        a.optString("summary"), "", "done", "");
                notifyJs("records");
                return "{\"ok\":true}";
            }
            case "kw.stopCapture":
                runOnUiThread(() -> Rec.stop(MainActivity.this));
                return "{\"ok\":true}";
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
            case "zalo.chats": {
                JSONArray rows = db.chats("Zalo", System.currentTimeMillis() - 60L * 86400000L);
                java.util.List<String> sel = Cfg.zGroups(this);
                JSONArray out = new JSONArray();
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject r = rows.optJSONObject(i);
                    r.put("on", sel.contains(r.optString("chat")));
                    seen.add(r.optString("chat"));
                    out.put(r);
                }
                for (String g : sel) if (!seen.contains(g)) {
                    JSONObject r = new JSONObject();
                    r.put("chat", g); r.put("n", 0); r.put("last", 0); r.put("on", true);
                    out.put(r);
                }
                JSONObject o = new JSONObject();
                o.put("chats", out); o.put("last", Cfg.zLast(this)); o.put("listener", NotifService.inst != null);
                return o;
            }
            case "zalo.groups.set": {
                JSONArray g = a.optJSONArray("groups");
                Cfg.setZGroups(this, g == null ? new JSONArray() : g);
                return "{\"ok\":true}";
            }
            case "zalo.summarize": {
                java.util.List<String> chats = new java.util.ArrayList<>();
                JSONArray g = a.optJSONArray("chats");
                if (g != null) for (int i = 0; i < g.length(); i++) if (!g.optString(i).isEmpty()) chats.add(g.optString(i));
                if (chats.isEmpty() && Cfg.zGroups(this).isEmpty())
                    return "{\"ok\":false,\"msg\":\"Chưa chọn nhóm Zalo nào.\"}";
                if (Brain.zJob.optBoolean("running")) return "{\"ok\":true,\"busy\":true}";
                Brain.zaloSummarize(this, chats, a.optInt("days", 0));
                return "{\"ok\":true}";
            }
            case "zalo.job": return Brain.zJob;
            case "inbox.get": {
                JSONObject o = new JSONObject();
                o.put("topic", Inbox.topic(MainActivity.this)); o.put("last", Cfg.sp(MainActivity.this).getLong("ntfyLast", 0));
                o.put("job", Inbox.job); o.put("every", Cfg.sp(MainActivity.this).getInt("ntfyEvery", 30));
                return o;
            }
            case "inbox.set": {
                String t = a.optString("topic").trim().replaceAll("^https?://ntfy\\.sh/", "").replaceAll("[^A-Za-z0-9_-]", "");
                Cfg.sp(this).edit().putString("ntfyTopic", t).remove("ntfySince").apply();
                Inbox.schedule(this);
                if (!t.isEmpty()) Inbox.checkAsync(this, true);
                return new JSONObject().put("topic", t);
            }
            case "inbox.every":
                Cfg.sp(this).edit().putInt("ntfyEvery", a.optInt("every", 30)).apply();
                Inbox.schedule(this);
                return "{\"ok\":true}";
            case "inbox.check":
                if (Inbox.topic(this).isEmpty()) return "{\"ok\":false,\"msg\":\"Chưa nhập mã hộp thư.\"}";
                Inbox.checkAsync(this, true);
                return "{\"ok\":true}";
            case "mb.get": return MatBang.state(this);
            case "mb.data": return MatBang.data(this);
            case "mb.set": {
                String t = a.optString("token").replaceAll("[^A-Za-z0-9_]", "");
                if (t.length() < 20) return "{\"ok\":false,\"msg\":\"Mã chưa đúng. Mã bắt đầu bằng github_pat_\"}";
                MatBang.setToken(this, t);
                MatBang.checkAsync(this, true);
                return "{\"ok\":true}";
            }
            case "mb.check":
                if (MatBang.token(this).isEmpty()) return "{\"ok\":false,\"msg\":\"Chưa dán mã GitHub.\"}";
                MatBang.checkAsync(this, true);
                return "{\"ok\":true}";
            case "mb.clear": MatBang.clear(this); return "{\"ok\":true}";
            case "daily.job": return Brain.dJob;
            case "live": {
                live = a.optBoolean("on");
                if (live) LiveService.start(this); else LiveService.stop(this);
                return "{\"ok\":true}";
            }
            case "near": return "{\"near\":" + near + "}";
            case "pause.get": {
                JSONObject o = new JSONObject();
                o.put("paused", Pause.paused(this)); o.put("secure", Pause.canSecure(this));
                o.put("a11y", Pause.a11yEnabled(this));
                o.put("a11yWasOn", Cfg.sp(this).getBoolean("a11yWasOn", false));
                return o;
            }
            case "pause.set": {
                boolean done = Pause.set(this, a.optBoolean("on"));
                if (!done) runOnUiThread(() -> open("a11y"));
                return new JSONObject().put("ok", true).put("needA11y", !done);
            }
            case "contacts.find": return Phone.find(this, a.optString("q"));
            case "call.now": {
                if (Pause.paused(this)) return "{\"error\":\"App đang tạm dừng\"}";
                final String num = a.optString("number");
                final boolean[] ok = {false};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(() -> { ok[0] = Phone.call(MainActivity.this, num); latch.countDown(); });
                latch.await(3, java.util.concurrent.TimeUnit.SECONDS);
                return new JSONObject().put("ok", ok[0]).put("direct", Phone.canCall(this));
            }
            case "zalo.chat": {
                final String num = a.optString("number");
                final boolean[] ok = {false};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(() -> { ok[0] = Phone.zaloChat(MainActivity.this, num); latch.countDown(); });
                latch.await(3, java.util.concurrent.TimeUnit.SECONDS);
                return new JSONObject().put("ok", ok[0]);
            }
            case "app.open": {
                final String name = a.optString("name");
                final String[] got = {null};
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                runOnUiThread(() -> {
                    try { got[0] = Phone.openApp(MainActivity.this, name); } catch (Exception ignored) { }
                    latch.countDown();
                });
                latch.await(3, java.util.concurrent.TimeUnit.SECONDS);
                return got[0] == null ? new JSONObject().put("ok", false) : new JSONObject().put("ok", true).put("app", got[0]);
            }
            case "wake.done": runOnUiThread(this::wakeDone); return "{\"ok\":true}";
            case "wipe": db.wipe(this); MatBang.clear(this); return "{\"ok\":true}";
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
