package pan.alexander.tordnscrypt.dialogs;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentController;
import androidx.fragment.app.FragmentHostCallback;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import androidx.lifecycle.ViewModelStore;
import androidx.lifecycle.ViewModelStoreOwner;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CancellationException;

import kotlinx.coroutines.CompletableJob;
import kotlinx.coroutines.JobKt;

import pan.alexander.tordnscrypt.dialogs.progressDialogs.CheckUpdatesDialog;
import pan.alexander.tordnscrypt.settings.SettingsActivity;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class ExtendedDialogFragmentTest {
    @Test public void dismissAfterSaveSurvivesRecreationAndFinishesOnResume() {
        Fixture[] fixture = new Fixture[1];
        onMain(() -> {
            fixture[0] = new Fixture();
            fixture[0].save();
            fixture[0].dialog.dismiss();
        });
        // Exceed the former three-retry deadline while the host remains stopped.
        SystemClock.sleep(500);
        onMain(() -> {
            try (Fixture current = fixture[0]) {
                assertTrue("Dismissal must not remove a retained fragment after saving", current.dialog.isAdded());
                assertEquals(current.originalWho, who(current.dialog));
                current.recreate();
                assertSame(current.dialog, current.manager().findFragmentByTag("dialog"));
                current.resume();
                assertNull(current.manager().findFragmentByTag("dialog"));
            }
        });
    }

    @Test public void dismissAllowingStateLossAlsoWaitsForSafeTransactions() {
        onMain(() -> {
            try (Fixture fixture = new Fixture()) {
                fixture.save();
                fixture.dialog.dismissAllowingStateLoss();
                fixture.manager().executePendingTransactions();
                assertTrue(fixture.dialog.isAdded());
                assertEquals(fixture.originalWho, who(fixture.dialog));
                fixture.resume();
                assertNull(fixture.manager().findFragmentByTag("dialog"));
            }
        });
    }

    @Test public void safeDismissalRemainsImmediateAndIdempotent() {
        onMain(() -> {
            try (Fixture fixture = new Fixture()) {
                fixture.dialog.dismiss();
                fixture.dialog.dismiss();
                fixture.manager().executePendingTransactions();
                assertNull(fixture.manager().findFragmentByTag("dialog"));
            }
            try (Fixture fixture = new Fixture()) {
                fixture.dialog.dismissNow();
                assertNull(fixture.manager().findFragmentByTag("dialog"));
            }
        });
    }

    @Test public void recreationWithoutDismissalKeepsTheDialog() {
        onMain(() -> {
            try (Fixture fixture = new Fixture()) {
                fixture.save();
                fixture.recreate();
                fixture.resume();
                assertSame(fixture.dialog, fixture.manager().findFragmentByTag("dialog"));
                assertEquals(fixture.originalWho, who(fixture.dialog));
            }
        });
    }

    @Test public void windowDismissalWhileStoppedRemovesOnceOnResume() {
        checkWindowDismissalWhileStopped(false, false);
    }

    @Test public void windowCancellationWhileStoppedRemovesOnceOnResume() {
        checkWindowDismissalWhileStopped(true, false);
    }

    @Test public void windowDismissalSurvivesActivityRecreation() {
        checkWindowDismissalWhileStopped(false, true);
    }

    @Test public void windowCancellationSurvivesActivityRecreation() {
        checkWindowDismissalWhileStopped(true, true);
    }

    private void checkWindowDismissalWhileStopped(boolean cancel, boolean recreate) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                new Intent(context, SettingsActivity.class))) {
            CountingDialog[] dialog = new CountingDialog[1];
            scenario.onActivity(activity -> {
                dialog[0] = new CountingDialog();
                dialog[0].showNow(activity.getSupportFragmentManager(), "window-dialog");
                assertTrue(dialog[0].requireDialog().isShowing());
            });
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.onActivity(activity -> {
                assertTrue(activity.getSupportFragmentManager().isStateSaved());
                if (cancel) {
                    dialog[0].requireDialog().cancel();
                } else {
                    dialog[0].requireDialog().dismiss();
                }
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                activity.getSupportFragmentManager().executePendingTransactions();
                assertTrue(dialog[0].isAdded());
                assertEquals(1, dialog[0].dismissCalls);
            });
            if (recreate) {
                scenario.recreate();
            }
            int[] callbacksBeforeResume = new int[1];
            scenario.onActivity(activity -> callbacksBeforeResume[0] = dialog[0].dismissCalls);
            scenario.moveToState(Lifecycle.State.RESUMED);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                activity.getSupportFragmentManager().executePendingTransactions();
                assertNull(activity.getSupportFragmentManager().findFragmentByTag("window-dialog"));
                assertEquals("Deferred removal must not repeat subclass callbacks",
                        callbacksBeforeResume[0], dialog[0].dismissCalls);
                assertNull(dialog[0].getDialog());
            });
            scenario.recreate();
            scenario.onActivity(activity -> assertNull(
                    activity.getSupportFragmentManager().findFragmentByTag("window-dialog")));
        }
    }

    @Test public void cancelledUpdateCheckDialogClosesAfterActivityRecreation() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        CompletableJob job = JobKt.Job(null);
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                new Intent(context, SettingsActivity.class))) {
            CheckUpdatesDialog[] dialog = new CheckUpdatesDialog[1];
            scenario.onActivity(activity -> {
                dialog[0] = new CheckUpdatesDialog();
                dialog[0].setCheckUpdatesTask(job);
                dialog[0].showNow(activity.getSupportFragmentManager(), "update-check");
                assertTrue(dialog[0].requireDialog().isShowing());
                ViewGroup customView = dialog[0].requireDialog().findViewById(
                        androidx.appcompat.R.id.custom);
                assertNotNull(customView);
                assertTrue(customView.getChildAt(0) instanceof ProgressBar);
                // Continuous progress animation prevents UI-idle waits on older Android.
                ((ProgressBar) customView.getChildAt(0)).setIndeterminate(false);
            });
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.onActivity(activity -> {
                assertTrue(activity.getSupportFragmentManager().isStateSaved());
                job.cancel(new CancellationException("Update check stopped"));
                dialog[0].dismiss();
                assertTrue(dialog[0].isAdded());
            });
            scenario.recreate();
            scenario.moveToState(Lifecycle.State.RESUMED);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                activity.getSupportFragmentManager().executePendingTransactions();
                assertNull(activity.getSupportFragmentManager().findFragmentByTag("update-check"));
                assertFalse(dialog[0].isAdded());
                assertNull(dialog[0].getDialog());
            });
            scenario.recreate();
            scenario.onActivity(activity -> assertNull(
                    activity.getSupportFragmentManager().findFragmentByTag("update-check")));
        } finally {
            job.cancel(new CancellationException("Test finished"));
        }
    }

    @Test public void realWindowSurvivesActivityRecreationWithoutDismissal() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (ActivityScenario<SettingsActivity> scenario = ActivityScenario.launch(
                new Intent(context, SettingsActivity.class))) {
            scenario.onActivity(activity ->
                    NotificationDialogFragment.newInstance("rotation").showNow(
                            activity.getSupportFragmentManager(), "rotation-dialog"));
            scenario.recreate();
            scenario.onActivity(activity -> {
                NotificationDialogFragment dialog = (NotificationDialogFragment)
                        activity.getSupportFragmentManager().findFragmentByTag("rotation-dialog");
                assertNotNull(dialog);
                assertTrue(dialog.requireDialog().isShowing());
                dialog.dismiss();
                activity.getSupportFragmentManager().executePendingTransactions();
            });
        }
    }

    public static final class CountingDialog extends NotificationDialogFragment {
        int dismissCalls;
        @Override public void onDismiss(@NonNull DialogInterface dialog) {
            dismissCalls++;
            super.onDismiss(dialog);
        }
    }

    private static void onMain(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private static String who(Fragment fragment) {
        try {
            Field field = Fragment.class.getDeclaredField("mWho");
            field.setAccessible(true);
            return (String) field.get(fragment);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ViewModelStore store = new ViewModelStore();
        private FragmentController controller;
        final NotificationDialogFragment dialog;
        final String originalWho;
        private Parcelable saved;

        Fixture() {
            attach();
            controller.dispatchCreate();
            dialog = (NotificationDialogFragment) NotificationDialogFragment.newInstance("restoration");
            manager().beginTransaction().add(dialog, "dialog").commitNow();
            dialog.setShowsDialog(false);
            originalWho = who(dialog);
        }

        private void attach() {
            controller = FragmentController.createController(new Host(store));
            controller.attachHost(null);
        }

        FragmentManager manager() { return controller.getSupportFragmentManager(); }

        void save() {
            try {
                Method save = FragmentManager.class.getDeclaredMethod("saveAllStateInternal");
                save.setAccessible(true);
                saved = (Parcelable) save.invoke(manager());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }

        void recreate() {
            controller.dispatchDestroy();
            attach();
            controller.restoreSaveState(saved);
            controller.dispatchCreate();
        }

        void resume() {
            controller.noteStateNotSaved();
            controller.dispatchActivityCreated();
            controller.dispatchStart();
            controller.dispatchResume();
            manager().executePendingTransactions();
        }

        @Override public void close() {
            store.clear();
            controller.dispatchDestroy();
        }
    }

    private static final class Host extends FragmentHostCallback<Context>
            implements LifecycleOwner, ViewModelStoreOwner {
        private final ViewModelStore store;
        private final LifecycleRegistry lifecycle = new LifecycleRegistry(this);
        Host(ViewModelStore store) {
            super(InstrumentationRegistry.getInstrumentation().getTargetContext(),
                    new Handler(Looper.getMainLooper()), 0);
            this.store = store;
            lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        }
        @NonNull @Override public Context onGetHost() {
            return InstrumentationRegistry.getInstrumentation().getTargetContext();
        }
        @NonNull @Override public LayoutInflater onGetLayoutInflater() {
            return LayoutInflater.from(onGetHost()).cloneInContext(onGetHost());
        }
        @NonNull @Override public Lifecycle getLifecycle() { return lifecycle; }
        @NonNull @Override public ViewModelStore getViewModelStore() { return store; }
    }
}
