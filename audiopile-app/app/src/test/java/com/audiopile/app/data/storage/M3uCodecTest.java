package com.audiopile.app.data.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

public final class M3uCodecTest {
    private final M3uCodec codec = new M3uCodec();

    @Test
    public void preservesImportOccurrenceMarkersAcrossEditingSerialization() throws Exception {
        List<PlaylistEntry> entries = List.of(
                new PlaylistEntry("../Music/track.mp3", "Track", "Artist", 120, "remote:1"));
        StringWriter output = new StringWriter();
        codec.write(output, entries);
        assertEquals("remote:1", codec.read(new StringReader(output.toString())).get(0).getImportKey());
    }

    @Test
    public void read_parsesBomCommentsMetadataAndRelativePaths() throws Exception {
        String source = "\uFEFF#EXTM3U\n"
                + "# an ordinary comment\n"
                + "#EXTINF:243,Massive Attack - Angel\n"
                + "../Music/Massive Attack/Mezzanine/01 - Angel.flac\n"
                + "../Music/Radiohead/OK Computer/01 - Airbag.flac\n";

        List<PlaylistEntry> entries = codec.read(new StringReader(source));

        assertEquals(2, entries.size());
        assertEquals("Massive Attack", entries.get(0).getArtist());
        assertEquals("Angel", entries.get(0).getTitle());
        assertEquals(243L, entries.get(0).getDurationSeconds());
        assertEquals("01 - Airbag", entries.get(1).getTitle());
    }

    @Test
    public void write_preservesOrderingAndProducesExtendedM3u() throws Exception {
        List<PlaylistEntry> entries = List.of(
                new PlaylistEntry("../Music/B.flac", "B", "Artist", 12),
                PlaylistEntry.fromPath("../Music/A.flac"));
        StringWriter output = new StringWriter();

        codec.write(output, entries);

        String value = output.toString();
        assertTrue(value.startsWith("#EXTM3U"));
        assertTrue(value.indexOf("../Music/B.flac") < value.indexOf("../Music/A.flac"));
        assertTrue(value.contains("#EXTINF:12,Artist - B"));
    }
}
