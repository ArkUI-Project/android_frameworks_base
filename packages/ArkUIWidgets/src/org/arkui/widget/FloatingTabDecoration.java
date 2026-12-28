/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

/** Elevated capsule + spring-animated selected pill for custom bottom navigation views. */
public final class FloatingTabDecoration {
    private static final long SPRING_DURATION_MS = 440L;
    private static final float SPRING_OMEGA = 20f;
    private static final float CAPSULE_SIDE_MARGIN_DP = 24f;
    private static final float CAPSULE_BOTTOM_MARGIN_DP = 8f;
    private static final float PILL_VERTICAL_GAP_DP = 8f;

    private static final TimeInterpolator SPRING = input -> {
        double x = input * (SPRING_DURATION_MS / 1000.0) * SPRING_OMEGA;
        return (float) (1.0 - (1.0 + x) * Math.exp(-x));
    };

    private final ViewGroup mHost;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect mItemRect = new Rect();
    private final RectF mCapsule = new RectF();
    private final RectF mLastCapsule = new RectF();
    private final RectF mTarget = new RectF();
    private final RectF mIndicator = new RectF();
    private final int mSurface;
    private final int mSelection;
    private final int mSelectedContent;
    private final int mContent;
    private ValueAnimator mAnimation;

    public FloatingTabDecoration(ViewGroup host) {
        mHost = host;
        Context context = host.getContext();
        int surfaceAttr = themeAttribute(context, "colorSurfaceContainerHighest");
        if (surfaceAttr == 0) {
            surfaceAttr = themeAttribute(context, "colorSurfaceContainerHigh");
        }
        TypedArray t = context.obtainStyledAttributes(new int[] {
                surfaceAttr,
                themeAttribute(context, "colorPrimary"),
                themeAttribute(context, "colorOnPrimary"),
                themeAttribute(context, "colorOnSurfaceVariant"),
                android.R.attr.colorBackground,
                android.R.attr.textColorPrimary,
                android.R.attr.colorAccent,
                android.R.attr.textColorSecondary
        });
        try {
            int background = t.getColor(4, Color.WHITE);
            int foreground = t.getColor(5, Color.BLACK);
            int accent = t.getColor(6, foreground);
            int secondary = t.getColor(7, foreground);
            mSurface = t.getColor(0, blend(background, foreground, 0.09f));
            // Dialer's colorPrimary is a neutral surface tone; the floating tab pill
            // must use the theme accent color instead.
            mSelection = accent;
            mSelectedContent = t.getColor(2, contrastFor(mSelection));
            mContent = t.getColor(3, secondary);
        } finally {
            t.recycle();
        }
        host.setBackground(null);
        host.setElevation(dp(6));
        host.setClipToOutline(false);
        host.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                updateCapsule();
                if (mCapsule.width() > 0f && mCapsule.height() > 0f) {
                    outline.setRoundRect(Math.round(mCapsule.left), Math.round(mCapsule.top),
                            Math.round(mCapsule.right), Math.round(mCapsule.bottom),
                            mCapsule.height() / 2f);
                } else {
                    outline.setEmpty();
                }
            }
        });
    }

    private static int themeAttribute(Context context, String name) {
        return context.getResources().getIdentifier(name, "attr", context.getPackageName());
    }

    private static int blend(int from, int to, float ratio) {
        float inv = 1f - ratio;
        return Color.argb(
                Math.round(Color.alpha(from) * inv + Color.alpha(to) * ratio),
                Math.round(Color.red(from) * inv + Color.red(to) * ratio),
                Math.round(Color.green(from) * inv + Color.green(to) * ratio),
                Math.round(Color.blue(from) * inv + Color.blue(to) * ratio));
    }

    private static int contrastFor(int color) {
        double luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color)
                + 0.114 * Color.blue(color)) / 255.0;
        return luminance > 0.5 ? blend(color, Color.BLACK, 0.78f) : Color.WHITE;
    }

    public int dp(float value) {
        return Math.round(value * mHost.getResources().getDisplayMetrics().density);
    }

    public int selectedContentColor() {
        return mSelectedContent;
    }

    public int contentColor() {
        return mContent;
    }

    public int contentWidth(int availableWidth) {
        return Math.min(dp(480),
                Math.max(0, availableWidth - dp(CAPSULE_SIDE_MARGIN_DP * 2f)));
    }

    private void updateCapsule() {
        int padLeft = mHost.getPaddingLeft();
        int padRight = mHost.getPaddingRight();
        int available = mHost.getWidth() - padLeft - padRight;
        int width = contentWidth(available);
        float left = padLeft + (available - width) / 2f;
        float right = left + width;
        float top = mHost.getPaddingTop();
        float bottom = mHost.getHeight() - mHost.getPaddingBottom()
                - dp(CAPSULE_BOTTOM_MARGIN_DP);
        if (bottom < top) bottom = top;
        mCapsule.set(left, top, right, bottom);
        if (!same(mLastCapsule, mCapsule)) {
            mLastCapsule.set(mCapsule);
            if (mHost.isAttachedToWindow()) mHost.invalidateOutline();
        }
    }

    public boolean hit(float x, float y) {
        updateCapsule();
        if (mCapsule.isEmpty()) return false;
        float r = Math.min(mCapsule.width(), mCapsule.height()) / 2f;
        float cx = Math.max(mCapsule.left + r, Math.min(x, mCapsule.right - r));
        float cy = Math.max(mCapsule.top + r, Math.min(y, mCapsule.bottom - r));
        float dx = x - cx;
        float dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    public void draw(Canvas canvas, View selected) {
        updateCapsule();
        if (mCapsule.isEmpty()) return;
        float radius = mCapsule.height() / 2f;
        mPaint.setStyle(Paint.Style.FILL);
        mPaint.setColor(mSurface);
        canvas.drawRoundRect(mCapsule, radius, radius, mPaint);

        if (selected == null || selected.getVisibility() != View.VISIBLE
                || selected.getWidth() == 0) {
            stop();
            mTarget.setEmpty();
            mIndicator.setEmpty();
            return;
        }
        mItemRect.set(0, 0, selected.getWidth(), selected.getHeight());
        mHost.offsetDescendantRectToMyCoords(selected, mItemRect);
        float vInset = dp(PILL_VERTICAL_GAP_DP);
        float left = Math.max(mCapsule.left, mItemRect.left);
        float right = Math.min(mCapsule.right, mItemRect.right);
        float top = Math.max(mCapsule.top + vInset, mItemRect.top + vInset);
        float bottom = Math.min(mCapsule.bottom - vInset, mItemRect.bottom - vInset);
        if (right <= left || bottom <= top) {
            stop();
            mTarget.setEmpty();
            mIndicator.setEmpty();
            return;
        }
        RectF next = new RectF(left, top, right, bottom);
        if (!same(mTarget, next)) {
            mTarget.set(next);
            animateTo();
        }
        if (mIndicator.isEmpty()) {
            mIndicator.set(mTarget);
        }
        if (!mIndicator.isEmpty()) {
            mPaint.setStyle(Paint.Style.FILL);
            mPaint.setColor(mSelection);
            float pillRadius = mIndicator.height() / 2f;
            canvas.drawRoundRect(mIndicator, pillRadius, pillRadius, mPaint);
        }
    }

    private static boolean same(RectF a, RectF b) {
        return a.left == b.left && a.top == b.top
                && a.right == b.right && a.bottom == b.bottom;
    }

    private void animateTo() {
        stop();
        if (mIndicator.isEmpty() || !ValueAnimator.areAnimatorsEnabled()) {
            mIndicator.set(mTarget);
            return;
        }
        final RectF start = new RectF(mIndicator);
        final RectF end = new RectF(mTarget);
        ValueAnimator animation = ValueAnimator.ofFloat(0f, 1f);
        animation.setDuration(SPRING_DURATION_MS);
        animation.setInterpolator(SPRING);
        animation.addUpdateListener(a -> {
            float f = a.getAnimatedFraction();
            mIndicator.set(
                    start.left + (end.left - start.left) * f,
                    start.top + (end.top - start.top) * f,
                    start.right + (end.right - start.right) * f,
                    start.bottom + (end.bottom - start.bottom) * f);
            mHost.invalidate();
        });
        mAnimation = animation;
        animation.start();
    }

    public void stop() {
        if (mAnimation != null) {
            mAnimation.cancel();
            mAnimation = null;
        }
    }
}