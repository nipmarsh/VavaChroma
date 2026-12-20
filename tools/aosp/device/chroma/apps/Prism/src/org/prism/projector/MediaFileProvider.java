package org.prism.projector;

import androidx.core.content.FileProvider;

/**
 * content:// URIs for files Prism Files hands to other apps (documents to a viewer, APKs to the system installer),
 * authority {@code org.prism.projector.files}, paths under /storage only (res/xml/media_file_paths.xml). Not exported:
 * an app reads a file only through the one-off read grant {@link FilesActivity} gives the resolved target.
 */
public class MediaFileProvider extends FileProvider {
}
