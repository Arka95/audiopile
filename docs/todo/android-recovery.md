# Android recovery follow-up

| Issue | Scope and acceptance |
|---|---|
| Missing downloaded audio | Catalog and tracker hits currently trust recorded paths, so a deleted file can be counted as reused. Design a confined existence check and recovery policy that distinguishes missing files from inaccessible providers, preserves checkpoints on transient errors, and tests both cases before changing reuse behavior. |
