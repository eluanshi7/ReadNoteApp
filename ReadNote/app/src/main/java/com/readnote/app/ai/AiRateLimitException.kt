package com.readnote.app.ai

/** 限流错误：携带服务端建议的等待秒数（Retry-After）。 */
class AiRateLimitException(val retryAfterSec: Long, message: String) : AiException(message)
