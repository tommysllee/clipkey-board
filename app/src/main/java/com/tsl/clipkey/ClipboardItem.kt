package com.tsl.clipkey

data class ClipboardItem(
    val id: String = "",
    val text: String = "",
    val shortcut: String = "",
    val pinned: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    val chunkCount: Int = 0,
    val displayLength: Int = 0
)
