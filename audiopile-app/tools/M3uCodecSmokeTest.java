import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.storage.M3uCodec;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;

public final class M3uCodecSmokeTest {
    public static void main(String[] args) throws Exception {
        M3uCodec codec = new M3uCodec();
        String input = "\uFEFF#EXTM3U\n#EXTINF:243,Massive Attack - Angel\n../Music/Angel.flac\n../Music/Airbag.flac\n";
        List<PlaylistEntry> parsed = codec.read(new StringReader(input));
        require(parsed.size() == 2, "Expected two tracks");
        require(parsed.get(0).getArtist().equals("Massive Attack"), "Artist metadata was not parsed");
        require(parsed.get(0).getDurationSeconds() == 243, "Duration metadata was not parsed");

        StringWriter writer = new StringWriter();
        codec.write(writer, Arrays.asList(parsed.get(1), parsed.get(0)));
        String output = writer.toString();
        require(output.startsWith("#EXTM3U"), "Missing extended M3U header");
        require(output.indexOf("Airbag.flac") < output.indexOf("Angel.flac"), "Order was not preserved");
        require(codec.read(new StringReader(output)).size() == 2, "Written playlist did not round-trip");
        System.out.println("M3uCodec smoke tests passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
