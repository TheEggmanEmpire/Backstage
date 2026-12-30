package moe.n4tsu.dextop.linux

import android.content.Context
import android.net.Uri
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.FolderRulesCache
import com.eggman.backstage.linux.FolderTrash
import com.eggman.backstage.linux.FolderTrashDocuments
import com.eggman.backstage.linux.PickedFolderGuard

/** Answers [LinuxFolders] from the user's folder rules. The decisions are the library's ([PickedFolderGuard]). */
internal object BackstageFolderGuard : LinuxFolders.Guard {
    private val rules = FolderRulesCache { Backstage.environment.settings }
    @Volatile private var guard: PickedFolderGuard? = null

    fun install() { LinuxFolders.guard = this }

    private fun guard(context: Context): PickedFolderGuard =
        guard ?: PickedFolderGuard(rules::state, FolderTrash.of(context)).also { guard = it }

    override fun write(context: Context, path: String): Int = guard(context).write(path)

    override fun discard(context: Context, path: String, document: Uri, directory: Boolean, overwritten: Boolean): Int =
        guard(context).discard(path, document.toString(), directory, overwritten) { FolderTrashDocuments.content(context, document) }

    override fun change(context: Context, path: String, document: Uri): Int =
        guard(context).change(path, document.toString()) { FolderTrashDocuments.content(context, document) }
}
