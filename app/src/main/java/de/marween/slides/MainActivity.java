package de.marween.slides;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.OutputStream;
import java.util.ArrayList;

/** Marv Slides: Slideshow-Editor (assets/index.html) mit Dateiauswahl und Video-Speichern. */
public class MainActivity extends Activity {
    private static final int PICK = 1;
    private static final String BG = "#121019";

    private WebView web;
    private FrameLayout root;
    private ValueCallback<Uri[]> pickCallback;
    private boolean immersive = false;

    // Laufender Video-Export
    private Uri saveUri;
    private OutputStream saveOut;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.parseColor(BG));
        getWindow().setNavigationBarColor(Color.parseColor(BG));

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor(BG));
        web = new WebView(this);
        root.addView(web);
        setContentView(root);

        // Ränder für Statusleiste/Navigationsleiste/Tastatur (Android 15 zeichnet randlos)
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int l, t, r, bo;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets s = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = ins.getInsets(WindowInsets.Type.ime());
                l = s.left; t = s.top; r = s.right; bo = Math.max(s.bottom, ime.bottom);
            } else {
                l = ins.getSystemWindowInsetLeft(); t = ins.getSystemWindowInsetTop();
                r = ins.getSystemWindowInsetRight(); bo = ins.getSystemWindowInsetBottom();
            }
            if (immersive) { l = t = r = bo = 0; }
            v.setPadding(l, t, r, bo);
            return ins;
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        web.setBackgroundColor(Color.parseColor(BG));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (pickCallback != null) pickCallback.onReceiveValue(null);
                pickCallback = cb;
                String mime = "*/*";
                String[] acc = p.getAcceptTypes();
                if (acc != null && acc.length > 0 && acc[0] != null && !acc[0].isEmpty()) mime = acc[0];
                boolean multi = p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                Intent i = null;
                if (mime.startsWith("image/") && Build.VERSION.SDK_INT >= 33) {
                    i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                    i.setType("image/*");
                    if (multi) i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
                }
                try {
                    if (i == null) throw new ActivityNotFoundException();
                    startActivityForResult(i, PICK);
                } catch (Exception e) {
                    Intent g = new Intent(Intent.ACTION_GET_CONTENT);
                    g.addCategory(Intent.CATEGORY_OPENABLE);
                    g.setType(mime);
                    if (multi) g.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try {
                        startActivityForResult(g, PICK);
                    } catch (Exception e2) {
                        pickCallback = null;
                        cb.onReceiveValue(null);
                        Toast.makeText(MainActivity.this, "Keine Dateiauswahl verfügbar", Toast.LENGTH_LONG).show();
                    }
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || pickCallback == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            ArrayList<Uri> list = new ArrayList<>();
            ClipData cd = data.getClipData();
            if (cd != null) for (int k = 0; k < cd.getItemCount(); k++) list.add(cd.getItemAt(k).getUri());
            else if (data.getData() != null) list.add(data.getData());
            if (!list.isEmpty()) out = list.toArray(new Uri[0]);
        }
        pickCallback.onReceiveValue(out);
        pickCallback = null;
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("(window.onBack&&window.onBack())?1:0", v -> {
            if (!"1".equals(v)) finish();
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.evaluateJavascript("document.dispatchEvent(new Event('appPause'))", null);
    }

    private void setFullscreenMode(boolean on) {
        immersive = on;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                if (on) {
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(WindowInsets.Type.systemBars());
                } else c.show(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : 0);
        }
        root.requestApplyInsets();
    }

    /** Schnittstelle für die Seite (window.Android). */
    private class Bridge {
        @JavascriptInterface
        public boolean saveStart(String name, String mime) {
            closeSave(false);
            try {
                ContentResolver cr = getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Marv Slides");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                saveUri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
                if (saveUri == null) return false;
                saveOut = cr.openOutputStream(saveUri);
                return saveOut != null;
            } catch (Exception e) {
                closeSave(false);
                return false;
            }
        }

        @JavascriptInterface
        public boolean saveChunk(String b64) {
            try {
                saveOut.write(Base64.decode(b64, Base64.DEFAULT));
                return true;
            } catch (Exception e) {
                closeSave(false);
                return false;
            }
        }

        @JavascriptInterface
        public String saveEnd() {
            Uri u = saveUri;
            return closeSave(true) ? u.toString() : "";
        }

        @JavascriptInterface
        public void share(String uri, String mime) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_STREAM, Uri.parse(uri));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, "Video teilen"));
            });
        }

        @JavascriptInterface
        public void open(String uri, String mime) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.parse(uri), mime);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try { startActivity(i); }
                catch (Exception e) { Toast.makeText(MainActivity.this, "Kein Videoplayer gefunden", Toast.LENGTH_LONG).show(); }
            });
        }

        @JavascriptInterface
        public void keepAwake(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void immersive(boolean on) {
            runOnUiThread(() -> setFullscreenMode(on));
        }
    }

    private boolean closeSave(boolean ok) {
        boolean done = false;
        try { if (saveOut != null) saveOut.close(); } catch (Exception e) { ok = false; }
        if (saveUri != null) {
            try {
                if (ok) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    getContentResolver().update(saveUri, v, null, null);
                    done = true;
                } else getContentResolver().delete(saveUri, null, null);
            } catch (Exception e) { done = false; }
        }
        saveOut = null;
        saveUri = null;
        return done;
    }
}
