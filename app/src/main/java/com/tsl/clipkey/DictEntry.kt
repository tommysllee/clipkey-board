package com.tsl.clipkey

data class DictEntry(
    val id: String = "",
    val phrase: String = "",
    val shortcut: String = "",
    val lang: String = "all",
    val timestamp: Long = System.currentTimeMillis()
)
