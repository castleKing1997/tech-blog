# 技术博客

技术文章、源码笔记与配套实验代码的仓库。文章只写本仓库内的东西，不引外部仓库或课程站点。

## 发布

推 `main` 触发 `.github/workflows/pages.yml`：Jekyll 构建 → 部署 Pages。站点 `https://castleking1997.github.io/tech-blog/`，**根目录就是站点根**，所以页面里引资源一律走 `relative_url` 或带 `baseurl` 的路径。

- 文章：`_posts/YYYY-MM-DD-<english-slug>.md`，文件名即 URL 的 slug（中文文件名会变成一长串百分号编码）
- 布局：`_layouts/default.html`，样式在 `assets/site.css`
- 文中别写裸的 Liquid 花括号，会把内容当模板吃掉
- 配套代码放 `code/<topic>/`，正文回链过去；`build/` 已在 `.gitignore`

## Agent skills

### Issue tracker

Issues live as GitHub issues in `castleKing1997/tech-blog` (public), driven by the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Default five-role vocabulary: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one `GLOSSARY.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.
