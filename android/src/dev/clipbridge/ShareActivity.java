package dev.clipbridge;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Share > Relay. A screenshot goes on the Mac's clipboard, files go to its Downloads, a single photo goes to both, and
 * text goes on the clipboard. It shows nothing and closes as soon as everything has been opened.
 */
public class ShareActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) return;
        ClipService service = ClipService.instance;
        if (service == null || service.loadKey() == null) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        List<Uri> uris = shared();
        String text = getIntent().getStringExtra(Intent.EXTRA_TEXT);
        if (uris.isEmpty()) {
            if (text == null || text.isEmpty()) say("Relay can’t send this");
            else {
                service.link.share(text, null);
                if (!service.link.isSecure()) sayLater(service);
            }
            finish();
            return;
        }
        String type = getContentResolver().getType(uris.get(0));
        boolean picture = uris.size() == 1 && (type == null ? getIntent().getType() : type).startsWith("image/");
        boolean screenshot = picture && name(uris.get(0)).toLowerCase(Locale.ROOT).startsWith("screenshot");
        boolean connected = service.link.isSecure();
        if (!screenshot) {
            service.sendFiles(uris, ok -> {
                if (!ok) say("Relay can’t send this");
                if (!picture) finish();
            });
        }
        if (picture) {
            service.sendPicture(uris.get(0), ok -> {
                if (screenshot && !ok) say("Relay can’t send this");
                else if (screenshot && !connected) sayLater(service);
                finish();
            });
        }
    }

    /** Only what another app shares, never a file of this app's own. */
    private List<Uri> shared() {
        List<Uri> all = new ArrayList<>(), good = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(getIntent().getAction())) {
            Uri one = getIntent().getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (one != null) all.add(one);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(getIntent().getAction())) {
            List<Uri> many = getIntent().getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (many != null) all.addAll(many);
        }
        for (Uri u : all) {
            if (u != null && "content".equals(u.getScheme()) && !String.valueOf(u.getAuthority()).endsWith(Pictures.AUTHORITY)) good.add(u);
        }
        return good;
    }

    private String name(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return String.valueOf(u.getLastPathSegment());
    }

    private void sayLater(ClipService service) {
        say(service.macName() + " isn’t nearby. Relay will send it when it connects.");
    }

    private void say(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }
}
