#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把导出的 xhzmsg-seeds-*.json 并进默认节点列表。

用法：
    python3 tools/merge-seeds.py xhzmsg-seeds-1750000000.json
    python3 tools/merge-seeds.py xhzmsg-seeds-1750000000.json --dry-run

它会改写 app/src/main/res/raw/default_relays.json。改完重新构建，
这些节点就真正常驻进 APK 了 —— 运行期的 app 没办法改写自己的 APK，
这一步只能发生在构建机上，这也是「自我更新」在安卓上的边界。
"""
import argparse
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_FILE = os.path.join(ROOT, "app", "src", "main", "res", "raw", "default_relays.json")


def load_urls(path):
    with open(path, "r", encoding="utf-8") as fh:
        data = json.load(fh)
    urls = []
    if isinstance(data, list):
        for item in data:
            if isinstance(item, str):
                urls.append(item)
            elif isinstance(item, dict) and isinstance(item.get("url"), str):
                urls.append(item["url"])
    elif isinstance(data, dict):
        for item in data.get("relays", []):
            if isinstance(item, str):
                urls.append(item)
            elif isinstance(item, dict) and isinstance(item.get("url"), str):
                urls.append(item["url"])
    return [u.strip() for u in urls if u.strip().startswith("wss://")]


def main(argv):
    parser = argparse.ArgumentParser(description="merge relay seeds into default_relays.json")
    parser.add_argument("seed_file", help="xhzmsg 导出的 seeds JSON")
    parser.add_argument("--defaults", default=DEFAULT_FILE, help="目标默认列表文件")
    parser.add_argument("--dry-run", action="store_true", help="只打印，不写入")
    args = parser.parse_args(argv)

    seeds = load_urls(args.seed_file)
    if not seeds:
        print("种子文件里没有可用的 wss:// 节点，什么都没改。")
        return 1

    existing = []
    if os.path.exists(args.defaults):
        existing = load_urls(args.defaults)

    merged = list(existing)
    added = []
    for url in seeds:
        if url not in merged:
            merged.append(url)
            added.append(url)

    print("原有节点 %d 个，种子 %d 个，新增 %d 个" % (len(existing), len(seeds), len(added)))
    for url in added:
        print("  + %s" % url)

    if args.dry_run:
        print("--dry-run：没有写文件")
        return 0

    with open(args.defaults, "w", encoding="utf-8") as fh:
        json.dump(merged, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print("已写入 %s，重新构建后生效。" % args.defaults)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
