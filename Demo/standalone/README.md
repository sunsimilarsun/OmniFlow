# OmniFlow 离线体验室

在这个目录执行下面的命令。构建只使用 Python 3.9 以上版本的标准库，页面资源全部随源码提供。

```sh
python3 build.py
```

双击生成的 `build/index.html`。可按应用名筛选，打开应用后用浏览器后退回到列表。也可单独打开或复制 `build/<应用名>/index.html`，例如 `build/search/index.html`。移动单页文件后，浏览器可能会给新路径分配不同的本地存储。

| 源码 | 可以尝试的操作 |
| --- | --- |
| [Search](apps/search/) | 输入 `xj`，选相机快捷方式并查看交接预览 |
| [Browser](apps/browser/) | 进入阅读模式，选中一句话，预览并导出 JSON |
| [Media](apps/media/) | 调整播放队列，暂停或恢复模拟下载 |
| [Notes](apps/notes/) | 新建笔记、检索正文，确认导入摘录 |
| [Todo](apps/todo/) | 安排日期和子任务，完成后撤销 |
| [RSS](apps/rss/) | 在样例订阅中阅读、收藏和重试 |
| [AI](apps/ai/) | 选定材料，检查发送预览并查看模拟摘要 |
| [Home](apps/home/) | 编辑组件和网格，预览后保存布局 |
| [Actions](apps/actions/) | 核对执行范围和回执，尝试关闭目标依赖 |

## 从网页浏览器到网页笔记

1. 在 Browser 打开《沿着湖岸，走进松林》，进入阅读模式并点选一句原文。选择“导出给 Notes”，核对内容后下载 JSON 文件。
2. 返回列表，在 Notes 选择导入，选取刚下载的文件。先取消一次，确认列表不变。再选同一文件，确认导入后检查标题、来源与正文。
3. 刷新后再导入同一文件，只能打开已有笔记。损坏的文件会给出错误提示。

这个流程需要用户主动保存和选择文件。其余跨应用操作、系统权限、下载进度和 AI 结果均为界面演示。请使用演示数据，浏览器可能在本地保留内容。原生功能范围见[仓库首页](../../README.md)。

## 本地回归

已安装 Node.js 22 或更新版本时，`python3 build.py --test` 会同时运行随各应用提供的模型测试。若当前 Node 环境可加载 `playwright` 并具有 Chromium，可接着运行以下脚本。使用自备浏览器时可将环境变量 `CHROME_BIN` 指向对应的可执行文件。

```sh
node tests/test_routes.cjs
node tests/test_shared9.cjs
node tests/test_clip_transfer.cjs
```

脚本使用临时浏览器上下文，验证入口和直接访问、返回时的筛选恢复、各应用的数据隔离，以及两个独立上下文中的摘录文件交接。生成的网页仅供本地运行，无需提交。
