/*
 * Modified by the ArkUI Project in 2026 for native small-window support.
 * Copyright (C) 2024 The Nameless-AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.wm.shell.popupview;

import static android.view.WindowManager.TRANSIT_CHANGE;

import android.app.WindowConfiguration;
import android.content.Context;
import android.graphics.Rect;
import android.util.Slog;
import android.view.SurfaceControl;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.AnimationUtils;
import android.view.animation.ClipRectAnimation;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;
import android.window.TransitionInfo;

import com.android.internal.arkui.SmallWindowSettings;
import com.android.wm.shell.popupview.PopUpViewTransitionAnimationAdapter;
import com.android.wm.shell.shared.TransitionUtil;

import java.util.ArrayList;
import java.util.List;

class PopUpViewTransitionAnimationSpec {

    private static final String TAG = "PopUpViewTransitionAnimationSpec";

    static final long ANIMATION_DURATION_MODE_CHANGING = 380L;
    static final long ANIMATION_DURATION_TO_BACK = 210L;

    static final long CHANGE_ANIMATION_DURATION = 380L;
    static final long CHANGE_ANIMATION_FADE_DURATION = 110L;
    static final long CHANGE_ANIMATION_FADE_OFFSET = 0L;

    static final long LAUNCH_FROM_RECENTS_ANIMATION_DURATION = 380L;

    private static final long HYPER_OS_EXPAND_DURATION = 420L;
    private static final long HYPER_OS_MINIMIZE_DURATION = 360L;
    private static final long HYPER_OS_CLOSE_DURATION = 220L;
    private static final Interpolator HYPER_OS_INTERPOLATOR =
            new PathInterpolator(.16f, 1f, .30f, 1f);
    private static final Interpolator FLYME_FLUID_INTERPOLATOR =
            new PathInterpolator(0.16f, 1.0f, 0.30f, 1.0f);
    private static final Interpolator FLYME_EXIT_INTERPOLATOR =
            new PathInterpolator(0.22f, 0.85f, 0.36f, 1.0f);

    private final Context mContext;

    private final LinearInterpolator mLinearInterpolator = new LinearInterpolator();

    static final Interpolator INTERPOLATOR_TO_BACK = FLYME_EXIT_INTERPOLATOR;
    static final Interpolator INTERPOLATOR_MODE_CHANGING = FLYME_FLUID_INTERPOLATOR;
    static final Interpolator INTERPOLATOR_MODE_CHANGING_FAST = FLYME_FLUID_INTERPOLATOR;
    static final Interpolator INTERPOLATOR_SCALE_BOUNCE = new PathInterpolator(0.2f, 1.6f, 0.35f, 1.05f);
    static final Interpolator INTERPOLATOR_SCALE_SMOOTH = FLYME_EXIT_INTERPOLATOR;
    static final Interpolator INTERPOLATOR_PIN_TO_PIN = FLYME_FLUID_INTERPOLATOR;

    private final Interpolator mFastOutExtraSlowInInterpolator;

    private float mTransitionAnimationScaleSetting = 1f;

    PopUpViewTransitionAnimationSpec(Context context) {
        mContext = context;
        mFastOutExtraSlowInInterpolator = AnimationUtils.loadInterpolator(context,
                android.R.interpolator.fast_out_extra_slow_in);
    }

    void setAnimScaleSetting(float scale) {
        mTransitionAnimationScaleSetting = scale;
    }

    Animation createFadeOutAnimation(TransitionInfo.Change change) {
        final boolean hyperOs = SmallWindowSettings.isHyperOsMode(mContext);
        final long duration = (long) ((hyperOs ? HYPER_OS_CLOSE_DURATION
                : ANIMATION_DURATION_TO_BACK) * mTransitionAnimationScaleSetting);
        final Interpolator closeInterpolator = hyperOs ? HYPER_OS_INTERPOLATOR
                : FLYME_EXIT_INTERPOLATOR;
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(closeInterpolator);
        final AlphaAnimation alphaAnimation = new AlphaAnimation(1.0f, 0.0f);
        alphaAnimation.setInterpolator(closeInterpolator);
        alphaAnimation.setDuration(duration);
        animationSet.addAnimation(alphaAnimation);

        final float startScale = change.mPopUpView.mStartScale;
        final float endScale = startScale * (hyperOs ? .78f : .86f);
        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);
        scaleAnimation.setInterpolator(closeInterpolator);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final float density = mContext.getResources().getDisplayMetrics().density;
        final float offsetX = change.mPopUpView.mWindowCrop.width() * (startScale - endScale) / 2f;
        final float offsetY = change.mPopUpView.mWindowCrop.height() * (startScale - endScale) / 2f
                - (hyperOs ? 20f : 12f) * density;
        final TranslateAnimation translateAnimation = new TranslateAnimation(
                change.mPopUpView.mStartPos.x, change.mPopUpView.mStartPos.x + offsetX,
                change.mPopUpView.mStartPos.y, change.mPopUpView.mStartPos.y + offsetY);
        translateAnimation.setInterpolator(closeInterpolator);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    List<PopUpViewTransitionAnimationAdapter> createChangeAnimationAdapters(TransitionInfo info, SurfaceControl.Transaction t) {
        final ArrayList<PopUpViewTransitionAnimationAdapter> adapters = new ArrayList<>();
        final Rect rect = new Rect();
        for (TransitionInfo.Change change : info.getChanges()) {
            if ((change.getFlags() & android.window.TransitionInfo.FLAG_POP_UP_VIEW) != 0
                    && change.getMode() == TRANSIT_CHANGE &&
                    !change.getStartAbsBounds().equals(change.getEndAbsBounds())) {
                rect.union(change.getStartAbsBounds());
                rect.union(change.getEndAbsBounds());
                final Animation[] animations = createChangeBoundsChangeAnimations(change, rect);
                final SurfaceControl leash = getOrCreateScreenshot(change, change, t);
                final TransitionInfo.Root root = TransitionUtil.getRootFor(change, info);
                if (leash != null) {
                    adapters.add(new PopUpViewTransitionAnimationAdapter.SnapshotAdapter(animations[0], change, leash));
                } else {
                    Slog.e(TAG, "Failed to take screenshot for change=" + change);
                }
                adapters.add(new PopUpViewTransitionAnimationAdapter.BoundsChangeAdapter(animations[1], change, root));
            }
        }
        return adapters;
    }

    Animation createLaunchFromRecentsAnimation(TransitionInfo.Change change) {
        final boolean hyperOs = SmallWindowSettings.isHyperOsMode(mContext);
        final Interpolator interpolator = hyperOs ? HYPER_OS_INTERPOLATOR
                : INTERPOLATOR_MODE_CHANGING;
        final long duration = (long) ((hyperOs ? HYPER_OS_EXPAND_DURATION
                : LAUNCH_FROM_RECENTS_ANIMATION_DURATION) * mTransitionAnimationScaleSetting);
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(interpolator);
        final AlphaAnimation alphaAnimation = new AlphaAnimation(1.0f, 1.0f);
        alphaAnimation.setDuration(duration);
        animationSet.addAnimation(alphaAnimation);

        final float startScale = change.mPopUpView.mStartScale;
        final float endScale = change.mPopUpView.mEndScale;
        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);
        scaleAnimation.setInterpolator(interpolator);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final TranslateAnimation translateAnimation = new TranslateAnimation(change.mPopUpView.mStartPos.x,
                change.mPopUpView.mEndPos.x, change.mPopUpView.mStartPos.y, change.mPopUpView.mEndPos.y);
        translateAnimation.setInterpolator(interpolator);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    Animation createAnimation(TransitionInfo.Change change) {
        final boolean hyperOs = SmallWindowSettings.isHyperOsMode(mContext);
        final boolean minimizing = change.getTaskInfo() != null
                && WindowConfiguration.isPinnedExtWindowMode(
                        change.getTaskInfo().getWindowingMode());
        final Interpolator interpolator = hyperOs ? HYPER_OS_INTERPOLATOR
                : INTERPOLATOR_MODE_CHANGING;
        final long modeDuration = hyperOs
                ? (minimizing ? HYPER_OS_MINIMIZE_DURATION : HYPER_OS_EXPAND_DURATION)
                : ANIMATION_DURATION_MODE_CHANGING;
        final long duration = (long) (modeDuration * mTransitionAnimationScaleSetting);
        final AnimationSet animationSet = new AnimationSet(false);
        animationSet.setInterpolator(interpolator);

        final float startScale = change.mPopUpView.mStartScale;
        final float endScale = change.mPopUpView.mEndScale;

        final ScaleAnimation scaleAnimation = new ScaleAnimation(startScale, endScale, startScale, endScale);

        // Scale and position must use the same clock and curve: otherwise the
        // apparent centre keeps moving after translation has already finished.
        scaleAnimation.setInterpolator(interpolator);
        scaleAnimation.setDuration(duration);
        animationSet.addAnimation(scaleAnimation);

        final TranslateAnimation translateAnimation = new TranslateAnimation(change.mPopUpView.mStartPos.x,
                change.mPopUpView.mEndPos.x, change.mPopUpView.mStartPos.y, change.mPopUpView.mEndPos.y);
        translateAnimation.setInterpolator(interpolator);
        translateAnimation.setDuration(duration);
        animationSet.addAnimation(translateAnimation);

        animationSet.initialize(0, 0, change.mPopUpView.mAppBounds.width(), change.mPopUpView.mAppBounds.height());
        return animationSet;
    }

    private Animation[] createChangeBoundsChangeAnimations(TransitionInfo.Change change, Rect rect) {
        final boolean hyperOs = SmallWindowSettings.isHyperOsMode(mContext);
        final Rect endBounds = change.getEndAbsBounds();
        final Rect startBounds = change.mPopUpView.mStartDragBounds;
        final float width = (float) Math.max(1, startBounds.width())
                / Math.max(1, endBounds.width());
        final float height = (float) Math.max(1, startBounds.height())
                / Math.max(1, endBounds.height());
        final long duration = (long) ((hyperOs ? HYPER_OS_EXPAND_DURATION
                : CHANGE_ANIMATION_DURATION) * mTransitionAnimationScaleSetting);

        final AnimationSet snapshot = new AnimationSet(false);
        final AlphaAnimation fade = new AlphaAnimation(1f, 0f);
        fade.setDuration((long) (CHANGE_ANIMATION_FADE_DURATION * mTransitionAnimationScaleSetting));
        fade.setStartOffset((long) (CHANGE_ANIMATION_FADE_OFFSET * mTransitionAnimationScaleSetting));
        snapshot.addAnimation(fade);
        final ScaleAnimation snapshotScale = new ScaleAnimation(
                1f / width, 1f / width, 1f / height, 1f / height);
        snapshotScale.setDuration(duration);
        snapshot.addAnimation(snapshotScale);
        snapshot.initialize(startBounds.width(), startBounds.height(),
                endBounds.width(), endBounds.height());

        final AnimationSet content = new AnimationSet(true);
        content.setInterpolator(hyperOs ? HYPER_OS_INTERPOLATOR : INTERPOLATOR_MODE_CHANGING);
        final ScaleAnimation scale = new ScaleAnimation(width, 1f, height, 1f);
        scale.setDuration(duration);
        content.addAnimation(scale);
        final TranslateAnimation translate = new TranslateAnimation(
                startBounds.left - endBounds.left, 0f, startBounds.top - endBounds.top, 0f);
        translate.setDuration(duration);
        content.addAnimation(translate);
        final Rect startCrop = new Rect(startBounds);
        final Rect endCrop = new Rect(endBounds);
        startCrop.offsetTo(0, 0);
        endCrop.offsetTo(0, 0);
        final ClipRectAnimation crop = new ClipRectAnimation(startCrop, endCrop);
        crop.setDuration(duration);
        content.addAnimation(crop);
        content.initialize(startBounds.width(), startBounds.height(), rect.width(), rect.height());
        return new Animation[]{snapshot, content};
    }

    private SurfaceControl getOrCreateScreenshot(TransitionInfo.Change change,
            TransitionInfo.Change change2, SurfaceControl.Transaction t) {
        final SurfaceControl snapshot = change.getSnapshot();
        if (snapshot != null) {
            t.reparent(snapshot, change2.getLeash());
        }
        return snapshot;
    }
}
