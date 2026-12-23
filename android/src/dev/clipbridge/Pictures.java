package dev.clipbridge;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Makes pictures small enough for Bluetooth, and lends the Mac's latest picture to the app it is pasted into. */
public class Pictures extends ContentProvider {
    static final String AUTHORITY = "dev.clipbridge.pictures";
    /** Enough for a whole Mac or phone screen at full sharpness. */
    private static final int MAX_PIXELS = 5_500_000;

    /** A much smaller copy, without the photo's place and other details, or null if it can't be read. */
    static byte[] shrink(ContentResolver from, Uri uri) {
        try {
            Bitmap b = decode(ImageDecoder.createSource(from, uri));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out);
            b.recycle();
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            Log.w(PhoneLink.TAG, "picture: " + e.getClass().getSimpleName());
            return null;
        }
    }

    private static Bitmap decode(ImageDecoder.Source source) throws IOException {
        return ImageDecoder.decodeBitmap(source, (decoder, info, s) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            double scale = Math.min(1, Math.min(Math.sqrt((double) MAX_PIXELS / w / h), 16000.0 / Math.max(w, h)));
            if (scale < 1) decoder.setTargetSize(Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)));
        });
    }

    /** The newest finished picture in the Screenshots folder, or `known` if there is none after it. */
    static long newestScreenshot(ContentResolver from, long known) {
        try (Cursor c = from.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[] {MediaStore.Images.Media._ID},
                MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? AND " + MediaStore.Images.Media.IS_PENDING + " = 0 AND "
                        + MediaStore.Images.Media._ID + " > ?",
                new String[] {"%/Screenshots/%", String.valueOf(known)}, MediaStore.Images.Media._ID + " DESC")) {
            return c != null && c.moveToFirst() ? c.getLong(0) : known;
        } catch (RuntimeException e) {
            Log.w(PhoneLink.TAG, "screenshots: " + e.getClass().getSimpleName());
            return known;
        }
    }

    private static File folder(Context c) {
        return new File(c.getCacheDir(), "pictures");
    }

    /** Keeps only the latest picture, as a PNG because every app accepts that. */
    static Uri save(Context c, byte[] picture) {
        try {
            Bitmap b = decode(ImageDecoder.createSource(ByteBuffer.wrap(picture)));
            File folder = folder(c);
            folder.mkdirs();
            File[] old = folder.listFiles();
            String name = System.currentTimeMillis() + ".png";
            try (FileOutputStream out = new FileOutputStream(new File(folder, name))) {
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            b.recycle();
            if (old != null) for (File f : old) f.delete();
            return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build();
        } catch (IOException | RuntimeException e) {
            Log.w(PhoneLink.TAG, "picture from the Mac: " + e.getClass().getSimpleName());
            return null;
        }
    }

    // ---- The provider. It is not exported: Android lets an app read a picture only when it is pasted there.

    private File file(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("\\d+\\.png")) throw new FileNotFoundException();
        return new File(folder(getContext()), name);
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!mode.equals("r")) throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
        MatrixCursor c = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            c.addRow(new Object[] {"Picture from Mac.png", file(uri).length()});
        } catch (FileNotFoundException e) {
            return null;
        }
        return c;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "image/png"; }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int update(Uri uri, ContentValues v, String where, String[] args) { return 0; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
}
