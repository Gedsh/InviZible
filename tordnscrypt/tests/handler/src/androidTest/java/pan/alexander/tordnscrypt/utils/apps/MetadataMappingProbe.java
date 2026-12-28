package pan.alexander.tordnscrypt.utils.apps;

import android.os.Looper;
import java.lang.reflect.Field;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;

/** Observes real mapper reads without adding a production test hook. */
public final class MetadataMappingProbe {
    public final AtomicInteger reads = new AtomicInteger();
    public final AtomicInteger mainThreadReads = new AtomicInteger();

    public InstalledApp watch(InstalledApp app) {
        Set<String> names = app.names;
        Set<String> observed = Collections.unmodifiableSet(new AbstractSet<String>() {
            @Override public int size() { return names.size(); }
            @Override public Iterator<String> iterator() {
                reads.incrementAndGet();
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadReads.incrementAndGet();
                }
                return names.iterator();
            }
        });
        try {
            // The replacement remains immutable; only iteration is observed.
            Field field = InstalledApp.class.getDeclaredField("names");
            field.setAccessible(true);
            field.set(app, observed);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return app;
    }

    public void reset() {
        reads.set(0);
        mainThreadReads.set(0);
    }
}
