"""构建九个离线页面和总入口。只需 Python 3.9+ 标准库。"""
import argparse
import shutil
import subprocess
import sys
from pathlib import Path
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parent
APPS = ("search", "browser", "media", "notes", "todo", "rss", "ai", "home", "actions")
SPECIAL = {"browser": "browser-v2.html", "notes": "notes-v2.html"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test", action="store_true", help="同时用 Node.js 运行各应用附带的模型测试")
    args = parser.parse_args()
    output = ROOT / "build"
    hub = ROOT / "hub.html"
    links = hub.read_text(encoding="utf-8")
    with TemporaryDirectory() as tmp:
        scratch = Path(tmp)
        entries = {}
        for name in APPS:
            if links.count(f'href="./{name}/index.html"') != 1:
                raise ValueError(f"总入口缺少独立链接或链接重复：{name}")
            work = scratch / name
            shutil.copytree(ROOT / "apps" / name, work)
            subprocess.run([sys.executable, "-B", "build.py"], cwd=work, check=True)
            page = work / SPECIAL.get(name, name + ".html")
            if not page.is_file() or not page.stat().st_size:
                raise ValueError(f"应用未生成页面：{name}")
            entries[name] = page
            if args.test:
                for test in sorted(work.glob("test*/*.cjs")):
                    subprocess.run(["node", str(test)], cwd=work, check=True)

        # 所有应用都构建成功后才更新使用者打开的目录。
        for name, page in entries.items():
            target = output / name
            target.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(page, target / "index.html")
        shutil.copyfile(hub, output / "index.html")
    print("请打开 build/index.html")


if __name__ == "__main__":
    main()
