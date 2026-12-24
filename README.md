# 技术博客

**站点：https://castleking1997.github.io/tech-blog/**

拆 JDK 源码、跑本机数字，把那些流传很广的「标准答案」逐句对一遍。

## 目录

- `_posts/` — 文章源文件（Markdown），文件名即 URL 的 slug
- `code/` — 每篇文章的配套代码，可独立编译运行
- `demo/` — 浏览器里能直接用的演算器与自测题
- `assets/site.css`、`_layouts/` — 站点样式与布局
- `docs/agents/` — 仓库的 agent 配置（issue 跟踪、标签、文档布局）

推 `main` 触发 GitHub Actions 的 Jekyll 构建并部署 Pages；写作与发布约定见 `AGENTS.md`。

## 配套代码

- `code/hashmap-lab` — 树化阈值 64、扩容保序、扰动函数三组实测
- `code/jvm-lab` — 内存分块、四种收集器日志、提前晋升、四种 OOM 各炸一遍

## 演示页

- `demo/hashmap-bucket` — 落桶演算器与自测题
- `demo/jvm-board` — GC 日志 / OOM 报错读牌器与自测题
