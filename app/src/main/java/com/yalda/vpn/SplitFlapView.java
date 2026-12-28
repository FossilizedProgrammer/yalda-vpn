package com.yalda.vpn;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * The connect switch as an airport split-flap board: dark letter windows, a
 * drum seam across each cell, and letters that turn over from left to right.
 * A new word arrives in two steps, as on a real board: the old word flaps away
 * to blank cells, then the new word flips in.
 */
public class SplitFlapView extends View {

    private static final String DRUM = " ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final long STAGGER_MS = 60L;
    private static final long STEP_MS = 85L;
    private static final long PHASE_GAP_MS = 130L;
    private static final int MAX_STEPS = 6;
    /** Cell count is fixed so the board never changes width with the word. */
    private static final int COLUMNS = 10;
    private static final long SOUND_GAP_MS = 28L;

    private static final int GLYPH_COLOR = 0xFFECE5D2;
    private static final int SEAM_COLOR = 0xCC000000;
    private static final int BORDER_COLOR = 0xFF6A5840;

    private final Paint boardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boardBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cellBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint seamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boardRect = new RectF();
    private final RectF cellRect = new RectF();

    private float density;
    private String target = "CONNECT";
    private char[] startChars = new char[0];
    private char[] endChars;
    private char[] shown;
    private float[] glyphScale;
    private List<char[]> paths = new ArrayList<>();
    private ValueAnimator animator;
    private Runnable scheduled;
    private Runnable nextPhase;
    private boolean latchAtEnd;
    private boolean cancelled;

    private SoundPool soundPool;
    private int[] flapSounds = new int[0];
    private int[] tapSounds = new int[0];
    private int latchSound;
    private final Random random = new Random();
    private long lastSoundAt;

    public SplitFlapView(Context context) {
        super(context);
        init();
    }

    public SplitFlapView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SplitFlapView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);

        glyphPaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        glyphPaint.setColor(GLYPH_COLOR);
        glyphPaint.setTextAlign(Paint.Align.CENTER);

        cellBorder.setStyle(Paint.Style.STROKE);
        cellBorder.setStrokeWidth(Math.max(1f, density));
        cellBorder.setColor(0xFF3D3A35);

        boardBorder.setStyle(Paint.Style.STROKE);
        boardBorder.setStrokeWidth(Math.max(1f, density));
        boardBorder.setColor(BORDER_COLOR);

        seamPaint.setColor(SEAM_COLOR);
        seamPaint.setStrokeWidth(Math.max(1f, density * 1.1f));

        shown = target.toCharArray();
        startChars = shown.clone();
        endChars = shown.clone();
        glyphScale = new float[shown.length];
        for (int i = 0; i < glyphScale.length; i++) {
            glyphScale[i] = 1f;
        }

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        soundPool = new SoundPool.Builder()
                .setMaxStreams(8)
                .setAudioAttributes(attrs)
                .build();
        flapSounds = new int[]{
                soundPool.load(getContext(), R.raw.flap_flap_1, 1),
                soundPool.load(getContext(), R.raw.flap_flap_2, 1),
                soundPool.load(getContext(), R.raw.flap_flap_3, 1),
                soundPool.load(getContext(), R.raw.flap_flap_4, 1),
        };
        tapSounds = new int[]{
                soundPool.load(getContext(), R.raw.flap_tap_1, 1),
                soundPool.load(getContext(), R.raw.flap_tap_2, 1),
        };
        latchSound = soundPool.load(getContext(), R.raw.flap_latch_1, 1);
    }

    /**
     * Clears the current word to blank cells, then turns the new word in,
     * staggered left to right, both with flap sound.
     */
    public void setLabel(String label) {
        if (label == null || label.isEmpty()) {
            label = " ";
        }
        label = label.toUpperCase(Locale.US);
        if (label.equals(target)) {
            return;
        }
        target = label;

        cancelAnimator();
        char[] from = shown.clone();
        char[] blank = new char[from.length];
        Arrays.fill(blank, ' ');
        beginPhase(from, blank, true, false, () -> {
            char[] word = target.toCharArray();
            char[] empty = new char[word.length];
            Arrays.fill(empty, ' ');
            beginPhase(empty, word, false, true, null);
        });
    }

    private void beginPhase(char[] from, char[] to, boolean backwards, boolean latch, Runnable next) {
        startChars = from;
        endChars = to;
        latchAtEnd = latch;
        nextPhase = next;

        int count = to.length;
        shown = new char[count];
        glyphScale = new float[count];
        paths = new ArrayList<>(count);

        long longest = 0L;
        for (int i = 0; i < count; i++) {
            char a = i < from.length ? from[i] : ' ';
            char b = to[i];
            char[] path = flapPath(a, b, backwards);
            paths.add(path);
            shown[i] = a;
            glyphScale[i] = 1f;
            longest = Math.max(longest, path.length);
        }

        if (longest == 0L) {
            System.arraycopy(to, 0, shown, 0, count);
            invalidate();
            scheduleNext();
            return;
        }

        long duration = STAGGER_MS * Math.max(0, count - 1) + STEP_MS * longest + STEP_MS;
        cancelled = false;
        animator = ValueAnimator.ofFloat(0f, (float) duration);
        animator.setDuration(duration);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(animation -> {
            applyFrame((long) (float) animation.getAnimatedValue());
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (cancelled) {
                    return;
                }
                animator = null;
                if (latchAtEnd) {
                    playLatch();
                }
                scheduleNext();
            }
        });
        animator.start();
        applyFrame(0L);
        invalidate();
    }

    private void scheduleNext() {
        Runnable next = nextPhase;
        nextPhase = null;
        if (next == null) {
            return;
        }
        if (scheduled != null) {
            removeCallbacks(scheduled);
        }
        scheduled = () -> {
            scheduled = null;
            next.run();
        };
        postDelayed(scheduled, PHASE_GAP_MS);
    }

    private void applyFrame(long time) {
        boolean stepped = false;
        for (int i = 0; i < shown.length; i++) {
            long local = time - STAGGER_MS * i;
            char[] path = paths.get(i);
            char first = i < startChars.length ? startChars[i] : ' ';
            if (local < 0L) {
                shown[i] = first;
                glyphScale[i] = 1f;
            } else if (local >= path.length * STEP_MS) {
                shown[i] = endChars[i];
                glyphScale[i] = 1f;
            } else {
                int step = (int) (local / STEP_MS);
                float frac = (local % STEP_MS) / (float) STEP_MS;
                char before = step == 0 ? first : path[step - 1];
                char glyph = frac < 0.5f ? before : path[step];
                stepped |= glyph != shown[i];
                shown[i] = glyph;
                glyphScale[i] = Math.max(0.06f, Math.abs((float) Math.cos(Math.PI * frac)));
            }
        }
        if (stepped) {
            playFlap();
        }
    }

    /**
     * The letters a flap shows on its way from one glyph to the next. The drum
     * can turn either way; clearing a word turns it down, past B and A to blank.
     */
    private char[] flapPath(char from, char to, boolean backwards) {
        int n = DRUM.length();
        int start = DRUM.indexOf(from);
        int end = DRUM.indexOf(to);
        if (start < 0) start = 0;
        if (end < 0) end = 0;
        int steps = backwards ? (start - end + n) % n : (end - start + n) % n;
        if (steps == 0) {
            return new char[0];
        }
        int first = Math.max(1, steps - MAX_STEPS + 1);
        char[] out = new char[steps - first + 1];
        for (int k = first; k <= steps; k++) {
            int index = backwards ? (start - k + n * 2) % n : (start + k) % n;
            out[k - first] = DRUM.charAt(index);
        }
        return out;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() == 0) {
            return;
        }

        int letters = Math.max(endChars.length, startChars.length);
        int count = Math.max(COLUMNS, letters);
        int offset = Math.max(0, (count - letters) / 2);

        float gap = 3f * density;
        float pad = 8f * density;
        float available = getWidth() - 2f * pad;
        float cellWidth = Math.min(30f * density,
                (available - gap * (count - 1)) / count);
        cellWidth = Math.max(cellWidth, 12f * density);
        float cellHeight = Math.min(cellWidth * 1.45f, getHeight() - 2f * pad);

        float cellsWidth = cellWidth * count + gap * (count - 1);
        float boardWidth = cellsWidth + 2f * pad;
        float boardHeight = cellHeight + 2f * pad;
        boardRect.set(
                (getWidth() - boardWidth) / 2f,
                (getHeight() - boardHeight) / 2f,
                (getWidth() + boardWidth) / 2f,
                (getHeight() + boardHeight) / 2f
        );

        boardPaint.setShader(new LinearGradient(
                boardRect.left, boardRect.top, boardRect.left, boardRect.bottom,
                new int[]{0xFF2A2B31, 0xFF16171B, 0xFF0E0F12},
                null, Shader.TileMode.CLAMP
        ));
        float radius = 10f * density;
        canvas.drawRoundRect(boardRect, radius, radius, boardPaint);
        canvas.drawRoundRect(boardRect, radius, radius, boardBorder);

        float left = (getWidth() - cellsWidth) / 2f;
        float top = (getHeight() - cellHeight) / 2f;
        float cellRadius = 3f * density;

        for (int i = 0; i < count; i++) {
            float x = left + i * (cellWidth + gap);
            cellRect.set(x, top, x + cellWidth, top + cellHeight);
            int letter = i - offset;
            boolean active = letter >= 0 && letter < shown.length;
            float scale = active ? glyphScale[letter] : 1f;
            char glyph = active ? shown[letter] : ' ';

            cellPaint.setShader(new LinearGradient(
                    cellRect.left, cellRect.top, cellRect.left, cellRect.bottom,
                    new int[]{0xFF2B2C33, 0xFF1B1C22, 0xFF1F2027, 0xFF101116},
                    null, Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(cellRect, cellRadius, cellRadius, cellPaint);
            canvas.drawRoundRect(cellRect, cellRadius, cellRadius, cellBorder);

            if (active) {
                canvas.save();
                canvas.clipRect(cellRect);
                float centerX = cellRect.centerX();
                float centerY = cellRect.centerY();
                canvas.scale(1f, scale, centerX, centerY);
                glyphPaint.setTextSize(cellHeight * 0.62f);
                float baseline = centerY - (glyphPaint.ascent() + glyphPaint.descent()) / 2f;
                canvas.drawText(String.valueOf(glyph), centerX, baseline, glyphPaint);
                canvas.restore();
            }

            canvas.drawLine(
                    cellRect.left, centerY(cellRect), cellRect.right, centerY(cellRect), seamPaint
            );
        }
    }

    private static float centerY(RectF rect) {
        return rect.top + rect.height() / 2f;
    }

    private void playFlap() {
        if (Settings.muteConnectSound(getContext())) {
            return;
        }
        if (soundPool == null || flapSounds.length == 0) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastSoundAt < SOUND_GAP_MS) {
            return;
        }
        lastSoundAt = now;
        soundPool.play(flapSounds[random.nextInt(flapSounds.length)], 0.45f, 0.45f, 1, 0, 1f);
        if (random.nextInt(4) == 0) {
            soundPool.play(tapSounds[random.nextInt(tapSounds.length)], 0.22f, 0.22f, 0, 0, 1f);
        }
    }

    private void playLatch() {
        if (Settings.muteConnectSound(getContext())) {
            return;
        }
        if (soundPool == null || latchSound == 0) {
            return;
        }
        soundPool.play(latchSound, 0.5f, 0.5f, 1, 0, 1f);
    }

    private void cancelAnimator() {
        if (scheduled != null) {
            removeCallbacks(scheduled);
            scheduled = null;
        }
        nextPhase = null;
        if (animator != null) {
            cancelled = true;
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimator();
        if (soundPool != null) {
            soundPool.release();
            soundPool = null;
        }
        super.onDetachedFromWindow();
    }
}
