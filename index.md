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
