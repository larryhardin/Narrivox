package app.nightstand.player;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Base64;
import android.webkit.WebView;

import org.json.JSONObject;

/** Reads the picture stored inside an audio file. The audio itself is not copied. */
final class EmbeddedCover {
    private EmbeddedCover() {}

    static void read(Context context, WebView webView, String raw) {
        new Thread(() -> {
            String payload = "{}";
            try {
                payload = extract(context, raw).toString();
            } catch (Exception ignored) {
                payload = "{}";
            }
            String script = "window.__narrivoxCover&&window.__narrivoxCover(" + JSONObject.quote(payload) + ")";
            if (webView != null) webView.post(() -> webView.evaluateJavascript(script, null));
        }, "narrivox-cover").start();
    }

    private static JSONObject extract(Context context, String raw) throws Exception {
        JSONObject json = new JSONObject();
        if (raw == null || !raw.startsWith("content:")) return json;
        Uri uri = Uri.parse(raw);
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        ParcelFileDescriptor descriptor = null;
        try {
            try {
                retriever.setDataSource(context, uri);
            } catch (Exception ignored) {
                descriptor = context.getContentResolver().openFileDescriptor(uri, "r");
                if (descriptor == null) return json;
                retriever.setDataSource(descriptor.getFileDescriptor());
            }
            put(json, "album", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            put(json, "title", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            put(json, "artist", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            put(json, "albumArtist", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
            byte[] picture = retriever.getEmbeddedPicture();
            if (picture != null && picture.length >= 32 && picture.length <= 4_000_000) {
                json.put("mime", picture[0] == (byte) 0x89 ? "image/png" : "image/jpeg");
                json.put("picture", Base64.encodeToString(picture, Base64.NO_WRAP));
            }
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
                // Already released.
            }
            if (descriptor != null) descriptor.close();
        }
        return json;
    }

    private static void put(JSONObject json, String key, String value) throws Exception {
        if (value == null || value.trim().isEmpty()) return;
        json.put(key, value.trim());
    }
}
