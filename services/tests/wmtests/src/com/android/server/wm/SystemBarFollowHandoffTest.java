/*
 * Copyright (C) 2026 The ArkUI Project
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

package com.android.server.wm;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Rect;
import android.os.Binder;
import android.platform.test.annotations.Presubmit;
import android.provider.Settings;
import android.view.SurfaceControl;

import androidx.test.filters.SmallTest;

import com.android.internal.util.test.FakeSettingsProvider;
import com.android.server.testutils.StubTransaction;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;
import org.mockito.ArgumentCaptor;

/** Controls the ordering of Shell commits, WM finishes and recents motion callbacks. */
@SmallTest
@Presubmit
public class SystemBarFollowHandoffTest {
    @Rule public final TestRule mSettings = FakeSettingsProvider.rule();

    private final SurfaceControl.Transaction mTransaction = spy(StubTransaction.class);
    private final WindowManagerService mWm = mock(WindowManagerService.class);
    private final DisplayContent mDisplay = mock(DisplayContent.class);
    private final WindowToken mToken = mock(WindowToken.class);
    private final SurfaceControl mBar = new MockSurfaceControlBuilder().build();
    private final SurfaceControl mDisplayParent = new MockSurfaceControlBuilder().build();
    private final SystemBarFollowController mController = new SystemBarFollowController(mWm);

    @Before
    public void setUp() {
        WindowTestsBase.setFieldValue(mWm, "mGlobalLock", new WindowManagerGlobalLock());
        WindowTestsBase.setFieldValue(mWm, "mH", mock(WindowManagerService.H.class));
        mWm.mSurfaceAnimationRunner = mock(SurfaceAnimationRunner.class);
        mWm.mTransactionFactory = () -> mTransaction;
        when(mWm.makeSurfaceBuilder()).thenAnswer(invocation -> new MockSurfaceControlBuilder());
        when(mWm.getAnimationScale(1)).thenReturn(1f);

        final Context context = mock(Context.class);
        final ContentResolver resolver = mock(ContentResolver.class);
        when(resolver.acquireProvider(Settings.AUTHORITY))
                .thenReturn(new FakeSettingsProvider().getIContentProvider());
        when(context.getContentResolver()).thenReturn(resolver);
        when(mDisplay.getDisplayUiContext()).thenReturn(context);
        when(mToken.getDisplayContent()).thenReturn(mDisplay);
        when(mToken.getParent()).thenReturn(mDisplay);
        when(mToken.getSurfaceControl()).thenReturn(mBar);
        when(mToken.getParentSurfaceControl()).thenReturn(mDisplayParent);
    }

    @Test
    public void testCommittedRecentsTakesOverLaunchWithoutDisplayFrameOrSecondFade() {
        final var launch = new StatusTransition(false /* closing */, false /* recents */);
        final SurfaceControl oldParent = launch.session.followingStatus;
        verify(launch.start).setAlpha(mBar, 0f);
        launch.commit();
        verify(mWm.mSurfaceAnimationRunner).startAnimation(any(), eq(mBar), any(), any());

        final var recents = new StatusTransition(true /* closing */, true /* recents */);
        recents.commit();
        verify(recents.start, never()).reparent(eq(mBar), any());
        clearInvocations(mTransaction, mWm.mSurfaceAnimationRunner);
        launch.session.finish();
        recents.session.setStatusAnimating(true);

        verify(mTransaction).reparent(mBar, recents.session.followingStatus);
        verify(mTransaction).remove(oldParent);
        verify(mTransaction, never()).reparent(mBar, mDisplayParent);
        verify(mTransaction, never()).setAlpha(eq(mBar), anyFloat());
        verify(mWm.mSurfaceAnimationRunner, never()).onAnimationCancelled(mBar);
        verify(mWm.mSurfaceAnimationRunner, never()).startAnimation(any(), any(), any(), any());
        recents.session.remove();
    }

    @Test
    public void testRapidReopenRetainsLastFittedBarUntilLatestStartCommits() {
        final var close = new StatusTransition(true /* closing */, false /* recents */);
        close.commit();
        final SurfaceControl oldParent = close.session.followingStatus;
        final var reopen = new StatusTransition(false /* closing */, false /* recents */);
        final SurfaceControl skippedParent = reopen.session.followingStatus;
        clearInvocations(mTransaction);
        close.session.finish();
        final var gesture = new StatusTransition(true /* closing */, true /* recents */);
        reopen.session.finish();
        reopen.commit(); // The superseded callback arrives out of order.

        verify(mTransaction, never()).reparent(eq(mBar), any());
        verify(mTransaction, never()).remove(oldParent);
        verify(mTransaction).remove(skippedParent);
        gesture.commit();
        verify(mTransaction).reparent(mBar, gesture.session.followingStatus);
        verify(mTransaction).remove(oldParent);
        verify(mTransaction, never()).setAlpha(eq(mBar), anyFloat());
        verify(mWm.mSurfaceAnimationRunner, never()).startAnimation(any(), any(), any(), any());
        gesture.session.remove();
    }

    @Test
    public void testCancelledHandoffRestoresBarAndReleasesBothParents() {
        final var close = new StatusTransition(true /* closing */, false /* recents */);
        close.commit();
        final SurfaceControl oldParent = close.session.followingStatus;
        final var reopen = new StatusTransition(false /* closing */, false /* recents */);
        final SurfaceControl newParent = reopen.session.followingStatus;
        clearInvocations(mTransaction);
        close.session.finish();
        reopen.session.remove();
        reopen.commit();

        verify(mTransaction).reparent(mBar, mDisplayParent);
        verify(mTransaction).setAlpha(mBar, 1f);
        verify(mTransaction).remove(oldParent);
        verify(mTransaction).remove(newParent);
        verify(mTransaction, never()).reparent(mBar, newParent);
    }

    @Test
    public void testShadeDuringHandoffRevokesLateStartAndStopsFade() {
        final Binder token = new Binder();
        final DisplayPolicy policy = mock(DisplayPolicy.class);
        final WindowState shade = mock(WindowState.class);
        when(mDisplay.getDisplayPolicy()).thenReturn(policy);
        when(policy.getNotificationShade()).thenReturn(shade);
        when(shade.getWindowToken()).thenReturn(token);
        final var launch = new StatusTransition(false /* closing */, false /* recents */);
        launch.commit();
        final SurfaceControl oldParent = launch.session.followingStatus;
        final var gesture = new StatusTransition(true /* closing */, true /* recents */);
        launch.session.finish();
        clearInvocations(mTransaction);
        mController.onNotificationShadeExpanded(token, true);

        verify(mWm.mSurfaceAnimationRunner).onAnimationCancelled(mBar);
        verify(mTransaction).remove(oldParent);
        verify(mTransaction).reparent(mBar, mDisplayParent);
        mController.onNotificationShadeExpanded(token, false);
        gesture.commit();
        gesture.session.setStatusAnimating(true);
        verify(mTransaction, never()).reparent(mBar, gesture.session.followingStatus);
        gesture.session.remove();
    }

    @Test
    public void testReopenDuringRestoreKeepsFadeInProgress() {
        final var close = new StatusTransition(true /* closing */, false /* recents */);
        close.commit();
        close.session.finish();
        verify(mWm.mSurfaceAnimationRunner).startAnimation(any(), eq(mBar), any(), any());

        final var reopen = new StatusTransition(false /* closing */, false /* recents */);
        reopen.commit();
        verify(reopen.start, never()).setAlpha(eq(mBar), anyFloat());
        verify(mWm.mSurfaceAnimationRunner, never()).onAnimationCancelled(mBar);
        verify(mWm.mSurfaceAnimationRunner).startAnimation(any(), eq(mBar), any(), any());
        reopen.session.remove();
    }

    @Test
    public void testLaunchInterruptedBeforeFirstCallbackStillFadesInExactlyOnce() {
        final var launch = new StatusTransition(false /* closing */, false /* recents */);
        final var gesture = new StatusTransition(true /* closing */, true /* recents */);
        launch.session.finish();
        gesture.commit();
        launch.commit();

        verify(mTransaction).reparent(mBar, gesture.session.followingStatus);
        verify(mWm.mSurfaceAnimationRunner).startAnimation(any(), eq(mBar), any(), any());
        gesture.session.remove();
    }

    @Test
    public void testStaleFadeCallbackCannotClearNewFadeOnSameSurface() {
        final var first = new StatusTransition(false /* closing */, false /* recents */);
        first.commit();
        final var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(mWm.mSurfaceAnimationRunner).startAnimation(
                any(), eq(mBar), any(), callback.capture());
        final Binder shade = new Binder();
        final DisplayPolicy policy = mock(DisplayPolicy.class);
        when(mDisplay.getDisplayPolicy()).thenReturn(policy);
        mController.onNotificationShadeExpanded(shade, true);
        first.session.remove();
        mController.onNotificationShadeExpanded(shade, false);

        final var second = new StatusTransition(false /* closing */, false /* recents */);
        second.commit();
        callback.getValue().run();
        final var posted = ArgumentCaptor.forClass(Runnable.class);
        verify(mWm.mH).post(posted.capture());
        posted.getValue().run();
        mController.onNotificationShadeExpanded(shade, true);
        verify(mWm.mSurfaceAnimationRunner, times(2)).onAnimationCancelled(mBar);
        second.session.remove();
    }

    @Test
    public void testRepeatedRecentsMotionDoesNotResetAlpha() {
        final var recents = new StatusTransition(true /* closing */, true /* recents */);
        recents.commit();
        recents.session.setStatusAnimating(false);
        clearInvocations(mTransaction);
        recents.session.setStatusAnimating(false);
        recents.session.setStatusAnimating(true);
        recents.session.setStatusAnimating(true);

        verify(mTransaction).reparent(mBar, recents.session.followingStatus);
        verify(mTransaction, never()).setAlpha(eq(mBar), anyFloat());
        verify(mWm.mSurfaceAnimationRunner).startAnimation(any(), eq(mBar), any(), any());
        recents.session.remove();
    }

    /** Delivers the start commit independently of the preceding transition's finish. */
    private final class StatusTransition {
        final SurfaceControl.Transaction start = spy(StubTransaction.class);
        final SystemBarFollowController.Session session;
        final SurfaceControl.TransactionCommittedListener listener;

        StatusTransition(boolean closing, boolean recents) {
            session = mController.new Session(1, mWm.mCurrentUserId, mDisplay,
                    false /* navigation */, false /* dark */, recents, closing, null);
            session.attachStatusBar(mToken,
                    new MockSurfaceControlBuilder().build(), new Rect(0, 0, 1080, 2400), start);
            final var captor = ArgumentCaptor.forClass(
                    SurfaceControl.TransactionCommittedListener.class);
            verify(start).addTransactionCommittedListener(any(), captor.capture());
            listener = captor.getValue();
        }

        void commit() {
            listener.onTransactionCommitted();
        }
    }
}
