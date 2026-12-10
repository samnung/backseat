package app.carapp.child.core

import app.carapp.child.library.LibraryBuilder
import app.carapp.child.library.VideoFile

/** One scan result, indexed for lookups. */
internal class Catalog(val files: List<VideoFile>) {
    val byId: Map<String, VideoFile> = files.associateBy { it.id }

    /** For each video id, the ids of its section in the order the library shows them. */
    val sectionOrder: Map<String, List<String>> =
        LibraryBuilder.build(files, emptyMap(), emptySet(), null, 0).sections
            .flatMap { section ->
                val ids = section.videos.map { it.id }
                ids.map { it to ids }
            }
            .toMap()
}
