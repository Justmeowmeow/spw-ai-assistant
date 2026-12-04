#!/usr/bin/env python3
"""兼容旧入口；所有 CLI / MCP 行为由同目录 Rust aura.exe 实现。
例如 python aura.py install-skill；推荐直接 aura.exe install-skill。
"""
import os
import subprocess
import sys
from pathlib import Path


def main(argv=None):
    executable = Path(__file__).resolve().with_name("aura.exe" if os.name == "nt" else "aura")
    if not executable.is_file():
        print("缺少原生 Aura CLI，请按 SPW Agent 接入引导重新安装完整客户端。", file=sys.stderr)
        return 2
    return subprocess.call([str(executable), *(sys.argv[1:] if argv is None else argv)])


if __name__ == "__main__":
    sys.exit(main())
