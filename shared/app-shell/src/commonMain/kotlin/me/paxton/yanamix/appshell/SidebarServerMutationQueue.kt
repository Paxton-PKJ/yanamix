package me.paxton.yanamix.appshell

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult

/**
 * 串行执行侧边栏成员／顺序变更。若某项失败，其后已排队的操作都建立在失败的乐观状态上，
 * 因而整批丢弃，并由失败项恢复该批次开始前的 UI 快照。
 */
internal class SidebarServerMutationQueue(
    scope: CoroutineScope,
) {
    private val commands = Channel<SidebarServerMutationCommand>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (command in commands) {
                when (val result = command.execute()) {
                    is DomainResult.Success -> command.onSuccess()
                    is DomainResult.Failure -> {
                        command.onFailure(result.error)
                        while (commands.tryReceive().isSuccess) {
                            // 后续命令依赖失败项的乐观状态，不能再提交到仓库。
                        }
                    }
                }
            }
        }
    }

    fun submit(command: SidebarServerMutationCommand) {
        check(commands.trySend(command).isSuccess) { "Sidebar server mutation queue is unavailable." }
    }
}

internal data class SidebarServerMutationCommand(
    val execute: suspend () -> DomainResult<Unit>,
    val onSuccess: () -> Unit,
    val onFailure: (DomainError) -> Unit,
)
