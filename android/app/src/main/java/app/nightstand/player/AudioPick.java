package app.nightstand.player;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Remembers audio files the user picked. The bytes stay where they are. */
final class AudioPick {
    static final int REQUEST = 9043;

    private final Activity activity;
    private final FolderImport.WebViewProvider webViewProvider;
    private final Object lock = new Object();
    private final List<Item> items = new ArrayList<>();

    private static final class Item {
        final String name;
        final Uri document;

        Item(String name, Uri document) {
            this.name = name;
            this.document = document;
        }
    }

    AudioPick(Activity activity, FolderImport.WebViewProvider webViewProvider) {
        this.activity = activity;
        this.webViewProvider = webViewProvider;
    }

    void fail() {
        notifyPicked(false);
    }

    void launch() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        String[] extra = { "audio/*", "application/ogg" };
        intent.putExtra(Intent.EXTRA_MIME_TYPES, extra);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        activity.startActivityForResult(intent, REQUEST);
    }

    void onResult(int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            notifyPicked(false);
            return;
        }
        int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
        List<Uri> picked = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int index = 0; index < clip.getItemCount(); index += 1) {
                Uri uri = clip.getItemAt(index).getUri();
                if (uri != null) picked.add(uri);
            }
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        synchronized (lock) {
            items.clear();
            for (Uri uri : picked) {
                try {
                    activity.getContentResolver().takePersistableUriPermission(uri, flags);
                } catch (SecurityException ignored) {
                    continue;
                }
                String name = displayName(uri);
                if (!audioName(name)) continue;
                items.add(new Item(name, uri));
            }
        }
        notifyPicked(count() > 0);
    }

    int count() {
        synchronized (lock) {
            return items.size();
        }
    }

    String name(int index) {
        synchronized (lock) {
            if (index < 0 || index >= items.size()) return "";
            return items.get(index).name;
        }
    }

    String uri(int index) {
        synchronized (lock) {
            if (index < 0 || index >= items.size()) return "";
            return items.get(index).document.toString();
        }
    }

    void release() {
        synchronized (lock) {
            items.clear();
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = activity.getContentResolver().query(
            uri,
            new String[] { OpenableColumns.DISPLAY_NAME },
            null,
            null,
            null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
            // Fall through to the path.
        }
        String last = uri.getLastPathSegment();
        return last == null ? "audio.mp3" : last;
    }

    private static boolean audioName(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".mp3")
            || lower.endsWith(".m4a")
            || lower.endsWith(".m4b")
            || lower.endsWith(".aac")
            || lower.endsWith(".wav")
            || lower.endsWith(".ogg")
            || lower.endsWith(".flac");
    }

    private void notifyPicked(boolean ok) {
        WebView webView = webViewProvider.webView();
        if (webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
            "window.__narrivoxAudioPicked&&window.__narrivoxAudioPicked(" + ok + ")",
            null
        ));
    }
}
