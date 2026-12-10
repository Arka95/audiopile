package com.audiopile.app.data.storage;

import static org.junit.Assert.*;

import org.junit.Test;
import java.util.Map;

/** Protects captured recommendation destinations across multiple SAF playlist replacements. */
public class PlaylistRecoveryAliasTest {
    @Test public void followsEveryRewriteWithoutUsingTheDisplayName() throws Exception {
        assertEquals("latest", PlaylistRecovery.resolveAlias("original",
                Map.of("original", "rewritten", "rewritten", "latest")));
        assertEquals("deleted", PlaylistRecovery.resolveAlias("deleted", Map.of("other", "same-name")));
    }

    @Test public void selfLinksTerminateAndCyclesFailInsteadOfHanging() throws Exception {
        assertEquals("same", PlaylistRecovery.resolveAlias("same", Map.of("same", "same")));
        assertThrows(StorageException.class, () -> PlaylistRecovery.resolveAlias("a", Map.of("a", "b", "b", "a")));
    }
}
