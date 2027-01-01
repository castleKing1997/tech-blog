---
layout: default
title: 锁范围账本：同一条 SQL 留几条锁，选一格直接算
description: 选「WHERE 长什么样 + 隔离级别」，看记录锁有几条、锁不锁空档、别人插入会怎样——依据全部来自本仓库这一轮 2 万行表的实测；下面六道点一下就对答案的选择题。
---

<p>同样一行结果，锁可能是 1 条，也可能是 20039 条。把「WHERE 长什么样」和「隔离级别」挑出来，五列结论直接给你。</p>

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
  .out th:nth-child(1), .out td:nth-child(1) { width: 8rem; }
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
      <label>WHERE 长什么样 + 隔离级别</label>
      <select id="comb">
        <option value="rr" selected>k = 500　无索引列　RR</option>
        <option value="rc">k = 500　无索引列　RC</option>
        <option value="pk">id = 2　主键等值　RR</option>
        <option value="uq">code = 'c050'　唯一索引等值　RR</option>
        <option value="grr">id BETWEEN 10 AND 20　范围　RR</option>
        <option value="grc">id BETWEEN 10 AND 20　范围　RC（持锁方）</option>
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
  // 读数全部来自 code/mysql-tx-lock：MySQL 8.0.46、页 16384、默认 RR
  var S = {
    rr:  { name: "k = 500（无索引）· RR", rec: "20038", total: "20039",
           mode: "X（next-key，记录 + 前面的空档）",
           gap: "每个扫过的条目都连空档一起锁",
           ins: "整张表范围都在手里，插哪都可能被挡",
           note: "2 万行的表，命中的只有 20 行；trx_rows_modified = 20" },
    rc:  { name: "k = 500（无索引）· RC", rec: "20", total: "21",
           mode: "X,REC_NOT_GAP",
           gap: "不锁空档",
           ins: "只挡这 20 行本身",
           note: "不匹配行的锁拿了就放，最后剩 20 条" },
    pk:  { name: "id = 2（主键等值）· RR", rec: "1", total: "2",
           mode: "X,REC_NOT_GAP",
           gap: "不锁（等值命中唯一索引）",
           ins: "只挡 id = 2 这一行",
           note: "LOCK_DATA = 2，就这一条" },
    uq:  { name: "code = 'c050'（唯一索引等值）· RR", rec: "2", total: "3",
           mode: "X,REC_NOT_GAP × 2",
           gap: "不锁",
           ins: "挡这一行，两侧索引条目都被锁住",
           note: "LOCK_DATA 分别是 'c050', 50 和 50" },
    grr: { name: "id BETWEEN 10 AND 20 · RR", rec: "2", total: "3",
           mode: "10 上一条 REC_NOT_GAP，30 上一条 GAP",
           gap: "锁 (10, 30) 这段空档",
           ins: "插 15 等 3.14 秒报 1205；插 20 等 2.15 秒报 1205；插 35 用 145 毫秒成功",
           note: "表里只有 5、10、30、40 四行" },
    grc: { name: "id BETWEEN 10 AND 20 · RC（持锁方）", rec: "1", total: "2",
           mode: "10 上一条 REC_NOT_GAP",
           gap: "不锁",
           ins: "插 15 用 135 毫秒成功",
           note: "插入方还是默认 RR，决定成败的是持锁方" }
  };

  function build(key) {
    var s = S[key];
    var good = '#1d6f42', bad = '#b3261e';
    var rows = [];
    rows.push(['记录锁条数', s.rec + ' 条', s.rec === '1' ? good : bad, 'data_locks 里 LOCK_TYPE = RECORD 的行数']);
    rows.push(['连表级 IX 一起', s.total + ' 条', '', '每个改表的事务都有一条 TABLE / IX，统计时要摘掉']);
    rows.push(['锁模式', s.mode, '', 'LOCK_MODE 原样抄的']);
    rows.push(['空档锁', s.gap, s.gap.indexOf('不锁') === 0 ? good : bad, '看 LOCK_MODE 里有没有 GAP']);
    rows.push(['别人插入会怎样', s.ins, '', s.note]);
    return rows;
  }

  function run() {
    var key = document.getElementById('comb').value;
    var rows = build(key);
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : (r[2] === '#b3261e' ? 'no' : '')) + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var tail;
    if (key === 'rr') {
      tail = '改 20 行留 20038 条记录锁，因为 <b>k 上没有索引</b>，只能顺着主键扫完整张表。';
    } else if (key === 'rc') {
      tail = '同一句 SQL 切成 RC，锁只剩 20 条 —— <b>差别不在行数，在要不要连空档一起锁</b>。';
    } else if (key === 'pk') {
      tail = '主键等值，InnoDB 知道最多一行，<b>最后只剩 1 条记录锁</b>。';
    } else if (key === 'uq') {
      tail = '唯一二级索引要动两个索引条目：<b>索引里的 c050 和它指向的主键记录</b>，所以是 2 条。';
    } else if (key === 'grr') {
      tail = '范围查本身只命中 10 这一行，<b>但 X,GAP 把 (10, 30) 的空档也守住了</b>，15、20 都插不进去。';
    } else {
      tail = '持锁方换成 RC，<b>空档不锁</b>，同样的插入 135 毫秒就进去了。';
    }
    document.getElementById('sumLine').innerHTML = '<b>' + S[key].name + '</b><br>' + tail;
  }

  document.getElementById('comb').addEventListener('change', run);
  run();
})();
</script>

<h2>六道题，点一下就对答案</h2>

<div class="quiz">
  <div class="bar-q">
    <span id="score">答对 0 / 0（共 6 题）</span>
    <button id="resetQuiz" type="button">全部重来</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var questions = [
    {
      q: '同一句 <code>UPDATE t_big SET pad=\'x\' WHERE k = 500</code>，命中 20 行。RR 下 <code>data_locks</code> 有 20039 条，RC 下只有 21 条。差的这 2 万条主要来自哪？',
      opts: ['表级意向锁在每个条目上各加一条', 'RR 给扫过的每个索引条目都上了 next-key 锁，RC 只留命中行的记录锁', 'RR 多开了两万个事务', 'RC 把加锁推迟到提交前才做'],
      answer: 1,
      why: '本机读数：RR 是 <code>PRIMARY RECORD X 20038</code> + <code>TABLE IX 1</code>；RC 是 <code>X,REC_NOT_GAP 20</code> + <code>IX 1</code>。表级 IX 只有一条，跟 2 万没关系。'
    },
    {
      q: '<code>WHERE id = 2</code> 和 <code>WHERE code = \'c050\'</code> 都只命中一行，锁却是 1 条和 2 条，为什么？',
      opts: ['唯一索引那张表数据更多', 'code 字段更长，锁的范围按字节算', '唯一二级索引要同时锁索引条目和它指向的主键记录', '唯一索引默认加的是共享锁'],
      answer: 2,
      why: '本机 <code>LOCK_DATA</code> 是 <code>\'c050\', 50</code> 和 <code>50</code> 两条，都在 <code>X,REC_NOT_GAP</code>；主键等值那条只有 <code>2</code> 一条。'
    },
    {
      q: 'RR 下 <code>WHERE id BETWEEN 10 AND 20 FOR UPDATE</code>，<code>data_locks</code> 里 <code>LOCK_DATA = 30</code> 那条是 <code>X,GAP</code>。插 15 被挡 3.14 秒，插 35 却 145 毫秒就进去了，说明什么？',
      opts: ['锁的是 30 这一行，15 被挡是因为主键冲突', '锁的是 30 前面的空档 (10, 30)，30 只是这段的右边界', '空档锁一加就锁到表尾', '只有 RC 才会锁空档'],
      answer: 1,
      why: '同一个持锁会话下：插 15 报 1205（等满 2 秒，外部计时 2151.5 ms），插 35 成功（145.4 ms）。如果 30 之后全锁死，35 也进不去。'
    },
    {
      q: '对面事务把 id=1 改成 900 还没提交。你的普通 SELECT 0.428 毫秒读到 1000，换 <code>FOR UPDATE</code> 却等 3.14 秒报 1205。这组对照说明？',
      opts: ['普通 SELECT 走 MVCC 快照、不加锁；FOR UPDATE 是当前读，要排队', '普通 SELECT 也加了共享锁，只是冲突时跳过', 'FOR UPDATE 的锁等待是 bug', '0.428 毫秒是因为命中了查询缓存'],
      answer: 0,
      why: '锁挡的是当前读。普通 SELECT 读自己 Read View 里的旧版本，所以既不等待也看不到未提交的 900；加锁读要摸最新版本，就必须等对面释放 X 锁。'
    },
    {
      q: '交叉更新的死锁里，B 从开事务到提交只花了 470.1 毫秒，A 在第二句 UPDATE 上收到 1213，而 <code>innodb_lock_wait_timeout</code> 设的是 10 秒。日志最后一行是 <code>*** WE ROLL BACK TRANSACTION (2)</code>。能得出什么？',
      opts: ['是等锁超时把它回滚的', '谁先开始谁先被回滚', '被回滚的是第 (2) 个被记录的事务，靠死锁检测而不是靠 timeout', '两个事务都被回滚了'],
      answer: 3,
      why: '10 秒 timeout 一次都没用上。日志里 <code>(1)</code> 是 2697、<code>(2)</code> 是 2696，被回滚的 2696 就是先动手的 A，它的第二句报 1213。'
    },
    {
      q: '同样 20000 行、同样只命中 20 行，把 <code>pad</code> 从 <code>varchar(8)</code> 换成 <code>varchar(400)</code>，RR 下挂在 <code>supremum pseudo-record</code> 上的锁从 38 条变成 572 条。这批锁跟着什么走？',
      opts: ['跟着命中的 20 行走', '跟着表的总行数走', '跟着聚簇索引的叶子页数走', '跟着表级意向锁走'],
      answer: 2,
      why: '本机读数：<code>pad 8</code> 是 39 个索引页、38 条 supremum；<code>pad 200</code> 是 305 页、304 条；<code>pad 400</code> 是 573 页、572 条；100 行的小表只有 1 页、1 条。行数不变改行宽，条数跟着页数动；改命中行数（20 行 vs 20000 行）它一动不动。'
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
