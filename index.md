---
layout: default
title: 文章
---
<ul class="post-list">
{% for post in site.posts %}
  <li>
    <span class="date">{{ post.date | date: "%Y-%m-%d" }}</span>
    <a href="{{ post.url | relative_url }}">{{ post.title }}</a>
    {% if post.description %}<span class="desc">{{ post.description }}</span>{% endif %}
  </li>
{% endfor %}
</ul>

<p class="tools">工具：<a href="{{ '/demo/hashmap-bucket/' | relative_url }}">落桶演算器与自测题</a> —— 在浏览器里手算 hash 落桶、扩容去向，附五道选择题。</p>
