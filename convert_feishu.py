# -*- coding: utf-8 -*-
"""把飞书知识库导出包转换为「阅读笔记」App 的备份导入包。"""
import json
import re
import zipfile
from datetime import datetime, timezone

from markdown_it import MarkdownIt

SRC = "preview-fef736.zip"
DST = "ReadNote-飞书笔记导入包.zip"

md = MarkdownIt("gfm-like").disable("linkify")

TEMPLATE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>__TITLE__</title>
<style>
  :root { color-scheme: light; }
  * { box-sizing: border-box; }
  body {
    margin: 0; padding: 28px 20px 64px; background: #FBF8F3; color: #1F2328;
    font-family: -apple-system, "PingFang SC", "Noto Sans CJK SC", "Microsoft YaHei", sans-serif;
    font-size: 17px; line-height: 1.85; word-break: break-word;
  }
  .note { max-width: 680px; margin: 0 auto; }
  h1.note-title { font-size: 23px; line-height: 1.4; margin: 0 0 10px; color: #1F2328; }
  .note-meta { font-size: 13px; color: #0F766E; margin-bottom: 6px; }
  .note-source { font-size: 12px; color: #9CA3AF; margin-bottom: 20px; }
  .note-source a { color: #9CA3AF; text-decoration: none; border-bottom: 1px dotted #9CA3AF; }
  .note-divider { border: none; border-top: 1px solid rgba(0,0,0,0.08); margin: 0 0 24px; }
  .note-content img { max-width: 100% !important; height: auto !important; display: block; margin: 12px auto; border-radius: 8px; }
  .note-content p { margin: 0 0 1em; }
  .note-content h1, .note-content h2 { font-size: 20px; margin: 1.4em 0 0.6em; }
  .note-content h3 { font-size: 18px; margin: 1.2em 0 0.5em; }
  .note-content blockquote { margin: 1em 0; padding: 4px 16px; border-left: 3px solid #0F766E; color: #4B5563; background: rgba(15,118,110,0.05); }
  .note-content a { color: #0F766E; }
  .note-content pre, .note-content code { font-family: "SF Mono", Consolas, monospace; font-size: 14px; background: rgba(0,0,0,0.05); border-radius: 6px; }
  .note-content pre { padding: 12px; overflow-x: auto; }
  .note-content table { border-collapse: collapse; width: 100%; display: block; overflow-x: auto; }
  .note-content td, .note-content th { border: 1px solid rgba(0,0,0,0.12); padding: 6px 10px; }
</style>
</head>
<body>
<div class="note">
  <h1 class="note-title">__TITLE__</h1>
  <div class="note-meta">__META__</div>
  <div class="note-source"><a href="__SOURCE_URL__">查看原文链接</a></div>
  <hr class="note-divider">
  <article class="note-content">__CONTENT__</article>
</div>
</body>
</html>
"""


def escape(s: str) -> str:
    return (s.replace("&", "&amp;").replace("<", "&lt;")
             .replace(">", "&gt;").replace('"', "&quot;"))


def strip_tags(html: str) -> str:
    s = re.sub(r"<script[^>]*>.*?</script>", " ", html, flags=re.S)
    s = re.sub(r"<style[^>]*>.*?</style>", " ", s, flags=re.S)
    s = re.sub(r"<[^>]+>", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def parse_ts(s: str) -> int:
    try:
        return int(datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp() * 1000)
    except Exception:
        return int(datetime.now(timezone.utc).timestamp() * 1000)


def main() -> None:
    z = zipfile.ZipFile(SRC)
    manifest = json.loads(z.read("manifest.json"))
    nodes = manifest["nodes"]

    notes = []
    files = {}  # path -> content(str)
    categories = []
    skipped_stub = 0
    failed = 0

    for node in nodes:
        if not node.get("export_success"):
            failed += 1
            continue
        md_paths = [p for p in node.get("local_paths", []) if p.endswith(".md")]
        if not md_paths:
            failed += 1
            continue
        md_path = md_paths[0]
        try:
            raw = z.read(md_path).decode("utf-8")
        except KeyError:
            failed += 1
            continue

        # 去掉开头的 <title>...</title>
        body = re.sub(r"^\s*<title>.*?</title>\s*", "", raw, flags=re.S)
        title = node.get("title") or md_path.rsplit("/", 1)[-1]

        # 跳过纯分类占位页（有子节点且正文极短）
        if node.get("has_child") and len(body.strip()) < 150:
            skipped_stub += 1
            continue

        hierarchy = node.get("hierarchy") or []
        if len(hierarchy) >= 2:
            category = hierarchy[0]
        else:
            category = "飞书知识库"
        # 分类名清洗（去掉 emoji 前缀干扰排序，保留可读性）
        category = category.strip() or "飞书知识库"

        note_id = re.search(r"_([A-Za-z0-9]+)\.md$", md_path)
        note_id = note_id.group(1) if note_id else f"n{len(notes):04d}"

        fragment = md.render(body)
        meta_parts = ["飞书知识库"]
        ts = node.get("exported_at", "")
        if ts:
            meta_parts.append(ts[:10])
        meta_parts.append(f"分类：{escape(category)}")
        html = (TEMPLATE
                .replace("__TITLE__", escape(title))
                .replace("__META__", " · ".join(meta_parts))
                .replace("__SOURCE_URL__", escape(node.get("url", "")))
                .replace("__CONTENT__", fragment))

        text = strip_tags(fragment)
        saved_at = parse_ts(ts) if ts else 0

        notes.append({
            "id": note_id,
            "title": title,
            "account": "飞书知识库",
            "url": node.get("url", ""),
            "publishTime": ts[:10],
            "savedAt": saved_at,
            "category": category,
            "snippet": text[:120],
            "imageCount": 0,
        })
        files[f"{note_id}/note.html"] = html
        files[f"{note_id}/content.txt"] = text
        if category not in categories:
            categories.append(category)

    index = {"version": 1, "categories": categories, "notes": notes}
    with zipfile.ZipFile(DST, "w", zipfile.ZIP_DEFLATED) as out:
        out.writestr("index.json", json.dumps(index, ensure_ascii=False))
        for path, content in files.items():
            out.writestr(path, content)

    print(f"导出成功: {len(notes)} 篇 | 跳过占位页: {skipped_stub} | 源失败: {failed}")
    print(f"分类 ({len(categories)}): {categories}")


if __name__ == "__main__":
    main()
