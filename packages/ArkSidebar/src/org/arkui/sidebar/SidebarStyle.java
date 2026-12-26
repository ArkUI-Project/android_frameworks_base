/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.sidebar;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

import com.android.internal.graphics.ColorUtils;
import com.android.internal.graphics.drawable.BackgroundBlurDrawable;

final class SidebarStyle {
    static final TimeInterpolator SPRING_EXPRESSIVE = springInterpolator(0.76f, 11.0f);
    static final TimeInterpolator SPRING_SNAPPY = springInterpolator(0.66f, 14.5f);
    static final TimeInterpolator EXIT_CRISP = new PathInterpolator(0.32f, 0f, 0.85f, 1f);
    static final TimeInterpolator DECEL_SMOOTH = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    static TimeInterpolator springInterpolator(float dampingRatio, float omega) {
        final float wd = omega * (float) Math.sqrt(Math.max(0.01f, 1f - dampingRatio * dampingRatio));
        final float endDecay = (float) Math.exp(-dampingRatio * omega);
        final float endValue = 1f - endDecay * ((float) Math.cos(wd)
                + (dampingRatio * omega / wd) * (float) Math.sin(wd));
        return t -> {
            if (t <= 0f) return 0f;
            if (t >= 1f) return 1f;
            float decay = (float) Math.exp(-dampingRatio * omega * t);
            float val = 1f - decay * ((float) Math.cos(wd * t)
                    + (dampingRatio * omega / wd) * (float) Math.sin(wd * t));
            return val / endValue;
        };
    }

    static int dp(Context c, float value) {
        return Math.round(c.getResources().getDisplayMetrics().density * value);
    }

    static GradientDrawable rounded(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    static TextView text(Context c, CharSequence label, int sp, int color) {
        TextView t = new TextView(c);
        t.setTextAppearance(com.android.settingslib.widget.theme.R.style.TextAppearance_SettingsLib_BodyMedium);
        t.setText(label);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    static int onSurface(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorOnSurface);
    }

    static int onSurfaceVariant(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorOnSurfaceVariant);
    }

    static int surfaceLow(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerLow);
    }

    static int surface(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerHigh);
    }

    static int surfaceHighest(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerHighest);
    }

    static int outlineVariant(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorOutlineVariant);
    }

    static int secondaryContainer(Context c) {
        return c.getColor(com.android.internal.R.color.materialColorSecondaryContainer);
    }

    static boolean isDarkSurface(int color) {
        return ColorUtils.calculateLuminance(color | 0xFF000000) < 0.35;
    }

    static RippleDrawable buttonBackground(Context c, int color, float radius) {
        int ripple = (onSurface(c) & 0x00FFFFFF) | 0x1F000000;
        return new RippleDrawable(ColorStateList.valueOf(ripple), rounded(color, radius),
                rounded(Color.WHITE, radius));
    }

    /** Applies frosted SurfaceFlinger blur + hairline border (compatible with miuix Advanced Material). */
    static boolean applyFrostedSurface(View view, int surfaceColor, float radius, int blurDp) {
        Context c = view.getContext();
        WindowManager wm = c.getSystemService(WindowManager.class);
        boolean blurEnabled = wm != null && wm.isCrossWindowBlurEnabled()
                && view.getViewRootImpl() != null;
        BackgroundBlurDrawable blur = blurEnabled
                ? view.getViewRootImpl().createBackgroundBlurDrawable() : null;
        boolean dark = isDarkSurface(surfaceColor);
        boolean advanced = Settings.Global.getInt(
                c.getContentResolver(), "arkui_advanced_material", 1) != 0;
        int fillAlpha = blur != null
                ? (advanced ? (dark ? 112 : 92) : (dark ? 176 : 154))
                : 246;
        GradientDrawable overlay = rounded(ColorUtils.setAlphaComponent(surfaceColor, fillAlpha), radius);
        int strokePx = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density * 0.5f));
        overlay.setStroke(strokePx, blur != null
                ? ColorUtils.setAlphaComponent(Color.WHITE,
                        advanced ? (dark ? 48 : 128) : (dark ? 34 : 96))
                : ColorUtils.setAlphaComponent(outlineVariant(c), 110));
        if (blur != null) {
            blur.setColor(Color.TRANSPARENT);
            blur.setCornerRadius(radius);
            blur.setBlurRadius(dp(c, blurDp));
            view.setBackground(new LayerDrawable(new Drawable[] { blur, overlay }));
            view.setOutlineAmbientShadowColor(Color.TRANSPARENT);
            view.setOutlineSpotShadowColor(Color.TRANSPARENT);
            view.setElevation(0f);
        } else {
            view.setBackground(overlay);
            view.setElevation(dp(c, 6));
        }
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        return blur != null;
    }

    /** Attaches M3 Expressive tactile spring press scale without consuming click or scroll gestures. */
    static void attachPressSpring(View view) {
        view.setOnTouchListener((v, e) -> {
            if (!ValueAnimator.areAnimatorsEnabled()) return false;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(85)
                        .setInterpolator(DECEL_SMOOTH).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(210)
                        .setInterpolator(SPRING_SNAPPY).start();
            }
            return false;
        });
    }

    /** Resolution-independent toolbar geometry; application artwork comes from PackageManager. */
    static final class Glyph extends View {
        static final int GRID = 0, BACK = 1, EDIT = 2, DOTS = 3, SEARCH = 4;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private int kind;
        private boolean mirrored;
        private float glyphScale = 1f;
        private float glyphRotation = 0f;
        private ValueAnimator morphAnimator;

        Glyph(Context c, int kind, String description) {
            super(c);
            this.kind = kind;
            setContentDescription(description);
            setFocusable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void setKind(int value) {
            cancelMorph();
            kind = value;
            mirrored = false;
            glyphScale = 1f;
            glyphRotation = 0f;
            invalidate();
        }

        void setKindAnimated(int value, boolean flipX, long durationMs) {
            if (kind == value && mirrored == flipX && morphAnimator == null) return;
            cancelMorph();
            if (durationMs <= 0 || !ValueAnimator.areAnimatorsEnabled()) {
                kind = value;
                mirrored = flipX;
                glyphScale = 1f;
                glyphRotation = 0f;
                invalidate();
                return;
            }
            final boolean[] swapped = { false };
            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            morphAnimator = animator;
            animator.setDuration(durationMs);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                if (t < 0.42f) {
                    float p = t / 0.42f;
                    glyphScale = 1f - 0.36f * p;
                    glyphRotation = (flipX ? 18f : -18f) * p;
                } else {
                    if (!swapped[0]) {
                        swapped[0] = true;
                        kind = value;
                        mirrored = flipX;
                    }
                    float p = Math.min(1f, (t - 0.42f) / 0.58f);
                    float s = SPRING_SNAPPY.getInterpolation(p);
                    glyphScale = 0.64f + 0.36f * s;
                    glyphRotation = (flipX ? -16f : 16f) * (1f - s);
                }
                invalidate();
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (morphAnimator != animation) return;
                    morphAnimator = null;
                    kind = value;
                    mirrored = flipX;
                    glyphScale = 1f;
                    glyphRotation = 0f;
                    invalidate();
                }
            });
            animator.start();
        }

        void cancelMorph() {
            if (morphAnimator != null) {
                ValueAnimator old = morphAnimator;
                morphAnimator = null;
                old.cancel();
            }
        }

        @Override protected void onDetachedFromWindow() {
            cancelMorph();
            animate().cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate((getWidth() - dp(getContext(), 24)) / 2f,
                    (getHeight() - dp(getContext(), 24)) / 2f);
            float unit = dp(getContext(), 24) / 24f;
            canvas.scale(unit, unit);
            if (glyphScale != 1f || glyphRotation != 0f || mirrored) {
                canvas.rotate(glyphRotation, 12f, 12f);
                canvas.scale(mirrored ? -glyphScale : glyphScale, glyphScale, 12f, 12f);
            }
            paint.setColor(onSurface(getContext()));
            paint.setStyle(Paint.Style.FILL);
            if (kind == GRID) {
                for (int x = 3; x <= 13; x += 10) for (int y = 3; y <= 13; y += 10) {
                    canvas.drawRoundRect(x, y, x + 8, y + 8, 2, 2, paint);
                }
            } else if (kind == DOTS) {
                for (int y = 5; y <= 19; y += 7) canvas.drawCircle(12, y, 2, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                if (kind == BACK) {
                    path.rewind();
                    path.moveTo(15, 4); path.lineTo(7, 12); path.lineTo(15, 20);
                    canvas.drawPath(path, paint);
                } else if (kind == SEARCH) {
                    canvas.drawCircle(10, 10, 6, paint);
                    canvas.drawLine(15, 15, 21, 21, paint);
                } else {
                    canvas.drawRoundRect(4, 5, 19, 21, 3, 3, paint);
                    canvas.drawLine(11, 13, 21, 3, paint);
                }
            }
            canvas.restore();
        }
    }
}
