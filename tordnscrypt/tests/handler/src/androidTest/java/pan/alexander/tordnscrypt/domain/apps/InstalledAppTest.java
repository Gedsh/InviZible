package pan.alexander.tordnscrypt.domain.apps;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper;

@RunWith(AndroidJUnit4.class)
public final class InstalledAppTest {
    @Test public void metadataCopiesAndProtectsSharedUidNamesAndPackages() {
        Set<String> names = new HashSet<>(Arrays.asList("Second", "First"));
        Set<String> packages = new HashSet<>(Arrays.asList("example.first", "example.second"));
        InstalledApp app = new InstalledApp(10001, "example.first", names, packages,
                false, true, false, false, 0);
        names.clear();
        packages.clear();
        assertEquals("First, Second", app.toString());
        assertEquals(2, app.packages.size());
        try {
            app.names.clear();
            fail("Names must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(2, app.names.size());
        }
        try {
            app.packages.add("example.unrelated");
            fail("Packages must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(2, app.packages.size());
        }
    }

    @Test public void emptySnapshotsAreAlwaysIncomplete() {
        assertFalse(new InstalledAppsSnapshot(Collections.emptyList(), true).complete);
        assertFalse(new InstalledAppsSnapshot(Collections.emptyList(), true, 3).complete);
    }

    @Test public void snapshotDoesNotShareItsSourceList() {
        InstalledApp app = InstalledAppMapper.fromApplicationData(new ApplicationData());
        List<InstalledApp> source = new ArrayList<>(Collections.singletonList(app));
        InstalledAppsSnapshot snapshot = new InstalledAppsSnapshot(source, true, 3);
        source.clear();
        assertSame(app, snapshot.apps.get(0));
        assertEquals(3, snapshot.revision);
        try {
            snapshot.apps.clear();
            fail("Snapshot list must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(1, snapshot.apps.size());
        }
    }

    @Test public void presentationMappingPreservesMetadataWithoutIconsOrSelections() {
        ApplicationData row = new ApplicationData("First", "example.first", 1010001,
                new android.graphics.drawable.ColorDrawable(android.graphics.Color.RED),
                true, true, true, true, true, 10);
        row.addName("Second");
        row.getPackages().add("example.second");
        InstalledApp metadata = InstalledAppMapper.fromApplicationData(row);
        ApplicationData copy = InstalledAppMapper.fromInstalledApp(metadata);
        assertTrue(row.hasSameMetadata(copy));
        assertNull(copy.getIcon());
        assertFalse(copy.getActive());
        copy.addName("Edited");
        copy.getPackages().clear();
        assertEquals("First, Second", metadata.toString());
        assertEquals(2, metadata.packages.size());
    }

    @Test public void labelsPreserveEmptyNamesAndEqualityDetectsMetadataChanges() {
        ApplicationData row = new ApplicationData("", "example.app", 10001,
                null, false, true, false, false, false, 0);
        row.addName("Second");
        InstalledApp metadata = InstalledAppMapper.fromApplicationData(row);
        assertEquals(row.toString(), metadata.toString());
        assertEquals(metadata, InstalledAppMapper.fromApplicationData(row));
        ApplicationData disabled = new ApplicationData("", "example.app", 10001,
                null, false, true, false, true, false, 0);
        disabled.addName("Second");
        assertNotEquals(metadata, InstalledAppMapper.fromApplicationData(disabled));
        row.getPackages().add("example.sibling");
        assertNotEquals(metadata, InstalledAppMapper.fromApplicationData(row));
    }
}
