package app.hoshino.harness.ui.chat

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.input.TextFieldValue

/**
 * A draft belongs to its originating conversation, never to whichever screen is visible when an
 * asynchronous send completes. Kept in the ViewModel across rotation, not in prefs, disk or logs.
 */
internal class ConversationDrafts {
    class Field : MutableState<TextFieldValue> {
        private val state = mutableStateOf(TextFieldValue(""))
        var revision = 0L
            private set
        override var value: TextFieldValue
            get() = state.value
            set(next) {
                // Caret movement alone should not leave a second copy ready to send. Editing and
                // retyping the very same text, however, is a new draft and must survive a late ack.
                if (state.value.text != next.text) revision++
                state.value = next
            }
        fun clearIfUnchanged(expectedRevision: Long): Boolean {
            if (revision != expectedRevision) return false
            value = TextFieldValue("")
            return true
        }
        override fun component1() = value
        override fun component2(): (TextFieldValue) -> Unit = { value = it }
    }

    private val fields = HashMap<String?, Field>()
    fun forSession(id: String?): Field = fields.getOrPut(id, ::Field)
    fun promoteUnbound(target: String, expected: Field) {
        if (fields[null] === expected) {
            fields.remove(null)
            fields.putIfAbsent(target, expected)
        }
    }
    fun releaseEmpty(id: String?) {
        if (fields[id]?.value?.text?.isEmpty() == true) fields.remove(id)
    }
    fun forget(id: String) { fields.remove(id) }
}
