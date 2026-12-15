package com.example.readflow.model.annotation

import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import kotlinx.serialization.Serializable

/**
 * Bounded, persistent undo/redo stack for an authoring session.
 *
 * - Each command carries a forward (do) and backward (undo) envelope delta.
 * - New command after undo invalidates redo (branch semantics).
 * - Stack size is bounded to prevent unbounded memory growth.
 * - The stack is serializable so it can persist with the annotation group.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
@Serializable
data class UndoRedoStack(
    val undoStack: List<UndoRedoCommand> = emptyList(),
    val redoStack: List<UndoRedoCommand> = emptyList(),
    val maxSize: Int = MAX_STACK_SIZE,
) {
    companion object {
        /** Maximum commands retained (configurable, documented constant). */
        const val MAX_STACK_SIZE: Int = 100

        /** Empty stack factory. */
        fun empty(maxSize: Int = MAX_STACK_SIZE): UndoRedoStack = UndoRedoStack(
            maxSize = maxSize,
        )
    }

    /** True when there is at least one command to undo. */
    val canUndo: Boolean = undoStack.isNotEmpty()

    /** True when there is at least one command to redo. */
    val canRedo: Boolean = redoStack.isNotEmpty()

    /**
     * Pushes a new command onto the undo stack.
     * Clears the redo stack (branch semantics: new action after undo invalidates redo).
     * Enforces the maximum size by dropping the oldest undo command if needed.
     */
    fun push(command: UndoRedoCommand): UndoRedoStack {
        val newUndo = (undoStack + command).takeLast(maxSize)
        return copy(undoStack = newUndo, redoStack = emptyList())
    }

    /**
     * Pops the most recent undo command and pushes it onto the redo stack.
     * Returns the command to execute (its backward delta) and the new stack.
     */
    fun undo(): Pair<UndoRedoCommand, UndoRedoStack>? {
        return undoStack.lastOrNull()?.let { command ->
            val newUndo = undoStack.dropLast(1)
            val newRedo = (redoStack + command).takeLast(maxSize)
            command to copy(undoStack = newUndo, redoStack = newRedo)
        }
    }

    /**
     * Pops the most recent redo command and pushes it back onto the undo stack.
     * Returns the command to execute (its forward delta) and the new stack.
     */
    fun redo(): Pair<UndoRedoCommand, UndoRedoStack>? {
        return redoStack.lastOrNull()?.let { command ->
            val newRedo = redoStack.dropLast(1)
            val newUndo = (undoStack + command).takeLast(maxSize)
            command to copy(undoStack = newUndo, redoStack = newRedo)
        }
    }

    /** Clears both stacks (e.g., when the annotation group is committed/persisted). */
    fun clear(): UndoRedoStack = copy(undoStack = emptyList(), redoStack = emptyList())
}

/**
 * One reversible editing command.
 *
 * [forward] is the envelope delta to apply for "do" (or redo).
 * [backward] is the envelope delta to apply for "undo".
 * Both are full envelope replacements for simplicity and determinism;
 * the repository applies them via compare-and-set on the payload column.
 *
 * [targetId] names the authoring group (the annotation row) the command
 * belongs to. It is empty for commands that are not bound to a row.
 * [forwardTargetExists] and [backwardTargetExists] record whether the group
 * row itself survives the corresponding state: deleting the last object of a
 * group removes the row, and undoing that delete has to restore it.
 */
@Serializable
data class UndoRedoCommand(
    val forward: AnnotationObjectEnvelope,
    val backward: AnnotationObjectEnvelope,
    val targetId: String = "",
    val forwardTargetExists: Boolean = true,
    val backwardTargetExists: Boolean = true,
    val timestamp: Long = System.currentTimeMillis(),
) {
    /** Creates a command from the old envelope (before) and new envelope (after). */
    companion object {
        fun fromChange(
            before: AnnotationObjectEnvelope,
            after: AnnotationObjectEnvelope,
            targetId: String = "",
            forwardTargetExists: Boolean = true,
            backwardTargetExists: Boolean = true,
        ): UndoRedoCommand {
            return UndoRedoCommand(
                forward = after,
                backward = before,
                targetId = targetId,
                forwardTargetExists = forwardTargetExists,
                backwardTargetExists = backwardTargetExists,
            )
        }
    }
}