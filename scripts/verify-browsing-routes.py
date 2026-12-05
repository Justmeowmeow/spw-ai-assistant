"""只读核对 SPW 浏览页面路由字段；不加载宿主类、不读取用户数据库。"""

import argparse
import hashlib
import json
import re
import subprocess
import zipfile
from pathlib import Path


PREFIX = "com.xuncorp.voxzen.ui.navigation.ScreenRoute$"
ROUTES = {
    "AlbumContent": {"title": "getTitle", "artist": "getArtist"},
    "PlaylistContent": {"id": "getId"},
    "FolderContent": {"folderName": "getFolderName", "vri": "getVri"},
}


def inspect_route(text, fields):
    actual = re.findall(r"private final ([\w.$]+) (\w+);", text)
    expected = [("java.lang.String", name) for name in fields]
    if actual != expected:
        raise ValueError("路由字段与已核实结构不同，需要重新检查")
    for field, getter in fields.items():
        block = re.search(r"public final java\.lang\.String " + re.escape(getter) + r"\(\);\s+Code:(.*?)(?=\n\s*(?:public|private|static)|\Z)", text, re.S)
        if block is None or not re.search(r"// Field " + re.escape(field) + r":Ljava/lang/String;", block.group(1)):
            raise ValueError("路由 getter 与预期字段不一致")
    return {"fields": list(fields), "getters": list(fields.values()), "route_contains_track_selection": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True, type=Path)
    parser.add_argument("--javap", default="javap", help="已安装 JDK 的 javap 路径")
    args = parser.parse_args()
    with args.host.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest().upper()
    results = {}
    with zipfile.ZipFile(args.host) as archive:
        for route, fields in ROUTES.items():
            cls = PREFIX + route
            archive.getinfo(cls.replace(".", "/") + ".class")
            result = subprocess.run([args.javap, "-classpath", str(args.host), "-p", "-c", cls],
                                    check=True, capture_output=True, encoding="utf-8")
            results[route] = inspect_route(result.stdout, fields)
    print(json.dumps({"host_sha256": digest, "routes": results,
                     "scope": "仅静态字段与 getter 绑定；不证明当前页面的选中歌曲、过滤、排序、分页、数据新鲜度或实机导航行为。"}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
