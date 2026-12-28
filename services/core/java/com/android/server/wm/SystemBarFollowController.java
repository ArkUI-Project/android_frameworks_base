/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package com.android.server.wm;

import static android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD;
import static android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN;
import static android.view.Display.DEFAULT_DISPLAY;
import static android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
import static android.view.WindowManager.TRANSIT_CLOSE;
import static android.view.WindowManager.TRANSIT_CHANGE;
import static android.view.WindowManager.TRANSIT_FLAG_IS_RECENTS;
import static android.view.WindowManager.TRANSIT_OPEN;
import static android.view.WindowManager.TRANSIT_TO_BACK;
import static android.view.WindowManager.TRANSIT_TO_FRONT;

import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.os.HandlerExecutor;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Slog;
import android.util.proto.ProtoOutputStream;
import android.view.SurfaceControl;
import android.view.WindowInsets;
import android.window.TransitionInfo;

import com.android.internal.arkui.SystemBarFollowSettings;

import java.io.PrintWriter;
import java.util.ArrayList;

/** Bar visuals inherit the app leash transform; input windows always stay on the display. */
final class SystemBarFollowController {
    private static final long STATUS_ATTACH_FADE_IN_MS = 200L;
    private static final long STATUS_RESTORE_FADE_IN_MS = 220L;

    private final WindowManagerService mService;
    private boolean mHideImeBar;
    private int mGeneration;
    private SurfaceControl mFadingHandle;
    private SurfaceControl mFadingStatusSurface;
    private int mStatusFadeGeneration;
    private Session mActiveSession;
    // Only the current owner can move the real bar. A queued transition can fit its empty
    // container immediately, but must wait for both its first frame and the owner's finish.
    private Session mStatusSession;
    private Session mPendingStatusSession;
    private IBinder mExpandedShadeToken;

    SystemBarFollowController(WindowManagerService service) { mService = service; }

    void systemReady() {
        // A recents transition remains alive while its card is idle. Only the trusted animation
        // owner can tell us when that card settles or starts expanding again.
        mService.mContext.registerReceiverForAllUsers(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                synchronized (mService.mGlobalLock) {
                    if (getSendingUserId() == mService.mCurrentUserId) {
                        boolean running = intent.getBooleanExtra("running", false);
                        if (mActiveSession != null && mActiveSession.recents) {
                            mActiveSession.setAnimating(running);
                        }
                        if (mStatusSession != null && mStatusSession.recents) {
                            mStatusSession.setStatusAnimating(running);
                        }
                        if (mPendingStatusSession != null && mPendingStatusSession.recents) {
                            mPendingStatusSession.setStatusAnimating(running);
                        }
                    }
                }
            }
        }, new IntentFilter("org.arkui.action.SYSTEM_BAR_FOLLOW_MOTION"),
                android.Manifest.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS,
                mService.mH, Context.RECEIVER_EXPORTED);
        IntentFilter resetFilter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        resetFilter.addAction(Intent.ACTION_USER_SWITCHED);
        mService.mContext.registerReceiverForAllUsers(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                synchronized (mService.mGlobalLock) {
                    if (Intent.ACTION_USER_SWITCHED.equals(intent.getAction())) {
                        refreshImeBarSetting();
                    }
                    restoreStatusBar();
                    cancelFade();
                }
            }
        }, resetFilter, null, mService.mH, Context.RECEIVER_NOT_EXPORTED);
        ContentObserver observer = new ContentObserver(mService.mH) {
            @Override public void onChange(boolean selfChange) {
                synchronized (mService.mGlobalLock) {
                    if (mStatusSession != null && (mService.getAnimationScale(1) == 0
                            || !SystemBarFollowSettings.statusEnabled(
                                    mStatusSession.display.getDisplayUiContext(),
                                    mService.mCurrentUserId))) {
                        restoreStatusBar();
                    }
                }
            }
        };
        mService.mContext.getContentResolver().registerContentObserver(Settings.System.getUriFor(
                Settings.System.ARKUI_STATUS_BAR_FOLLOW), false, observer,
                android.os.UserHandle.USER_ALL);
        mService.mContext.getContentResolver().registerContentObserver(Settings.Global.getUriFor(
                Settings.Global.TRANSITION_ANIMATION_SCALE), false, observer);
        mService.mContext.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ARKUI_HIDE_IME_BAR), false,
                new ContentObserver(mService.mH) {
                    @Override public void onChange(boolean selfChange) {
                        synchronized (mService.mGlobalLock) {
                            refreshImeBarSetting();
                        }
                    }
                }, android.os.UserHandle.USER_ALL);
        synchronized (mService.mGlobalLock) {
            refreshImeBarSetting();
        }
    }

    private void refreshImeBarSetting() {
        boolean hide = Settings.Secure.getIntForUser(mService.mContext.getContentResolver(),
                Settings.Secure.ARKUI_HIDE_IME_BAR, 0, mService.mCurrentUserId) != 0;
        if (mHideImeBar == hide) return;
        mHideImeBar = hide;
        DisplayContent display = mService.getDefaultDisplayContentLocked();
        if (display != null) {
            display.getInsetsPolicy().updateBarControlTarget(display.mCurrentFocus);
            display.getInsetsStateController().notifyInsetsChanged();
        }
    }

    boolean hideImeBar(DisplayContent display) {
        return mHideImeBar && display.getDisplayId() == DEFAULT_DISPLAY
                && SystemBarFollowSettings.isGestureNavigation(display.getDisplayUiContext());
    }

    /** Called under the WM lock after validating the default display's shade window. */
    void onNotificationShadeExpanded(IBinder token, boolean expanded) {
        mExpandedShadeToken = expanded ? token : null;
        // The shade header uses display coordinates. Neither an in-flight app nor a queued
        // transition may keep moving the original bar underneath it. A collapse must not
        // bring an old app's transform back, even if recents sends a late motion callback.
        if (expanded) restoreStatusBar();
    }

    boolean isShadeExpanded(DisplayContent display) {
        if (mExpandedShadeToken == null) return false;
        // SystemUI can replace its window without delivering the final collapse callback.
        WindowState shade = display.getDisplayPolicy().getNotificationShade();
        return shade != null && shade.getWindowToken() == mExpandedShadeToken;
    }

    Session start(TransitionInfo info, SurfaceControl.Transaction start,
            SurfaceControl.Transaction finish, SurfaceControl.Transaction cleanup) {
        DisplayContent display = mService.mRoot.getDisplayContent(DEFAULT_DISPLAY);
        if (display == null || display.isKeyguardLocked()
                || display.getAsyncRotationController() != null
                || mService.getAnimationScale(1) == 0) return null;
        Context context = display.getDisplayUiContext();
        int user = mService.mCurrentUserId;
        boolean navigation = SystemBarFollowSettings.navigationEnabled(context, user);
        boolean status = !isShadeExpanded(display)
                && SystemBarFollowSettings.statusEnabled(context, user);
        if (!navigation && !status) return null;

        for (TransitionInfo.Change change : info.getChanges()) {
            var task = change.getTaskInfo();
            int mode = change.getMode();
            if (task == null || task.displayId != DEFAULT_DISPLAY
                    || task.getActivityType() != ACTIVITY_TYPE_STANDARD
                    || task.getWindowingMode() != WINDOWING_MODE_FULLSCREEN
                    || (mode != TRANSIT_OPEN && mode != TRANSIT_TO_FRONT
                            && mode != TRANSIT_CLOSE && mode != TRANSIT_TO_BACK)
                    || change.getStartRotation() != change.getEndRotation()) continue;
            WindowContainer<?> container = WindowContainer.fromBinder(
                    change.getContainer().asBinder());
            Task app = container == null ? null : container.asTask();
            boolean closing = mode == TRANSIT_CLOSE || mode == TRANSIT_TO_BACK;
            WindowState window = findWindowForTransition(app, closing);
            if (window == null) continue;
            Rect bounds = closing ? change.getStartAbsBounds() : change.getEndAbsBounds();
            if (bounds.isEmpty()) continue;

            cancelFade();
            Session session = new Session(++mGeneration, user, display, navigation,
                    (window.mAttrs.insetsFlags.appearance & APPEARANCE_LIGHT_NAVIGATION_BARS) != 0,
                    (info.getFlags() & TRANSIT_FLAG_IS_RECENTS) != 0, closing, app);
            mActiveSession = session;
            if (mPendingStatusSession != null) {
                mPendingStatusSession.statusRevoked = true;
                mPendingStatusSession = null;
            }
            try {
                WindowState statusWindow = display.getDisplayPolicy().getStatusBar();
                if (status && window.isRequestedVisible(WindowInsets.Type.statusBars())
                        && statusWindow != null
                        && statusWindow.mToken != null
                        && statusWindow.mToken.getAnimationLeash() == null
                        && statusWindow.mToken.getSurfaceControl() != null) {
                    session.attachStatusBar(statusWindow.mToken, change.getLeash(), bounds, start);
                }
                if (navigation && window.isRequestedVisible(WindowInsets.Type.navigationBars())) {
                    SurfaceControl handle = makeHandle(display, change.getLeash(), bounds.width(),
                            bounds.height(), session.dark, start, "ArkUI following gesture handle");
                    session.surfaces.add(handle);
                    session.followingHandle = handle;
                    finish.reparent(handle, null);
                    cleanup.reparent(handle, null);
                } else {
                    session.navigation = false;
                }
                session.addStatusBarTarget(info, change, bounds);
                return session;
            } catch (RuntimeException e) {
                Slog.w("SystemBarFollow", "Cannot create transition visuals", e);
                // attachStatusBar may already have written its reparent into the start
                // transaction. Override it in that same transaction if a later allocation fails.
                if (mStatusSession == session) session.writeStatusBarRestore(start);
                session.remove();
                return null;
            }
        }
        return null;
    }

    static WindowState findWindowForTransition(Task task, boolean closing) {
        if (task == null) return null;
        if (closing) {
            // The outgoing activity still supplies the bars while its visible window closes.
            ActivityRecord top = task.getTopMostActivity();
            WindowState window = top == null ? null : top.findMainWindow(false);
            if (window != null && window.isVisibleNow()) return window;
        }

        // A launch alias can remain above the displayed activity until the transition finishes.
        ActivityRecord activity = task.getTopNonFinishingActivity();
        WindowState window = activity == null ? null : activity.findMainWindow(false);
        if (window == null && activity != null) window = activity.findMainWindow();
        if (window != null) return window;

        // A windowless launch activity must not obscure the app already drawing below it.
        activity = task.getActivity(
                r -> !r.finishing && r.findMainWindow(false) != null);
        if (activity != null) return activity.findMainWindow(false);

        if (closing) {
            // Finishing the last activity still needs the visible app's bar visibility/appearance.
            activity = task.getActivity(r -> {
                WindowState appWindow = r.findMainWindow(false);
                return r.finishing && appWindow != null && appWindow.isVisibleNow();
            });
            if (activity != null) return activity.findMainWindow(false);
        }

        // A cold launch may not have added its real app window yet.
        activity = task.getActivity(r -> !r.finishing && r.findMainWindow() != null);
        return activity == null ? null : activity.findMainWindow();
    }

    private void restoreStatusBar() {
        if (mPendingStatusSession != null) {
            mPendingStatusSession.statusRevoked = true;
            mPendingStatusSession = null;
        }
        try (var transaction = mService.mTransactionFactory.get()) {
            boolean dirty = false;
            if (mFadingStatusSurface != null) {
                cancelStatusBarFade(transaction);
                dirty = true;
            }
            if (mStatusSession != null) {
                mStatusSession.revokeStatusBar(transaction);
                dirty = true;
            }
            if (dirty) transaction.apply();
        }
    }

    private void cancelStatusBarFade(SurfaceControl.Transaction transaction) {
        if (mFadingStatusSurface == null) return;
        SurfaceControl surface = mFadingStatusSurface;
        mFadingStatusSurface = null;
        mService.mSurfaceAnimationRunner.onAnimationCancelled(surface);
        if (surface.isValid()) transaction.setAlpha(surface, 1f);
    }

    private void startStatusBarFadeIn(SurfaceControl target, long baseDurationMs,
            SurfaceControl.Transaction transaction) {
        if (target == null || !target.isValid()) return;
        // Fade the real bar, not a short-lived app container. A handoff can then preserve
        // the current alpha and remaining animation without sampling or restarting it.
        if (mFadingStatusSurface == target) return;
        cancelStatusBarFade(transaction);
        long duration = Math.round(baseDurationMs * mService.getAnimationScale(1));
        if (duration <= 0) {
            transaction.setAlpha(target, 1f);
            return;
        }
        mFadingStatusSurface = target;
        final int generation = ++mStatusFadeGeneration;
        mService.mSurfaceAnimationRunner.startAnimation(new LocalAnimationAdapter.AnimationSpec() {
            @Override public long getDuration() { return duration; }
            @Override public void apply(SurfaceControl.Transaction t, SurfaceControl leash, long time) {
                float progress = Math.min(1f, time / (float) Math.max(1L, duration));
                float inv = 1f - progress;
                t.setAlpha(leash, 1f - inv * inv * inv);
            }
            @Override public void dump(PrintWriter pw, String prefix) {
                pw.println(prefix + "ArkUI status bar follow fade-in");
            }
            @Override public void dumpDebugInner(ProtoOutputStream proto) { }
        }, target, transaction, () -> mService.mH.post(() -> {
            synchronized (mService.mGlobalLock) {
                // The same token can already be running a newer fade.
                if (mStatusFadeGeneration == generation && mFadingStatusSurface == target) {
                    mFadingStatusSurface = null;
                }
            }
        }));
    }

    private SurfaceControl makeHandle(DisplayContent display, SurfaceControl parent,
            int width, int height, boolean dark, SurfaceControl.Transaction transaction,
            String name) {
        float density = display.getDisplayUiContext().getResources().getDisplayMetrics().density;
        int handleWidth = Math.min(width, Math.round(108 * density));
        int handleHeight = Math.max(1, Math.round(4 * density));
        SurfaceControl handle = mService.makeSurfaceBuilder().setName(name).setParent(parent)
                .setColorLayer().setCallsite("SystemBarFollowController.makeHandle").build();
        float color = dark ? .08f : .95f;
        transaction.setColor(handle, new float[] {color, color, color})
                .setWindowCrop(handle, handleWidth, handleHeight)
                .setCornerRadius(handle, handleHeight / 2f)
                .setPosition(handle, (width - handleWidth) / 2f,
                        Math.max(0, height - Math.round(10 * density) - handleHeight))
                .setLayer(handle, Integer.MAX_VALUE).show(handle);
        return handle;
    }

    private void cancelFade() {
        if (mFadingHandle == null) return;
        SurfaceControl handle = mFadingHandle; mFadingHandle = null;
        mService.mSurfaceAnimationRunner.onAnimationCancelled(handle);
        try (var transaction = new SurfaceControl.Transaction()) {
            transaction.remove(handle).apply();
        }
        handle.release();
    }

    private void startFade(SurfaceControl handle, DisplayContent display, int user,
            SurfaceControl.Transaction transaction, Runnable finished) {
        long duration = Math.round(SystemBarFollowSettings.fadeDuration(
                display.getDisplayUiContext(), user) * mService.getAnimationScale(1));
        mService.mSurfaceAnimationRunner.startAnimation(new LocalAnimationAdapter.AnimationSpec() {
            @Override public long getDuration() { return duration; }
            @Override public void apply(SurfaceControl.Transaction t, SurfaceControl leash, long time) {
                float progress = Math.min(1f, time / (float) Math.max(1, duration));
                t.setAlpha(leash, (1 - progress) * (1 - progress));
            }
            @Override public void dump(PrintWriter pw, String prefix) {
                pw.println(prefix + "ArkUI gesture handle fade");
            }
            @Override public void dumpDebugInner(ProtoOutputStream proto) { }
        }, handle, transaction, finished);
    }

    final class Session {
        final int generation, user;
        final DisplayContent display;
        final boolean dark, recents, closing;
        final Task statusTask;
        final ArrayList<SurfaceControl> surfaces = new ArrayList<>();
        boolean navigation;
        SurfaceControl followingHandle;
        boolean followingHandleFading;
        WindowToken statusToken;
        SurfaceControl statusSurface;
        SurfaceControl statusAppLeash;
        SurfaceControl followingStatus;
        // The last fitted container, kept only until this transition's first frame commits.
        SurfaceControl inheritedStatus;
        int statusRotation;
        boolean statusStarted;
        boolean statusRestored;
        boolean statusNeedsFade;
        boolean statusMotionRunning = true;
        boolean statusRevoked;

        Session(int generation, int user, DisplayContent display, boolean navigation, boolean dark,
                boolean recents, boolean closing, Task statusTask) {
            this.generation = generation; this.user = user; this.display = display;
            this.navigation = navigation; this.dark = dark; this.recents = recents;
            this.closing = closing; this.statusTask = statusTask;
        }

        void attachStatusBar(WindowToken token, SurfaceControl appLeash, Rect bounds,
                SurfaceControl.Transaction start) {
            statusToken = token;
            statusSurface = token.getSurfaceControl();
            statusAppLeash = appLeash;
            statusRotation = display.getRotation();
            followingStatus = mService.makeSurfaceBuilder()
                    .setName("ArkUI following original status bar").setParent(appLeash)
                    .setContainerLayer().setCallsite("SystemBarFollowController.attachStatusBar")
                    .build();
            surfaces.add(followingStatus);
            // Only the existing status bar is moved. Its real window keeps drawing and receiving
            // the foreground app's contrast updates; no second set of glyphs stays on the display.
            start.setPosition(followingStatus, -bounds.left, -bounds.top)
                    .setLayer(followingStatus, Integer.MAX_VALUE - 1)
                    .show(followingStatus);
            // Shell may merge the old finish with the next start. A pre-recorded restore in
            // either finish or cleanup would expose a full-width bar before WM can hand it
            // off. Decide its final parent in remove(), once the successor is known.
            if (mStatusSession == null) {
                mStatusSession = this;
                start.reparent(statusSurface, followingStatus).setLayer(statusSurface, 0);
                if (mFadingStatusSurface != statusSurface) {
                    cancelStatusBarFade(start);
                    statusNeedsFade = !closing;
                    start.setAlpha(statusSurface, statusNeedsFade ? 0f : 1f);
                }
            } else {
                mPendingStatusSession = this;
                statusRestored = true;
            }
            // Replay latest motion intent and fade the attached status bar in once presented.
            start.addTransactionCommittedListener(new HandlerExecutor(mService.mH), () -> {
                synchronized (mService.mGlobalLock) {
                    if (followingStatus == null || !followingStatus.isValid()) return;
                    statusStarted = true;
                    if (mStatusSession != this) return;
                    try (var transaction = mService.mTransactionFactory.get()) {
                        updateStatusBarMotion(transaction);
                        transaction.apply();
                    }
                }
            });
        }

        void addStatusBarTarget(TransitionInfo info, TransitionInfo.Change app, Rect bounds) {
            if (followingStatus == null) return;
            // The animation owner changes its crop every frame. A child non-app target lets it
            // fit the existing full-width bar into that crop without moving or copying pixels.
            // This is a second handle to the same container, not a mirrored Surface.
            TransitionInfo.Change bar = new TransitionInfo.Change(null,
                    new SurfaceControl(followingStatus, "ArkUI original status bar target"));
            bar.setParent(app.getContainer());
            // An opening target has its geometry ready but is still waiting for the real bar.
            // Let the animation owner avoid capturing that temporarily empty container.
            bar.setMode(mPendingStatusSession == this ? TRANSIT_OPEN : TRANSIT_CHANGE);
            bar.setFlags(TransitionInfo.FLAG_IS_SYSTEM_WINDOW | TransitionInfo.FLAG_NO_ANIMATION
                    | TransitionInfo.FLAG_ARKUI_STATUS_BAR_FOLLOW);
            Rect source = new Rect(0, 0, bounds.width(), bounds.height());
            bar.setStartAbsBounds(source);
            bar.setEndAbsBounds(source);
            bar.setDisplayId(DEFAULT_DISPLAY, DEFAULT_DISPLAY);
            bar.setRotation(app.getStartRotation(), app.getEndRotation());
            info.addChange(bar);
        }

        private void writeStatusBarRestore(SurfaceControl.Transaction transaction) {
            if (statusToken == null || statusSurface == null || !statusSurface.isValid()) return;
            SurfaceControl animationLeash = statusToken.getAnimationLeash();
            if (animationLeash != null && animationLeash.isValid()) {
                // Rotation or keyguard can take control after this session started. Preserve that
                // newer animator's ownership rather than pulling its real window out of its leash.
                transaction.reparent(statusSurface, animationLeash)
                        .setLayer(statusSurface, 0)
                        .setAlpha(statusSurface, 1f);
                return;
            }
            SurfaceControl parent = statusToken.getParentSurfaceControl();
            if (parent == null || !parent.isValid()) return;
            transaction.reparent(statusSurface, parent);
            SurfaceControl relative = statusToken.getLastRelativeLayer();
            if (relative != null && relative.isValid()) {
                transaction.setRelativeLayer(statusSurface, relative, statusToken.getLastLayer());
            } else {
                transaction.setLayer(statusSurface, statusToken.getLastLayer());
            }
            if (mFadingStatusSurface != statusSurface) transaction.setAlpha(statusSurface, 1f);
        }

        private boolean canFadeStatusBarRestore() {
            return statusToken != null
                    && statusSurface != null && statusSurface.isValid()
                    && statusToken.getAnimationLeash() == null
                    && !isShadeExpanded(display)
                    && !display.isKeyguardLocked() && !display.isRemoved()
                    && display.getAsyncRotationController() == null
                    && user == mService.mCurrentUserId
                    && mService.getAnimationScale(1) != 0
                    && SystemBarFollowSettings.statusEnabled(display.getDisplayUiContext(), user);
        }

        void restoreStatusBar(SurfaceControl.Transaction transaction, boolean fadeIn) {
            if (followingStatus == null || mStatusSession != this) return;
            statusNeedsFade = false;
            if (!canFadeStatusBarRestore()) {
                cancelStatusBarFade(transaction);
            } else if (fadeIn && !statusRestored) {
                startStatusBarFadeIn(statusSurface, STATUS_RESTORE_FADE_IN_MS, transaction);
            }
            writeStatusBarRestore(transaction);
            if (followingStatus.isValid()) transaction.hide(followingStatus);
            releaseInheritedStatus(transaction);
            statusRestored = true;
        }

        void revokeStatusBar(SurfaceControl.Transaction transaction) {
            statusRevoked = true;
            statusMotionRunning = false;
            restoreStatusBar(transaction, false);
        }

        private boolean canFollowStatusBar() {
            return mStatusSession == this && isStatusBarValid();
        }

        private boolean isStatusBarValid() {
            return !statusRevoked
                    && followingStatus != null && followingStatus.isValid()
                    && statusSurface != null && statusSurface.isValid()
                    && statusAppLeash != null && statusAppLeash.isValid()
                    && statusToken != null && statusToken.getSurfaceControl() == statusSurface
                    && statusToken.getParent() != null && statusToken.getDisplayContent() == display
                    && statusToken.getAnimationLeash() == null
                    && !isShadeExpanded(display)
                    && !display.isKeyguardLocked() && !display.isRemoved()
                    && display.getAsyncRotationController() == null
                    && display.getRotation() == statusRotation
                    && user == mService.mCurrentUserId && mService.getAnimationScale(1) != 0
                    && SystemBarFollowSettings.statusEnabled(display.getDisplayUiContext(), user);
        }

        private void takeStatusBarFrom(Session previous, SurfaceControl.Transaction transaction) {
            if (!previous.statusRestored && previous.statusSurface == statusSurface) {
                // Finish can precede the new start callback. Keep the *visible* parent even
                // across several interruptions, never an intermediate empty container.
                inheritedStatus = previous.inheritedStatus != null
                        ? previous.inheritedStatus : previous.followingStatus;
                previous.inheritedStatus = null;
                previous.surfaces.remove(inheritedStatus);
                statusRestored = false;
                statusNeedsFade = previous.statusNeedsFade;
            } else {
                previous.restoreStatusBar(transaction, false);
            }
            mStatusSession = this;
            if (statusStarted) updateStatusBarMotion(transaction);
        }

        private void releaseInheritedStatus(SurfaceControl.Transaction transaction) {
            if (inheritedStatus == null) return;
            if (inheritedStatus.isValid()) transaction.remove(inheritedStatus);
            inheritedStatus = null;
        }

        private void updateStatusBarMotion(SurfaceControl.Transaction transaction) {
            if (!canFollowStatusBar()) {
                revokeStatusBar(transaction);
                return;
            }
            if (!statusMotionRunning) {
                restoreStatusBar(transaction, true);
                return;
            }
            if (statusRestored || inheritedStatus != null) {
                transaction.reparent(statusSurface, followingStatus)
                        .setLayer(statusSurface, 0)
                        .show(followingStatus);
                releaseInheritedStatus(transaction);
            }
            if (statusNeedsFade || statusRestored) {
                startStatusBarFadeIn(statusSurface, STATUS_ATTACH_FADE_IN_MS, transaction);
            }
            statusNeedsFade = false;
            statusRestored = false;
        }

        void remove() {
            remove(false);
        }

        private void remove(boolean fadeInStatusRestore) {
            if (mActiveSession == this) mActiveSession = null;
            if (followingHandle != null) {
                mService.mSurfaceAnimationRunner.onAnimationCancelled(followingHandle);
                followingHandle = null;
            }
            try (var transaction = mService.mTransactionFactory.get()) {
                if (mPendingStatusSession == this) mPendingStatusSession = null;
                if (mStatusSession == this) {
                    final Session next = mPendingStatusSession;
                    mPendingStatusSession = null;
                    if (next != null && next.isStatusBarValid()) {
                        next.takeStatusBarFrom(this, transaction);
                    } else {
                        restoreStatusBar(transaction, fadeInStatusRestore && !statusRevoked);
                        mStatusSession = null;
                    }
                }
                statusRevoked = true;
                statusMotionRunning = false;
                for (SurfaceControl surface : surfaces) {
                    if (surface.isValid()) transaction.remove(surface);
                }
                transaction.apply();
            }
            followingStatus = null;
            statusSurface = null;
            statusAppLeash = null;
            statusToken = null;
            for (SurfaceControl surface : surfaces) surface.release();
            surfaces.clear();
        }

        void setStatusAnimating(boolean running) {
            if (statusRevoked || statusMotionRunning == running) return;
            statusMotionRunning = running;
            if (!statusStarted || mStatusSession != this) return;
            try (var transaction = mService.mTransactionFactory.get()) {
                updateStatusBarMotion(transaction);
                transaction.apply();
            }
        }

        void setAnimating(boolean running) {
            if (followingHandle == null || !followingHandle.isValid()) return;
            if (!running && followingHandleFading) return;
            mService.mSurfaceAnimationRunner.onAnimationCancelled(followingHandle);
            followingHandleFading = !running;
            try (var transaction = new SurfaceControl.Transaction()) {
                if (running) transaction.setAlpha(followingHandle, 1);
                else startFade(followingHandle, display, user, transaction, () -> { });
                transaction.apply();
            }
        }

        void finish() {
            final boolean taskStillVisible = statusTask != null && statusTask.isAttached()
                    && statusTask.isVisibleRequested();
            final boolean fadeInRestore = (closing && !recents) || (recents && !taskStillVisible);
            remove(fadeInRestore);
            if (!navigation || generation != mGeneration || user != mService.mCurrentUserId
                    || display.isKeyguardLocked() || display.isRemoved()
                    || !SystemBarFollowSettings.navigationEnabled(display.getDisplayUiContext(), user)
                    || mService.getAnimationScale(1) == 0) return;
            WindowState nav = display.getDisplayPolicy().getNavigationBar();
            if (nav == null || !nav.isVisible() || nav.getSurfaceControl() == null) return;
            cancelFade();
            try (var transaction = new SurfaceControl.Transaction()) {
                SurfaceControl handle = makeHandle(display, nav.getSurfaceControl(),
                        nav.getFrame().width(), nav.getFrame().height(), dark, transaction,
                        "ArkUI fading gesture handle");
                mFadingHandle = handle;
                startFade(handle, display, user, transaction, () -> mService.mH.post(() -> {
                    synchronized (mService.mGlobalLock) {
                        if (mFadingHandle == handle) cancelFade();
                    }
                }));
                transaction.apply();
            } catch (RuntimeException e) {
                Slog.w("SystemBarFollow", "Cannot finish gesture handle fade", e);
                cancelFade();
            }
        }
    }
}
