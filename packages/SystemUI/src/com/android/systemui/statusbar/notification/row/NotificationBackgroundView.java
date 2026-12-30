/*
 * Copyright (C) 2014 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License
 */

package com.android.systemui.statusbar.notification.row;

import static com.android.systemui.Flags.notificationRowTransparency;
import static com.android.systemui.util.ColorUtilKt.hexColorString;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewRootImpl;
import android.view.ViewTreeObserver;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.util.ContrastColorUtil;
import com.android.systemui.Dumpable;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.notification.shared.NotificationAddXOnHoverToDismiss;
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout;
import com.android.systemui.util.DrawableDumpKt;

import java.io.PrintWriter;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * A view that can be used for both the dimmed and normal background of an notification.
 */
public class NotificationBackgroundView extends View implements Dumpable,
        ExpandableNotificationRow.DismissButtonTargetVisibilityListener {

    private final boolean mDontModifyCorners;
    private Drawable mBackground;
    private int mClipTopAmount;
    private int mTopOverlap;
    private int mBottomOverlap;
    private int mClipBottomAmount;
    private int mTintColor;
    @Nullable private Integer mRippleColor;
    private final float[] mCornerRadii = new float[8];
    private final float[] mFocusOverlayCornerRadii = new float[8];
    private float mFocusOverlayStroke = 0;
    private boolean mBottomIsRounded;
    private boolean mBottomAmountClips = true;
    private int mActualHeight = -1;
    private int mActualWidth = -1;
    private boolean mExpandAnimationRunning;
    private int mExpandAnimationWidth = -1;
    private int mExpandAnimationHeight = -1;
    private int mDrawableAlpha = 255;
    private final ColorStateList mLightColoredStatefulColors;
    private final ColorStateList mDarkColoredStatefulColors;
    private int mNormalColor;
    private final int convexR = 9;
    private final int concaveR = 22;

    private static final float GLASS_BLUR_RADIUS_DP = 28f;
    private static final float GLASS_RIM_STROKE_DP = 0.75f;
    private static final int GLASS_RIM_COLOR_LIGHT = 0x80FFFFFF;
    private static final int GLASS_RIM_COLOR_DARK = 0x24FFFFFF;

    // True only if the dismiss button is visible.
    private boolean mDrawDismissButtonCutout = false;

    @Nullable private BackgroundBlurDrawable mBlurDrawable;
    private final int mGlassBlurRadiusPx;
    private final Paint mGlassRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mGlassRimPath = new Path();
    private final Rect mReusableBounds = new Rect();
    private int mGlassRimColor;
    private boolean mBlurSupported = true;
    private boolean mCrossWindowBlurEnabled;
    private boolean mAggregatedVisible;
    private boolean mPreDrawRegistered;
    private boolean mBlurClippedOut;
    private int mLastBlurAlpha = -1;
    private final int[] mStackClip = new int[2];
    private final int[] mStackLocation = new int[2];
    private final Consumer<Boolean> mCrossWindowBlurListener = enabled -> {
        mCrossWindowBlurEnabled = Boolean.TRUE.equals(enabled);
        if (!mCrossWindowBlurEnabled) {
            hideBlurDrawable();
        }
        updatePreDrawRegistration();
        invalidate();
    };
    private final ViewTreeObserver.OnPreDrawListener mPreDrawListener = () -> {
        syncBlurAlphaFromHierarchy();
        return true;
    };

    public NotificationBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDontModifyCorners = getResources().getBoolean(R.bool.config_clipNotificationsToOutline);
        mLightColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_light);
        mDarkColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_dark);
        if (notificationRowTransparency()) {
            mNormalColor = ActivatableNotificationView.resolveGlassNormalColor(getContext());
        } else  {
            mNormalColor = mContext.getColor(
                    com.android.internal.R.color.materialColorSurfaceContainerHigh);
        }
        mFocusOverlayStroke = getResources().getDimension(R.dimen.notification_focus_stroke_width);
        final float density = getResources().getDisplayMetrics().density;
        mGlassBlurRadiusPx = Math.max(1, Math.round(GLASS_BLUR_RADIUS_DP * density));
        mGlassRimPaint.setStyle(Paint.Style.STROKE);
        mGlassRimPaint.setStrokeWidth(Math.max(1f, GLASS_RIM_STROKE_DP * density));
        updateGlassRimColor();
    }

    private void updateGlassRimColor() {
        final boolean isNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        mGlassRimColor = isNight ? GLASS_RIM_COLOR_DARK : GLASS_RIM_COLOR_LIGHT;
    }

    public void setBlurSupported(boolean supported) {
        if (mBlurSupported == supported) {
            return;
        }
        mBlurSupported = supported;
        if (!mBlurSupported) {
            hideBlurDrawable();
        }
        updatePreDrawRegistration();
        invalidate();
    }

    public void updateBlurAlpha() {
        syncBlurAlphaFromHierarchy();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (notificationRowTransparency()) {
            mNormalColor = ActivatableNotificationView.resolveGlassNormalColor(getContext());
        }
        updateGlassRimColor();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAggregatedVisible = isShown();
        final WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm != null) {
            mCrossWindowBlurEnabled = wm.isCrossWindowBlurEnabled();
            wm.addCrossWindowBlurEnabledListener(mCrossWindowBlurListener);
        } else {
            mCrossWindowBlurEnabled = false;
        }
        final ViewRootImpl viewRoot = getViewRootImpl();
        if (viewRoot != null && notificationRowTransparency()) {
            mBlurDrawable = viewRoot.createBackgroundBlurDrawable();
            if (mBlurDrawable != null) {
                mBlurDrawable.setBlurRadius(mGlassBlurRadiusPx);
                mBlurDrawable.setColor(Color.TRANSPARENT);
                mBlurDrawable.setAlpha(0);
                mBlurDrawable.setVisible(false, false);
                mLastBlurAlpha = 0;
            }
        }
        updatePreDrawRegistration();
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        removePreDrawListener();
        final WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm != null) {
            wm.removeCrossWindowBlurEnabledListener(mCrossWindowBlurListener);
        }
        if (mBlurDrawable != null) {
            mBlurDrawable.setVisible(false, false);
            mBlurDrawable.setAlpha(0);
            mBlurDrawable = null;
        }
        mLastBlurAlpha = -1;
        mAggregatedVisible = false;
        super.onDetachedFromWindow();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        mAggregatedVisible = isVisible;
        if (!isVisible) {
            hideBlurDrawable();
            removePreDrawListener();
        } else {
            updatePreDrawRegistration();
            invalidate();
        }
    }

    private boolean isGlassBlurActive() {
        if (mBlurDrawable == null || !mAggregatedVisible || !mBlurSupported
                || !mCrossWindowBlurEnabled || mExpandAnimationRunning || mDrawableAlpha <= 0
                || !notificationRowTransparency()) {
            return false;
        }
        final int tintAlpha = Color.alpha(mTintColor);
        return tintAlpha > 0 && tintAlpha < 255;
    }

    private void hideBlurDrawable() {
        if (mBlurDrawable != null) {
            if (mLastBlurAlpha != 0) {
                mBlurDrawable.setAlpha(0);
                mLastBlurAlpha = 0;
            }
            if (mBlurDrawable.isVisible()) {
                mBlurDrawable.setVisible(false, false);
            }
        }
    }

    private float computeEffectiveAlpha() {
        float alpha = (mDrawableAlpha / 255f) * getAlpha();
        if (alpha <= 0.005f) {
            return 0f;
        }
        ViewParent parent = getParent();
        while (parent instanceof View view) {
            if (view.getVisibility() != VISIBLE) {
                return 0f;
            }
            alpha *= view.getAlpha();
            if (alpha <= 0.005f) {
                return 0f;
            }
            parent = view.getParent();
        }
        return alpha;
    }

    private void syncBlurAlphaFromHierarchy() {
        if (!isGlassBlurActive() || mBlurClippedOut) {
            hideBlurDrawable();
            return;
        }
        final int alphaInt = Math.round(computeEffectiveAlpha() * 255f);
        if (alphaInt <= 1) {
            hideBlurDrawable();
            return;
        }
        if (!mBlurDrawable.isVisible()) {
            invalidate();
            return;
        }
        if (mLastBlurAlpha != alphaInt) {
            mBlurDrawable.setAlpha(alphaInt);
            mLastBlurAlpha = alphaInt;
        }
        syncBlurClip();
    }

    /** Cuts the glass where the list cuts this card, for example below the clock of the shade. */
    private void syncBlurClip() {
        ViewParent parent = getParent();
        while (parent != null && !(parent instanceof NotificationStackScrollLayout)) {
            parent = parent.getParent();
        }
        final boolean changed;
        if (parent instanceof NotificationStackScrollLayout stack
                && stack.getVerticalContentClip(mStackClip)) {
            stack.getLocationInSurface(mStackLocation);
            changed = mBlurDrawable.setVerticalClip(mStackLocation[1] + mStackClip[0],
                    mStackLocation[1] + mStackClip[1]);
        } else {
            changed = mBlurDrawable.setVerticalClip(Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        if (changed) {
            // The regions of this frame may have been collected already.
            postInvalidateOnAnimation();
        }
    }

    private void updatePreDrawRegistration() {
        if (isAttachedToWindow() && mAggregatedVisible && mBlurDrawable != null
                && mBlurSupported && mCrossWindowBlurEnabled && notificationRowTransparency()) {
            if (!mPreDrawRegistered) {
                final ViewTreeObserver vto = getViewTreeObserver();
                if (vto.isAlive()) {
                    vto.addOnPreDrawListener(mPreDrawListener);
                    mPreDrawRegistered = true;
                }
            }
        } else {
            removePreDrawListener();
        }
    }

    private void removePreDrawListener() {
        if (mPreDrawRegistered) {
            final ViewTreeObserver vto = getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnPreDrawListener(mPreDrawListener);
            }
            mPreDrawRegistered = false;
        }
    }

    @Override
    public void onTargetVisibilityChanged(boolean targetVisible) {
        if (NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode()) {
            return;
        }

        if (mDrawDismissButtonCutout != targetVisible) {
            mDrawDismissButtonCutout = targetVisible;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float clipTop = Math.max(mClipTopAmount, mTopOverlap);
        int clipBottomAmount = Math.max(mClipBottomAmount, mBottomOverlap);
        if (clipTop + clipBottomAmount < getActualHeight() || mExpandAnimationRunning) {
            if (!mExpandAnimationRunning && mBackground != null
                    && getParent() instanceof ExpandableNotificationRow row
                    && row.drawsSeparateCard() && !row.hasCustomOutline()) {
                // A fully clipped row can cache zero pixel radii even with full roundness.
                // Resolve against the visible card before the fill, blur and rim use the cache.
                float height = getActualHeight() - clipTop - clipBottomAmount;
                float radius = Math.min(row.getMaxRadius(), height * 0.5f);
                setRadius(radius, radius);
            }
            canvas.save();
            if (!mExpandAnimationRunning) {
                canvas.clipRect(0, clipTop, getWidth(),
                        getActualHeight() - clipBottomAmount);
            }

            if (!NotificationAddXOnHoverToDismiss.isEnabled()) {
                computeBoundsInto(mReusableBounds);
                drawGlassBlur(canvas, mReusableBounds, clipTop, clipBottomAmount);
                draw(canvas, mBackground);
                drawGlassRim(canvas, mReusableBounds);
                canvas.restore();
                return;
            }

            Rect backgroundBounds = null;
            if (mBackground != null || mDrawDismissButtonCutout) {
                backgroundBounds = calculateBackgroundBounds();
            }

            if (mDrawDismissButtonCutout) {
                canvas.clipPath(calculateDismissButtonCutoutPath(backgroundBounds));
            }

            if (backgroundBounds != null) {
                drawGlassBlur(canvas, backgroundBounds, clipTop, clipBottomAmount);
            }

            if (mBackground != null) {
                mBackground.setBounds(backgroundBounds);
                mBackground.draw(canvas);
            }

            if (backgroundBounds != null) {
                drawGlassRim(canvas, backgroundBounds);
            }

            canvas.restore();
        } else {
            mBlurClippedOut = true;
            hideBlurDrawable();
        }
    }

    private void computeBoundsInto(Rect outBounds) {
        int top = 0;
        int bottom = getActualHeight();
        if (mBottomIsRounded
                && mBottomAmountClips
                && !mExpandAnimationRunning) {
            bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
        }

        final boolean alignedToRight = isAlignedToRight();
        final int width = getWidth();
        final int actualWidth = getActualWidth();

        int left = alignedToRight ? width - actualWidth : 0;
        int right = alignedToRight ? width : actualWidth;

        if (mExpandAnimationRunning) {
            // Horizontally center this background view inside of the container
            left = (int) ((width - actualWidth) / 2.0f);
            right = (int) (left + actualWidth);
        }
        outBounds.set(left, top, right, bottom);
    }

    private void drawGlassBlur(Canvas canvas, Rect bgBounds, float clipTop, int clipBottomAmount) {
        if (!isGlassBlurActive()) {
            hideBlurDrawable();
            return;
        }

        final int visibleTop = Math.max(bgBounds.top, (int) Math.ceil(clipTop));
        final int visibleBottom = Math.min(bgBounds.bottom, getActualHeight() - clipBottomAmount);
        final int visibleWidth = bgBounds.right - bgBounds.left;
        final int visibleHeight = visibleBottom - visibleTop;
        if (visibleWidth <= 0 || visibleHeight <= 0) {
            mBlurClippedOut = true;
            hideBlurDrawable();
            return;
        }
        mBlurClippedOut = false;

        final int alphaInt = Math.round(computeEffectiveAlpha() * 255f);
        if (alphaInt <= 1) {
            hideBlurDrawable();
            return;
        }

        final int topClipDelta = visibleTop - bgBounds.top;
        final int bottomClipDelta = bgBounds.bottom - visibleBottom;
        final float maxR = Math.min(visibleWidth, visibleHeight) * 0.5f;
        final float topR = Math.min(
                topClipDelta > 0 ? Math.max(0f, mCornerRadii[0] - topClipDelta) : mCornerRadii[0],
                maxR);
        final float bottomR = Math.min(
                bottomClipDelta > 0
                        ? Math.max(0f, mCornerRadii[4] - bottomClipDelta) : mCornerRadii[4],
                maxR);

        mBlurDrawable.setBounds(bgBounds.left, visibleTop, bgBounds.right, visibleBottom);
        mBlurDrawable.setCornerRadius(topR, topR, bottomR, bottomR);
        if (mLastBlurAlpha != alphaInt) {
            mBlurDrawable.setAlpha(alphaInt);
            mLastBlurAlpha = alphaInt;
        }
        syncBlurClip();
        if (!mBlurDrawable.isVisible()) {
            mBlurDrawable.setVisible(true, false);
        }
        mBlurDrawable.draw(canvas);
    }

    private void drawGlassRim(Canvas canvas, Rect bgBounds) {
        if (!isGlassBlurActive() || bgBounds.width() <= 0 || bgBounds.height() <= 0) {
            return;
        }
        final int baseRimAlpha = Color.alpha(mGlassRimColor);
        final int scaledAlpha = (baseRimAlpha * mDrawableAlpha) / 255;
        if (scaledAlpha <= 0) {
            return;
        }
        final float inset = mGlassRimPaint.getStrokeWidth() * 0.5f;
        if (bgBounds.width() <= inset * 2f || bgBounds.height() <= inset * 2f) {
            return;
        }
        mGlassRimPaint.setColor((mGlassRimColor & 0x00FFFFFF) | (scaledAlpha << 24));
        mGlassRimPath.reset();
        mGlassRimPath.addRoundRect(
                bgBounds.left + inset,
                bgBounds.top + inset,
                bgBounds.right - inset,
                bgBounds.bottom - inset,
                mCornerRadii,
                Path.Direction.CW);
        canvas.drawPath(mGlassRimPath, mGlassRimPaint);
    }

    private Path calculateDismissButtonCutoutPath(Rect backgroundBounds) {
        // TODO(b/365585705): Adapt to RTL after the UX design is finalized.

        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        Path path = new Path();

        final int left = backgroundBounds.left;
        final int right = backgroundBounds.right;
        final int top = backgroundBounds.top;
        final int bottom = backgroundBounds.bottom;

        // Generate the path clockwise from the left-top corner.
        path.moveTo(left, top);
        path.lineTo(right - 2 * convexR - concaveR, top);
        path.quadTo(right - convexR - concaveR, top, right - convexR - concaveR,
                top + convexR);
        path.quadTo(right - convexR - concaveR, top + convexR + concaveR, right - convexR,
                top + convexR + concaveR);
        path.quadTo(right, top + convexR + concaveR, right, top + 2 * convexR + concaveR);
        path.lineTo(right, bottom);
        path.lineTo(left, bottom);
        path.lineTo(left, top);

        return path;
    }

    private Rect calculateBackgroundBounds() {
        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        int top = 0;
        int bottom = getActualHeight();
        if (mBottomIsRounded
                && mBottomAmountClips
                && !mExpandAnimationRunning) {
            bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
        }
        final boolean alignedToRight = isAlignedToRight();
        final int width = getWidth();
        final int actualWidth = getActualWidth();

        int left = alignedToRight ? width - actualWidth : 0;
        int right = alignedToRight ? width : actualWidth;

        if (mExpandAnimationRunning) {
            // Horizontally center this background view inside of the container
            left = (int) ((width - actualWidth) / 2.0f);
            right = (int) (left + actualWidth);
        }

        return new Rect(left, top, right, bottom);
    }

    /**
     * @return Whether the background view should be right-aligned. This only matters if the
     * actualWidth is different than the full (measured) width. In other words, this is used to
     * define the short-shelf alignment.
     */
    protected boolean isAlignedToRight() {
        return isLayoutRtl();
    }

    private void draw(Canvas canvas, Drawable drawable) {
        NotificationAddXOnHoverToDismiss.assertInLegacyMode();

        if (drawable != null) {
            int top = 0;
            int bottom = getActualHeight();
            if (mBottomIsRounded
                    && mBottomAmountClips
                    && !mExpandAnimationRunning) {
                bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
            }

            final boolean alignedToRight = isAlignedToRight();
            final int width = getWidth();
            final int actualWidth = getActualWidth();

            int left = alignedToRight ? width - actualWidth : 0;
            int right = alignedToRight ? width : actualWidth;

            if (mExpandAnimationRunning) {
                // Horizontally center this background view inside of the container
                left = (int) ((width - actualWidth) / 2.0f);
                right = (int) (left + actualWidth);
            }
            drawable.setBounds(left, top, right, bottom);
            drawable.draw(canvas);
        }
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return super.verifyDrawable(who) || who == mBackground;
    }

    @Override
    protected void drawableStateChanged() {
        setState(getDrawableState());
    }

    @Override
    public void drawableHotspotChanged(float x, float y) {
        if (mBackground != null) {
            mBackground.setHotspot(x, y);
        }
    }

    /**
     * Stateful colors are colors that will overlay on the notification original color when one of
     * hover states, pressed states or other similar states is activated.
     */
    private void setStatefulColors() {
        // How much of the glass shows through doesn't make it a different colour.
        if (((mTintColor ^ mNormalColor) & 0x00FFFFFF) != 0) {
            ColorStateList newColor = ContrastColorUtil.isColorDark(mTintColor)
                    ? mDarkColoredStatefulColors : mLightColoredStatefulColors;
            ((GradientDrawable) getStatefulBackgroundLayer().mutate()).setColor(newColor);
        }
    }

    /**
     * Sets a background drawable. As we need to change our bounds independently of layout, we need
     * the notion of a background independently of the regular View background..
     */
    public void setCustomBackground(Drawable background) {
        if (mBackground != null) {
            mBackground.setCallback(null);
            unscheduleDrawable(mBackground);
        }
        mBackground = background;
        mRippleColor = null;
        mBackground.mutate();
        if (mBackground != null) {
            mBackground.setCallback(this);
            setTint(mTintColor);
        }
        if (mBackground instanceof RippleDrawable) {
            ((RippleDrawable) mBackground).setForceSoftware(true);
        }
        updateBackgroundRadii();
        invalidate();
    }

    public void setCustomBackground(int drawableResId) {
        final Drawable d = mContext.getDrawable(drawableResId);
        setCustomBackground(d);
    }

    public Drawable getBaseBackgroundLayer() {
        return ((LayerDrawable) mBackground).getDrawable(0);
    }

    private Drawable getStatefulBackgroundLayer() {
        return ((LayerDrawable) mBackground).getDrawable(1);
    }

    public void setTint(int tintColor) {
        Drawable baseLayer = getBaseBackgroundLayer();
        if (notificationRowTransparency()) {
            ((GradientDrawable) baseLayer.mutate()).setColor(tintColor);

        } else {
            baseLayer.mutate().setTintMode(PorterDuff.Mode.SRC_ATOP);
            baseLayer.setTint(tintColor);
        }
        mTintColor = tintColor;
        setStatefulColors();
        if (!isGlassBlurActive()) {
            hideBlurDrawable();
        }
        invalidate();
    }

    public void setActualHeight(int actualHeight) {
        if (mExpandAnimationRunning) {
            return;
        }
        mActualHeight = actualHeight;
        mBlurClippedOut = false;
        invalidate();
    }

    private int getActualHeight() {
        if (mExpandAnimationRunning && mExpandAnimationHeight > -1) {
            return mExpandAnimationHeight;
        } else if (mActualHeight > -1) {
            return mActualHeight;
        }
        return getHeight();
    }

    public void setActualWidth(int actualWidth) {
        mActualWidth = actualWidth;
    }

    private int getActualWidth() {
        if (mExpandAnimationRunning && mExpandAnimationWidth > -1) {
            return mExpandAnimationWidth;
        } else if (mActualWidth > -1) {
            return mActualWidth;
        }
        return getWidth();
    }

    public void setClipTopAmount(int clipTopAmount) {
        mClipTopAmount = clipTopAmount;
        mBlurClippedOut = false;
        invalidate();
    }

    /**
     * Sets the overlap on the top of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipTopAmount, however it is a separate way to clip which is usually
     * then combined with the clipTopAmount to take the maximum.
     */
    public void setTopOverlap(int topOverlap) {
        mTopOverlap = topOverlap;
        mBlurClippedOut = false;
        invalidate();
    }

    /**
     * Sets the overlap on the bottom of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipBottomAmount, however it is a separate way to clip which is usually
     * then combined with the clipBottomAmount to take the maximum.
     */
    public void setBottomOverlap(int bottomOverlap) {
        mBottomOverlap = bottomOverlap;
        mBlurClippedOut = false;
        invalidate();
    }

    public void setClipBottomAmount(int clipBottomAmount) {
        mClipBottomAmount = clipBottomAmount;
        mBlurClippedOut = false;
        invalidate();
    }

    @Override
    public boolean hasOverlappingRendering() {

        // Prevents this view from creating a layer when alpha is animating.
        return false;
    }

    public void setState(int[] drawableState) {
        if (mBackground != null && mBackground.isStateful()) {
            mBackground.setState(drawableState);
        }
    }

    public void setRippleColor(int color) {
        if (mBackground instanceof RippleDrawable) {
            RippleDrawable ripple = (RippleDrawable) mBackground;
            ripple.setColor(ColorStateList.valueOf(color));
            mRippleColor = color;
        } else {
            mRippleColor = null;
        }
    }

    public void setDrawableAlpha(int drawableAlpha) {
        mDrawableAlpha = drawableAlpha;
        if (mExpandAnimationRunning) {
            return;
        }
        mBackground.setAlpha(drawableAlpha);
        updateBlurAlpha();
    }

    /**
     * Sets the current top and bottom radius for this background.
     */
    public void setRadius(float topRoundness, float bottomRoundness) {
        if (topRoundness == mCornerRadii[0] && bottomRoundness == mCornerRadii[4]) {
            return;
        }
        mBottomIsRounded = bottomRoundness != 0.0f;
        mCornerRadii[0] = topRoundness;
        mCornerRadii[1] = topRoundness;
        mCornerRadii[2] = topRoundness;
        mCornerRadii[3] = topRoundness;
        mCornerRadii[4] = bottomRoundness;
        mCornerRadii[5] = bottomRoundness;
        mCornerRadii[6] = bottomRoundness;
        mCornerRadii[7] = bottomRoundness;
        updateBackgroundRadii();
    }

    public void setBottomAmountClips(boolean clips) {
        if (clips != mBottomAmountClips) {
            mBottomAmountClips = clips;
            invalidate();
        }
    }

    private void updateBackgroundRadii() {
        if (mDontModifyCorners) {
            return;
        }
        if (mBackground instanceof LayerDrawable layerDrawable) {
            int numberOfLayers = layerDrawable.getNumberOfLayers();
            for (int i = 0; i < numberOfLayers; i++) {
                GradientDrawable gradientDrawable = (GradientDrawable) layerDrawable.getDrawable(i);
                gradientDrawable.setCornerRadii(mCornerRadii);
            }
            updateFocusOverlayRadii(layerDrawable);
        }
    }

    private void updateFocusOverlayRadii(LayerDrawable background) {
        GradientDrawable overlay =
                (GradientDrawable) background.findDrawableByLayerId(
                        R.id.notification_focus_overlay);
        for (int i = 0; i < mCornerRadii.length; i++) {
            // in theory subtracting mFocusOverlayStroke/2 should be enough but notification
            // background is still peeking a bit from below - probably due to antialiasing or
            // overlay uneven scaling. So let's subtract full mFocusOverlayStroke to make sure the
            // radius is a bit smaller and covers background corners fully
            mFocusOverlayCornerRadii[i] = Math.max(0, mCornerRadii[i] - mFocusOverlayStroke);
        }
        overlay.setCornerRadii(mFocusOverlayCornerRadii);
    }

    /** Set the current expand animation size. */
    public void setExpandAnimationSize(int width, int height) {
        mExpandAnimationHeight = height;
        mExpandAnimationWidth = width;
        invalidate();
    }

    public void setExpandAnimationRunning(boolean running) {
        mExpandAnimationRunning = running;
        if (mBackground instanceof LayerDrawable) {
            GradientDrawable gradientDrawable =
                    (GradientDrawable) ((LayerDrawable) mBackground).getDrawable(0);
            // Speed optimization: disable AA if transfer mode is not SRC_OVER. AA is not easy to
            // spot during animation anyways.
            gradientDrawable.setAntiAlias(!running);
        }
        if (mExpandAnimationRunning) {
            hideBlurDrawable();
        } else {
            setDrawableAlpha(mDrawableAlpha);
        }
        invalidate();
    }

    @Override
    public void dump(PrintWriter pw, @NonNull String[] args) {
        pw.println("mDontModifyCorners: " + mDontModifyCorners);
        pw.println("mClipTopAmount: " + mClipTopAmount);
        pw.println("mClipBottomAmount: " + mClipBottomAmount);
        pw.println("mTopOverlap: " + mTopOverlap);
        pw.println("mBottomOverlap: " + mBottomOverlap);
        pw.println("mCornerRadii: " + Arrays.toString(mCornerRadii));
        pw.println("mBottomIsRounded: " + mBottomIsRounded);
        pw.println("mBottomAmountClips: " + mBottomAmountClips);
        pw.println("mActualWidth: " + mActualWidth);
        pw.println("mActualHeight: " + mActualHeight);
        pw.println("mTintColor: " + hexColorString(mTintColor));
        pw.println("mRippleColor: " + hexColorString(mRippleColor));
        pw.println("mBackground: " + DrawableDumpKt.dumpToString(mBackground));
    }

    /** create a concise dump of this view's colors */
    public String toDumpString() {
        return "<NotificationBackgroundView"
                + " tintColor=" + hexColorString(mTintColor)
                + " rippleColor=" + hexColorString(mRippleColor)
                + " bgColor=" + DrawableDumpKt.getSolidColor(mBackground)
                + ">";

    }
}
