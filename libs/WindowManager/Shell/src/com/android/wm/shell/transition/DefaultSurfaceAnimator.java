/*
 * Modified by the ArkUI Project in 2026 for interruptible page transition animations.
 * Copyright (C) 2024 The Android Open Source Project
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
 * limitations under the License.
 */

package com.android.wm.shell.transition;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceControl;
import android.view.animation.Animation;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.Transformation;

import com.android.wm.shell.common.ShellExecutor;
import com.android.wm.shell.shared.TransactionPool;

import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class DefaultSurfaceAnimator {

    private static final Interpolator CONTINUITY_DECELERATE =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    private static final float SPRING_DAMPING_OMEGA_FACTOR = 6.5f;
    private static final long MIN_CONTINUITY_DURATION_MS = 180L;

    /**
     * Immutable mid-flight visual transform of a surface relative to its resting offset.
     * Published from the animation thread and read on the main thread when interrupting.
     */
    static final class SurfaceAnimState {
        final float tx;
        final float ty;
        final float scaleX;
        final float scaleY;
        final float alpha;
        final float velX;
        final float velY;
        final long timestampMs;

        SurfaceAnimState(float tx, float ty, float scaleX, float scaleY, float alpha,
                float velX, float velY, long timestampMs) {
            this.tx = tx;
            this.ty = ty;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.alpha = alpha;
            this.velX = velX;
            this.velY = velY;
            this.timestampMs = timestampMs;
        }
    }

    /** Handle for an interruptible surface animation created by this class. */
    static final class SurfaceAnimatorHandle {
        @NonNull final Animator animator;
        @NonNull final AnimationAdapter adapter;
        @NonNull final AtomicBoolean skipEndSnap;

        SurfaceAnimatorHandle(@NonNull Animator animator, @NonNull AnimationAdapter adapter,
                @NonNull AtomicBoolean skipEndSnap) {
            this.animator = animator;
            this.adapter = adapter;
            this.skipEndSnap = skipEndSnap;
        }

        @Nullable
        SurfaceAnimState getLastState() {
            return adapter.getLastState();
        }
    }

    /** Builds an animator for the surface and adds it to the `animations` list. */
    static void buildSurfaceAnimation(@NonNull ArrayList<Animator> animations,
            @NonNull Animation anim, @NonNull SurfaceControl leash,
            @NonNull Runnable finishCallback, @NonNull TransactionPool pool,
            @NonNull ShellExecutor mainExecutor, @Nullable Point position, float cornerRadius,
            @Nullable Rect clipRect,
            @Nullable TransitionAnimationHelper.RoundedContentPerDisplay roundedBounds) {
        buildTrackedSurfaceAnimation(animations, anim, leash, finishCallback, pool,
                mainExecutor, position, cornerRadius, clipRect, roundedBounds, null /* startT */);
    }

    /**
     * Builds an interruptible surface animator, optionally writing its initial frame into
     * {@code startT} for atomic handoff without intermediate flash frames.
     */
    @NonNull
    static SurfaceAnimatorHandle buildTrackedSurfaceAnimation(
            @NonNull ArrayList<Animator> animations,
            @NonNull Animation anim, @NonNull SurfaceControl leash,
            @NonNull Runnable finishCallback, @NonNull TransactionPool pool,
            @NonNull ShellExecutor mainExecutor, @Nullable Point position, float cornerRadius,
            @Nullable Rect clipRect,
            @Nullable TransitionAnimationHelper.RoundedContentPerDisplay roundedBounds,
            @Nullable SurfaceControl.Transaction startT) {
        final DefaultAnimationAdapter adapter = new DefaultAnimationAdapter(anim, leash,
                position, clipRect, cornerRadius, roundedBounds);
        if (startT != null) {
            adapter.applyInitialState(startT);
        }
        return buildTrackedSurfaceAnimation(animations, anim.computeDurationHint(),
                finishCallback, pool, mainExecutor, adapter);
    }

    /**
     * Attempts to build a continuity-preserving animator starting from an interrupted surface's
     * mid-flight transform and velocity and ending at {@code anim}'s target end state.
     * Returns {@code null} if {@code anim} uses unsupported transforms (e.g., rotation/skew)
     * or has zero duration.
     */
    @Nullable
    static SurfaceAnimatorHandle buildContinuitySurfaceAnimation(
            @NonNull ArrayList<Animator> animations,
            @NonNull Animation anim, @NonNull SurfaceControl leash,
            @NonNull SurfaceAnimState startState,
            @NonNull Runnable finishCallback, @NonNull TransactionPool pool,
            @NonNull ShellExecutor mainExecutor, @Nullable Point position, float cornerRadius,
            @Nullable Rect clipRect,
            @Nullable TransitionAnimationHelper.RoundedContentPerDisplay roundedBounds,
            @Nullable SurfaceControl.Transaction startT) {
        final long origDuration = anim.computeDurationHint();
        if (origDuration <= 0L) {
            return null;
        }
        final Transformation probeStart = new Transformation();
        final Transformation probeEnd = new Transformation();
        final float[] startVals = new float[9];
        final float[] endVals = new float[9];
        anim.getTransformation(0L, probeStart);
        probeStart.getMatrix().getValues(startVals);
        anim.getTransformation(origDuration, probeEnd);
        probeEnd.getMatrix().getValues(endVals);

        // Fall back to stock playback for rotated or skewed animations.
        if (Math.abs(startVals[Matrix.MSKEW_X]) > 1e-4f
                || Math.abs(startVals[Matrix.MSKEW_Y]) > 1e-4f
                || Math.abs(endVals[Matrix.MSKEW_X]) > 1e-4f
                || Math.abs(endVals[Matrix.MSKEW_Y]) > 1e-4f) {
            return null;
        }

        final float origStartTx = startVals[Matrix.MTRANS_X];
        final float origStartTy = startVals[Matrix.MTRANS_Y];
        final float origStartAlpha = probeStart.getAlpha();
        final float endTx = endVals[Matrix.MTRANS_X];
        final float endTy = endVals[Matrix.MTRANS_Y];
        final float endScaleX = endVals[Matrix.MSCALE_X];
        final float endScaleY = endVals[Matrix.MSCALE_Y];
        final float endAlpha = probeEnd.getAlpha();

        // Prevent a black flash when interrupting a page transition before its fade-in completes:
        // a surface expected to stay opaque must not start nearly transparent while the incoming
        // surface is also still at alpha 0.
        float effectiveStartAlpha = startState.alpha;
        if (endAlpha >= 0.99f && origStartAlpha >= 0.99f && effectiveStartAlpha < 0.85f) {
            effectiveStartAlpha = 1.0f;
        } else if (endAlpha >= 0.99f && effectiveStartAlpha < 0.15f) {
            effectiveStartAlpha = 0.15f;
        }
        final SurfaceAnimState effectiveStartState = effectiveStartAlpha == startState.alpha
                ? startState
                : new SurfaceAnimState(startState.tx, startState.ty, startState.scaleX,
                        startState.scaleY, effectiveStartAlpha, startState.velX,
                        startState.velY, startState.timestampMs);

        final float nominalDist = (float) Math.hypot(endTx - origStartTx, endTy - origStartTy);
        final float remainingDist = (float) Math.hypot(endTx - startState.tx, endTy - startState.ty);
        final float travelRatio = nominalDist > 1f
                ? Math.max(0.38f, Math.min(1.0f, remainingDist / nominalDist))
                : 0.65f;
        final long minDur = Math.min(MIN_CONTINUITY_DURATION_MS, origDuration);
        final long adaptiveDuration = Math.max(minDur,
                Math.min(origDuration, Math.round(origDuration * (0.45f + 0.55f * travelRatio))));

        final ContinuityAnimationAdapter adapter = new ContinuityAnimationAdapter(
                anim, origDuration, adaptiveDuration, leash, position, clipRect, cornerRadius,
                roundedBounds, effectiveStartState, endTx, endTy, endScaleX, endScaleY, endAlpha);
        if (startT != null) {
            adapter.applyInitialState(startT);
        }
        return buildTrackedSurfaceAnimation(animations, adaptiveDuration,
                finishCallback, pool, mainExecutor, adapter);
    }

    /** Builds an animator for the surface and adds it to the `animations` list. */
    static void buildSurfaceAnimation(@NonNull ArrayList<Animator> animations,
            @NonNull Animation anim, @NonNull Runnable finishCallback,
            @NonNull TransactionPool pool, @NonNull ShellExecutor mainExecutor,
            @NonNull AnimationAdapter updateListener) {
        buildTrackedSurfaceAnimation(animations, anim.computeDurationHint(),
                finishCallback, pool, mainExecutor, updateListener);
    }

    @NonNull
    private static SurfaceAnimatorHandle buildTrackedSurfaceAnimation(
            @NonNull ArrayList<Animator> animations, long durationMs,
            @NonNull Runnable finishCallback,
            @NonNull TransactionPool pool, @NonNull ShellExecutor mainExecutor,
            @NonNull AnimationAdapter updateListener) {
        final SurfaceControl.Transaction transaction = pool.acquire();
        updateListener.setTransaction(transaction);
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        // Animation length is already expected to be scaled.
        va.overrideDurationScale(1.0f);
        va.setDuration(durationMs);
        final AtomicBoolean skipEndSnap = new AtomicBoolean(false);
        setupValueAnimator(va, updateListener, (vanim) -> {
            pool.release(transaction);
            mainExecutor.execute(() -> {
                animations.remove(vanim);
                finishCallback.run();
            });
        }, skipEndSnap);
        animations.add(va);
        return new SurfaceAnimatorHandle(va, updateListener, skipEndSnap);
    }

    /** The animation adapter for buildSurfaceAnimation. */
    abstract static class AnimationAdapter implements ValueAnimator.AnimatorUpdateListener {
        @NonNull final SurfaceControl mLeash;
        @NonNull SurfaceControl.Transaction mTransaction;
        private Choreographer mChoreographer;

        private volatile SurfaceAnimState mLastState;
        private float mPrevTx;
        private float mPrevTy;
        private float mSmoothedVelX;
        private float mSmoothedVelY;
        private long mPrevSampleTimeMs;
        private boolean mHasPrevSample;

        AnimationAdapter(@NonNull SurfaceControl leash) {
            mLeash = Objects.requireNonNull(leash, "leash is null in AnimationAdapter constructor");
        }

        void setTransaction(@NonNull SurfaceControl.Transaction transaction) {
            mTransaction = transaction;
        }

        @Nullable
        SurfaceAnimState getLastState() {
            return mLastState;
        }

        void seedInitialState(float tx, float ty, float scaleX, float scaleY, float alpha,
                float velX, float velY) {
            final long now = SystemClock.uptimeMillis();
            mPrevTx = tx;
            mPrevTy = ty;
            mSmoothedVelX = velX;
            mSmoothedVelY = velY;
            mPrevSampleTimeMs = now;
            mHasPrevSample = true;
            mLastState = new SurfaceAnimState(tx, ty, scaleX, scaleY, alpha, velX, velY, now);
        }

        void recordVisualState(float tx, float ty, float scaleX, float scaleY, float alpha) {
            final long now = SystemClock.uptimeMillis();
            if (mHasPrevSample) {
                final long dt = now - mPrevSampleTimeMs;
                if (dt >= 4L && dt <= 120L) {
                    final float instVelX = (tx - mPrevTx) * 1000f / dt;
                    final float instVelY = (ty - mPrevTy) * 1000f / dt;
                    mSmoothedVelX = 0.6f * instVelX + 0.4f * mSmoothedVelX;
                    mSmoothedVelY = 0.6f * instVelY + 0.4f * mSmoothedVelY;
                    mPrevTx = tx;
                    mPrevTy = ty;
                    mPrevSampleTimeMs = now;
                } else if (dt > 120L) {
                    mSmoothedVelX = 0f;
                    mSmoothedVelY = 0f;
                    mPrevTx = tx;
                    mPrevTy = ty;
                    mPrevSampleTimeMs = now;
                }
            } else {
                mPrevTx = tx;
                mPrevTy = ty;
                mSmoothedVelX = 0f;
                mSmoothedVelY = 0f;
                mPrevSampleTimeMs = now;
                mHasPrevSample = true;
            }
            mLastState = new SurfaceAnimState(
                    tx, ty, scaleX, scaleY, alpha, mSmoothedVelX, mSmoothedVelY, now);
        }

        @Override
        public void onAnimationUpdate(@NonNull ValueAnimator animator) {
            // The finish callback in buildSurfaceAnimation will ensure that the animation ends
            // with fraction 1.
            final long currentPlayTime = animator.getAnimatedFraction() >= 1f
                    ? animator.getDuration()
                    : Math.min(animator.getDuration(), animator.getCurrentPlayTime());
            applyTransformation(animator, currentPlayTime);
            if (mChoreographer == null) {
                mChoreographer = Choreographer.getInstance();
            }
            mTransaction.setFrameTimelineVsync(mChoreographer.getVsyncId());
            mTransaction.apply();
        }

        abstract void applyTransformation(@NonNull ValueAnimator animator, long currentPlayTime);
    }

    private static class DefaultAnimationAdapter extends AnimationAdapter {
        final Transformation mTransformation = new Transformation();
        final float[] mMatrix = new float[9];
        @NonNull final Animation mAnim;
        @Nullable final Point mPosition;
        @Nullable final Rect mClipRect;
        @Nullable private final Rect mAnimClipRect;
        final float mCornerRadius;
        final int mWindowBottom;

        /**
         * Inset changes aren't synchronized with transitions, so use a "provider" to track the
         * bottom of the display content during the animation.
         */
        @Nullable final TransitionAnimationHelper.RoundedContentPerDisplay mRoundedContentBounds;

        DefaultAnimationAdapter(@NonNull Animation anim, @NonNull SurfaceControl leash,
                @Nullable Point position, @Nullable Rect clipRect, float cornerRadius,
                TransitionAnimationHelper.RoundedContentPerDisplay roundedBounds) {
            super(leash);
            mAnim = anim;
            mPosition = (position != null && (position.x != 0 || position.y != 0))
                    ? position : null;
            mClipRect = (clipRect != null && !clipRect.isEmpty()) ? clipRect : null;
            mAnimClipRect = mClipRect != null ? new Rect() : null;
            mCornerRadius = cornerRadius;
            mWindowBottom = clipRect != null ? clipRect.bottom : 0;
            mRoundedContentBounds = roundedBounds;

            // Seed frame-0 visual state so an immediate interruption before frame 1 still has
            // an accurate starting transform.
            mTransformation.clear();
            mAnim.getTransformation(0L, mTransformation);
            mTransformation.getMatrix().getValues(mMatrix);
            seedInitialState(mMatrix[Matrix.MTRANS_X], mMatrix[Matrix.MTRANS_Y],
                    mMatrix[Matrix.MSCALE_X], mMatrix[Matrix.MSCALE_Y],
                    mTransformation.getAlpha(), 0f, 0f);
        }

        void applyInitialState(@NonNull SurfaceControl.Transaction t) {
            applyTransformationToTransaction(t, 0L, false /* recordVelocity */);
        }

        @Override
        void applyTransformation(@NonNull ValueAnimator animator, long currentPlayTime) {
            applyTransformationToTransaction(mTransaction, currentPlayTime, true);
        }

        private void applyTransformationToTransaction(@NonNull SurfaceControl.Transaction t,
                long currentPlayTime, boolean recordVelocity) {
            final Transformation transformation = mTransformation;
            final SurfaceControl leash = mLeash;
            transformation.clear();
            mAnim.getTransformation(currentPlayTime, transformation);
            if (recordVelocity) {
                transformation.getMatrix().getValues(mMatrix);
                recordVisualState(mMatrix[Matrix.MTRANS_X], mMatrix[Matrix.MTRANS_Y],
                        mMatrix[Matrix.MSCALE_X], mMatrix[Matrix.MSCALE_Y],
                        transformation.getAlpha());
            }
            if (mPosition != null) {
                transformation.getMatrix().postTranslate(mPosition.x, mPosition.y);
            }
            t.setMatrix(leash, transformation.getMatrix(), mMatrix);
            t.setAlpha(leash, transformation.getAlpha());

            applyCropAndCorners(t, leash, transformation, mClipRect, mAnimClipRect,
                    mRoundedContentBounds, mWindowBottom, mCornerRadius, mAnim.hasRoundedCorners());
        }
    }

    /**
     * Continuity-preserving animator used when a page transition interrupts a running one.
     * Starts from the exact interrupted visual transform and smoothly settles into the new
     * transition's target end state using a critically damped spring trajectory.
     */
    private static class ContinuityAnimationAdapter extends AnimationAdapter {
        private final Transformation mProbeTransformation = new Transformation();
        private final Matrix mWorkMatrix = new Matrix();
        private final float[] mMatrix = new float[9];
        @NonNull private final Animation mReferenceAnim;
        private final long mOrigDuration;
        private final long mDuration;
        @Nullable private final Point mPosition;
        @Nullable private final Rect mClipRect;
        @Nullable private final Rect mAnimClipRect;
        private final float mCornerRadius;
        private final int mWindowBottom;
        @Nullable private final TransitionAnimationHelper.RoundedContentPerDisplay mRoundedContentBounds;

        private final float mStartTx;
        private final float mStartTy;
        private final float mStartScaleX;
        private final float mStartScaleY;
        private final float mStartAlpha;
        private final float mEndTx;
        private final float mEndTy;
        private final float mEndScaleX;
        private final float mEndScaleY;
        private final float mEndAlpha;
        private final float mEffVelX;
        private final float mEffVelY;
        private final float mOmega;
        private final float mResidualX;
        private final float mResidualY;
        private final long mAlphaDurationMs;

        ContinuityAnimationAdapter(@NonNull Animation referenceAnim, long origDuration,
                long duration, @NonNull SurfaceControl leash, @Nullable Point position,
                @Nullable Rect clipRect, float cornerRadius,
                @Nullable TransitionAnimationHelper.RoundedContentPerDisplay roundedBounds,
                @NonNull SurfaceAnimState startState,
                float endTx, float endTy, float endScaleX, float endScaleY, float endAlpha) {
            super(leash);
            mReferenceAnim = referenceAnim;
            mOrigDuration = Math.max(1L, origDuration);
            mDuration = Math.max(1L, duration);
            mPosition = (position != null && (position.x != 0 || position.y != 0))
                    ? position : null;
            mClipRect = (clipRect != null && !clipRect.isEmpty()) ? clipRect : null;
            mAnimClipRect = mClipRect != null ? new Rect() : null;
            mCornerRadius = cornerRadius;
            mWindowBottom = clipRect != null ? clipRect.bottom : 0;
            mRoundedContentBounds = roundedBounds;

            mStartTx = startState.tx;
            mStartTy = startState.ty;
            mStartScaleX = startState.scaleX;
            mStartScaleY = startState.scaleY;
            mStartAlpha = startState.alpha;
            mEndTx = endTx;
            mEndTy = endTy;
            mEndScaleX = endScaleX;
            mEndScaleY = endScaleY;
            mEndAlpha = endAlpha;

            final float durationSec = mDuration / 1000f;
            mOmega = SPRING_DAMPING_OMEGA_FACTOR / durationSec;
            mEffVelX = clampVelocity(startState.velX, endTx - mStartTx, durationSec);
            mEffVelY = clampVelocity(startState.velY, endTy - mStartTy, durationSec);

            final float x0 = mStartTx - mEndTx;
            final float y0 = mStartTy - mEndTy;
            final float endExp = (float) Math.exp(-mOmega * durationSec);
            mResidualX = (x0 + (mEffVelX + mOmega * x0) * durationSec) * endExp;
            mResidualY = (y0 + (mEffVelY + mOmega * y0) * durationSec) * endExp;

            if (mEndAlpha < mStartAlpha) {
                mAlphaDurationMs = Math.min(mDuration, Math.max(120L, Math.round(mDuration * 0.45f)));
            } else if (mEndAlpha > mStartAlpha) {
                mAlphaDurationMs = Math.min(mDuration, Math.max(100L, Math.round(mDuration * 0.35f)));
            } else {
                mAlphaDurationMs = mDuration;
            }

            seedInitialState(mStartTx, mStartTy, mStartScaleX, mStartScaleY, mStartAlpha,
                    mEffVelX, mEffVelY);
        }

        private static float clampVelocity(float rawVel, float deltaToTarget, float durationSec) {
            // Preserve forward momentum; softly damp opposing velocity on reversals so the surface
            // turns smoothly without overshooting off-screen.
            final boolean sameDirection = rawVel * deltaToTarget >= 0f;
            final float scaled = rawVel * (sameDirection ? 0.85f : 0.35f);
            final float maxSpeed = 3.5f * Math.max(Math.abs(deltaToTarget), 160f) / durationSec;
            return Math.max(-maxSpeed, Math.min(maxSpeed, scaled));
        }

        void applyInitialState(@NonNull SurfaceControl.Transaction t) {
            applyFrame(t, 0L, false /* recordVelocity */);
        }

        @Override
        void applyTransformation(@NonNull ValueAnimator animator, long currentPlayTime) {
            applyFrame(mTransaction, currentPlayTime, true);
        }

        private void applyFrame(@NonNull SurfaceControl.Transaction t, long currentPlayTime,
                boolean recordVelocity) {
            final float s = Math.max(0f, Math.min(1f, (float) currentPlayTime / mDuration));
            final float tx;
            final float ty;
            final float scaleX;
            final float scaleY;
            final float alpha;
            if (s >= 1f) {
                tx = mEndTx;
                ty = mEndTy;
                scaleX = mEndScaleX;
                scaleY = mEndScaleY;
                alpha = mEndAlpha;
            } else {
                final float tSec = currentPlayTime / 1000f;
                final float exp = (float) Math.exp(-mOmega * tSec);
                final float x0 = mStartTx - mEndTx;
                final float y0 = mStartTy - mEndTy;
                final float s2 = s * s;
                tx = mEndTx + (x0 + (mEffVelX + mOmega * x0) * tSec) * exp - s2 * mResidualX;
                ty = mEndTy + (y0 + (mEffVelY + mOmega * y0) * tSec) * exp - s2 * mResidualY;

                final float eased = CONTINUITY_DECELERATE.getInterpolation(s);
                scaleX = mStartScaleX + (mEndScaleX - mStartScaleX) * eased;
                scaleY = mStartScaleY + (mEndScaleY - mStartScaleY) * eased;

                if (mStartAlpha == mEndAlpha) {
                    alpha = mEndAlpha;
                } else {
                    final float alphaProgress = Math.max(0f, Math.min(1f,
                            (float) currentPlayTime / Math.max(1L, mAlphaDurationMs)));
                    alpha = mStartAlpha + (mEndAlpha - mStartAlpha) * alphaProgress;
                }
            }

            if (recordVelocity) {
                recordVisualState(tx, ty, scaleX, scaleY, alpha);
            }

            mWorkMatrix.reset();
            mWorkMatrix.setScale(scaleX, scaleY);
            mWorkMatrix.postTranslate(tx, ty);
            if (mPosition != null) {
                mWorkMatrix.postTranslate(mPosition.x, mPosition.y);
            }
            t.setMatrix(mLeash, mWorkMatrix, mMatrix);
            t.setAlpha(mLeash, alpha);

            if (mClipRect != null) {
                mProbeTransformation.clear();
                mReferenceAnim.getTransformation(
                        Math.min(mOrigDuration, Math.round(s * mOrigDuration)),
                        mProbeTransformation);
                applyCropAndCorners(t, mLeash, mProbeTransformation, mClipRect, mAnimClipRect,
                        mRoundedContentBounds, mWindowBottom, mCornerRadius,
                        mReferenceAnim.hasRoundedCorners());
            }
        }
    }

    private static void applyCropAndCorners(@NonNull SurfaceControl.Transaction t,
            @NonNull SurfaceControl leash, @NonNull Transformation transformation,
            @Nullable Rect clipRect, @Nullable Rect animClipRect,
            @Nullable TransitionAnimationHelper.RoundedContentPerDisplay roundedContentBounds,
            int windowBottom, float cornerRadius, boolean hasRoundedCorners) {
        if (clipRect == null || animClipRect == null) {
            return;
        }
        boolean needCrop = false;
        if (roundedContentBounds != null) {
            clipRect.bottom = Math.min(roundedContentBounds.mBounds.bottom, windowBottom);
        }

        animClipRect.set(clipRect);
        if (transformation.hasClipRect()) {
            animClipRect.intersectUnchecked(transformation.getClipRect());
            needCrop = true;
        }
        final Insets extensionInsets = Insets.min(transformation.getInsets(), Insets.NONE);
        if (!extensionInsets.equals(Insets.NONE)) {
            // Clip out any overflowing edge extension.
            animClipRect.inset(extensionInsets);
            needCrop = true;
        }
        if (cornerRadius > 0 && hasRoundedCorners) {
            // Rounded corner can only be applied if a crop is set.
            t.setCornerRadius(leash, cornerRadius);
            needCrop = true;
        }
        if (needCrop) {
            t.setWindowCrop(leash, animClipRect);
        }
    }

    /**
     * Setup some callback logic on a value-animator. This helper ensures that a value animator
     * finishes at its final fraction (1f) and that relevant callbacks are only called once.
     */
    public static ValueAnimator setupValueAnimator(ValueAnimator animator,
            ValueAnimator.AnimatorUpdateListener updateListener,
            Consumer<ValueAnimator> afterFinish) {
        return setupValueAnimator(animator, updateListener, afterFinish, null /* skipEndSnap */);
    }

    private static ValueAnimator setupValueAnimator(ValueAnimator animator,
            ValueAnimator.AnimatorUpdateListener updateListener,
            Consumer<ValueAnimator> afterFinish,
            @Nullable AtomicBoolean skipEndSnap) {
        animator.addUpdateListener(updateListener);
        animator.addListener(new AnimatorListenerAdapter() {
            // It is possible for the end/cancel to be called more than once, which may cause
            // issues if the animating surface has already been released. Track the finished
            // state here to skip duplicate callbacks. See b/252872225.
            private boolean mFinished;

            @Override
            public void onAnimationStart(Animator animation) {
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                onFinish();
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                onFinish();
            }

            private void onFinish() {
                if (mFinished) return;
                mFinished = true;
                // Apply transformation of end state in case the animation is canceled, unless
                // interrupted for a seamless handoff into the next page transition.
                if ((skipEndSnap == null || !skipEndSnap.get())
                        && animator.getAnimatedFraction() < 1f) {
                    animator.setCurrentFraction(1f);
                }
                afterFinish.accept(animator);
                // The update listener can continue to be called after the animation has ended if
                // end() is called manually again before the finisher removes the animation.
                // Remove it manually here to prevent animating a released surface.
                // See b/252872225.
                animator.removeUpdateListener(updateListener);
            }
        });
        return animator;
    }
}
