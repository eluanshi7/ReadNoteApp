package com.readnote.app.data

object HtmlTemplate {

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;")

    fun render(
        title: String,
        account: String,
        publishTime: String,
        sourceUrl: String,
        category: String,
        tags: List<String> = emptyList(),
        contentHtml: String,
    ): String {
        val metaLine = buildString {
            if (account.isNotBlank()) append(escape(account))
            if (publishTime.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(escape(publishTime))
            }
            if (isNotEmpty()) append(" · ")
            append("分类：").append(escape(category))
        }
        val tagsLine = if (tags.isEmpty()) "" else buildString {
            append("<div class=\"note-tags\">")
            tags.forEach { append("<span>#").append(escape(it)).append("</span>") }
            append("</div>")
        }
        return TEMPLATE
            .replace("__TITLE__", escape(title))
            .replace("__META__", metaLine)
            .replace("__TAGS__", tagsLine)
            .replace("__SOURCE_URL__", escape(sourceUrl))
            .replace("__CONTENT__", contentHtml)
    }

    private const val TEMPLATE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>__TITLE__</title>
<style>
  :root { color-scheme: light; }
  * { box-sizing: border-box; }
  body {
    margin: 0;
    padding: 28px 20px 64px;
    background: #FBF8F3;
    color: #1F2328;
    font-family: -apple-system, "PingFang SC", "Noto Sans CJK SC", "Microsoft YaHei", sans-serif;
    font-size: 17px;
    line-height: 1.85;
    word-break: break-word;
  }
  .note { max-width: 680px; margin: 0 auto; }
  h1.note-title {
    font-size: 23px;
    line-height: 1.4;
    margin: 0 0 10px;
    color: #1F2328;
  }
  .note-meta {
    font-size: 13px;
    color: #0F766E;
    margin-bottom: 6px;
  }
  .note-source {
    font-size: 12px;
    color: #9CA3AF;
    margin-bottom: 20px;
  }
  .note-tags { margin: 2px 0 4px; }
  .note-tags span {
    display: inline-block;
    background: rgba(15,118,110,0.08);
    color: #0F766E;
    font-size: 12px;
    padding: 2px 10px;
    border-radius: 999px;
    margin: 2px 6px 2px 0;
  }
  .note-source a { color: #9CA3AF; text-decoration: none; border-bottom: 1px dotted #9CA3AF; }
  .note-divider { border: none; border-top: 1px solid rgba(0,0,0,0.08); margin: 0 0 24px; }
  .note-content img, .note-content img[data-src] {
    max-width: 100% !important;
    height: auto !important;
    display: block;
    margin: 12px auto;
    border-radius: 8px;
  }
  .note-content p { margin: 0 0 1em; }
  .note-content section { max-width: 100% !important; }
  .note-content blockquote {
    margin: 1em 0;
    padding: 4px 16px;
    border-left: 3px solid #0F766E;
    color: #4B5563;
    background: rgba(15,118,110,0.05);
  }
  .note-content a { color: #0F766E; }
  .note-content pre, .note-content code {
    font-family: "SF Mono", Consolas, monospace;
    font-size: 14px;
    background: rgba(0,0,0,0.05);
    border-radius: 6px;
  }
  .note-content pre { padding: 12px; overflow-x: auto; }
  .note-content table { border-collapse: collapse; width: 100%; }
  .note-content td, .note-content th { border: 1px solid rgba(0,0,0,0.12); padding: 6px 10px; }
  .ai-warning {
    background: #FEF3C7;
    border: 1px solid rgba(245,158,11,0.4);
    color: #92400E;
    padding: 10px 14px;
    border-radius: 8px;
    font-size: 14px;
    line-height: 1.6;
    margin-bottom: 20px;
  }
  /* 墨水屏模式：纯黑白、去彩色、去圆角、图片灰度 */
  html.eink body { background: #FFFFFF; color: #000000; }
  html.eink h1.note-title { color: #000000; }
  html.eink .note-meta { color: #000000; }
  html.eink .note-tags span {
    background: none; color: #000000;
    border: 1px solid #000000; border-radius: 0;
  }
  html.eink .note-source, html.eink .note-source a {
    color: #000000; border-bottom: 1px solid #000000;
  }
  html.eink .note-divider { border-top: 1px solid #000000; }
  html.eink .note-content a { color: #000000; text-decoration: underline; }
  html.eink .note-content blockquote {
    border-left: 3px solid #000000; background: none; color: #000000;
  }
  html.eink .note-content img, html.eink .note-content img[data-src] {
    border-radius: 0; filter: grayscale(100%);
  }
  html.eink .note-content pre, html.eink .note-content code {
    background: none; border: 1px solid #000000; border-radius: 0; color: #000000;
  }
  html.eink .note-content td, html.eink .note-content th { border: 1px solid #000000; }
  html.eink .ai-warning {
    background: none; border: 1px solid #000000; color: #000000; border-radius: 0;
  }
</style>
</head>
<body>
<div class="note">
  <h1 class="note-title">__TITLE__</h1>
  <div class="note-meta">__META__</div>
  __TAGS__
  <div class="note-source"><a href="__SOURCE_URL__">查看原文链接</a></div>
  <hr class="note-divider">
  <article class="note-content">__CONTENT__</article>
</div>
</body>
</html>
"""
}
