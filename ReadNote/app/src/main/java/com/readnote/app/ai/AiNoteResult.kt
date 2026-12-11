package com.readnote.app.ai

data class AiNoteResult(
    val html: String,
    val plainText: String,
    val category: String? = null,
    val tags: List<String> = emptyList(),
)
