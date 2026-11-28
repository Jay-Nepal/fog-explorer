#!/usr/bin/env python3
"""Tiny UI helper for the emulator preview.

  ui.py tap  id:exploreButton     tap a view by its resource id
  ui.py tap  text:Download        tap the first view whose text contains this
  ui.py text id:streetsText       print a view's text
"""
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.jaynepal.fogexplorer"


def dump():
    last = ""
    for _ in range(6):
        r = subprocess.run(
            ["adb", "exec-out", "uiautomator", "dump", "/dev/tty"],
            capture_output=True, text=True, timeout=60,
        )
        out = r.stdout
        i, j = out.find("<?xml"), out.rfind("</hierarchy>")
        if i >= 0 and j > 0:
            return ET.fromstring(out[i:j + len("</hierarchy>")])
        last = (out + r.stderr)[-300:]
        time.sleep(2)
    sys.exit("uiautomator dump failed: " + last)


def find(root, selector):
    kind, _, value = selector.partition(":")
    for node in root.iter("node"):
        if kind == "id" and node.get("resource-id") == f"{PKG}:id/{value}":
            return node
        if kind == "text" and value.lower() in (node.get("text") or "").lower():
            return node
    return None


def main():
    action, selector = sys.argv[1], sys.argv[2]
    node = find(dump(), selector)
    if node is None:
        sys.exit(f"not found: {selector}")
    if action == "text":
        print(node.get("text") or "")
        return
    left_top, right_bottom = node.get("bounds")[1:-1].split("][")
    x1, y1 = map(int, left_top.split(","))
    x2, y2 = map(int, right_bottom.split(","))
    subprocess.run(["adb", "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)], check=True)
    print(f"tapped {selector}")


if __name__ == "__main__":
    main()
