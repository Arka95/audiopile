package com.audiopile.app.data.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.importing.PlaylistPublication;
import com.audiopile.app.importing.RemoteTrack;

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

    @Test
    public void preservesPlaylistAndOccurrenceDirectivesThroughReorderingAndRemoval() throws Exception {
        String source = "#EXTM3U custom-header\n#PLAYLIST:Road trip\n#CUSTOM-PLAYLIST:keep\n"
                + "#EXTINF:42 tvg-id=\"one\",Artist - One\n#TRACK-CUSTOM:first\n../Music/Same.mp3\n"
                + "#AUDIOPILE-KEY:second\n#EXTINF:43,Artist - Two\n#TRACK-CUSTOM:second\n"
                + "../Music/Same.mp3\n#trailing comment\n";
        M3uCodec.Document document = codec.readDocument(new StringReader(source));
        StringWriter reordered = new StringWriter();
        codec.writeDocument(reordered, document.withEntries(
                List.of(document.entries().get(1), document.entries().get(0))));
        M3uCodec.Document reread = codec.readDocument(new StringReader(reordered.toString()));

        assertTrue(reordered.toString().startsWith("#EXTM3U custom-header"));
        assertTrue(reordered.toString().contains("#PLAYLIST:Road trip"));
        assertTrue(reordered.toString().contains("#CUSTOM-PLAYLIST:keep"));
        assertTrue(reordered.toString().contains("#EXTINF:42 tvg-id=\"one\",Artist - One"));
        assertTrue(reordered.toString().endsWith("#trailing comment" + System.lineSeparator()));
        assertTrue(reread.entries().get(0).getM3uDirectives().contains("#TRACK-CUSTOM:second"));
        assertTrue(reread.entries().get(1).getM3uDirectives().contains("#TRACK-CUSTOM:first"));

        StringWriter removed = new StringWriter();
        codec.writeDocument(removed, reread.withEntries(List.of(reread.entries().get(1))));
        assertTrue(removed.toString().contains("#TRACK-CUSTOM:first"));
        assertTrue(!removed.toString().contains("#TRACK-CUSTOM:second"));
        assertTrue(removed.toString().contains("#trailing comment"));
    }

    @Test
    public void retainsEmptyPlaylistDirectivesWhenAddingTheFirstSong() throws Exception {
        M3uCodec.Document document = codec.readDocument(
                new StringReader("#EXTM3U\n#PLAYLIST:Empty\n#CUSTOM:keep\n"));
        StringWriter output = new StringWriter();
        codec.writeDocument(output, document.withEntries(List.of(PlaylistEntry.fromPath("../Music/New.mp3"))));

        assertTrue(output.toString().contains("#PLAYLIST:Empty"));
        assertTrue(output.toString().contains("#CUSTOM:keep"));
        assertEquals("../Music/New.mp3", codec.read(new StringReader(output.toString())).get(0).getPath());
    }

    @Test
    public void publicationAttributionKeepsExistingOccurrenceDirectives() throws Exception {
        M3uCodec.Document document = codec.readDocument(new StringReader(
                "#EXTM3U\n#PLAYLIST:Imported\n#EXTINF:7,Song\n#CUSTOM-TRACK:keep\n../Music/Song.mp3\n"));
        RemoteTrack track = new RemoteTrack("id", "Song", "", "", 0, 7, "");
        CatalogSong song = CatalogSong.pending("source:1", "source", track)
                .completed("url", "../Music/Song.mp3");
        List<PlaylistEntry> updated = PlaylistPublication.appendMissing(document.entries(), List.of(song));
        StringWriter output = new StringWriter();
        codec.writeDocument(output, document.withEntries(updated));

        M3uCodec.Document reread = codec.readDocument(new StringReader(output.toString()));
        assertEquals("source:1", reread.entries().get(0).getImportKey());
        assertTrue(reread.entries().get(0).getM3uDirectives().contains("#CUSTOM-TRACK:keep"));
        assertTrue(output.toString().contains("#PLAYLIST:Imported"));
    }
}
