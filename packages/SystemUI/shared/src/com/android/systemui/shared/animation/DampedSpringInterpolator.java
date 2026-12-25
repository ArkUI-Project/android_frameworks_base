/*
 * Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.shared.animation;

import android.view.animation.Interpolator;

/** A finite spring which retains the release velocity and settles at the exact endpoint. */
public final class DampedSpringInterpolator implements Interpolator {
    private final double mDurationSeconds;
    private final double mDamping;
    private final double mDecay;
    private final double mRoot;
    private final double mInitialVelocity;

    /** Uses the original spring profile for existing callers such as Launcher. */
    public DampedSpringInterpolator(float velocity, float distance, long durationMillis) {
        this(velocity, distance, durationMillis, 324f, .78f);
    }

    /** Velocity is in units/second; distance uses the same units, including its sign. */
    public DampedSpringInterpolator(float velocity, float distance, long durationMillis,
            float stiffness, float damping) {
        mDurationSeconds = Math.max(1L, durationMillis) / 1000.0;
        final double frequency = Math.sqrt(Float.isFinite(stiffness)
                ? Math.max(100f, Math.min(1500f, stiffness)) : 700f);
        mDamping = Float.isFinite(damping) ? Math.max(.5f, Math.min(1.5f, damping)) : .9f;
        mDecay = mDamping * frequency;
        mRoot = frequency * Math.sqrt(Math.abs(1.0 - mDamping * mDamping));
        final double normalizedVelocity = Math.abs(distance) > .0001f && Float.isFinite(velocity)
                ? (double) velocity / distance : 0.0;
        // The endpoint envelope itself contributes to the initial derivative.
        mInitialVelocity = Math.max(-4 * frequency, Math.min(4 * frequency, normalizedVelocity))
                - 2.0 / mDurationSeconds;
    }

    @Override
    public float getInterpolation(float fraction) {
        if (fraction <= 0f) return 0f;
        if (fraction >= 1f) return 1f;
        final double time = fraction * mDurationSeconds;
        final double remaining = 1.0 - fraction;
        return (float) (1 + remaining * remaining * response(time, false));
    }

    /** The normalized velocity in units/second at the given, uneased time fraction. */
    public float getVelocity(float fraction) {
        if (fraction >= 1f) return 0f;
        final double progress = Math.max(0f, fraction);
        final double time = progress * mDurationSeconds;
        final double remaining = 1.0 - progress;
        return (float) (remaining * remaining * response(time, true)
                - 2 * remaining / mDurationSeconds * response(time, false));
    }

    private double response(double time, boolean derivative) {
        // This is the same damped response as Launcher WindowMotion, here starting one
        // normalized unit from the target and converging to that target with no base curve.
        if (mDamping < 1.0) {
            final double sine = Math.sin(mRoot * time);
            final double cosine = Math.cos(mRoot * time);
            final double coefficient = (mInitialVelocity - mDecay) / mRoot;
            final double offset = -cosine + coefficient * sine;
            return Math.exp(-mDecay * time) * (derivative
                    ? mRoot * (sine + coefficient * cosine) - mDecay * offset : offset);
        }
        if (mDamping > 1.0) {
            final double slow = -mDecay + mRoot;
            final double fast = -mDecay - mRoot;
            final double coefficient = (mInitialVelocity + fast) / (slow - fast);
            final double slowTerm = coefficient * Math.exp(slow * time);
            final double fastTerm = (-1 - coefficient) * Math.exp(fast * time);
            return derivative ? slow * slowTerm + fast * fastTerm : slowTerm + fastTerm;
        }
        final double slope = mInitialVelocity - mDecay;
        final double offset = -1 + slope * time;
        return Math.exp(-mDecay * time) * (derivative ? slope - mDecay * offset : offset);
    }
}
