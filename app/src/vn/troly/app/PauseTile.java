package vn.troly.app;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Ô "Trợ lý" trong bảng điều khiển nhanh: một chạm để tạm dừng / chạy lại app. */
public class PauseTile extends TileService {

    static void refresh(Context c) {
        try {
            TileService.requestListeningState(c, new ComponentName(c, PauseTile.class));
        } catch (Exception ignored) { }
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        boolean paused = Pause.paused(this);
        t.setState(paused ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.setLabel("Trợ lý");
        t.setSubtitle(paused ? "Đang tạm dừng" : "Đang chạy");
        t.setIcon(Icon.createWithResource(this, R.drawable.ic_stat));
        t.updateTile();
    }

    @Override
    public void onStartListening() { update(); }

    @Override
    public void onClick() {
        boolean paused = Pause.paused(this);
        boolean done = Pause.set(this, !paused);
        update();
        if (!done) {
            // Chưa có quyền tự bật Trợ năng: mở thẳng trang Trợ năng để bật lại.
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startActivityAndCollapse(PendingIntent.getActivity(this, 20, i,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
                } else {
                    startActivityAndCollapse(i);
                }
            } catch (Exception ignored) { }
        }
    }
}
