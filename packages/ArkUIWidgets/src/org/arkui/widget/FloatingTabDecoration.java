/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.arkui.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/** Capsule container + selected pill decoration for custom bottom navigation views. */
public final class FloatingTabDecoration {
    private final ViewGroup mHost;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect mItemRect = new Rect();
    private final RectF mCapsule = new RectF();
    private final RectF mTarget = new RectF();
    private final RectF mIndicator = new RectF();
    private final int mSurface;
    private final int mSelection;
    private final int mOutline;
    private final int mSelectedContent;
    private final int mContent;
    private ValueAnimator mAnimation;

    public FloatingTabDecoration(ViewGroup host) {
        mHost = host;
        Context context = host.getContext();
        TypedArray t = context.obtainStyledAttributes(new int[] {
                themeAttribute(context, "colorSurfaceContainerHigh"),
                themeAttribute(context, "colorSecondaryContainer"),
                themeAttribute(context, "colorOutlineVariant"),
                themeAttribute(context, "colorOnSecondaryContainer"),
                themeAttribute(context, "colorOnSurfaceVariant"),
                android.R.attr.colorBackground,
                android.R.attr.colorAccent,
                android.R.attr.textColorPrimary,
                android.R.attr.textColorSecondary
        });
        try {
            int background = t.getColor(5, Color.WHITE);
            int primary = t.getColor(7, Color.BLACK);
            int accent = t.getColor(6, primary);
            mSurface = t.getColor(0, blend(background, primary, 0.09f));
            mSelection = t.getColor(1, blend(mSurface, accent, 0.25f));
            mOutline = t.getColor(2, blend(mSurface, primary, 0.20f));
            mSelectedContent = t.getColor(3, primary);
            mContent = t.getColor(4, t.getColor(8, primary));
        } finally {
            t.recycle();
        }
        host.setBackground(null);
        host.setElevation(dp(4));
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
        return Math.min(dp(480), Math.max(0, availableWidth - dp(32)));
    }

    private void updateCapsule() {
        int padLeft = mHost.getPaddingLeft();
        int padRight = mHost.getPaddingRight();
        int available = mHost.getWidth() - padLeft - padRight;
        int width = contentWidth(available);
        float left = padLeft + (available - width) / 2f;
        float right = left + width;
        float top = mHost.getPaddingTop();
        float bottom = mHost.getHeight() - mHost.getPaddingBottom() - dp(8);
        if (bottom <= top) bottom = mHost.getHeight();
        mCapsule.set(left, top, right, bottom);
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
        mPaint.setStyle(Paint.Style.STROKE);
        mPaint.setStrokeWidth(dp(1));
        mPaint.setColor(mOutline);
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
        float inset = dp(4);
        float left = Math.max(mCapsule.left + inset, mItemRect.left + inset);
        float right = Math.min(mCapsule.right - inset, mItemRect.right - inset);
        float top = Math.max(mCapsule.top + inset, mItemRect.top + inset);
        float bottom = Math.min(mCapsule.bottom - inset, mItemRect.bottom - inset);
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
        animation.setDuration(180);
        animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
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