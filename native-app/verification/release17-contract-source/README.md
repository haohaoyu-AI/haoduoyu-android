# Pinned website source evidence

Eight text-only source files were fetched through the connected GitHub repository API at commit 5044ed66af80f9593879453d23c88c3851a06f12 of haohaoyu-AI/haoduoyu-web. Each UTF-8 byte sequence was checked against its returned Git blob SHA-1; manifest.json also records SHA-256, byte count and the exact source URL.

The existing release policy in the desktop audit pins this commit. This is code-contract evidence, not a fresh production deployment, production-data or live-write test. No credentials or user records are included.

Key deltas: templates support separate archived-list GET and archive/restore POST with version CAS; todo notes are included in full snapshots and updated through their own PATCH sharing the todo version; note PUT registers new custom labels atomically, and v3 reads default to the category builtin if no explicit label-set override exists.
