package org.prism.projector.core;

/** One row of the file browser. */
public final class FileEntry {
    public final String path;
    public final String name;
    public final boolean dir;
    public final long size;
    public final long modifiedMs;

    public FileEntry(String path, String name, boolean dir, long size, long modifiedMs) {
        this.path = path;
        this.name = name;
        this.dir = dir;
        this.size = size;
        this.modifiedMs = modifiedMs;
    }
}
