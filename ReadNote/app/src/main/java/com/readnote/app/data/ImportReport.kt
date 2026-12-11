package com.readnote.app.data

data class ImportReport(
    val imported: Int,
    val skipped: Int,
    val failed: Int,
    val backupFormat: Boolean,
)
