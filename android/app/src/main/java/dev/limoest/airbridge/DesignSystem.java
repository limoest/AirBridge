package dev.limoest.airbridge;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.PathInterpolator;

/**
 * Shared visual tokens, sharp stroke vector icons, tactile press states,
 * and fluid motion primitives for AirBridge.
 */
final class DesignSystem {
    static final PathInterpolator EASE_OUT = new PathInterpolator(0.23f, 1f, 0.32f, 1f);
    static final PathInterpolator EASE_SHEET = new PathInterpolator(0.32f, 0.72f, 0f, 1f);

    static final class Palette {
        final boolean dark;
        final int bg;
        final int surface;
        final int surfaceElevated;
        final int barBg;
        final int divider;
        final int ink;
        final int sub;
        final int muted;
        final int blue;
        final int blueSoft;
        final int green;
        final int greenSoft;
        final int red;
        final int redSoft;
        final int heroTint;
        final int heroStroke;

        Palette(boolean dark) {
            this.dark = dark;
            this.bg = Color.parseColor(dark ? "#0B0D11" : "#F4F6FA");
            this.surface = Color.parseColor(dark ? "#151821" : "#FFFFFF");
            this.surfaceElevated = Color.parseColor(dark ? "#1F2432" : "#EDF1F8");
            this.barBg = Color.parseColor(dark ? "#11141C" : "#FAFBFD");
            this.divider = Color.parseColor(dark ? "#252A36" : "#E3E8F0");
            this.ink = Color.parseColor(dark ? "#F8FAFC" : "#0F172A");
            this.sub = Color.parseColor(dark ? "#94A3B8" : "#64748B");
            this.muted = Color.parseColor(dark ? "#64748B" : "#94A3B8");
            this.blue = Color.parseColor(dark ? "#2997FF" : "#007AFF");
            this.blueSoft = Color.parseColor(dark ? "#242997FF" : "#14007AFF");
            this.green = Color.parseColor(dark ? "#30D158" : "#16A34A");
            this.greenSoft = Color.parseColor(dark ? "#2230D158" : "#1616A34A");
            this.red = Color.parseColor(dark ? "#FF453A" : "#DC2626");
            this.redSoft = Color.parseColor(dark ? "#22FF453A" : "#14DC2626");
            this.heroTint = Color.parseColor(dark ? "#16202F" : "#F0F7FF");
            this.heroStroke = Color.parseColor(dark ? "#263B59" : "#CFE4FF");
        }
    }

    static boolean isDark(Context ctx) {
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static Palette palette(Context ctx) {
        return new Palette(isDark(ctx));
    }

    static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    static boolean animationsEnabled(Context ctx) {
        try {
            return Settings.Global.getFloat(ctx.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
        } catch (Exception ignored) {
            return true;
        }
    }

    static void applyEdgeToEdge(Activity act, View topInsetTarget, View bottomInsetTarget, Palette p) {
        Window w = act.getWindow();
        if (w == null) return;
        w.setDecorFitsSystemWindows(false);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        View decor = w.getDecorView();
        WindowInsetsController ctrl = decor.getWindowInsetsController();
        if (ctrl != null) {
            int flags = p.dark ? 0
                    : (WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            ctrl.setSystemBarsAppearance(flags,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        final int topBaseL = topInsetTarget != null ? topInsetTarget.getPaddingLeft() : 0;
        final int topBaseT = topInsetTarget != null ? topInsetTarget.getPaddingTop() : 0;
        final int topBaseR = topInsetTarget != null ? topInsetTarget.getPaddingRight() : 0;
        final int topBaseB = topInsetTarget != null ? topInsetTarget.getPaddingBottom() : 0;

        final int botBaseL = bottomInsetTarget != null ? bottomInsetTarget.getPaddingLeft() : 0;
        final int botBaseT = bottomInsetTarget != null ? bottomInsetTarget.getPaddingTop() : 0;
        final int botBaseR = bottomInsetTarget != null ? bottomInsetTarget.getPaddingRight() : 0;
        final int botBaseB = bottomInsetTarget != null ? bottomInsetTarget.getPaddingBottom() : 0;

        decor.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            if (topInsetTarget != null) {
                topInsetTarget.setPadding(topBaseL + sys.left, topBaseT + sys.top,
                        topBaseR + sys.right, topBaseB);
            }
            if (bottomInsetTarget != null) {
                bottomInsetTarget.setPadding(botBaseL + sys.left, botBaseT,
                        botBaseR + sys.right, botBaseB + sys.bottom);
            }
            return insets;
        });
        decor.requestApplyInsets();
    }

    static void attachPressFeedback(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled() || !animationsEnabled(v.getContext())) return false;
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.97f).scaleY(0.97f).alpha(0.90f)
                        .setDuration(90).setInterpolator(EASE_OUT).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(160).setInterpolator(EASE_OUT).start();
            }
            return false;
        });
    }

    static void enableLayoutTransition(android.view.ViewGroup group) {
        if (group == null || !animationsEnabled(group.getContext())) return;
        android.animation.LayoutTransition lt = new android.animation.LayoutTransition();
        lt.enableTransitionType(android.animation.LayoutTransition.CHANGING);
        lt.setDuration(240);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGING, EASE_SHEET);
        lt.setInterpolator(android.animation.LayoutTransition.APPEARING, EASE_SHEET);
        lt.setInterpolator(android.animation.LayoutTransition.DISAPPEARING, EASE_OUT);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGE_APPEARING, EASE_SHEET);
        lt.setInterpolator(android.animation.LayoutTransition.CHANGE_DISAPPEARING, EASE_OUT);
        group.setLayoutTransition(lt);
    }

    static void revealCard(View view) {
        if (view.getVisibility() == View.VISIBLE && view.getAlpha() > 0.99f) return;
        view.animate().cancel();
        view.setVisibility(View.VISIBLE);
        if (!animationsEnabled(view.getContext())) {
            view.setAlpha(1f);
            view.setTranslationY(0f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        view.setAlpha(0f);
        view.setTranslationY(dp(view.getContext(), 10));
        view.setScaleX(0.97f);
        view.setScaleY(0.97f);
        view.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260)
                .setInterpolator(EASE_SHEET)
                .setListener(null)
                .start();
    }

    static void hideCard(View view) {
        if (view.getVisibility() != View.VISIBLE) return;
        view.animate().cancel();
        if (!animationsEnabled(view.getContext())) {
            view.setVisibility(View.GONE);
            return;
        }
        view.animate()
                .alpha(0f)
                .translationY(-dp(view.getContext(), 6))
                .scaleX(0.98f)
                .scaleY(0.98f)
                .setDuration(180)
                .setInterpolator(EASE_OUT)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        view.setVisibility(View.GONE);
                        view.setAlpha(1f);
                        view.setTranslationY(0f);
                        view.setScaleX(1f);
                        view.setScaleY(1f);
                        view.animate().setListener(null);
                    }
                })
                .start();
    }

    static GradientDrawable roundedRect(int fillColor, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    static GradientDrawable roundedCard(int fillColor, int strokeColor, int strokePx, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(strokePx, strokeColor);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    static String resolveAliasOrName(SharedPreferences sp, String mac, String fallbackName) {
        if (mac != null && !mac.isEmpty()) {
            String alias = sp.getString("peer_alias_" + mac.toLowerCase(), "").trim();
            if (!alias.isEmpty()) return alias;
        }
        return (fallbackName == null || fallbackName.trim().isEmpty()) ? "Apple 设备" : fallbackName;
    }

    static void saveAlias(SharedPreferences sp, String mac, String alias) {
        if (mac == null || mac.isEmpty()) return;
        String key = "peer_alias_" + mac.toLowerCase();
        String trimmed = alias == null ? "" : alias.trim();
        if (trimmed.isEmpty()) {
            sp.edit().remove(key).apply();
        } else {
            sp.edit().putString(key, trimmed).apply();
        }
    }

    /**
     * Smooth fluid pill toggle switch with 48dp minimum touch target.
     */
    static final class SmoothToggle extends View {
        interface Listener {
            void onChanged(boolean checked);
        }

        private boolean checked = false;
        private float progress = 0f;
        private int trackOnColor;
        private int trackOffColor;
        private ValueAnimator anim;
        private Listener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();

        SmoothToggle(Context ctx, int trackOnColor, int trackOffColor) {
            super(ctx);
            this.trackOnColor = trackOnColor;
            this.trackOffColor = trackOffColor;
            setClickable(true);
            setFocusable(true);
            thumbPaint.setColor(Color.WHITE);
            shadowPaint.setColor(Color.argb(38, 0, 0, 0));
            setOnClickListener(v -> {
                setChecked(!checked, true);
                if (listener != null) listener.onChanged(checked);
            });
        }

        void setOnChangedListener(Listener l) {
            this.listener = l;
        }

        boolean isChecked() {
            return checked;
        }

        void setChecked(boolean value, boolean notifyOrAnimate) {
            if (this.checked == value && anim == null) {
                progress = value ? 1f : 0f;
                invalidate();
                return;
            }
            this.checked = value;
            float target = value ? 1f : 0f;
            if (anim != null) anim.cancel();
            if (!notifyOrAnimate || !animationsEnabled(getContext())) {
                progress = target;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(progress, target);
            anim.setDuration(200);
            anim.setInterpolator(EASE_OUT);
            anim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(getContext(), 54), dp(getContext(), 48));
        }

        @Override
        protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float tw = 50f * d;
            float th = 30f * d;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            trackRect.set(cx - tw / 2f, cy - th / 2f, cx + tw / 2f, cy + th / 2f);
            trackPaint.setColor(blendArgb(trackOffColor, trackOnColor, progress));
            c.drawRoundRect(trackRect, th / 2f, th / 2f, trackPaint);

            float pad = 3f * d;
            float r = (th - 2f * pad) / 2f;
            float minX = trackRect.left + pad + r;
            float maxX = trackRect.right - pad - r;
            float tx = minX + (maxX - minX) * progress;
            c.drawCircle(tx, cy + 1f * d, r, shadowPaint);
            c.drawCircle(tx, cy, r, thumbPaint);
        }
    }

    private static int blendArgb(int c0, int c1, float t) {
        int a = Math.round(Color.alpha(c0) + (Color.alpha(c1) - Color.alpha(c0)) * t);
        int r = Math.round(Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t);
        int g = Math.round(Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t);
        int b = Math.round(Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t);
        return Color.argb(a, r, g, b);
    }

    /**
     * Brand T1 logo mark rendered directly from the launcher vector drawables,
     * clipped into a smooth squircle with an optional soft radar pulse halo.
     */
    static final class BrandEmblemView extends View {
        private boolean pulsing = false;
        private float pulseT = 0f;
        private ValueAnimator pulseAnim;
        private final android.graphics.drawable.Drawable bgDrawable;
        private final android.graphics.drawable.Drawable fgDrawable;
        private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Path clipPath = new Path();

        BrandEmblemView(Context ctx, boolean showTileBg, boolean dark) {
            super(ctx);
            this.bgDrawable = ctx.getDrawable(R.drawable.ic_launcher_background);
            this.fgDrawable = ctx.getDrawable(R.drawable.ic_launcher_foreground);
            haloPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setColor(dark ? Color.argb(34, 255, 255, 255) : Color.argb(24, 15, 23, 42));
        }

        void setPulsing(boolean active) {
            if (this.pulsing == active) return;
            this.pulsing = active;
            if (pulseAnim != null) {
                pulseAnim.cancel();
                pulseAnim = null;
            }
            if (active && animationsEnabled(getContext())) {
                pulseAnim = ValueAnimator.ofFloat(0f, 1f);
                pulseAnim.setDuration(2200);
                pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
                pulseAnim.setInterpolator(EASE_OUT);
                pulseAnim.addUpdateListener(a -> {
                    pulseT = (float) a.getAnimatedValue();
                    invalidate();
                });
                pulseAnim.start();
            } else {
                pulseT = 0f;
                invalidate();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (pulseAnim != null) pulseAnim.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h);
            float cx = w / 2f;
            float cy = h / 2f;

            if (pulsing && animationsEnabled(getContext())) {
                float r = s * (0.36f + 0.14f * pulseT);
                int alpha = Math.round(96 * (1f - pulseT));
                haloPaint.setStrokeWidth(Math.max(2f, s * 0.03f));
                haloPaint.setColor(Color.argb(alpha, 48, 209, 88));
                c.drawCircle(cx, cy, r, haloPaint);
            }

            float pad = s * 0.04f;
            box.set(cx - s / 2f + pad, cy - s / 2f + pad, cx + s / 2f - pad, cy + s / 2f - pad);
            float rx = box.width() * 0.24f;
            clipPath.reset();
            clipPath.addRoundRect(box, rx, rx, Path.Direction.CW);

            int save = c.save();
            c.clipPath(clipPath);
            // Expand adaptive icon bounds slightly (108dp canvas -> 72dp viewport) so emblem fills tile nicely
            float expand = box.width() * 0.18f;
            int l = Math.round(box.left - expand);
            int t = Math.round(box.top - expand);
            int r = Math.round(box.right + expand);
            int b = Math.round(box.bottom + expand);
            if (bgDrawable != null) {
                bgDrawable.setBounds(l, t, r, b);
                bgDrawable.draw(c);
            }
            if (fgDrawable != null) {
                fgDrawable.setBounds(l, t, r, b);
                fgDrawable.draw(c);
            }
            c.restoreToCount(save);

            borderPaint.setStrokeWidth(Math.max(1f, s * 0.015f));
            c.drawRoundRect(box, rx, rx, borderPaint);
        }
    }

    /**
     * Crisp 24x24 geometric stroke icons for tabs, devices, and actions.
     */
    static final class VectorIcon extends View {
        static final int HOME = 1;
        static final int SETTINGS = 2;
        static final int ABOUT = 3;
        static final int MAC = 4;
        static final int IPHONE = 5;
        static final int APPLE_OTHER = 6;
        static final int CHEVRON = 7;
        static final int UPLOAD = 8;
        static final int DOWNLOAD = 9;
        static final int EDIT = 10;
        static final int GUIDE = 11;
        static final int SHIELD = 12;

        private final int type;
        private int tint;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final Path path = new Path();

        VectorIcon(Context ctx, int type, int tint) {
            super(ctx);
            this.type = type;
            this.tint = tint;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setTint(int color) {
            this.tint = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            float ox = (getWidth() - s) / 2f;
            float oy = (getHeight() - s) / 2f;
            float u = s / 24f;
            paint.setColor(tint);
            paint.setStrokeWidth(Math.max(1.5f, 1.85f * u));

            switch (type) {
                case HOME:
                    for (float r : new float[] { 8.5f, 5.2f }) {
                        rf.set(ox + (12 - r) * u, oy + (11.5f - r) * u,
                                ox + (12 + r) * u, oy + (11.5f + r) * u);
                        c.drawArc(rf, 130f, 280f, false, paint);
                    }
                    c.drawLine(ox + 12 * u, oy + 12 * u, ox + 12 * u, oy + 19.5f * u, paint);
                    break;

                case SETTINGS:
                    for (float y : new float[] { 8f, 16f }) {
                        c.drawLine(ox + 4 * u, oy + y * u, ox + 20 * u, oy + y * u, paint);
                    }
                    paint.setStyle(Paint.Style.FILL);
                    c.drawCircle(ox + 9.5f * u, oy + 8f * u, 2.3f * u, paint);
                    c.drawCircle(ox + 15f * u, oy + 16f * u, 2.3f * u, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;

                case ABOUT:
                    c.drawCircle(ox + 12 * u, oy + 12 * u, 8.5f * u, paint);
                    c.drawLine(ox + 12 * u, oy + 11 * u, ox + 12 * u, oy + 16 * u, paint);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawCircle(ox + 12 * u, oy + 7.8f * u, 1.1f * u, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;

                case MAC:
                    rf.set(ox + 4 * u, oy + 5.5f * u, ox + 20 * u, oy + 16 * u);
                    c.drawRoundRect(rf, 1.8f * u, 1.8f * u, paint);
                    c.drawLine(ox + 2.5f * u, oy + 18.5f * u, ox + 21.5f * u, oy + 18.5f * u, paint);
                    break;

                case IPHONE:
                    rf.set(ox + 7 * u, oy + 3 * u, ox + 17 * u, oy + 21 * u);
                    c.drawRoundRect(rf, 2.5f * u, 2.5f * u, paint);
                    c.drawLine(ox + 10.5f * u, oy + 5.5f * u, ox + 13.5f * u, oy + 5.5f * u, paint);
                    break;

                case APPLE_OTHER:
                    rf.set(ox + 5 * u, oy + 5 * u, ox + 19 * u, oy + 19 * u);
                    c.drawRoundRect(rf, 4 * u, 4 * u, paint);
                    c.drawCircle(ox + 12 * u, oy + 12 * u, 2.5f * u, paint);
                    break;

                case CHEVRON:
                    path.reset();
                    path.moveTo(ox + 9.5f * u, oy + 6.5f * u);
                    path.lineTo(ox + 15 * u, oy + 12 * u);
                    path.lineTo(ox + 9.5f * u, oy + 17.5f * u);
                    c.drawPath(path, paint);
                    break;

                case UPLOAD:
                    c.drawLine(ox + 12 * u, oy + 16.5f * u, ox + 12 * u, oy + 5.5f * u, paint);
                    path.reset();
                    path.moveTo(ox + 7.5f * u, oy + 10 * u);
                    path.lineTo(ox + 12 * u, oy + 5.5f * u);
                    path.lineTo(ox + 16.5f * u, oy + 10 * u);
                    c.drawPath(path, paint);
                    c.drawLine(ox + 6 * u, oy + 19.5f * u, ox + 18 * u, oy + 19.5f * u, paint);
                    break;

                case DOWNLOAD:
                    c.drawLine(ox + 12 * u, oy + 5.5f * u, ox + 12 * u, oy + 16.5f * u, paint);
                    path.reset();
                    path.moveTo(ox + 7.5f * u, oy + 12 * u);
                    path.lineTo(ox + 12 * u, oy + 16.5f * u);
                    path.lineTo(ox + 16.5f * u, oy + 12 * u);
                    c.drawPath(path, paint);
                    c.drawLine(ox + 6 * u, oy + 19.5f * u, ox + 18 * u, oy + 19.5f * u, paint);
                    break;

                case EDIT:
                    path.reset();
                    path.moveTo(ox + 5 * u, oy + 19 * u);
                    path.lineTo(ox + 6.2f * u, oy + 14.5f * u);
                    path.lineTo(ox + 16.2f * u, oy + 4.5f * u);
                    path.lineTo(ox + 19.5f * u, oy + 7.8f * u);
                    path.lineTo(ox + 9.5f * u, oy + 17.8f * u);
                    path.close();
                    c.drawPath(path, paint);
                    break;

                case GUIDE:
                    rf.set(ox + 5 * u, oy + 4 * u, ox + 19 * u, oy + 20 * u);
                    c.drawRoundRect(rf, 2.5f * u, 2.5f * u, paint);
                    c.drawLine(ox + 8.5f * u, oy + 9 * u, ox + 15.5f * u, oy + 9 * u, paint);
                    c.drawLine(ox + 8.5f * u, oy + 13 * u, ox + 13.5f * u, oy + 13 * u, paint);
                    break;

                case SHIELD:
                    path.reset();
                    path.moveTo(ox + 12 * u, oy + 3.5f * u);
                    path.lineTo(ox + 19 * u, oy + 6.5f * u);
                    path.lineTo(ox + 19 * u, oy + 12 * u);
                    path.quadTo(ox + 19 * u, oy + 17.5f * u, ox + 12 * u, oy + 20.5f * u);
                    path.quadTo(ox + 5 * u, oy + 17.5f * u, ox + 5 * u, oy + 12 * u);
                    path.lineTo(ox + 5 * u, oy + 6.5f * u);
                    path.close();
                    c.drawPath(path, paint);
                    break;
            }
        }
    }

    /**
     * Small circular upload progress spinner that morphs cleanly into a checkmark (or error X) on completion.
     */
    static final class UploadStatusCircle extends View {
        private static final int STATE_SPIN = 0;
        private static final int STATE_OK = 1;
        private static final int STATE_ERR = 2;

        private int state = STATE_SPIN;
        private float spinAngle = 0f;
        private float checkProgress = 0f;
        private ValueAnimator anim;
        private final Palette pal;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcBox = new RectF();
        private final Path markPath = new Path();

        UploadStatusCircle(Context ctx, Palette pal) {
            super(ctx);
            this.pal = pal;
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setColor(pal.surfaceElevated);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            arcPaint.setColor(pal.blue);
            fillPaint.setStyle(Paint.Style.FILL);
            markPaint.setStyle(Paint.Style.STROKE);
            markPaint.setStrokeCap(Paint.Cap.ROUND);
            markPaint.setStrokeJoin(Paint.Join.ROUND);
            markPaint.setColor(Color.WHITE);
            startSpin();
        }

        private void startSpin() {
            if (anim != null) anim.cancel();
            if (!animationsEnabled(getContext())) return;
            anim = ValueAnimator.ofFloat(0f, 360f);
            anim.setDuration(900);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new android.view.animation.LinearInterpolator());
            anim.addUpdateListener(a -> {
                spinAngle = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        void setLoading() {
            state = STATE_SPIN;
            checkProgress = 0f;
            startSpin();
            invalidate();
        }

        void setSuccess() {
            state = STATE_OK;
            playEndAnim();
        }

        void setFailed() {
            state = STATE_ERR;
            playEndAnim();
        }

        private void playEndAnim() {
            if (anim != null) anim.cancel();
            if (!animationsEnabled(getContext())) {
                checkProgress = 1f;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(320);
            anim.setInterpolator(EASE_OUT);
            anim.addUpdateListener(a -> {
                checkProgress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float sw = s * 0.09f;
            float r = (s - sw * 2f) / 2f;
            arcBox.set(cx - r, cy - r, cx + r, cy + r);

            if (state == STATE_SPIN) {
                trackPaint.setStrokeWidth(sw);
                arcPaint.setStrokeWidth(sw);
                c.drawCircle(cx, cy, r, trackPaint);
                c.drawArc(arcBox, spinAngle, 105f, false, arcPaint);
                return;
            }

            fillPaint.setColor(state == STATE_OK ? pal.green : pal.red);
            float scale = 0.85f + 0.15f * checkProgress;
            c.drawCircle(cx, cy, r * scale, fillPaint);

            markPaint.setStrokeWidth(sw * 0.95f);
            markPath.reset();
            if (state == STATE_OK) {
                float x1 = cx - r * 0.36f, y1 = cy + r * 0.02f;
                float x2 = cx - r * 0.08f, y2 = cy + r * 0.30f;
                float x3 = cx + r * 0.38f, y3 = cy - r * 0.24f;
                markPath.moveTo(x1, y1);
                if (checkProgress <= 0.45f) {
                    float t = checkProgress / 0.45f;
                    markPath.lineTo(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t);
                } else {
                    float t = (checkProgress - 0.45f) / 0.55f;
                    markPath.lineTo(x2, y2);
                    markPath.lineTo(x2 + (x3 - x2) * t, y2 + (y3 - y2) * t);
                }
            } else {
                float d = r * 0.30f * checkProgress;
                markPath.moveTo(cx - d, cy - d);
                markPath.lineTo(cx + d, cy + d);
                markPath.moveTo(cx + d, cy - d);
                markPath.lineTo(cx - d, cy + d);
            }
            c.drawPath(markPath, markPaint);
        }
    }

    static String defaultDeviceName(Context ctx) {
        try {
            String name = Settings.Global.getString(ctx.getContentResolver(), Settings.Global.DEVICE_NAME);
            if (name != null) {
                name = name.trim();
                if (!name.isEmpty()) return name;
            }
        } catch (Throwable ignored) {}
        return android.os.Build.MODEL;
    }

    static String resolveDeviceName(Context ctx, SharedPreferences prefs) {
        String fallback = defaultDeviceName(ctx);
        String saved = prefs.getString("device_name", "");
        if (saved == null || saved.trim().isEmpty()) return fallback;
        if (!prefs.getBoolean("device_name_custom", false) && saved.equals(android.os.Build.MODEL)) {
            return fallback;
        }
        return saved;
    }
}
