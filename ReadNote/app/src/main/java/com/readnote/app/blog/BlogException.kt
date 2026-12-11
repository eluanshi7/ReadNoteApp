package com.readnote.app.blog

class BlogException(message: String, val httpCode: Int = 0) : Exception(message)
