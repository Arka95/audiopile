package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.res.Resources;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Classifies the storage volume that holds the library root.
 * USB-C drives need the root data folder treated as the catalog source; SD cards behave like internal storage.
 */
public final class LibraryLocation {
    public enum Kind { INTERNAL, SD_CARD, USB_DRIVE, DISCONNECTED, OTHER }

    record Volume(String id, boolean removable, String description) {}

    /** Android's own volume labels; patterns are built from localized system format strings. */
    record Labels(@Nullable Pattern usb, @Nullable Pattern sdCard) {}

    static final String EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents";

    private LibraryLocation() {}

    public static boolean isUsbStorage(Context context, @Nullable Uri root) {
        return resolve(context, root) == Kind.USB_DRIVE;
    }

    /** Resolve the root's volume against currently mounted Android storage volumes.
     * A non-primary volume that is no longer mounted is reported as DISCONNECTED.
     */
    public static Kind resolve(Context context, @Nullable Uri root) {
        if (root == null) return Kind.OTHER;
        String documentId;
        try {
            documentId = DocumentsContract.getTreeDocumentId(root);
        } catch (IllegalArgumentException exception) {
            return Kind.OTHER;
        }
        StorageManager storage = context.getSystemService(StorageManager.class);
        List<Volume> volumes = new ArrayList<>();
        if (storage != null) {
            for (StorageVolume volume : storage.getStorageVolumes()) {
                if (volume.getUuid() == null) continue;
                String description = volume.getDescription(context);
                volumes.add(new Volume(volume.getUuid(), volume.isRemovable(), description == null ? "" : description));
            }
        }
        return classify(root.getAuthority(), documentId, volumes, systemLabels(), usbMassStorageAttached(context));
    }

    /** Pure classification of a tree document ID; descriptions decide USB versus SD card.
     * A custom filesystem label replaces Android's description, so an attached USB mass-storage device decides then.
     */
    static Kind classify(@Nullable String authority, String documentId, List<Volume> volumes,
                         Labels labels, boolean usbMassStorageAttached) {
        if (!EXTERNAL_STORAGE_AUTHORITY.equals(authority)) return Kind.OTHER;
        int separator = documentId.indexOf(':');
        if (separator <= 0) return Kind.OTHER;
        String volumeId = documentId.substring(0, separator);
        if ("primary".equalsIgnoreCase(volumeId) || "home".equalsIgnoreCase(volumeId)) return Kind.INTERNAL;
        for (Volume volume : volumes) {
            if (!volume.id().equalsIgnoreCase(volumeId)) continue;
            if (!volume.removable()) return Kind.INTERNAL;
            if (matches(labels.usb(), volume.description())) return Kind.USB_DRIVE;
            if (matches(labels.sdCard(), volume.description())) return Kind.SD_CARD;
            return usbMassStorageAttached ? Kind.USB_DRIVE : Kind.SD_CARD;
        }
        return Kind.DISCONNECTED;
    }

    /** Build a pattern accepting Android's plain and vendor-labelled descriptions for one disk type. */
    static @Nullable Pattern labelPattern(@Nullable String plain, @Nullable String labelled) {
        List<String> options = new ArrayList<>();
        if (plain != null && !plain.isBlank()) options.add(Pattern.quote(plain));
        if (labelled != null && !labelled.isBlank()) {
            String[] parts = labelled.split("%(?:1\\$)?s", -1);
            List<String> quoted = new ArrayList<>();
            for (String part : parts) quoted.add(part.isEmpty() ? "" : Pattern.quote(part));
            options.add(String.join(".+", quoted));
        }
        return options.isEmpty() ? null : Pattern.compile("(?:" + String.join("|", options) + ")");
    }

    private static boolean matches(@Nullable Pattern pattern, String description) {
        return pattern != null && pattern.matcher(description).matches();
    }

    private static Labels systemLabels() {
        return new Labels(labelPattern(systemString("storage_usb_drive"), systemString("storage_usb_drive_label")),
                labelPattern(systemString("storage_sd_card"), systemString("storage_sd_card_label")));
    }

    private static @Nullable String systemString(String name) {
        Resources resources = Resources.getSystem();
        int id = resources.getIdentifier(name, "string", "android");
        if (id == 0) return null;
        try {
            return resources.getString(id);
        } catch (Resources.NotFoundException exception) {
            return null;
        }
    }

    private static boolean usbMassStorageAttached(Context context) {
        UsbManager usb = context.getSystemService(UsbManager.class);
        if (usb == null) return false;
        try {
            for (UsbDevice device : usb.getDeviceList().values()) {
                if (device.getDeviceClass() == UsbConstants.USB_CLASS_MASS_STORAGE) return true;
                for (int index = 0; index < device.getInterfaceCount(); index++) {
                    if (device.getInterface(index).getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE) return true;
                }
            }
        } catch (RuntimeException ignored) {
            // USB host enumeration is best effort; classification then falls back to SD card behaviour.
        }
        return false;
    }
}
