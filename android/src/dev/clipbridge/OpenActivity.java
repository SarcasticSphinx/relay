package dev.clipbridge;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

/** Opens a received file, or the Downloads folder it is in. Shows nothing itself. */
public class OpenActivity extends Activity {
    static final String OPEN = "dev.clipbridge.OPEN", FOLDER = "dev.clipbridge.FOLDER", NOTICE = "notice";

    static Intent intent(Context c, String action, Uri file, int notice) {
        return new Intent(action, file, c, OpenActivity.class).putExtra(NOTICE, notice).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved == null) {
            Uri file = getIntent().getData();
            Notices.remove(this, getIntent().getIntExtra(NOTICE, 0));
            if (FOLDER.equals(getIntent().getAction())) folder();
            else if (!exists(file)) say("This file was moved or deleted");
            else open(file);
        }
        finish();
    }

    private void open(Uri file) {
        String type = getContentResolver().getType(file);
        // Android installs apps only from an app that may do so, such as Files.
        if ("application/vnd.android.package-archive".equals(type)) {
            folder();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(file, type)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            say("No app on this phone can open this file");
            folder();
        }
    }

    private void folder() {
        try {
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            say("The file is in Downloads");
        }
    }

    private boolean exists(Uri file) {
        try (Cursor c = getContentResolver().query(file, new String[] {MediaStore.MediaColumns._ID}, null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void say(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }
}
