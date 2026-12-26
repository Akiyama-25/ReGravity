#!/usr/bin/env python3
"""把源码里的混淆 / 脱敏占位符替换成目标应用的真实标识。

用法：
    python3 tools/apply_placeholders.py            # 就地替换
    python3 tools/apply_placeholders.py --check    # 替换后检查是否还有残留占位符
    python3 tools/apply_placeholders.py --dry-run  # 只统计不写入

映射来源：tools/placeholder-map.txt
  KEY=VALUE            替换 @KEY@ 令牌
  LEGACY_XXX=VALUE     纯文本替换（逆向脱敏占位符）
"""
from __future__ import annotations

import argparse
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAP_FILE = os.path.join(ROOT, "tools", "placeholder-map.txt")
SELF = os.path.abspath(__file__)

TEXT_EXT = {
    ".kt", ".kts", ".java", ".xml", ".gradle", ".properties", ".pro", ".toml",
    ".md", ".txt", ".json", ".yml", ".yaml", ".cfg", ".conf", ".sh", ".py",
}
SKIP_DIRS = {".git", "build", ".gradle", ".idea", "out", "node_modules", ".kotlin"}

TOKEN_RE = re.compile(r"@[A-Z][A-Z0-9_]*@")


def load_map() -> tuple[dict[str, str], dict[str, str]]:
    tokens: dict[str, str] = {}
    legacy: dict[str, str] = {}
    with open(MAP_FILE, encoding="utf-8") as fh:
        for raw in fh:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = (part.strip() for part in line.split("=", 1))
            if key.startswith("LEGACY_"):
                legacy[key[len("LEGACY_"):]] = value
            else:
                tokens[key] = value
    return tokens, legacy


def iter_files(root: str):
    for base, dirs, files in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d not in SKIP_DIRS)
        for name in sorted(files):
            path = os.path.join(base, name)
            if os.path.abspath(path) in (os.path.abspath(MAP_FILE), SELF):
                continue
            if os.path.splitext(name)[1].lower() not in TEXT_EXT:
                continue
            yield path


def substitute(text: str, tokens: dict[str, str], legacy: dict[str, str]) -> str:
    # 长的值先替换，避免前缀互相覆盖
    for key in sorted(tokens, key=len, reverse=True):
        text = text.replace(f"@{key}@", tokens[key])
    for key in sorted(legacy, key=len, reverse=True):
        text = text.replace(key, legacy[key])
    return text


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="替换后检查是否仍有占位符残留")
    parser.add_argument("--dry-run", action="store_true", help="只统计，不写入")
    parser.add_argument("--root", default=ROOT, help="要处理的目录（默认仓库根）")
    args = parser.parse_args()

    tokens, legacy = load_map()
    if not tokens:
        print("placeholder-map.txt 里没有任何 KEY=VALUE 映射", file=sys.stderr)
        return 2

    changed: list[tuple[str, int]] = []
    for path in iter_files(args.root):
        try:
            with open(path, encoding="utf-8") as fh:
                original = fh.read()
        except (UnicodeDecodeError, OSError):
            continue
        updated = substitute(original, tokens, legacy)
        if updated == original:
            continue
        hits = sum(original.count(f"@{k}@") for k in tokens) + sum(
            original.count(k) for k in legacy
        )
        changed.append((os.path.relpath(path, args.root), hits))
        if not args.dry_run:
            with open(path, "w", encoding="utf-8") as fh:
                fh.write(updated)

    print(f"已处理文件 {len(changed)} 个，替换 {sum(n for _, n in changed)} 处")
    for rel, n in changed:
        print(f"  {rel}: {n}")

    if not args.check:
        return 0

    leftovers: list[tuple[str, list[str]]] = []
    for path in iter_files(args.root):
        if os.path.splitext(path)[1].lower() in {".md", ".txt"}:
            continue  # 文档里提到令牌字样是正常的
        try:
            with open(path, encoding="utf-8") as fh:
                text = fh.read()
        except (UnicodeDecodeError, OSError):
            continue
        found = sorted(set(TOKEN_RE.findall(text)))
        found += sorted({k for k in legacy if k in text})
        if found:
            leftovers.append((os.path.relpath(path, args.root), found))
    if leftovers:
        print("仍存在未展开的占位符：", file=sys.stderr)
        for rel, found in leftovers:
            print(f"  {rel}: {', '.join(found)}", file=sys.stderr)
        return 1
    print("占位符检查通过：无残留")
    return 0


if __name__ == "__main__":
    sys.exit(main())