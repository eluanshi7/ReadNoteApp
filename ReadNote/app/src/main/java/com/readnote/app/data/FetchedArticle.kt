package com.readnote.app.data

data class FetchedArticle(
    val url: String,
    val title: String,
    val account: String,
    val publishTime: String,
    val contentHtml: String,
    val plainText: String,
    val images: List<FetchedImage>,
)
