package com.behoerdenbuddy.android.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.behoerdenbuddy.android.domain.model.ChatMessage
import com.behoerdenbuddy.android.domain.model.MessageRole
import com.behoerdenbuddy.android.domain.usecase.SendMessageResult
import com.behoerdenbuddy.android.domain.usecase.SendMessageUseCase
import com.behoerdenbuddy.android.domain.repository.ChatRepository
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

data class AttachedDocument(
    val uri: Uri,
    val name: String,
    val sizeKb: Long = 0L
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val inputText: String = "",
    val isLoading: Boolean = false,
    val isTyping: Boolean = false,
    val attachedDocument: AttachedDocument? = null,
    val sessionInfo: SessionInfo? = null,
    val error: String? = null
)

data class SessionInfo(
    val used: Int,
    val total: Int,
    val isTrial: Boolean
)

sealed class ChatEvent {
    object NavigateToPaywall : ChatEvent()
    data class ShowError(val message: String) : ChatEvent()
    object MessageCopied : ChatEvent()
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val sendMessageUseCase: SendMessageUseCase,
    private val chatRepository: ChatRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ChatEvent>()
    val events = _events.asSharedFlow()

    init {
        loadMessages()
        // Auto-send any initial query passed via navigation (e.g. from ProcessDetail)
        val initialQuery = savedStateHandle.get<String>("initialQuery")?.takeIf { it.isNotBlank() }
        if (initialQuery != null) {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(inputText = initialQuery)
                sendMessage()
            }
        }
    }

    private fun loadMessages() {
        viewModelScope.launch {
            chatRepository.getMessages().collect { messages ->
                _uiState.value = _uiState.value.copy(messages = messages)
            }
        }
    }

    fun onInputChanged(text: String) {
        _uiState.value = _uiState.value.copy(inputText = text)
    }

    fun onDocumentAttached(uri: Uri, name: String, sizeKb: Long = 0L) {
        _uiState.value = _uiState.value.copy(
            attachedDocument = AttachedDocument(uri = uri, name = name, sizeKb = sizeKb)
        )
    }

    fun clearAttachment() {
        _uiState.value = _uiState.value.copy(attachedDocument = null)
    }

    fun sendMessage() {
        val text = _uiState.value.inputText.trim()
        val attachment = _uiState.value.attachedDocument
        if (text.isEmpty() && attachment == null) return
        if (_uiState.value.isLoading || _uiState.value.isTyping) return

        val messageContent = buildString {
            attachment?.let { append("[Document: ${it.name}]\n") }
            if (text.isNotEmpty()) append(text)
        }

        viewModelScope.launch {
            val userMessage = ChatMessage(
                id = UUID.randomUUID().toString(),
                content = messageContent,
                role = MessageRole.USER,
                timestamp = System.currentTimeMillis()
            )

            _uiState.value = _uiState.value.copy(
                inputText = "",
                attachedDocument = null,
                isTyping = true
            )
            chatRepository.saveMessage(userMessage)

            val result = sendMessageUseCase(messageContent, _uiState.value.messages)

            when (result) {
                is SendMessageResult.SessionCapReached -> {
                    _uiState.value = _uiState.value.copy(isTyping = false)
                    _events.emit(ChatEvent.NavigateToPaywall)
                }
                is SendMessageResult.Error -> {
                    _uiState.value = _uiState.value.copy(isTyping = false)
                    _events.emit(ChatEvent.ShowError(result.message))
                }
                is SendMessageResult.Success -> {
                    var responseText = ""
                    val assistantMessageId = UUID.randomUUID().toString()

                    result.responseFlow.collect { chunk ->
                        responseText += chunk
                        val currentMessages = _uiState.value.messages.toMutableList()
                        val existingIndex = currentMessages.indexOfFirst { it.id == assistantMessageId }
                        val updatedMessage = ChatMessage(
                            id = assistantMessageId,
                            content = responseText,
                            role = MessageRole.ASSISTANT,
                            timestamp = System.currentTimeMillis(),
                            isStreaming = true
                        )
                        if (existingIndex >= 0) {
                            currentMessages[existingIndex] = updatedMessage
                        } else {
                            currentMessages.add(updatedMessage)
                        }
                        _uiState.value = _uiState.value.copy(
                            messages = currentMessages,
                            isTyping = false
                        )
                    }

                    val finalMessage = ChatMessage(
                        id = assistantMessageId,
                        content = responseText,
                        role = MessageRole.ASSISTANT,
                        timestamp = System.currentTimeMillis(),
                        isStreaming = false
                    )
                    chatRepository.saveMessage(finalMessage)
                }
            }
        }
    }

    fun onMessageLongPressed(content: String) {
        viewModelScope.launch {
            _events.emit(ChatEvent.MessageCopied)
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            chatRepository.clearHistory()
        }
    }
}
