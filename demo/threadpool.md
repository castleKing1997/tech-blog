---
layout: default
title: 线程池演算器与自测题
description: 填四个参数，看一批任务各走哪条路——进线程、进队列、扩容还是被拒；下面五道选择题点一下就对答案。
---

<p>任务进来只有四道判断：核心没满就开线程，队列能放就排队，队列满了才扩到 max，都挤不进就拒绝。把参数填进去，每个任务的去向都能自己算出来。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; }
  .lab input[type=number] {
    font-family: "JetBrains Mono", Consolas, monospace; font-size: .88rem; padding: .35rem .5rem;
    border: 1px solid #d8d5cc; background: #fff; width: 6.5rem;
  }
  .lab label.check { display: flex; align-items: center; gap: .35rem; font-size: .85rem; margin-bottom: .45rem; }
  .lab .presets { display: flex; gap: .4rem; flex-wrap: wrap; }
  .lab button { font: inherit; font-size: .8rem; padding: .22rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; border-radius: 3px; font-family: "JetBrains Mono", Consolas, monospace; }
  .lab button:hover { border-color: #b3261e; color: #b3261e; }
  .out { width: 100%; border-collapse: collapse; font-size: .86rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .38rem .55rem; text-align: left; }
  .out thead th { background: #f7f6f2; font-weight: 600; font-size: .8rem; color: #444; }
  .out td.mono { font-family: "JetBrains Mono", Consolas, monospace; }
  .out td.core { color: #1d6f42; }
  .out td.queue { color: #7a5c00; }
  .out td.grow { color: #1a4fa0; }
  .out td.rej  { color: #b3261e; font-weight: 600; }
  .sum { font-size: .88rem; margin: .9rem 0 .2rem; line-height: 1.9; }
  .sum b { font-family: "JetBrains Mono", Consolas, monospace; }
  .bar { display: flex; height: 2.1rem; margin: .8rem 0 .4rem; border: 1px solid #cfccc4; }
  .bar div { display: flex; align-items: center; justify-content: center; font-size: .72rem; font-family: "JetBrains Mono", Consolas, monospace; border-right: 1px solid #e0ddd5; overflow: hidden; white-space: nowrap; color: #fff; }
  .bar div:last-child { border-right: none; }
  .bar .c-core { background: #2f7a52; }
  .bar .c-grow { background: #2b5aa8; }
  .bar .c-queue { background: #a3832f; }
  .bar .c-rej { background: #b3261e; }
  .legend { font-size: .78rem; color: #666; display: flex; gap: 1rem; flex-wrap: wrap; margin-bottom: .4rem; }
  .legend span { display: inline-flex; align-items: center; gap: .3rem; }
  .legend i { width: .8rem; height: .8rem; display: inline-block; }
  .legend .l-core { background: #2f7a52; }
  .legend .l-grow { background: #2b5aa8; }
  .legend .l-queue { background: #a3832f; }
  .legend .l-rej { background: #b3261e; }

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
    <div><label>corePoolSize</label><input id="core" type="number" min="0" value="2"></div>
    <div><label>maximumPoolSize</label><input id="max" type="number" min="0" value="8"></div>
    <div>
      <label>队列容量（0 = SynchronousQueue）</label>
      <input id="cap" type="number" min="0" value="3">
      <label class="check"><input id="unbounded" type="checkbox"> 无界队列（LinkedBlockingQueue）</label>
    </div>
    <div><label>提交任务数（全部堵住不结束）</label><input id="total" type="number" min="1" value="12"></div>
  </div>
  <div class="row">
    <div class="presets">
      <button data-p="2,8,3,12,0">core2 / max8 / 队列3 / 12 个</button>
      <button data-p="2,8,0,12,0">换 SynchronousQueue</button>
      <button data-p="2,8,0,12,1">换无界队列</button>
      <button data-p="2,2,0,12,1">newFixedThreadPool(2)</button>
      <button data-p="0,1000,0,20,0">newCachedThreadPool 式</button>
      <button data-p="1,1,1,3,0">四种拒绝策略的配置</button>
    </div>
  </div>

  <div class="legend">
    <span><i class="l-core"></i>开核心线程</span>
    <span><i class="l-grow"></i>队列满、扩到 max</span>
    <span><i class="l-queue"></i>进队列排队</span>
    <span><i class="l-rej"></i>拒绝</span>
  </div>

  <table class="out">
    <thead>
      <tr><th>任务</th><th>去向</th><th>poolSize</th><th>队列里</th><th>largest</th></tr>
    </thead>
    <tbody id="simBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
  <div class="bar" id="tally"></div>
  <p style="font-size:.8rem;color:#666;margin:.2rem 0 0">
    每次提交后立刻读一次快照。任务都堵着不结束，所以队列只会涨不会掉。
  </p>
</div>

<script>
(function () {
  function run() {
    var core = parseInt(document.getElementById('core').value, 10);
    var max = parseInt(document.getElementById('max').value, 10);
    var capRaw = parseInt(document.getElementById('cap').value, 10);
    var unbounded = document.getElementById('unbounded').checked;
    var total = parseInt(document.getElementById('total').value, 10);

    if (isNaN(core) || core < 0) core = 0;
    if (isNaN(max) || max < 0) max = 0;
    if (max < core) max = core;
    if (isNaN(total) || total < 1) total = 1;
    var cap = unbounded ? Infinity : (isNaN(capRaw) || capRaw < 0 ? 0 : capRaw);

    var workers = 0, queued = 0, largest = 0;
    var rows = [];
    var tally = { core: 0, grow: 0, queue: 0, rej: 0 };

    for (var i = 1; i <= Math.min(total, 60); i++) {
      var where, cls, text;
      if (workers < core) {
        workers++; where = 'core';
      } else if (queued < cap) {
        queued++; where = 'queue';
        // execute() 里入队成功还要复查一次：线程数为 0 时补一个（core=0 的池子靠这一行才不会卡死）
        if (workers === 0) workers++;
      } else if (workers < max) {
        workers++; where = 'grow';
      } else {
        where = 'rej';
      }
      if (where === 'core') text = '开核心线程';
      else if (where === 'queue') text = '进队列排队';
      else if (where === 'grow') text = '队列满 → 扩到 max';
      else text = '拒绝';
      tally[where]++;
      if (workers > largest) largest = workers;
      rows.push({ no: i, where: where, text: text, pool: workers, q: queued, largest: largest });
    }

    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td class="mono">#' + r.no + '</td><td class="' + r.where + '">' + r.text +
        '</td><td class="mono">' + r.pool + '</td><td class="mono">' +
        (r.q === Infinity ? '—' : r.q) + '</td><td class="mono">' + r.largest + '</td>';
      body.appendChild(tr);
    });

    var accepted = tally.core + tally.grow + tally.queue;
    var qCapText = unbounded ? '无界' : cap;
    document.getElementById('sumLine').innerHTML =
      '总容量 <b>' + (core + (unbounded ? '∞' : cap) + (max - core)) + '</b>　' +
      '接住 <b>' + accepted + '</b> 个，拒掉 <b>' + tally.rej + '</b> 个　' +
      'final poolSize <b>' + workers + '</b>　largest <b>' + largest + '</b>　' +
      '（core ' + core + ' + 队列 ' + qCapText + ' + 扩容 ' + (max - core) + '）';

    var bar = document.getElementById('tally');
    bar.innerHTML = '';
    var parts = [
      { k: 'core', cls: 'c-core', label: '核心 ' },
      { k: 'grow', cls: 'c-grow', label: '扩容 ' },
      { k: 'queue', cls: 'c-queue', label: '队列 ' },
      { k: 'rej', cls: 'c-rej', label: '拒绝 ' }
    ];
    parts.forEach(function (p) {
      if (!tally[p.k]) return;
      var d = document.createElement('div');
      d.className = p.cls;
      d.style.width = (tally[p.k] / rows.length * 100) + '%';
      d.textContent = p.label + tally[p.k];
      bar.appendChild(d);
    });
  }

  document.querySelectorAll('.presets button').forEach(function (b) {
    b.addEventListener('click', function () {
      var p = b.getAttribute('data-p').split(',');
      document.getElementById('core').value = p[0];
      document.getElementById('max').value = p[1];
      document.getElementById('cap').value = p[2];
      document.getElementById('total').value = p[3];
      document.getElementById('unbounded').checked = p[4] === '1';
      run();
    });
  });
  ['core', 'max', 'cap', 'total'].forEach(function (id) {
    document.getElementById(id).addEventListener('input', run);
  });
  document.getElementById('unbounded').addEventListener('change', run);
  run();
})();
</script>

<h2>五道题，点一下就对答案</h2>

<div class="quiz">
  <div class="bar-q">
    <span id="score">答对 0 / 5</span>
    <button id="resetQuiz" type="button">全部重来</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var questions = [
    {
      q: '<code>core=2</code>、<code>max=8</code>、队列容量 3，任务全都堵着不结束。第 3 个任务进来时，池子做了什么？',
      opts: ['开了第 3 个线程', '让它进队列，<code>poolSize</code> 仍然是 2', '直接把 <code>max</code> 从 8 调到 3', '拒绝了它'],
      answer: 1,
      why: '<code>execute()</code> 第一道判断是「线程数 &lt; corePoolSize」。已经有 2 个线程，条件不成立，往下走第二道：队列还有空位，就 <code>offer</code> 进去。实测 #3 的 <code>queued=1</code>、<code>poolSize=2</code>，一动不动。'
    },
    {
      q: '同一个池子，为什么第 6 个任务才让 <code>poolSize</code> 从 2 跳到 3？',
      opts: ['因为两个线程这时才变忙', '因为队列 3 个位置刚好塞满，<code>offer</code> 失败才会往下走「扩到 max」', '因为 <code>max</code> 在第 6 次提交时才被读出来', '因为第 3 到第 5 个任务已经跑完了'],
      answer: 1,
      why: '第二道判断只有一个出口通向加人：<code>workQueue.offer()</code> 返回 <code>false</code>。前 5 个任务把 2 个线程和 3 个队列位置占满，第 6 个任务才撞上这个 <code>false</code>。实测 #6 的 <code>ran by</code> 是 <code>6@w-3</code>——它没进队列，直接交给了新线程。'
    },
    {
      q: '把队列换成无界的 <code>LinkedBlockingQueue()</code>，同样 12 个堵住的任务，<code>largest</code> 是多少？',
      opts: ['8，跟有界队列一样会扩到 max', '12，任务有多少线程就有多少', '2，无界队列永远填不满，max 一次都没被问到', '取决于有多少个 CPU 核'],
      answer: 2,
      why: '实测 <code>accepted=12 rejected=0 poolSize=2 largest=2 queue=10</code>。队列 10 个位置都塞得下，第三道判断（扩到 max）压根走不到，<code>maximumPoolSize=8</code> 在这条路径上是死代码。'
    },
    {
      q: '<code>CallerRunsPolicy</code> 那一行实测耗时 4009 毫秒，说明什么？',
      opts: ['拒绝处理器内部有 4 秒的重试等待', '主线程自己把被拒的任务跑完了，跑完 <code>execute()</code> 才返回', '队列里的任务被依次执行了 4 轮', '<code>CallerRunsPolicy</code> 会把任务重新丢回队列等 4 秒'],
      answer: 1,
      why: '实测的 <code>caller did</code> 一列是 <code>r-2,main,r-2</code>，<code>main</code> 就在里面。任务里写的是 <code>await(4000, MILLISECONDS)</code>，所以主线程卡了 4 秒。这也是四种策略里唯一带反压的。'
    },
    {
      q: '调 <code>shutdown()</code> 之后，反射读到 <code>ctl</code> 从 <code>-536870910</code> 变成 <code>2</code>。为什么？',
      opts: ['线程数被清零了', '高 3 位从 RUNNING 的 <code>0xE0000000</code> 换成 <code>0</code>，低 29 位那 2 个线程还在', '整个 int 被重新赋值成队列长度', '<code>shutdown()</code> 会把 <code>ctl</code> 重置为新建时的值'],
      answer: 1,
      why: '<code>shutdown()</code> 只调 <code>advanceRunState(SHUTDOWN)</code>，改的是高 3 位；两个线程还活着，低 29 位保持 2，拼起来就是 <code>0 | 2 = 2</code>。RUNNING 那 3 位全 1，所以活着的时候整个 int 是负数。'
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
    scoreEl.textContent = '答对 0 / ' + questions.length;

    questions.forEach(function (item, qi) {
      var wrap = document.createElement('div');
      wrap.className = 'q';

      var h3 = document.createElement('h3');
      h3.innerHTML = '<span class="no">' + (qi + 1) + '.</span>' + item.q;
      wrap.appendChild(h3);

      var why = document.createElement('div');
      why.className = 'why';
      why.innerHTML = '<b>答案：' + keys[item.answer] + '</b>　' + item.why;

      item.opts.forEach(function (text, oi) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'opt';
        btn.innerHTML = '<span class="key">' + keys[oi] + '</span>' + text;
        btn.addEventListener('click', function () {
          if (wrap.dataset.done === '1') return;
          wrap.dataset.done = '1';
          var buttons = wrap.querySelectorAll('.opt');
          Array.prototype.forEach.call(buttons, function (b) { b.disabled = true; });
          if (oi === item.answer) {
            btn.classList.add('ok');
            correct++;
          } else {
            btn.classList.add('bad');
            buttons[item.answer].classList.add('ok');
          }
          answered++;
          why.classList.add('show');
          scoreEl.textContent = '答对 ' + correct + ' / ' + questions.length +
            (answered < questions.length ? '（还剩 ' + (questions.length - answered) + ' 题）' : '');
        });
        wrap.appendChild(btn);
      });

      wrap.appendChild(why);
      body.appendChild(wrap);
    });
  }

  document.getElementById('resetQuiz').addEventListener('click', build);
  build();
})();
</script>
