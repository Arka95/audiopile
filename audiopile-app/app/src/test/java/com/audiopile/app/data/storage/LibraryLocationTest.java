package com.audiopile.app.data.storage;

import static com.audiopile.app.data.storage.LibraryLocation.Kind.*;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;

/** Volume classification: only USB-C drives are distinguished; SD cards behave like internal storage. */
public class LibraryLocationTest {
    private static final String AUTHORITY = LibraryLocation.EXTERNAL_STORAGE_AUTHORITY;
    private static final LibraryLocation.Labels LABELS = new LibraryLocation.Labels(
            LibraryLocation.labelPattern("USB drive", "%1$s USB drive"),
            LibraryLocation.labelPattern("SD card", "%1$s SD card"));

    private static LibraryLocation.Kind classify(String documentId, String description, boolean usbAttached) {
        return LibraryLocation.classify(AUTHORITY, documentId,
                List.of(new LibraryLocation.Volume("1A2B-3C4D", true, description)), LABELS, usbAttached);
    }

    @Test public void primaryStorageIsInternal() {
        assertEquals(INTERNAL, classify("primary:Audiopile", "", true));
    }

    @Test public void androidDiskDescriptionsDecideUsbOrSdCard() {
        assertEquals(USB_DRIVE, classify("1A2B-3C4D:Audiopile", "USB drive", false));
        assertEquals(USB_DRIVE, classify("1a2b-3c4d:Audiopile", "SanDisk USB drive", false));
        assertEquals(SD_CARD, classify("1A2B-3C4D:Audiopile", "Samsung SD card", true));
    }

    @Test public void customVolumeLabelFallsBackToAttachedUsbMassStorage() {
        assertEquals(USB_DRIVE, classify("1A2B-3C4D:Audiopile", "MUSIC", true));
        assertEquals(SD_CARD, classify("1A2B-3C4D:Audiopile", "MUSIC", false));
    }

    @Test public void unmountedVolumeIsDisconnectedAndOtherProvidersAreOther() {
        assertEquals(DISCONNECTED, classify("9999-0000:Audiopile", "USB drive", true));
        assertEquals(OTHER, LibraryLocation.classify("com.example.cloud", "1A2B-3C4D:Audiopile",
                List.of(), LABELS, true));
    }
}
