package app.nightstand.player;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/** Streams a book the user already has. The bytes stay in the original file. */
final class OriginalAudio {
    private OriginalAudio() {}

    static WebResourceResponse open(Context context, WebResourceRequest request) {
        Uri url = request.getUrl();
        if (url == null || !"/__vox_audio".equals(url.getPath())) return null;
        try {
            WebResourceResponse audio = stream(context, url, request);
            if (audio != null) return audio;
        } catch (Exception ignored) {
            // Fall through to a short failure. A missing response makes play wait forever.
        }
        return new WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            new HashMap<>(),
            new java.io.ByteArrayInputStream(new byte[0])
        );
    }

    private static WebResourceResponse stream(Context context, Uri url, WebResourceRequest request) throws Exception {
        String raw = url.getQueryParameter("u");
        String bookId = url.getQueryParameter("v");
        String chapterId = url.getQueryParameter("c");
        ParcelFileDescriptor descriptor = null;
        try {
            if (raw != null && raw.startsWith("content:")) {
                descriptor = context.getContentResolver().openFileDescriptor(Uri.parse(raw), "r");
            } else if (bookId != null && chapterId != null) {
                File file = vaultFile(context, bookId, chapterId);
                if (file == null || !file.isFile()) return null;
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            } else {
                return null;
            }
            if (descriptor == null) return null;
            long total = descriptor.getStatSize();
            if (total <= 0) {
                descriptor.close();
                return null;
            }
            long[] span = range(header(request, "Range"), total);
            long start = span[0];
            long end = span[1];
            FileInputStream input = new FileInputStream(descriptor.getFileDescriptor());
            FileChannel channel = input.getChannel();
            String mime = sniff(channel);
            channel.position(start);
            ParcelFileDescriptor owned = descriptor;
            descriptor = null;
            InputStream body = new Limited(input, end - start + 1) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        owned.close();
                    }
                }
            };
            boolean partial = header(request, "Range") != null;
            Map<String, String> headers = new HashMap<>();
            headers.put("Accept-Ranges", "bytes");
            headers.put("Content-Length", Long.toString(end - start + 1));
            headers.put("Access-Control-Allow-Origin", "*");
            if (partial) headers.put("Content-Range", "bytes " + start + "-" + end + "/" + total);
            return new WebResourceResponse(
                mime,
                null,
                partial ? 206 : 200,
                partial ? "Partial Content" : "OK",
                headers,
                body
            );
        } catch (Exception error) {
            if (descriptor != null) descriptor.close();
            throw error;
        }
    }

    private static String header(WebResourceRequest request, String name) {
        String value = request.getRequestHeaders().get(name);
        if (value != null) return value;
        return request.getRequestHeaders().get(name.toLowerCase());
    }

    private static long[] range(String header, long total) {
        long start = 0;
        long end = total - 1;
        if (header == null) return new long[] { start, end };
        String value = header.trim().toLowerCase();
        if (!value.startsWith("bytes=")) return new long[] { start, end };
        String spec = value.substring(6).split(",")[0].trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return new long[] { start, end };
        try {
            String from = spec.substring(0, dash).trim();
            String to = spec.substring(dash + 1).trim();
            if (from.isEmpty()) {
                long suffix = Long.parseLong(to);
                start = suffix <= 0 ? 0 : Math.max(0, total - suffix);
            } else {
                start = Long.parseLong(from);
                if (!to.isEmpty()) end = Long.parseLong(to);
            }
        } catch (NumberFormatException ignored) {
            return new long[] { 0, total - 1 };
        }
        if (start < 0) start = 0;
        if (end >= total) end = total - 1;
        if (start > end) start = 0;
        return new long[] { start, end };
    }

    private static String sniff(FileChannel channel) throws IOException {
        byte[] head = new byte[12];
        channel.position(0);
        int read = channel.read(java.nio.ByteBuffer.wrap(head));
        if (read >= 8) {
            String mark = new String(head, 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if ("ftyp".equals(mark)) return "audio/mp4";
            if ("ID3".equals(new String(head, 0, 3, java.nio.charset.StandardCharsets.US_ASCII))) return "audio/mpeg";
            if ((head[0] & 0xff) == 0xff && (head[1] & 0xe0) == 0xe0) return "audio/mpeg";
            if ("OggS".equals(new String(head, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))) return "audio/ogg";
            if ("fLaC".equals(new String(head, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))) return "audio/flac";
            if ("RIFF".equals(new String(head, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))) return "audio/wav";
        }
        return "audio/mp4";
    }

    static File vaultFile(Context context, String bookId, String chapterId) {
        if (!safe(bookId) || !safe(chapterId)) return null;
        return new File(new File(new File(new File(context.getFilesDir(), "narrivox"), "audio"), bookId), chapterId);
    }

    private static boolean safe(String id) {
        if (id == null || id.isEmpty() || id.length() > 180) return false;
        for (int i = 0; i < id.length(); i += 1) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '.'
                || c == '_'
                || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    private static class Limited extends InputStream {
        private final InputStream input;
        private long left;

        Limited(InputStream input, long left) {
            this.input = input;
            this.left = left;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int value = input.read();
            if (value >= 0) left -= 1;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (left <= 0) return -1;
            int count = input.read(buffer, offset, (int) Math.min(length, left));
            if (count > 0) left -= count;
            return count;
        }

        @Override
        public void close() throws IOException {
            input.close();
        }
    }
}
