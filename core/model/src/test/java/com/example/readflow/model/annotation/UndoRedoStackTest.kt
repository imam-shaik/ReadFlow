package com.example.readflow.model.annotation

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.2: bounded undo/redo stack with branch semantics and persistence. */
class UndoRedoStackTest {

    private val envelope1 = AnnotationObjectEnvelope(objects = emptyList())
    private val envelope2 = envelope1.copy(schemaVersion = 1)
    private val envelope3 = envelope1.copy(schemaVersion = 1)

    @Test
    fun `empty stack has no undo or redo`() {
        val stack = UndoRedoStack.empty()

        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
        assertNull(stack.undo())
        assertNull(stack.redo())
    }

    @Test
    fun `push enables undo and clears redo`() {
        val stack = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))

        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)
    }

    @Test
    fun `undo returns backward envelope and enables redo`() {
        val stack = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))

        val (command, newStack) = stack.undo()!!

        assertEquals("undo returns the backward delta", envelope1, command.backward)
        assertEquals("new stack can redo", envelope2, newStack.redo()!!.first.forward)
        assertFalse(newStack.canUndo)
        assertTrue(newStack.canRedo)
    }

    @Test
    fun `redo returns forward envelope and enables undo`() {
        val stack = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))
            .undo()!!.second

        val (command, newStack) = stack.redo()!!

        assertEquals("redo returns the forward delta", envelope2, command.forward)
        assertTrue(newStack.canUndo)
        assertFalse(newStack.canRedo)
    }

    @Test
    fun `new push after undo clears redo (branch semantics)`() {
        val afterUndo = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))
            .undo()!!.second

        val newStack = afterUndo.push(UndoRedoCommand.fromChange(envelope1, envelope3))

        assertTrue(newStack.canUndo)
        assertFalse("redo stack cleared by new branch", newStack.canRedo)
    }

    @Test
    fun `max size enforced by dropping oldest undo`() {
        var stack = UndoRedoStack.empty(maxSize = 3)
        val timestamps = mutableListOf<Long>()
        repeat(4) { i ->
            val before = AnnotationObjectEnvelope(objects = emptyList())
            val after = AnnotationObjectEnvelope(objects = emptyList())
            val cmd = UndoRedoCommand.fromChange(before, after)
            timestamps.add(cmd.timestamp)
            stack = stack.push(cmd)
        }

        assertEquals("only maxSize commands retained", 3, stack.undoStack.size)
        // The oldest command (first timestamp) should have been dropped
        assertTrue("oldest timestamp not in stack", timestamps.first() !in stack.undoStack.map { it.timestamp })
        // The remaining 3 timestamps should be in the stack in order
        assertEquals("timestamps in stack match", timestamps.drop(1), stack.undoStack.map { it.timestamp })
    }

    @Test
    fun `redo stack also bounded by max size`() {
        var stack = UndoRedoStack.empty(maxSize = 2)
        repeat(3) { i ->
            val before = AnnotationObjectEnvelope(objects = emptyList())
            val after = AnnotationObjectEnvelope(objects = emptyList())
            stack = stack.push(UndoRedoCommand.fromChange(before, after))
        }
        stack = stack.undo()!!.second
        stack = stack.undo()!!.second

        assertEquals("redo stack bounded", 2, stack.redoStack.size)
    }

    @Test
    fun `clear empties both stacks`() {
        val stack = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))
            .clear()

        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
    }

    @Test
    fun `command timestamp recorded for debugging`() {
        val beforePush = System.currentTimeMillis()
        val command = UndoRedoCommand.fromChange(envelope1, envelope2)
        val afterPush = System.currentTimeMillis()

        assertTrue(command.timestamp >= beforePush)
        assertTrue(command.timestamp <= afterPush)
    }

    @Test
    fun `serializable round-trip preserves state`() {
        val json = Json { encodeDefaults = true }
        val original = UndoRedoStack.empty()
            .push(UndoRedoCommand.fromChange(envelope1, envelope2))
            .push(UndoRedoCommand.fromChange(envelope2, envelope3))

        val encoded = json.encodeToString(UndoRedoStack.serializer(), original)
        val decoded = json.decodeFromString(UndoRedoStack.serializer(), encoded)

        assertEquals(original.undoStack.size, decoded.undoStack.size)
        assertEquals(original.redoStack.size, decoded.redoStack.size)
        assertEquals(original.maxSize, decoded.maxSize)
    }

    @Test
    fun `command carries the target group and the row existence of both states`() {
        val command = UndoRedoCommand.fromChange(
            before = envelope1,
            after = envelope2,
            targetId = "row-1",
            forwardTargetExists = false,
            backwardTargetExists = true,
        )

        assertEquals("row-1", command.targetId)
        assertFalse("forward state removes the group row", command.forwardTargetExists)
        assertTrue("backward state restores the group row", command.backwardTargetExists)
    }

    @Test
    fun `target fields survive a serialisation round trip`() {
        val json = Json { encodeDefaults = true }
        val original = UndoRedoStack.empty().push(
            UndoRedoCommand.fromChange(
                before = envelope1,
                after = envelope2,
                targetId = "row-7",
                forwardTargetExists = false,
                backwardTargetExists = true,
            ),
        )

        val decoded = json.decodeFromString(
            UndoRedoStack.serializer(),
            json.encodeToString(UndoRedoStack.serializer(), original),
        )

        val command = decoded.undoStack.single()
        assertEquals("row-7", command.targetId)
        assertFalse(command.forwardTargetExists)
        assertTrue(command.backwardTargetExists)
    }
}