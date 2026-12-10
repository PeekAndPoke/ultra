package io.peekandpoke.ultra.depot.domain

import io.peekandpoke.ultra.datetime.MpInstant
import io.peekandpoke.ultra.depot.repos.DepotRepository

/**
 * Definition of a depot file
 */
sealed interface DepotItem {

    companion object {
        /** The order of every listing: by [name], compared as strings; a folder before a file of the same name. */
        val nameOrder: Comparator<DepotItem> = compareBy<DepotItem> { it.name }.thenBy { it !is Folder }
    }

    interface Folder : DepotItem

    interface File : DepotItem {
        /** The size of the file in bytes */
        val size: Long?

        /** Gets the content of the file */
        suspend fun getContent(): DepotContent
    }

    /** The bucket the file belongs to */
    val repo: DepotRepository<*>

    /** The path of the item */
    val path: String

    /** Get the path to the parent item */
    val parentPath: String get() = repo.getParentPath(path)

    /** The name of the item */
    val name: String

    /** When was the file last modified */
    val lastModifiedAt: MpInstant?

    /** Fully qualifying uri of the file */
    val uri: DepotUri get() = DepotUri.of(this)
}
