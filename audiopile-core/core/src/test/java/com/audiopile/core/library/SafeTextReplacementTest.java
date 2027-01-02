package com.audiopile.core.library;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.*;
/** Exercises staged replacement and recovery with a fault-injecting provider. */
public class SafeTextReplacementTest {
    @Test public void partialWritesAndRenameFailuresPreservePreviousContent() throws Exception {
        Fake files = new Fake();
        files.contents.put("list.m3u", bytes("old"));
        SafeTextReplacement<Node> replacement = new SafeTextReplacement<>(files);
        files.partial = true;
        assertThrows(IOException.class, () -> replacement.write("list.m3u", bytes("new")));
        assertArrayEquals(bytes("old"), files.contents.get("list.m3u"));
        files.partial = false;
        files.failPublish = true;
        assertThrows(IOException.class, () -> replacement.write("list.m3u", bytes("new")));
        assertArrayEquals(bytes("old"), files.contents.get("list.m3u"));
        assertEquals(1, files.contents.size());
    }

    @Test public void interruptedReplacementRecoversAndSuccessfulWritePublishes() throws Exception {
        Fake files = new Fake();
        files.contents.put(".audiopile-previous-list.m3u", bytes("old"));
        SafeTextReplacement<Node> replacement = new SafeTextReplacement<>(files);
        replacement.recover("list.m3u");
        assertArrayEquals(bytes("old"), files.contents.get("list.m3u"));
        replacement.write("list.m3u", bytes("new"));
        assertArrayEquals(bytes("new"), files.contents.get("list.m3u"));
        assertEquals(1, files.contents.size());
    }

    @Test public void recoveringOneNameLeavesOtherInterruptedDocumentsAlone() throws Exception {
        Fake files = new Fake();
        files.contents.put(".audiopile-previous-Favourites.m3u", bytes("favourites"));
        files.contents.put(".audiopile-previous-Favourites.m3u8", bytes("alternate"));
        files.contents.put(".audiopile-previous-Other.m3u", bytes("other"));
        SafeTextReplacement<Node> replacement = new SafeTextReplacement<>(files);

        replacement.recover("Favourites.m3u");
        replacement.recover("Favourites.m3u8");

        assertArrayEquals(bytes("favourites"), files.contents.get("Favourites.m3u"));
        assertArrayEquals(bytes("alternate"), files.contents.get("Favourites.m3u8"));
        assertArrayEquals(bytes("other"), files.contents.get(".audiopile-previous-Other.m3u"));
    }

    @Test public void interruptionBeforePublishRestoresPreviousDocument() throws Exception {
        Fake files = new Fake();
        files.contents.put("list.m3u", bytes("old"));
        files.interruptBackup = true;
        try {
            assertThrows(IOException.class, () -> new SafeTextReplacement<>(files).write("list.m3u", bytes("new")));
            assertArrayEquals(bytes("old"), files.contents.get("list.m3u"));
            assertEquals(1, files.contents.size());
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void providerErrorAfterPublishingDoesNotDeleteThePublishedDocument() {
        Fake files = new Fake();
        files.contents.put("list.m3u", bytes("old"));
        files.throwAfterPublish = true;
        assertThrows(IOException.class, () -> new SafeTextReplacement<>(files).write("list.m3u", bytes("new")));
        assertArrayEquals(bytes("new"), files.contents.get("list.m3u"));
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static final class Node {
        String name;
        Node(String name) { this.name = name; }
    }

    private static final class Fake implements SafeTextReplacement.IFiles<Node> {
        final Map<String, byte[]> contents = new HashMap<>();
        boolean partial;
        boolean failPublish;
        boolean interruptBackup;
        boolean throwAfterPublish;
        public Node find(String name) { return contents.containsKey(name) ? new Node(name) : null; }
        public Node create(String name) { contents.put(name, new byte[0]); return new Node(name); }
        public String name(Node file) { return file.name; }
        public void write(Node file, byte[] bytes) { contents.put(file.name, partial ? new byte[0] : bytes); }
        public byte[] read(Node file) { return contents.get(file.name); }
        public boolean rename(Node file, String name) throws IOException {
            if (failPublish && file.name.startsWith(".pending-")) return false;
            boolean publish = file.name.startsWith(".pending-");
            contents.put(name, contents.remove(file.name));
            file.name = name;
            if (interruptBackup && name.startsWith(".audiopile-previous-")) Thread.currentThread().interrupt();
            if (publish && throwAfterPublish) throw new IOException("Provider reported an error after rename.");
            return true;
        }
        public void delete(Node file) { contents.remove(file.name); }
    }
}
