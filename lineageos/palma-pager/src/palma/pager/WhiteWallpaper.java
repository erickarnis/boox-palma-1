package palma.pager;

import android.app.Activity;
import android.app.WallpaperManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;

/**
 * Sets a plain white wallpaper for the home and lock screens through WallpaperManager, so Android
 * recomputes the wallpaper colours (dark text on the lock screen). No UI; finishes at once.
 * adb: am start -n palma.pager/.WhiteWallpaper
 */
public class WhiteWallpaper extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            WallpaperManager wm = WallpaperManager.getInstance(this);
            int w = Math.max(wm.getDesiredMinimumWidth(), 824), h = Math.max(wm.getDesiredMinimumHeight(), 1648);
            Bitmap bm = Bitmap.createBitmap(Math.min(w, 2048), Math.min(h, 2048), Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            int id = wm.setBitmap(bm, null, true, WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK);
            Log.i("palma-pager", "white wallpaper set, id " + id);
        } catch (Exception e) {
            Log.e("palma-pager", "white wallpaper failed", e);
        }
        finish();
    }
}
