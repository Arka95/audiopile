package com.audiopile.core.interfaces;

import com.audiopile.core.model.ImportProgress;

/** Receives progress snapshots while a playlist is imported. */
public interface IProgressListener {
    void update(ImportProgress progress);
}
