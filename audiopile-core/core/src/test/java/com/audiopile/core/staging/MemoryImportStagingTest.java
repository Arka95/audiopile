package com.audiopile.core.staging;

import com.audiopile.core.interfaces.IImportStaging;

/** Runs the staging contract against the in-memory implementation. */
public class MemoryImportStagingTest extends ImportStagingContractTest {
    @Override protected IImportStaging create() {
        return new MemoryImportStaging();
    }
}
