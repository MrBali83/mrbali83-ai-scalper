import re, sys
target, path = sys.argv[1], sys.argv[2]
try:
    xml = open(path, encoding="utf-8", errors="ignore").read()
except OSError:
    sys.exit(0)
for m in re.finditer(r"<node [^>]*>", xml):
    n = m.group(0)
    txt = re.search(r' text="([^"]*)"', n)
    desc = re.search(r' content-desc="([^"]*)"', n)
    if (txt and txt.group(1) == target) or (desc and desc.group(1) == target):
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            break
