---
layout: default
title: 索引读法账本：读多少项、跳几棵树，推演器与自测题
description: 选过滤条件和要哪些列，看这条 SQL 要读多少个索引项、回多少次表、大概多少毫秒——依据全部来自本仓库这一轮 200 万行实测；下面五道点一下就对答案的选择题。
---

<p>一条 SQL 贵不贵，只看两件事：读了多少个索引项，跳了几棵树。把这两个选项挑出来，五列结论直接给你。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; margin-bottom: .25rem; }
  .lab select {
    font: inherit; font-size: .85rem; padding: .3rem .5rem; border: 1px solid #d8d5cc;
    background: #fff; font-family: "JetBrains Mono", Consolas, monospace;
  }
  .out { width: 100%; border-collapse: collapse; font-size: .86rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .38rem .55rem; text-align: left; vertical-align: top; }
  .out thead th { background: #f7f6f2; font-weight: 600; font-size: .8rem; color: #444; white-space: nowrap; }
  .out th:nth-child(1), .out td:nth-child(1) { width: 11rem; }
  .out td.mono { font-family: "JetBrains Mono", Consolas, monospace; }
  .out td.yes { color: #1d6f42; font-weight: 600; }
  .out td.no  { color: #b3261e; font-weight: 600; }
  .sum { font-size: .88rem; margin: .9rem 0 .2rem; line-height: 1.9; }
  .sum b { font-family: "JetBrains Mono", Consolas, monospace; }
  .sum code { font-family: "JetBrains Mono", Consolas, monospace; background: #f2efe8; padding: 0 .25rem; }

  .quiz { margin-top: 2.6rem; }
  .quiz .bar-q { display: flex; align-items: baseline; gap: 1rem; font-size: .85rem; color: #555; margin-bottom: 1rem; }
  .quiz .bar-q button { font: inherit; font-size: .8rem; padding: .2rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; }
  .quiz .q { border-top: 1px solid #e5e5e5; padding: 1rem 0 .4rem; }
  .quiz .q h3 { font-size: .98rem; margin: 0 0 .7rem; line-height: 1.6; }
  .quiz .q h3 .no { color: #b3261e; margin-right: .35rem; }
  .quiz .opt { display: block; width: 100%; text-align: left; font: inherit; font-size: .9rem; line-height: 1.6; padding: .45rem .7rem; margin: .35rem 0; border: 1px solid #e0ddd5; background: #fff; cursor: pointer; border-radius: 3px; }
  .quiz .opt:hover:not(:disabled) { border-color: #b3261e; }
  .quiz .opt:disabled { cursor: default; }
  .quiz .opt .key { display: inline-block; width: 1.3rem; color: #999; }
  .quiz .opt.ok { border-color: #1d6f42; background: #f2f8f2; }
  .quiz .opt.ok .key { color: #1d6f42; font-weight: 700; }
  .quiz .opt.bad { border-color: #b3261e; background: #fdf3f2; }
  .quiz .opt.bad .key { color: #b3261e; font-weight: 700; }
  .quiz .why { display: none; font-size: .86rem; color: #444; background: #faf8f3; border-left: 3px solid #d8d5cc; padding: .5rem .7rem; margin: .3rem 0 .8rem; }
  .quiz .why.show { display: block; }
  .quiz .why b { color: #1a1a1a; }
</style>

<div class="lab">
  <div class="row">
    <div>
      <label>过滤条件走哪棵树</label>
      <select id="filter">
        <option value="city" selected>city='bj'　二级索引，命中 25 万行</option>
        <option value="cityage">city='bj' AND age=18　二级索引，命中 5 万行</option>
        <option value="keyset">id &gt; 1000123　主键范围，只取 10 行</option>
      </select>
    </div>
    <div>
      <label>要哪些列</label>
      <select id="cols">
        <option value="cover" selected>只要索引里有的列（city / age / id）</option>
        <option value="row">要整行（name / email / created 都得拿）</option>
      </select>
    </div>
  </div>

  <table class="out">
    <thead>
      <tr><th>看什么</th><th>结果</th><th>依据</th></tr>
    </thead>
    <tbody id="simBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
</div>

<script>
(function () {
  // 读数全部来自 code/mysql-index 的 01-covering.sql 与 02-deep-page.sql
  var F = {
    city:    { name: "city='bj'", rows: 250000, entries: 250000,
               coverMs: 39.1, rowMs: 919,
               coverPlan: 'Covering index lookup', rowPlan: 'Index lookup' },
    cityage: { name: "city='bj' AND age=18", rows: 50000, entries: 50000,
               coverMs: 7.96, rowMs: 321,
               coverPlan: 'Covering index lookup', rowPlan: 'Index lookup' },
    keyset:  { name: 'id > 1000123', rows: 10, entries: 9,
               coverMs: 0.105, rowMs: 0.105,
               coverPlan: 'Index range scan（主键本身是聚簇索引）', rowPlan: 'Index range scan（主键本身是聚簇索引）' }
  };
  var C = {
    cover: { name: '只读索引列', lookup: false },
    row:   { name: '要整行', lookup: true }
  };

  function build(filter, cols) {
    var f = F[filter], c = C[cols];
    var rows = [];
    var good = '#1d6f42', bad = '#b3261e';
    var isKeyset = filter === 'keyset';
    var lookup = c.lookup && !isKeyset;
    var ms = c.lookup ? f.rowMs : f.coverMs;
    var plan = c.lookup ? f.rowPlan : f.coverPlan;

    rows.push(['读多少行', lookup ? '先读 ' + f.rows + ' 行索引项，再回表 ' + f.rows + ' 次' : '读 ' + f.entries + ' 个索引项，不回表',
      lookup ? bad : good, 'Handler_read_next = ' + f.entries]);

    rows.push(['跳几棵树', isKeyset ? '一棵：聚簇索引自己' : lookup ? '两棵：idx_city_age + 聚簇索引' : '一棵：idx_city_age',
      lookup ? bad : good, 'EXPLAIN ANALYZE 报的是 ' + plan]);

    rows.push(['回表几次', lookup ? String(f.rows) : '0', lookup ? bad : good,
      lookup ? '二级索引叶子只有 city/age/id，拿 name 得按主键再跳一次' : isKeyset ? '主键索引的叶子本来就是整行' : 'Extra 里有 Using index']);

    rows.push(['实测耗时', ms + ' ms', lookup ? bad : good,
      filter === 'city' ? (lookup ? '本机 935 ms（索引段 919 ms）' : '本机 50.5 ms（索引段 39.1 ms）')
        : filter === 'cityage' ? (lookup ? '本机 321 ms，命中 5 万行' : '本机 7.96 ms，命中 5 万行')
          : '本机 0.105 ms，read_next = 9']);

    rows.push(['这条划算吗', lookup ? '不划算：贵的那部分正是 ' + f.rows + ' 次回表' : '划算：读多少给多少',
      lookup ? bad : good, lookup ? '要么让列进索引，要么只取索引里有的列' : isKeyset ? '游标翻页把 offset 也一起省了' : '覆盖索引最省的一种']);

    return rows;
  }

  function run() {
    var filter = document.getElementById('filter').value;
    var cols = document.getElementById('cols').value;
    var rows = build(filter, cols);
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : (r[2] === '#b3261e' ? 'no' : '')) + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var head = '<b>' + F[filter].name + '</b> · ' + C[cols].name;
    var tail;
    if (filter === 'keyset') {
      tail = '主键范围本身就落在聚簇索引上，不存在回表这回事；<b>0.105 ms 跟 offset 1000000 那句的 281 ms 是一组对照</b>，差在读不读前面那 100 万行。';
    } else if (cols === 'row') {
      tail = '同样 ' + F[filter].rows + ' 行，多要一列 name 就从 ' + F[filter].coverMs + ' ms 涨到 ' + F[filter].rowMs + ' ms；<b>回表的账要乘以行数</b>，单行看不到。';
    } else {
      tail = '要的列都在索引页上，只跳一棵树；<b>' + F[filter].entries + ' 个索引项就是这个代价的全部</b>。';
    }
    document.getElementById('sumLine').innerHTML = head + '<br>' + tail;
  }

  document.getElementById('filter').addEventListener('change', run);
  document.getElementById('cols').addEventListener('change', run);
  run();
})();
</script>

<h2>五道题，点一下就对答案</h2>

<div class="quiz">
  <div class="bar-q">
    <span id="score">答对 0 / 0（共 5 题）</span>
    <button id="resetQuiz" type="button">全部重来</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var questions = [
    {
      q: '同样 <code>WHERE city=\'bj\'</code>、同样走 <code>idx_city_age</code>、同样命中 250000 行，<code>SUM(age)</code> 39.1 ms，<code>SUM(CHAR_LENGTH(name))</code> 919 ms。差别在哪？',
      opts: ['第二句要排序，多了排序开销', '第二句要 name，name 不在索引里，25 万行逐行回表', '第二句的索引统计过期了', '第二句多算了一个函数，函数的开销就有 900 ms'],
      answer: 1,
      why: '本机读数：Covering index lookup 39.1 ms，Index lookup 919 ms，行数都是 250000。差的就是那 25 万次按主键跳回聚簇索引。'
    },
    {
      q: '<code>SELECT * FROM t_user ORDER BY id LIMIT 1000000, 10</code> 只返回 10 行，它的 <code>Handler_read_next</code> 实测是多少？',
      opts: ['10', '9', '1 000 009', '2 000 000'],
      answer: 2,
      why: '本机读数：1 000 009，同时 EXPLAIN ANALYZE 显示 Index scan 读了 1e+6 行。换成 <code>LIMIT 10</code> 就只读 9 项。'
    },
    {
      q: '延迟关联 208 ms，原写法 281 ms，只快了 1.35 倍。这组读数说明什么？',
      opts: ['延迟关联没用，不如不写', '延迟关联省的是回表，offset 那 100 万项还是得数', '延迟关联的快来自缓存命中', '281 和 208 的差是网络传输'],
      answer: 1,
      why: '本机读数：子查询 Covering index scan 181 ms，回表 10 次共 0.03 ms。100 万项的 offset 一分没省；要省它得换成 <code>WHERE id &gt; ?</code>，实测 0.105 ms。'
    },
    {
      q: '联合索引 <code>idx_city_age(city, age)</code>，<code>city varchar(16)</code> utf8mb4。<code>WHERE city=\'bj\'</code> 的 <code>key_len=66</code>，加上 <code>AND age=25</code> 后变 67。这 1 字节说明什么？',
      opts: ['age 这一列进了索引的定位范围', '索引总长度是 67', '表里多插了一行', '优化器把 age 当成了 2 字节'],
      answer: 0,
      why: '本机读数：66 = 16×4 + 2，只用到 city；67 = 66 + 1，两列都用了，<code>ref</code> 从 <code>const</code> 变成 <code>const,const</code>。只给 age 时 <code>possible_keys</code> 直接为空。'
    },
    {
      q: '<code>EXPLAIN SELECT * FROM t_user WHERE city=\'bj\' AND age&gt;20</code> 给出 <code>possible_keys=idx_city_age</code>、<code>key=NULL</code>、<code>type=ALL</code>。同样的 WHERE 换成 <code>COUNT(*)</code>，计划变成 <code>range</code> + <code>Using index</code>，54.7 ms。怎么解释？',
      opts: ['索引坏了，重建就能恢复', '两个语句查的不是同一批行', 'SELECT * 的时候索引被锁住了', '要整行就得回表，优化器选了顺扫；只要计数就能覆盖，于是走索引'],
      answer: 3,
      why: '本机读数：<code>SUM(CHAR_LENGTH(name))</code> 版本走 Table scan，<code>Handler_read_rnd_next</code> = 2 000 001，533 ms；<code>COUNT(*)</code> 版本读 200000 行索引项，54.7 ms。差的不是索引在不在，是要不要整行。'
    }
  ];

  var body = document.getElementById('quizBody');
  var scoreEl = document.getElementById('score');
  var answered = 0;
  var correct = 0;
  var keys = ['A', 'B', 'C', 'D'];

  function build() {
    body.innerHTML = '';
    answered = 0;
    correct = 0;
    updateScore();
    questions.forEach(function (item, qi) {
      var wrap = document.createElement('div');
      wrap.className = 'q';

      var h = document.createElement('h3');
      h.innerHTML = '<span class="no">' + (qi + 1) + '.</span>' + item.q;
      wrap.appendChild(h);

      var why = document.createElement('div');
      why.className = 'why';
      why.innerHTML = '<b>答案：</b>' + item.why;

      var done = false;
      item.opts.forEach(function (text, oi) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'opt';
        btn.innerHTML = '<span class="key">' + keys[oi] + '</span>' + text;
        btn.addEventListener('click', function () {
          if (done) return;
          done = true;
          answered++;
          var opts = wrap.querySelectorAll('.opt');
          opts.forEach(function (o) { o.disabled = true; });
          opts[item.answer].classList.add('ok');
          if (oi === item.answer) {
            correct++;
          } else {
            btn.classList.add('bad');
          }
          why.classList.add('show');
          updateScore();
        });
        wrap.appendChild(btn);
      });

      wrap.appendChild(why);
      body.appendChild(wrap);
    });
  }

  function updateScore() {
    scoreEl.textContent = '答对 ' + correct + ' / ' + answered + '（共 ' + questions.length + ' 题）';
  }

  document.getElementById('resetQuiz').addEventListener('click', build);
  build();
})();
</script>
