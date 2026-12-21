package com.noteit.app.ink

import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.PageContent
import com.noteit.app.model.SyncedBlockPayload

/**
 * Pure helper to extract and merge Notion-style Live Synced Blocks across multiple notebooks.
 * Position/size and Flexcil reference-link metadata remain local to each page.
 */
object SyncedBlockMerger {

    fun extractPayload(block: CanvasBlock): SyncedBlockPayload {
        return SyncedBlockPayload(
            blockType = block.blockType,
            title = block.title,
            body = block.body,
            icon = block.icon,
            color = block.color,
            tabs = block.tabs,
            activeTabIndex = block.activeTabIndex,
            columns = block.columns,
            isExpanded = block.isExpanded
        )
    }

    fun applyPayload(block: CanvasBlock, payload: SyncedBlockPayload): CanvasBlock {
        return block.copy(
            blockType = payload.blockType,
            title = payload.title,
            body = payload.body,
            icon = payload.icon,
            color = payload.color,
            tabs = payload.tabs,
            activeTabIndex = payload.activeTabIndex,
            columns = payload.columns,
            isExpanded = payload.isExpanded
        )
    }

    fun mergeIntoPage(
        content: PageContent,
        syncedMap: Map<String, SyncedBlockPayload>
    ): PageContent {
        if (syncedMap.isEmpty() || content.blocks.isEmpty()) return content
        var changed = false
        val updatedBlocks = content.blocks.map { block ->
            val groupId = block.syncGroupId
            val shared = if (groupId != null) syncedMap[groupId] else null
            if (shared != null) {
                val merged = applyPayload(block, shared)
                if (merged != block) {
                    changed = true
                    merged
                } else block
            } else block
        }
        return if (changed) content.copy(blocks = updatedBlocks) else content
    }
}
