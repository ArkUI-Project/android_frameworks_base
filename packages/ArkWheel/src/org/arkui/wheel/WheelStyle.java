/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.wheel;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

import com.android.internal.graphics.ColorUtils;
import com.android.internal.graphics.drawable.BackgroundBlurDrawable;

final class WheelStyle {
    static final TimeInterpolator SPRING_EXPRESSIVE = springInterpolator(0.76f, 11.5f);
    static final TimeInterpolator SPRING_SNAPPY = springInterpolator(0.68f, 15.0f);
    static final TimeInterpolator SCRIM_ENTER = new PathInterpolator(0f, 0f, 0.2f, 1f);
    static final TimeInterpolator EXIT_CRISP = new PathInterpolator(0.32f, 0f, 0.85f, 1f);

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

    static int dp(Context c, float n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }
    static int surfaceLow(Context c) { return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerLow); }
    static int surface(Context c) { return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerHigh); }
    static int surfaceHighest(Context c) { return c.getColor(com.android.internal.R.color.materialColorSurfaceContainerHighest); }
    static int onSurface(Context c) { return c.getColor(com.android.internal.R.color.materialColorOnSurface); }
    static int onSurfaceVariant(Context c) { return c.getColor(com.android.internal.R.color.materialColorOnSurfaceVariant); }
    static int outlineVariant(Context c) { return c.getColor(com.android.internal.R.color.materialColorOutlineVariant); }
    static int primary(Context c) { return c.getColor(com.android.internal.R.color.materialColorPrimary); }
    static int onPrimary(Context c) { return c.getColor(com.android.internal.R.color.materialColorOnPrimary); }
    static int container(Context c) { return c.getColor(com.android.internal.R.color.materialColorPrimaryContainer); }
    static int onContainer(Context c) { return c.getColor(com.android.internal.R.color.materialColorOnPrimaryContainer); }
    static int secondaryContainer(Context c) { return c.getColor(com.android.internal.R.color.materialColorSecondaryContainer); }
    static int onSecondaryContainer(Context c) { return c.getColor(com.android.internal.R.color.materialColorOnSecondaryContainer); }

    static boolean isDarkSurface(int color) {
        return ColorUtils.calculateLuminance(color | 0xFF000000) < 0.35;
    }

    static boolean isAdvancedMaterialEnabled(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), "arkui_advanced_material", 1) != 0;
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(radius); return d;
    }

    static GradientDrawable roundRadii(int color, float[] radii) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadii(radii); return d;
    }

    static RippleDrawable button(Context c, int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf((onSurface(c) & 0xffffff) | 0x22000000),
                round(color, radius), round(Color.WHITE, radius));
    }

    static RippleDrawable connectedTab(Context c, int color, float outer, float inner, boolean leading) {
        float[] radii = leading
                ? new float[] { outer, outer, inner, inner, inner, inner, outer, outer }
                : new float[] { inner, inner, outer, outer, outer, outer, inner, inner };
        return new RippleDrawable(ColorStateList.valueOf((onSurface(c) & 0xffffff) | 0x22000000),
                roundRadii(color, radii), roundRadii(Color.WHITE, radii));
    }

    /** Applies airy frosted SurfaceFlinger glass + luminous hairline border (compatible with miuix Advanced Material). */
    static boolean applyFrostedSurface(View view, int surfaceColor, float radius, int blurDp) {
        Context c = view.getContext();
        WindowManager wm = c.getSystemService(WindowManager.class);
        boolean blurEnabled = wm != null && wm.isCrossWindowBlurEnabled()
                && view.getViewRootImpl() != null;
        BackgroundBlurDrawable blur = blurEnabled
                ? view.getViewRootImpl().createBackgroundBlurDrawable() : null;
        boolean dark = isDarkSurface(surfaceColor);
        boolean advanced = isAdvancedMaterialEnabled(c);
        int fillAlpha = blur != null
                ? (advanced ? (dark ? 112 : 92) : (dark ? 176 : 154))
                : 246;
        GradientDrawable overlay = round(ColorUtils.setAlphaComponent(surfaceColor, fillAlpha), radius);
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
        } else {
            view.setBackground(overlay);
            if (view.getElevation() == 0f) view.setElevation(dp(c, 8));
        }
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        return blur != null;
    }

    /** Attaches M3 Expressive tactile spring press scale to any clickable view. */
    static void attachPressSpring(View view) {
        view.setOnTouchListener((v, e) -> {
            if (!ValueAnimator.areAnimatorsEnabled()) return false;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(90)
                        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(SPRING_SNAPPY).start();
            }
            return false;
        });
    }

    static TextView text(Context c, CharSequence label, int sp) {
        TextView view = new TextView(c);
        view.setTextAppearance(com.android.settingslib.widget.theme.R.style.TextAppearance_SettingsLib_BodyMedium);
        view.setText(label); view.setTextSize(sp); view.setTextColor(onSurface(c)); return view;
    }

    /**
     * Expressive wheel icon: cleanly morphs from circle to soft rounded squircle with radial
     * spring pop-out and unified tonal fill/glyph contrast on hover (zero nested-ring artifacts).
     */
    static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        private final RectF bounds = new RectF();
        private final Drawable artwork;
        private final Drawable monochromeForeground;
        private final Symbol symbol;
        private final boolean inset;
        private final int restBg, activeBg, restGlyph, activeGlyph;
        private final float popOutPx;
        private float baseX, baseY;
        private boolean hasArcPosition;
        private float arcScale = 1f;
        private float radialX, radialY;
        private boolean highlighted;
        private float highlightProgress;
        private ValueAnimator morphAnimator;

        Icon(Context c, WheelCatalog.Item item, boolean themed) {
            super(c);
            restBg = secondaryContainer(c);
            activeBg = primary(c);
            restGlyph = onSecondaryContainer(c);
            activeGlyph = onPrimary(c);
            popOutPx = dp(c, 10);
            Drawable source = item.icon;
            boolean monochrome = themed && source instanceof AdaptiveIconDrawable
                    && ((AdaptiveIconDrawable) source).getMonochrome() != null;
            if (monochrome) {
                Drawable fg = ((AdaptiveIconDrawable) source).getMonochrome();
                if (fg.getConstantState() != null) fg = fg.getConstantState().newDrawable(c.getResources());
                fg = fg.mutate();
                fg.setTint(restGlyph);
                monochromeForeground = fg;
                // Draw monochrome foreground directly over our morphed tonal squircle instead of
                // wrapping in AdaptiveIconDrawable (which fills its backing bitmap with black).
                artwork = fg;
            } else {
                monochromeForeground = null;
                artwork = source.getConstantState() == null ? source
                        : source.getConstantState().newDrawable(c.getResources()).mutate();
            }
            symbol = artwork instanceof Symbol ? (Symbol) artwork : null;
            if (symbol != null) symbol.setColor(restGlyph);
            inset = item.component == null;
            rimPaint.setStyle(Paint.Style.STROKE);
            setContentDescription(item.label); setFocusable(true); setClickable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    int w = view.getWidth(), h = view.getHeight();
                    if (w <= 0 || h <= 0) return;
                    float corner = morphedCorner(Math.min(w, h) / 2f);
                    outline.setRoundRect(0, 0, w, h, corner);
                }
            });
        }

        void setArcPosition(float x, float y) {
            baseX = x;
            baseY = y;
            hasArcPosition = true;
            applyTransform();
        }

        void setArcScale(float scale) {
            arcScale = scale;
            applyTransform();
        }

        void setRadialVector(float ux, float uy) {
            radialX = ux;
            radialY = uy;
            applyTransform();
        }

        private float morphedCorner(float halfSize) {
            // M3 Expressive shape morph: circle (1.0) -> soft rounded squircle (0.56) on selection.
            float clamped = Math.max(0f, Math.min(1f, highlightProgress));
            return halfSize * (1f - 0.44f * clamped);
        }

        private void applyTransform() {
            float scale = arcScale * (1f + 0.16f * highlightProgress);
            setScaleX(scale);
            setScaleY(scale);
            if (hasArcPosition) {
                setX(baseX + radialX * popOutPx * highlightProgress);
                setY(baseY + radialY * popOutPx * highlightProgress);
            }
        }

        private void applyGlyphTint(float clamped) {
            int glyphColor = ColorUtils.blendARGB(restGlyph, activeGlyph, clamped);
            if (symbol != null) symbol.setColor(glyphColor);
            if (monochromeForeground != null) monochromeForeground.setTint(glyphColor);
        }

        void highlight(boolean value) {
            if (highlighted == value) return;
            highlighted = value;
            if (morphAnimator != null) { morphAnimator.cancel(); morphAnimator = null; }
            float target = value ? 1f : 0f;
            if (!ValueAnimator.areAnimatorsEnabled()) {
                highlightProgress = target;
                applyTransform();
                applyGlyphTint(target);
                invalidateOutline();
                invalidate();
                return;
            }
            float start = highlightProgress;
            morphAnimator = ValueAnimator.ofFloat(0f, 1f);
            morphAnimator.setDuration(value ? 210 : 170);
            morphAnimator.setInterpolator(value ? SPRING_SNAPPY : EXIT_CRISP);
            morphAnimator.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                highlightProgress = start + (target - start) * f;
                float clamped = Math.max(0f, Math.min(1f, highlightProgress));
                applyTransform();
                applyGlyphTint(clamped);
                invalidateOutline();
                invalidate();
            });
            morphAnimator.start();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float half = Math.min(w, h) / 2f;
            float clamped = Math.max(0f, Math.min(1f, highlightProgress));
            float corner = morphedCorner(half);
            bounds.set(0, 0, w, h);
            paint.setColor(ColorUtils.blendARGB(restBg, activeBg, clamped));
            c.drawRoundRect(bounds, corner, corner, paint);

            clip.rewind();
            clip.addRoundRect(0, 0, w, h, corner, corner, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            if (monochromeForeground != null) {
                int extraW = Math.round(w * AdaptiveIconDrawable.getExtraInsetFraction());
                int extraH = Math.round(h * AdaptiveIconDrawable.getExtraInsetFraction());
                artwork.setBounds(-extraW, -extraH, Math.round(w) + extraW, Math.round(h) + extraH);
            } else {
                int border = inset ? Math.round(half * 0.44f) : 0;
                artwork.setBounds(border, border, Math.round(w) - border, Math.round(h) - border);
            }
            artwork.draw(c);
            c.restore();

            // Crisp luminous rim: subtle 0.75dp edge at rest, accented 1.5dp highlight when hovered.
            float density = getResources().getDisplayMetrics().density;
            float strokeW = density * (0.75f + 0.75f * clamped);
            float halfStroke = strokeW / 2f;
            rimPaint.setStrokeWidth(strokeW);
            rimPaint.setColor(monochromeForeground == null && symbol == null && clamped > 0.02f
                    ? ColorUtils.blendARGB(ColorUtils.setAlphaComponent(Color.WHITE, 72),
                            activeBg, clamped)
                    : ColorUtils.setAlphaComponent(Color.WHITE, Math.round(56 + 74 * clamped)));
            c.drawRoundRect(halfStroke, halfStroke, w - halfStroke, h - halfStroke,
                    Math.max(0f, corner - halfStroke), Math.max(0f, corner - halfStroke), rimPaint);
        }

        @Override protected void onDetachedFromWindow() {
            if (morphAnimator != null) { morphAnimator.cancel(); morphAnimator = null; }
            animate().cancel();
            super.onDetachedFromWindow();
        }
    }

    static final class Symbol extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int kind;
        Symbol(Context c, int kind) { this.kind = kind; p.setColor(onSecondaryContainer(c)); }
        void setColor(int color) { p.setColor(color); invalidateSelf(); }
        @Override public void draw(Canvas c) {
            c.save(); c.translate(getBounds().left, getBounds().top);
            c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f);
            p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeCap(Paint.Cap.ROUND);
            path.rewind();
            switch (kind) {
                case 9:
                    for (int turn = 0; turn < 4; turn++) {
                        c.save(); c.rotate(turn * 90, 12, 12);
                        path.rewind(); path.moveTo(3, 8); path.lineTo(3, 3); path.lineTo(8, 3); c.drawPath(path, p); c.restore();
                    }
                    c.drawLine(7, 9, 17, 9, p); c.drawLine(12, 9, 12, 17, p); break;
                case 1: path.moveTo(15, 4); path.lineTo(7, 12); path.lineTo(15, 20); c.drawPath(path, p); break;
                case 2:
                    path.moveTo(3, 11); path.lineTo(12, 3); path.lineTo(21, 11);
                    path.lineTo(21, 21); path.lineTo(15, 21); path.lineTo(15, 14);
                    path.lineTo(9, 14); path.lineTo(9, 21); path.lineTo(3, 21); path.close(); c.drawPath(path, p); break;
                case 3: c.drawRoundRect(5, 3, 19, 21, 3, 3, p); c.drawLine(1, 7, 1, 17, p); break;
                case 4:
                    path.moveTo(4, 17); path.quadTo(6, 14, 6, 9); path.cubicTo(6, 1, 18, 1, 18, 9);
                    path.quadTo(18, 14, 20, 17); path.close(); c.drawPath(path, p); c.drawArc(9, 18, 15, 22, 0, 180, false, p); break;
                case 5:
                    for (int y = 6; y <= 18; y += 6) { c.drawLine(3, y, 21, y, p); c.drawCircle(y == 12 ? 16 : 8, y, 2, p); } break;
                case 6:
                    c.drawRoundRect(4, 4, 20, 20, 3, 3, p); c.drawCircle(12, 12, 4, p);
                    c.drawLine(1, 7, 1, 1, p); c.drawLine(1, 1, 7, 1, p);
                    c.drawLine(17, 23, 23, 23, p); c.drawLine(23, 23, 23, 17, p); break;
                case 7:
                    c.drawRoundRect(5, 10, 19, 22, 3, 3, p); c.drawArc(8, 2, 16, 16, 180, 180, false, p); c.drawPoint(12, 16, p); break;
                case 8:
                    path.moveTo(6, 2); path.lineTo(18, 2); path.lineTo(18, 7); path.lineTo(15, 11);
                    path.lineTo(15, 22); path.lineTo(9, 22); path.lineTo(9, 11); path.lineTo(6, 7);
                    path.close(); c.drawPath(path, p); c.drawLine(6, 6, 18, 6, p); c.drawPoint(12, 14, p); break;
                default:
                    p.setStyle(Paint.Style.FILL);
                    for (int x = 4; x <= 20; x += 8) c.drawCircle(x, 12, 2, p);
            }
            c.restore();
        }
        @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { p.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return 48; }
        @Override public int getIntrinsicHeight() { return 48; }
    }
}
