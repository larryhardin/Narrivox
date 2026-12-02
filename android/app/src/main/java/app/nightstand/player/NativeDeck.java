package app.nightstand.player;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;

/** Plays a local chapter outside the page, so the page never waits on the file. */
final class NativeDeck {
    private final MainActivity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioAttributes attributes = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build();

    private MediaPlayer player;
    private AudioFocusRequest focus;
    private boolean prepared;
    private boolean wantPlay;
    private int pendingSeek;
    private float rate = 1f;
    private float volume = 1f;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            MediaPlayer current = player;
            if (current == null || !prepared) return;
            try {
                if (!current.isPlaying()) return;
                emit("time", current.getCurrentPosition(), current.getDuration());
                main.postDelayed(this, 250);
            } catch (Exception ignored) {
                // The player was released between checks.
            }
        }
    };

    NativeDeck(MainActivity activity) {
        this.activity = activity;
    }

    void play(String target, int positionMs, boolean autoplay) {
        releasePlayer();
        if (target == null || target.isEmpty()) {
            emit("error", 0, 0);
            return;
        }
        MediaPlayer next = new MediaPlayer();
        player = next;
        prepared = false;
        wantPlay = autoplay;
        pendingSeek = Math.max(0, positionMs);
        next.setAudioAttributes(attributes);
        next.setVolume(volume, volume);
        next.setOnPreparedListener(this::onPrepared);
        next.setOnCompletionListener((finished) -> {
            main.removeCallbacks(tick);
            emit("ended", finished.getDuration(), finished.getDuration());
        });
        next.setOnErrorListener((failed, what, extra) -> {
            main.removeCallbacks(tick);
            emit("error", 0, 0);
            return true;
        });
        try {
            if (target.startsWith("content:")) {
                next.setDataSource(activity, Uri.parse(target));
            } else if (target.startsWith("vault:")) {
                String body = target.substring("vault:".length());
                int split = body.indexOf('\n');
                if (split <= 0) throw new IllegalArgumentException("vault");
                File file = OriginalAudio.vaultFile(activity, body.substring(0, split), body.substring(split + 1));
                if (file == null || !file.isFile()) throw new IllegalArgumentException("missing");
                next.setDataSource(file.getAbsolutePath());
            } else {
                throw new IllegalArgumentException("target");
            }
            next.prepareAsync();
        } catch (Exception ignored) {
            releasePlayer();
            emit("error", 0, 0);
        }
    }

    void pause() {
        wantPlay = false;
        main.removeCallbacks(tick);
        MediaPlayer current = player;
        if (current != null && prepared) {
            try {
                if (current.isPlaying()) current.pause();
            } catch (Exception ignored) {
                // Already stopped.
            }
        }
        emit("paused", position(), duration());
    }

    void resume() {
        MediaPlayer current = player;
        if (current == null || !prepared) return;
        wantPlay = true;
        try {
            requestFocus();
            current.start();
            applyRate();
            main.removeCallbacks(tick);
            main.post(tick);
            emit("time", current.getCurrentPosition(), current.getDuration());
        } catch (Exception ignored) {
            emit("error", 0, 0);
        }
    }

    void seek(int positionMs) {
        MediaPlayer current = player;
        pendingSeek = Math.max(0, positionMs);
        if (current == null || !prepared) return;
        try {
            current.seekTo(pendingSeek);
            emit("time", pendingSeek, current.getDuration());
        } catch (Exception ignored) {
            emit("error", 0, 0);
        }
    }

    void rate(float next) {
        if (next < 0.5f || next > 3f) return;
        rate = next;
        if (player != null && prepared && wantPlay) applyRate();
    }

    void volume(float next) {
        volume = Math.max(0f, Math.min(1f, next));
        if (player != null) {
            try {
                player.setVolume(volume, volume);
            } catch (Exception ignored) {
                // The player is between states.
            }
        }
    }

    void stop() {
        releasePlayer();
    }

    private void onPrepared(MediaPlayer ready) {
        if (ready != player) return;
        prepared = true;
        try {
            int length = ready.getDuration();
            if (pendingSeek > 500 && length > pendingSeek) {
                ready.setOnSeekCompleteListener((done) -> {
                    if (done != player) return;
                    if (wantPlay) begin(done);
                    emit("ready", done.getCurrentPosition(), done.getDuration());
                });
                ready.seekTo(pendingSeek);
                return;
            }
            if (wantPlay) begin(ready);
            emit("ready", ready.getCurrentPosition(), length);
        } catch (Exception ignored) {
            emit("error", 0, 0);
        }
    }

    private void begin(MediaPlayer ready) {
        requestFocus();
        ready.start();
        applyRate();
        main.removeCallbacks(tick);
        main.post(tick);
    }

    private void applyRate() {
        if (Build.VERSION.SDK_INT < 23 || player == null) return;
        try {
            player.setPlaybackParams(new PlaybackParams().setSpeed(rate));
        } catch (Exception ignored) {
            // Some files ignore speed changes.
        }
    }

    private void requestFocus() {
        AudioManager manager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        if (manager == null || Build.VERSION.SDK_INT < 26) return;
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener((change) -> {
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        pause();
                    }
                })
                .build();
        }
        manager.requestAudioFocus(focus);
    }

    private int position() {
        try {
            return player != null && prepared ? player.getCurrentPosition() : pendingSeek;
        } catch (Exception ignored) {
            return pendingSeek;
        }
    }

    private int duration() {
        try {
            return player != null && prepared ? player.getDuration() : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    private void releasePlayer() {
        main.removeCallbacks(tick);
        prepared = false;
        MediaPlayer current = player;
        player = null;
        if (current == null) return;
        try {
            current.setOnPreparedListener(null);
            current.setOnCompletionListener(null);
            current.setOnErrorListener(null);
            current.reset();
            current.release();
        } catch (Exception ignored) {
            // Already released.
        }
    }

    private void emit(String event, int position, int duration) {
        WebView webView = activity.getBridge() == null ? null : activity.getBridge().getWebView();
        if (webView == null) return;
        String script = "window.__narrivoxDeck&&window.__narrivoxDeck("
            + JSONObject.quote(event) + "," + position + "," + duration + ")";
        webView.evaluateJavascript(script, null);
    }
}
