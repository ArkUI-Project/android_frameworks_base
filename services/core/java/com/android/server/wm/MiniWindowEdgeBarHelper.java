/*
 * Modified by the ArkUI Project in 2026 for native small-window support.
 * Copyright (C) 2023-2024 The Nameless-AOSP Project
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static com.android.internal.arkui.DebugConstants.DEBUG_POP_UP;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Paint.Style;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.util.Slog;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;

import com.android.internal.R;

class MiniWindowEdgeBarHelper {

    private static final String TAG = "MiniWindowEdgeBarHelper";

    private static final int DRAG_SCALE_TYPE_NONE = 0;
    private static final int DRAG_SCALE_TYPE_TO_CLOSE = 1;
    private static final int DRAG_SCALE_TYPE_TO_FULL = 2;

    private static final float MIN_DRAG_SCALE = 0.42f;
    private static final float MIN_RESIZE_SCALE = 0.50f;
    private static final float MAX_RESIZE_SCALE = 0.96f;
    private static final float MAX_DRAG_OVERFLOW = 0.16f;
    private static final float MAX_DRAG_SCALE_CAP = 1.04f;
    private static final float CLOSE_PREVIEW_ALPHA = 0.72f;

    private static final float FULLSCREEN_MIN_DISTANCE_DP = 28f;
    private static final float FULLSCREEN_MAX_DISTANCE_DP = 72f;
    private static final float CLOSE_MIN_DISTANCE_DP = 32f;
    private static final float CLOSE_MAX_DISTANCE_DP = 64f;
    private static final float HYSTERESIS_DP = 10f;
    private static final float FLING_VELOCITY_THRESHOLD_DP = 760f;
    private static final float FLING_CANCEL_VELOCITY_DP = 560f;
    private static final float FLING_MIN_DISTANCE_DP = 22f;
    private static final float BAR_TOUCH_PAD_DP = 28f;

    private final RectF mBarBounds = new RectF();
    private final RectF mBarTouchBounds = new RectF();
    private final RectF mDrawBarBounds = new RectF();
    private final RectF mOutlineBounds = new RectF();
    private final RectF mBadgeBounds = new RectF();
    private final Rect mDisplayBounds = new Rect();

    private Paint mPaint;
    private Paint mOutlinePaint;
    private Paint mBadgePaint;
    private Paint mBadgeTextPaint;
    private Task mTask;
    private int mTaskGeneration;
    private TaskWindowSurfaceInfo mTaskWindowSurfaceInfo;
    private View mView;
    private VelocityTracker mVelocityTracker;

    private int mBarHeight;
    private int mBarMargin;
    private int mBarRadius;
    private int mBarWidth;
    private float mDensity = 1f;

    private int mPrimaryColor;
    private int mErrorColor;
    private int mErrorContainerColor;
    private int mOnErrorContainerColor;
    private int mSurfaceBadgeColor;
    private int mOnSurfaceColor;
    private String mFullscreenLabel = "";
    private String mCloseLabel = "";

    private float mDragSlop;

    private boolean mScrolling = false;
    private boolean mListening = false;
    private boolean mSurfaceAnimating;
    private float mSurfaceAlpha = 1.0f;

    private int mDragScaleType = DRAG_SCALE_TYPE_NONE;
    private float mStartScale = 1.0f;
    private Point mStartCenterPos = new Point();

    private float mStartX;
    private float mStartY;
    private float mCurrentScale = 1.0f;
    private boolean mTouchStarted;
    private boolean mMoving;
    private boolean mResizeHorizontally;
    private float mResizeDisplaySize;
    private float mFullscreenDragDistance;
    private float mCloseDragDistance;
    private float mThresholdHysteresis;

    private final Runnable mStartMoving = () -> {
        if (mTouchStarted && !mScrolling && mTask != null && mTaskWindowSurfaceInfo != null) {
            mMoving = true;
            PopUpWindowController.getInstance().startMovingTask(mTask, mStartX, mStartY);
            PopUpWindowController.getInstance().triggerVibrate();
            if (mView != null) {
                mView.invalidate();
            }
        }
    };

    boolean isSurfaceAnimating() {
        return mSurfaceAnimating;
    }

    void setSurfaceAnimating(boolean animating) {
        if (mView == null) return;
        final int generation = mTaskGeneration;
        mView.post(() -> {
            if (generation != mTaskGeneration) return;
            mSurfaceAnimating = animating;
            if (animating) mBarTouchBounds.setEmpty();
            else updateBounds();
            mView.invalidate();
        });
    }

    void onDragResizeChanged(float scale, Rect displayBound, boolean isLandscape) {
        if (mListening && mView != null) {
            final int generation = mTaskGeneration;
            mView.postOnAnimation(() -> {
                if (generation != mTaskGeneration || !mListening || mTask == null
                        || !mTask.getWindowConfiguration().isMiniExtWindowMode()) return;
                updateBoundsOnDrag(scale, displayBound, isLandscape);
                mView.invalidate();
            });
        }
    }

    void onResizeChanged() {
        if (mView != null) {
            mView.postOnAnimation(() -> {
                updateBounds();
                mView.invalidate();
            });
        }
    }

    void onVisibilityChanged(int visibility) {
        if (visibility == View.VISIBLE) {
            mListening = true;
            updateBounds();
        } else {
            if (mView != null) {
                mView.removeCallbacks(mStartMoving);
            }
            recycleVelocityTracker();
            restoreSurfaceAlphaIfNeeded();
            mScrolling = false;
            mTouchStarted = false;
            mMoving = false;
            mDragScaleType = DRAG_SCALE_TYPE_NONE;
            mListening = false;
        }
    }

    void onOrientationChanged() {
        if (mListening && mView != null) {
            mView.postOnAnimation(() -> {
                updateBounds();
                mView.invalidate();
            });
        }
    }

    void onDraw(Canvas canvas) {
        if (mTask == null || !mTask.getWindowConfiguration().isMiniExtWindowMode()
                || mSurfaceAnimating || mBarBounds.isEmpty()) {
            return;
        }

        if (mScrolling && mDragScaleType == DRAG_SCALE_TYPE_TO_FULL && !mDisplayBounds.isEmpty()) {
            final float inset = dp(3f);
            mOutlineBounds.set(
                    mDisplayBounds.left + inset,
                    mDisplayBounds.top + inset,
                    mDisplayBounds.right - inset,
                    mDisplayBounds.bottom - inset);
            final float corner = dp(30f);
            mOutlinePaint.setColor(withAlpha(mPrimaryColor, 0.85f));
            canvas.drawRoundRect(mOutlineBounds, corner, corner, mOutlinePaint);
        }

        mDrawBarBounds.set(mBarBounds);
        final boolean landscape = mBarBounds.height() > mBarBounds.width();
        if (mTouchStarted || mMoving || mScrolling) {
            final float lengthDelta;
            final float thicknessDelta;
            if (mDragScaleType == DRAG_SCALE_TYPE_TO_FULL) {
                lengthDelta = dp(8f);
                thicknessDelta = dp(1.2f);
                mPaint.setColor(mPrimaryColor);
            } else if (mDragScaleType == DRAG_SCALE_TYPE_TO_CLOSE) {
                lengthDelta = -dp(6f);
                thicknessDelta = dp(1.0f);
                mPaint.setColor(mErrorColor);
            } else {
                lengthDelta = dp(3f);
                thicknessDelta = dp(0.7f);
                mPaint.setColor(mPrimaryColor);
            }
            if (landscape) {
                mDrawBarBounds.inset(-thicknessDelta, -lengthDelta);
            } else {
                mDrawBarBounds.inset(-lengthDelta, -thicknessDelta);
            }
        } else {
            mPaint.setColor(withAlpha(mPrimaryColor, 0.88f));
        }

        final float drawRadius = Math.max(mBarRadius,
                Math.min(mDrawBarBounds.width(), mDrawBarBounds.height()) * 0.5f);
        canvas.drawRoundRect(mDrawBarBounds, drawRadius, drawRadius, mPaint);

        if (mScrolling && (mDragScaleType == DRAG_SCALE_TYPE_TO_FULL
                || mDragScaleType == DRAG_SCALE_TYPE_TO_CLOSE)) {
            drawGestureBadge(canvas, landscape);
        }
    }

    private void drawGestureBadge(Canvas canvas, boolean landscape) {
        final boolean toClose = mDragScaleType == DRAG_SCALE_TYPE_TO_CLOSE;
        final String label = toClose ? mCloseLabel : mFullscreenLabel;
        if (label == null || label.isEmpty()) {
            return;
        }
        final float textWidth = mBadgeTextPaint.measureText(label);
        final float padH = dp(14f);
        final float badgeHeight = dp(30f);
        final float badgeWidth = textWidth + padH * 2f;
        final float gap = dp(12f);

        float centerX = mDrawBarBounds.centerX();
        float centerY;
        if (landscape) {
            centerX = mDrawBarBounds.centerX();
            centerY = mDrawBarBounds.top - gap - badgeHeight * 0.5f;
        } else if (toClose) {
            centerY = mDrawBarBounds.top - gap - badgeHeight * 0.5f;
        } else {
            final float belowY = mDrawBarBounds.bottom + gap + badgeHeight * 0.5f;
            if (!mDisplayBounds.isEmpty() && belowY + badgeHeight * 0.5f > mDisplayBounds.bottom - dp(24f)) {
                centerY = mDrawBarBounds.top - gap - badgeHeight * 0.5f;
            } else {
                centerY = belowY;
            }
        }

        if (!mDisplayBounds.isEmpty()) {
            final float margin = dp(16f);
            centerX = Math.max(mDisplayBounds.left + margin + badgeWidth * 0.5f,
                    Math.min(mDisplayBounds.right - margin - badgeWidth * 0.5f, centerX));
            centerY = Math.max(mDisplayBounds.top + margin + badgeHeight * 0.5f,
                    Math.min(mDisplayBounds.bottom - margin - badgeHeight * 0.5f, centerY));
        }

        mBadgeBounds.set(
                centerX - badgeWidth * 0.5f,
                centerY - badgeHeight * 0.5f,
                centerX + badgeWidth * 0.5f,
                centerY + badgeHeight * 0.5f);
        mBadgePaint.setColor(toClose
                ? withAlpha(mErrorContainerColor, 0.94f)
                : withAlpha(mSurfaceBadgeColor, 0.94f));
        mBadgeTextPaint.setColor(toClose ? mOnErrorContainerColor : mOnSurfaceColor);

        final float radius = badgeHeight * 0.5f;
        canvas.drawRoundRect(mBadgeBounds, radius, radius, mBadgePaint);
        final Paint.FontMetrics fm = mBadgeTextPaint.getFontMetrics();
        final float baseline = centerY - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(label, centerX, baseline, mBadgeTextPaint);
    }

    private void handleActionDown(MotionEvent event) {
        mTouchStarted = mBarTouchBounds.contains(event.getRawX(), event.getRawY())
                && mTask != null && mTaskWindowSurfaceInfo != null
                && mTask.getWindowConfiguration().isMiniExtWindowMode() && !mSurfaceAnimating;
        if (!mTouchStarted) {
            return;
        }
        mTaskWindowSurfaceInfo.cancelPopUpViewAnimation();
        mStartX = event.getRawX();
        mStartY = event.getRawY();
        mScrolling = false;
        mMoving = false;
        mDragScaleType = DRAG_SCALE_TYPE_NONE;
        recycleVelocityTracker();
        mVelocityTracker = VelocityTracker.obtain();
        mVelocityTracker.addMovement(event);

        final int rotation = mTask.mDisplayContent != null
                ? mTask.mDisplayContent.getRotation()
                : mTask.getWindowConfiguration().getDisplayRotation();
        mResizeHorizontally = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        if (mTaskWindowSurfaceInfo != null) {
            mStartScale = mTaskWindowSurfaceInfo.getWindowSurfaceScale();
            mCurrentScale = mStartScale;
            mStartCenterPos = mTaskWindowSurfaceInfo.getWindowCenterPosition();
        }

        mDisplayBounds.setEmpty();
        if (mTask.mDisplayContent != null) {
            mTask.mDisplayContent.getBounds(mDisplayBounds);
        }
        if (mDisplayBounds.isEmpty() && mView != null) {
            final DisplayMetrics metrics = mView.getContext().getResources().getDisplayMetrics();
            mDisplayBounds.set(0, 0, metrics.widthPixels, metrics.heightPixels);
        }
        mResizeDisplaySize = Math.max(1f,
                mResizeHorizontally ? mDisplayBounds.width() : mDisplayBounds.height());

        final WindowInsets windowInsets = mView != null ? mView.getRootWindowInsets() : null;
        final Insets insets = windowInsets != null
                ? windowInsets.getInsets(WindowInsets.Type.navigationBars()
                        | WindowInsets.Type.mandatorySystemGestures()
                        | WindowInsets.Type.displayCutout())
                : Insets.NONE;

        final float edgeMargin = dp(12f);
        final float availableDown = Math.max(0f, (mResizeHorizontally
                ? mDisplayBounds.right - insets.right - mStartX
                : mDisplayBounds.bottom - insets.bottom - mStartY) - edgeMargin);
        final float availableUp = Math.max(0f, (mResizeHorizontally
                ? mStartX - (mDisplayBounds.left + insets.left)
                : mStartY - (mDisplayBounds.top + insets.top)) - edgeMargin);

        // Anchor both fullscreen and close thresholds at DOWN using density-scaled ergonomic
        // distances clamped to reachable display space so they never collapse to touch slop.
        mFullscreenDragDistance = Math.max(
                Math.max(mDragSlop * 2.2f, dp(FULLSCREEN_MIN_DISTANCE_DP)),
                Math.min(dp(FULLSCREEN_MAX_DISTANCE_DP), availableDown * 0.65f));
        mCloseDragDistance = Math.max(
                Math.max(mDragSlop * 2.5f, dp(CLOSE_MIN_DISTANCE_DP)),
                Math.min(dp(CLOSE_MAX_DISTANCE_DP), availableUp * 0.55f));
        mThresholdHysteresis = dp(HYSTERESIS_DP);

        if (mView != null) {
            mView.postDelayed(mStartMoving, ViewConfiguration.getLongPressTimeout());
            mView.invalidate();
        }
    }

    private void handleActionMove(MotionEvent event) {
        if (!mTouchStarted || mTaskWindowSurfaceInfo == null || mTask == null) {
            return;
        }
        if (mMoving) {
            PopUpWindowController.getInstance().updateMovingTask(
                    mTask, event.getRawX(), event.getRawY());
            onResizeChanged();
            return;
        }
        final float dx = event.getRawX() - mStartX;
        final float dy = event.getRawY() - mStartY;
        final float primaryDelta = mResizeHorizontally ? dx : dy;
        final float secondaryDelta = mResizeHorizontally ? dy : dx;
        if (!mScrolling) {
            if (Math.hypot(dx, dy) > mDragSlop
                    && (Math.abs(primaryDelta) >= mDragSlop
                            || Math.abs(primaryDelta) >= Math.abs(secondaryDelta) * 0.55f)) {
                if (mView != null) {
                    mView.removeCallbacks(mStartMoving);
                }
                mScrolling = true;
            } else {
                return;
            }
        }

        final float dragDistance = primaryDelta;
        final float scaleDelta = (dragDistance / mResizeDisplaySize) * 1.15f;
        final float rawScale = mStartScale + scaleDelta;
        final float minDragScale = Math.max(MIN_DRAG_SCALE, mStartScale * 0.66f);
        final float maxDragScale = Math.min(MAX_DRAG_SCALE_CAP,
                Math.max(MAX_RESIZE_SCALE, mStartScale + MAX_DRAG_OVERFLOW));

        final float newScale;
        if (rawScale > MAX_RESIZE_SCALE) {
            newScale = Math.min(maxDragScale,
                    MAX_RESIZE_SCALE + (rawScale - MAX_RESIZE_SCALE) * 0.35f);
        } else if (rawScale < minDragScale) {
            newScale = Math.max(MIN_DRAG_SCALE,
                    minDragScale + (rawScale - minDragScale) * 0.35f);
        } else {
            newScale = rawScale;
        }
        mCurrentScale = newScale;

        int newDragScaleType = mDragScaleType;
        if (mDragScaleType == DRAG_SCALE_TYPE_TO_FULL) {
            if (dragDistance < mFullscreenDragDistance - mThresholdHysteresis) {
                newDragScaleType = dragDistance <= -mCloseDragDistance
                        ? DRAG_SCALE_TYPE_TO_CLOSE : DRAG_SCALE_TYPE_NONE;
            }
        } else if (mDragScaleType == DRAG_SCALE_TYPE_TO_CLOSE) {
            if (dragDistance > -(mCloseDragDistance - mThresholdHysteresis)) {
                newDragScaleType = dragDistance >= mFullscreenDragDistance
                        ? DRAG_SCALE_TYPE_TO_FULL : DRAG_SCALE_TYPE_NONE;
            }
        } else {
            if (dragDistance >= mFullscreenDragDistance) {
                newDragScaleType = DRAG_SCALE_TYPE_TO_FULL;
            } else if (dragDistance <= -mCloseDragDistance) {
                newDragScaleType = DRAG_SCALE_TYPE_TO_CLOSE;
            }
        }

        if (newDragScaleType != mDragScaleType) {
            mDragScaleType = newDragScaleType;
            if (mDragScaleType != DRAG_SCALE_TYPE_NONE) {
                PopUpWindowController.getInstance().triggerVibrate();
            }
        }

        float surfaceAlpha = 1.0f;
        if (dragDistance < 0f && mCloseDragDistance > 0f) {
            final float progress = Math.min(1f, (-dragDistance) / mCloseDragDistance);
            if (progress > 0.45f) {
                final float t = (progress - 0.45f) / 0.55f;
                surfaceAlpha = 1.0f - (1.0f - CLOSE_PREVIEW_ALPHA) * t;
            }
        }

        applyWindowScale(newScale, surfaceAlpha);
    }

    private void applyWindowScale(float scale, float alpha) {
        if (mTask == null || mTask.mSurfaceControl == null || mTaskWindowSurfaceInfo == null) {
            return;
        }

        Rect displayBound = new Rect();
        if (mTask.mDisplayContent != null) {
            mTask.mDisplayContent.getBounds(displayBound);
        }

        Point pos = new Point();
        Rect bounds = mTask.getBounds();
        float scaleFactor = WindowResizingAlgorithm.getPositionAndScaleFactorForTask(
                bounds, displayBound, mStartCenterPos, scale,
                false, pos);

        mTaskWindowSurfaceInfo.setWindowSurfaceScale(scale);
        mTaskWindowSurfaceInfo.setWindowSurfaceScaleFactor(scaleFactor);

        SurfaceControl.Transaction t = mTask.getSyncTransaction();
        SurfaceControl leash = mTask.mSurfaceControl;
        if (leash != null && leash.isValid()) {
            float realScale = mTaskWindowSurfaceInfo.getWindowSurfaceRealScale();
            t.setPosition(leash, pos.x, pos.y)
             .setScale(leash, realScale, realScale)
             .setAlpha(leash, alpha)
             .apply();
            mSurfaceAlpha = alpha;
        }

        final int displayRotation = mTask.mDisplayContent != null
                ? mTask.mDisplayContent.getRotation() : Surface.ROTATION_0;
        final boolean isLandscape = displayRotation == Surface.ROTATION_90
                || displayRotation == Surface.ROTATION_270;
        DimmerWindow.getInstance().onDragResizeChanged(scale,
                mTaskWindowSurfaceInfo.getTaskWindowSurfaceBoundsOnDrag(displayBound), isLandscape);
    }

    private void restoreSurfaceAlphaIfNeeded() {
        if (mSurfaceAlpha == 1.0f) {
            return;
        }
        mSurfaceAlpha = 1.0f;
        final Task task = mTask;
        if (task == null) {
            return;
        }
        synchronized (task.mAtmService.mGlobalLock) {
            if (task.mSurfaceControl != null && task.mSurfaceControl.isValid()) {
                task.getSyncTransaction().setAlpha(task.mSurfaceControl, 1.0f).apply();
            }
        }
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    boolean onTouchEvent(MotionEvent event) {
        final Task task = mTask;
        if (task == null) {
            return false;
        }
        synchronized (task.mAtmService.mGlobalLock) {
            return onTouchEventLocked(event);
        }
    }

    private boolean onTouchEventLocked(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                handleActionDown(event);
                return mTouchStarted;

            case MotionEvent.ACTION_MOVE:
                if (mTouchStarted && mVelocityTracker != null) {
                    mVelocityTracker.addMovement(event);
                }
                handleActionMove(event);
                return mTouchStarted;

            case MotionEvent.ACTION_UP:
                if (mView != null) {
                    mView.removeCallbacks(mStartMoving);
                }
                if (mTouchStarted) {
                    if (mVelocityTracker != null) {
                        mVelocityTracker.addMovement(event);
                    }
                    // UP may contain the last movement beyond the fullscreen/close threshold.
                    handleActionMove(event);
                    float primaryVelocity = 0f;
                    if (mVelocityTracker != null) {
                        mVelocityTracker.computeCurrentVelocity(1000);
                        primaryVelocity = mResizeHorizontally
                                ? mVelocityTracker.getXVelocity()
                                : mVelocityTracker.getYVelocity();
                    }
                    recycleVelocityTracker();
                    mTouchStarted = false;
                    if (mMoving) {
                        mMoving = false;
                        PopUpWindowController.getInstance().finishMovingTask(mTask);
                        onResizeChanged();
                    } else if (mScrolling) {
                        final float dragDistance = mResizeHorizontally
                                ? event.getRawX() - mStartX : event.getRawY() - mStartY;
                        applyFlingDecision(dragDistance, primaryVelocity);
                        handleDragEnd();
                    }
                    mScrolling = false;
                    if (mView != null) {
                        mView.invalidate();
                    }
                    return true;
                }
                break;

            case MotionEvent.ACTION_CANCEL:
                if (mView != null) {
                    mView.removeCallbacks(mStartMoving);
                }
                recycleVelocityTracker();
                if (mTouchStarted) {
                    mTouchStarted = false;
                    if (mMoving) {
                        mMoving = false;
                        PopUpWindowController.getInstance().cancelMovingTask(mTask);
                        onResizeChanged();
                    } else if (mScrolling) {
                        restoreSurfaceAlphaIfNeeded();
                        mDragScaleType = DRAG_SCALE_TYPE_NONE;
                        settleWindowScale(mStartScale);
                    }
                    mScrolling = false;
                    if (mView != null) {
                        mView.invalidate();
                    }
                    return true;
                }
                break;
        }
        return false;
    }

    private void applyFlingDecision(float dragDistance, float primaryVelocity) {
        final float minFlingDist = Math.max(mDragSlop * 1.5f, dp(FLING_MIN_DISTANCE_DP));
        final float flingVel = dp(FLING_VELOCITY_THRESHOLD_DP);
        final float cancelVel = dp(FLING_CANCEL_VELOCITY_DP);
        if (mDragScaleType == DRAG_SCALE_TYPE_NONE) {
            if (primaryVelocity >= flingVel && dragDistance >= minFlingDist) {
                mDragScaleType = DRAG_SCALE_TYPE_TO_FULL;
                PopUpWindowController.getInstance().triggerVibrate();
            } else if (primaryVelocity <= -flingVel && dragDistance <= -minFlingDist) {
                mDragScaleType = DRAG_SCALE_TYPE_TO_CLOSE;
                PopUpWindowController.getInstance().triggerVibrate();
            }
        } else if (mDragScaleType == DRAG_SCALE_TYPE_TO_FULL && primaryVelocity <= -cancelVel) {
            mDragScaleType = DRAG_SCALE_TYPE_NONE;
        } else if (mDragScaleType == DRAG_SCALE_TYPE_TO_CLOSE && primaryVelocity >= cancelVel) {
            mDragScaleType = DRAG_SCALE_TYPE_NONE;
        }
    }

    private void handleDragEnd() {
        if (mTask == null) {
            return;
        }

        switch (mDragScaleType) {
            case DRAG_SCALE_TYPE_TO_CLOSE:
                final float closeStartAlpha = mSurfaceAlpha;
                mSurfaceAlpha = 1.0f;
                PopUpWindowController.getInstance().closeMiniWindow(mTask, closeStartAlpha);
                break;

            case DRAG_SCALE_TYPE_TO_FULL:
                restoreSurfaceAlphaIfNeeded();
                // Use the task that owns this drag, not a potentially rebound dimmer task.
                PopUpWindowController.getInstance().exitMiniWindowingMode(mTask);
                break;

            case DRAG_SCALE_TYPE_NONE:
            default:
                restoreSurfaceAlphaIfNeeded();
                final float targetScale = Math.max(MIN_RESIZE_SCALE,
                        Math.min(MAX_RESIZE_SCALE, mCurrentScale));
                settleWindowScale(targetScale);
                break;
        }

        mDragScaleType = DRAG_SCALE_TYPE_NONE;
    }

    private void settleWindowScale(float targetScale) {
        if (mTaskWindowSurfaceInfo == null || mTask == null || mTask.mDisplayContent == null) {
            return;
        }

        Rect displayBound = new Rect();
        if (mTask.mDisplayContent != null) {
            mTask.mDisplayContent.getBounds(displayBound);
        }

        final int displayRotation = mTask.mDisplayContent.getRotation();
        final boolean isLandscape = displayRotation == Surface.ROTATION_90
                || displayRotation == Surface.ROTATION_270;

        Point currentCenterPos = mTaskWindowSurfaceInfo.getWindowCenterPosition();
        Point startPos = new Point();
        Rect bounds = mTask.getBounds();
        float startScale = mTaskWindowSurfaceInfo.getWindowSurfaceScale();
        float startScaleFactor = WindowResizingAlgorithm.getPositionAndScaleFactorForTask(
                bounds, displayBound, currentCenterPos, startScale,
                false, startPos);

        Point endPos = new Point();
        float endScaleFactor = WindowResizingAlgorithm.getPositionAndScaleFactorForTask(
                bounds, displayBound, currentCenterPos, targetScale,
                false, endPos);

        float startWinScale = startScale * startScaleFactor;
        float endWinScale = targetScale * endScaleFactor;

        mTaskWindowSurfaceInfo.setWindowSurfaceScale(targetScale);
        mTaskWindowSurfaceInfo.setWindowSurfaceScaleFactor(endScaleFactor);

        mTaskWindowSurfaceInfo.resizeWindowWithAnimation(startPos, endPos,
                bounds.width(), bounds.height(),
                startWinScale, endWinScale, displayBound, isLandscape);
    }

    void updateResources() {
        final Context context = getContext();
        if (context == null) {
            return;
        }
        mDensity = context.getResources().getDisplayMetrics().density;
        mBarWidth = context.getResources().getDimensionPixelSize(R.dimen.mini_window_bar_width);
        mBarHeight = context.getResources().getDimensionPixelSize(R.dimen.mini_window_bar_height);
        mBarRadius = context.getResources().getDimensionPixelSize(R.dimen.mini_window_bar_radius);
        mBarMargin = context.getResources().getDimensionPixelSize(R.dimen.mini_window_bar_margin);
        mPrimaryColor = context.getColor(R.color.materialColorPrimary);
        mErrorColor = context.getColor(R.color.materialColorError);
        mErrorContainerColor = context.getColor(R.color.materialColorErrorContainer);
        mOnErrorContainerColor = context.getColor(R.color.materialColorOnErrorContainer);
        mSurfaceBadgeColor = context.getColor(R.color.materialColorSurfaceContainerHigh);
        mOnSurfaceColor = context.getColor(R.color.materialColorOnSurface);
        mFullscreenLabel = context.getString(R.string.hyperos_window_fullscreen);
        mCloseLabel = context.getString(R.string.hyperos_window_close);
        if (mPaint != null) {
            mPaint.setColor(mPrimaryColor);
        }
        if (mOutlinePaint != null) {
            mOutlinePaint.setStrokeWidth(dp(2.5f));
            mOutlinePaint.setColor(mPrimaryColor);
        }
        if (mBadgeTextPaint != null) {
            mBadgeTextPaint.setTextSize(dp(12.5f));
        }
    }

    RectF getBarTouchBounds() {
        return new RectF(mBarTouchBounds);
    }

    void setUp(View view) {
        mView = view;
        mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mPaint.setStyle(Style.FILL);
        mOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mOutlinePaint.setStyle(Style.STROKE);
        mBadgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mBadgePaint.setStyle(Style.FILL);
        mBadgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mBadgeTextPaint.setTextAlign(Paint.Align.CENTER);
        mBadgeTextPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        updateResources();

        mDragSlop = (float) ViewConfiguration.get(getContext()).getScaledTouchSlop();

        updateBounds();
    }

    void setTask(Task task) {
        task = task != null ? task.getRootTask() : null;
        if (mTask == task) {
            return;
        }
        mTaskGeneration++;
        mSurfaceAnimating = false;
        if (mView != null) {
            mView.removeCallbacks(mStartMoving);
        }
        recycleVelocityTracker();
        restoreSurfaceAlphaIfNeeded();
        if (mMoving && mTask != null) {
            PopUpWindowController.getInstance().cancelMovingTask(mTask);
        }
        mMoving = false;
        mTouchStarted = false;
        mBarBounds.setEmpty();
        mBarTouchBounds.setEmpty();
        mTask = task;
        if (DEBUG_POP_UP) {
            Slog.d(TAG, "setTask: " + (task != null));
        }
        if (mTask != null) {
            mTaskWindowSurfaceInfo = mTask.mWindowContainerExt.getTaskWindowSurfaceInfo();
        } else {
            mTaskWindowSurfaceInfo = null;
        }
        mScrolling = false;
        mStartX = 0f;
        mStartY = 0f;
        mDragScaleType = DRAG_SCALE_TYPE_NONE;
        onResizeChanged();
    }

    private void updateBoundsOnDrag(float scale, Rect bounds, boolean isLandscape) {
        updateBarGeometry(scale, bounds, isLandscape);
    }

    private void updateBounds() {
        mBarBounds.setEmpty();
        mBarTouchBounds.setEmpty();
        final Task rootTask = mTask != null ? mTask.getRootTask() : null;
        if (rootTask == null || mTaskWindowSurfaceInfo == null || mView == null) {
            return;
        }
        if (!rootTask.getWindowConfiguration().isMiniExtWindowMode()) {
            return;
        }
        final Rect displayBound = new Rect();
        if (rootTask.mDisplayContent != null) {
            rootTask.mDisplayContent.getBounds(displayBound);
        }
        if (displayBound.isEmpty()) {
            return;
        }
        mDisplayBounds.set(displayBound);
        final Point pos = new Point();
        final Rect bound = rootTask.getBounds();
        final float scale = mTaskWindowSurfaceInfo.getWindowSurfaceScale();
        final float scaleFactor = WindowResizingAlgorithm.getPositionAndScaleFactorForTask(
                bound, displayBound, mTaskWindowSurfaceInfo.getWindowCenterPosition(), scale,
                false, pos);
        final float realScale = scale * scaleFactor;
        final Rect bounds = new Rect(0, 0, bound.width(), bound.height());
        bounds.scale(realScale);
        bounds.offsetTo(pos.x, pos.y);

        final int displayRotation = rootTask.getWindowConfiguration().getDisplayRotation();
        final boolean isLandscape = displayRotation == Surface.ROTATION_90
                || displayRotation == Surface.ROTATION_270;
        updateBarGeometry(scale, bounds, isLandscape);
    }

    private void updateBarGeometry(float scale, Rect bounds, boolean isLandscape) {
        final RectF barBounds = new RectF();
        final float clampedScale = Math.max(0.65f, Math.min(1.05f, scale));
        final float height = mBarHeight * clampedScale;
        final float margin = mBarMargin * clampedScale;
        final float width = mBarWidth * clampedScale;
        final float touchPad = dp(BAR_TOUCH_PAD_DP);
        if (isLandscape) {
            barBounds.left = bounds.right + margin;
            barBounds.top = bounds.top + ((bounds.height() - width) / 2f);
            barBounds.right = barBounds.left + height;
            barBounds.bottom = barBounds.top + width;

            mBarTouchBounds.left = bounds.right;
            mBarTouchBounds.top = barBounds.top - touchPad;
            mBarTouchBounds.right = barBounds.right + touchPad;
            mBarTouchBounds.bottom = barBounds.bottom + touchPad;
        } else {
            barBounds.left = bounds.left + ((bounds.width() - width) / 2f);
            barBounds.top = bounds.bottom + margin;
            barBounds.right = barBounds.left + width;
            barBounds.bottom = barBounds.top + height;

            mBarTouchBounds.left = barBounds.left - touchPad;
            mBarTouchBounds.top = bounds.bottom;
            mBarTouchBounds.right = barBounds.right + touchPad;
            mBarTouchBounds.bottom = barBounds.bottom + touchPad;
        }
        mBarBounds.set(barBounds);
    }

    private float dp(float value) {
        return value * mDensity;
    }

    private static int withAlpha(int color, float alphaRatio) {
        final int alpha = Math.max(0, Math.min(255, Math.round(Color.alpha(color) * alphaRatio)));
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private Context getContext() {
        if (mView == null) {
            return null;
        }
        return mView.getContext();
    }
}
