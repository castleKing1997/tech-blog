---
layout: default
title: 共享还是各存一份：选路推演器与自测题
description: 选一个需求和一种线程来源，看该走 ConcurrentHashMap 还是 ThreadLocal、会踩什么坑、对应本仓库哪条实测读数；下面五道点一下就对答案的选择题。
---

<p>同一份数据，要么所有线程看一份，要么每个线程存一份。把你手上的需求挑出来、再选线程从哪来，四列结论直接给你——依据全部来自本仓库这一轮实测。</p>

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
  .out th:nth-child(1), .out td:nth-child(1) { width: 9rem; }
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
      <label>这份数据要干什么</label>
      <select id="need">
        <option value="count" selected>跨线程计数（每个 URL 被访问几次）</option>
        <option value="cache">共享缓存（一堆线程读同一份配置）</option>
        <option value="ctx">请求上下文（traceId / 当前用户）</option>
        <option value="fmt">复用 SimpleDateFormat</option>
      </select>
    </div>
    <div>
      <label>线程从哪来</label>
      <select id="src">
        <option value="pool" selected>固定线程池（线程复用）</option>
        <option value="new">每次新建一个线程（用完就死）</option>
        <option value="main">只有 main 一个线程</option>
        <option value="async">CompletableFuture 默认池</option>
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
  // 结论来自 code/chm-tl 的 read / grow / resize / readgrow / own / spill / slots 七个模式
  var NEED = {
    count: { name: '跨线程计数', way: 'CHM', why: '计数的意义就是所有线程看到同一份总和' },
    cache: { name: '共享缓存', way: 'CHM', why: '缓存要所有线程命中同一份，各存一份等于没有缓存' },
    ctx:   { name: '请求上下文', way: 'TL',  why: '上下文只属于当前请求，不该被别的线程看见' },
    fmt:   { name: '复用 SimpleDateFormat', way: 'TL', why: 'SimpleDateFormat 不是线程安全的，各存一份最省事' }
  };
  var SRC = {
    pool:  { name: '固定线程池', reuse: true },
    new:   { name: '每次新建线程', reuse: false },
    main:  { name: '只有 main 一个线程', reuse: true },
    async: { name: 'CompletableFuture 默认池', reuse: true }
  };

  function build(need, src) {
    var n = NEED[need], s = SRC[src];
    var rows = [];
    var good = '#1d6f42', bad = '#b3261e';

    rows.push(['该走哪条路', n.way === 'CHM' ? 'ConcurrentHashMap' : 'ThreadLocal', good, n.why]);

    if (n.way === 'CHM') {
      rows.push(['安全靠什么', '桶头 volatile 读 + 空桶 CAS + 锁桶头', '', 'putVal 三条路，锁的粒度是一个桶']);
      rows.push(['代价', '同桶写要排队，异桶写互不影响', bad, '本机：锁住桶 01 头节点，get 3us，同桶 put 905ms，桶 67 的 put 29us']);
      rows.push(['能不能读到一半的数据', '能，读不参与锁', good, '本机：8 写 4 读共 20 万次 get，表从 2048 扩到 131072，0 次返回 null']);
      rows.push(['计数怎么算', 'baseCount + counterCells 摊开', '', '本机 10 线程 x 1000：baseCount=419，cells=9581，合计 10000']);
    } else {
      rows.push(['安全靠什么', '不共享：值存在 Thread.threadLocals 里', '', 'set 里 getMap(t) 取的就是 t.threadLocals']);
      rows.push(['代价', s.reuse ? '线程被复用，值会串给下一个任务' : '线程用完就死，map 跟着线程一起回收', s.reuse ? bad : good,
        s.reuse ? '本机单线程池：任务 B 在 pool-1-thread-1 上读到 task-A-value' : '没有复用就没有下一个任务，但 remove 仍然该写']);
      rows.push(['忘了 remove 会怎样', s.reuse ? '下一个任务读到你的值，不报错，直接给错数据' : '线程结束后由线程对象带着一起回收', s.reuse ? bad : '',
        '本机：C 在 finally 里 remove 之后，D 读到 null']);
      rows.push(['内存上要小心什么', 'key 弱引用会被回收，value 强引用还挂着', bad, '本机：置 null 后 GC 三轮，key=null，value 仍占 8 MB']);
    }

    rows.push(['对应写法', n.way === 'CHM' ? 'map.put / map.get，不加外部锁' : 'try { tl.set(v) ... } finally { tl.remove() }', '',
      n.way === 'CHM' ? 'put 只锁一个桶，读不加锁' : s.reuse ? '线程池里这条 finally 是硬要求' : '线程不复用时漏 remove 的后果轻一些']);
    return rows;
  }

  function run() {
    var need = document.getElementById('need').value;
    var src = document.getElementById('src').value;
    var rows = build(need, src);
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : (r[2] === '#b3261e' ? 'no' : '')) + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var head = '<b>' + NEED[need].name + '</b> · ' + SRC[src].name;
    var tail;
    if (NEED[need].way === 'CHM') {
      tail = src === 'main'
        ? '只有一个线程时 CHM 也能用，只是那些桶锁和 CAS 都白搭；单线程场景一个普通 HashMap 就够。'
        : '多个线程看见同一份数据，就只能共享；<b>锁在桶上，读不参与锁</b>，这就是 CHM 的全部取舍。';
    } else {
      tail = SRC[src].reuse
        ? '线程会被复用，<b>threadLocals 挂在线程上，不挂在任务上</b>；set 了不 remove，下一个人就捡到你的值。'
        : '线程用完就死，map 跟着线程一起走；但 remove 还是建议写在 finally 里，换到线程池就不至于翻车。';
    }
    document.getElementById('sumLine').innerHTML = head + '<br>' + tail;
  }

  document.getElementById('need').addEventListener('change', run);
  document.getElementById('src').addEventListener('change', run);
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
      q: '一个线程用 <code>synchronized</code> 占住桶 01 的头节点 900ms。同一段时间里，<code>get</code> 桶 01 花了 3us，<code>put</code> 同一个桶花了 905ms，<code>put</code> 桶 67 花了 29us。这组读数说明什么？',
      opts: ['整张表被锁住了，所以读也被挡住了一部分', '读只读桶头、不拿锁；同桶的写要等那把桶锁，异桶的写碰不到它', '905ms 是 CAS 失败重试攒出来的', 'get 之所以快，是因为读到了旧值'],
      answer: 1,
      why: '本机读数：get 3us，同桶 put 905ms，桶 67 的 put 29us。905ms 就是 holder 持锁的时长，put 在等 <code>synchronized (f)</code>；get 走的是 <code>tabAt</code>，一次 volatile 读，不参与这把锁。'
    },
    {
      q: '<code>new ConcurrentHashMap&lt;&gt;(64)</code> 第一次 put 之后，反射读到的 <code>table.length</code> 是多少？',
      opts: ['64，构造器传多少就是多少', '128，因为先算 64 + 64/2 + 1 = 97，再取不小于 97 的 2 的幂', '96，因为要留 1/4 空位', '16，构造器参数只影响扩容阈值'],
      answer: 1,
      why: '本机实测：默认 16；传 1 得 2；传 16 得 32；传 64 得 128；传 100 得 256。阈值跟着表长走，是 0.75 倍：8192 对应 6144，16384 对应 12288。'
    },
    {
      q: '10 个线程各 put 1000 次，跑完 <code>size()</code> 是 10000，可 <code>table.length</code> 只有 8192，<code>sizeCtl</code> 停在 6144。再补一次 put 表才翻到 16384。这段代码里的解释是？',
      opts: ['size() 算错了，实际没到 10000', '落到空桶的 put 里 binCount 是 0，<code>addCount</code> 走到 <code>if (check &lt;= 1) return;</code> 就返回了，扩容判定没跑', '表长 8192 就是 10000 个 key 的上限', 'CHM 要等下一次读才会扩容'],
      answer: 1,
      why: '本机连跑三次都是 size=10000、table=8192、sizeCtl=6144，补一次 put 变 16384/12288。源码里空桶 CAS 插入的 binCount 是 0，<code>addCount</code> 会在这行直接返回。'
    },
    {
      q: '把一个 ThreadLocal 的强引用置 null，<code>System.gc()</code> 三轮后 dump，槽位里是 <code>key = null, value = byte[8388608]</code>。为什么 value 还在？',
      opts: ['因为 value 也被弱引用包着，只是还没轮到它', '因为弱引用只包 key，value 是 Entry 的普通字段，强引用链上没有 ThreadLocal', '因为 GC 不回收数组', '因为 ThreadLocalMap 把 value 复制了一份'],
      answer: 1,
      why: '本机读数：set 之后 slot 3 是 key 活着、8 MB；三轮 GC 后 key=null，8 MB 原样。引用链是 Thread → threadLocals → Entry → value，全是强引用。'
    },
    {
      q: '单线程池里，任务 A <code>set</code> 了值没 remove，任务 B 什么都没设，<code>get</code> 会返回什么？',
      opts: ['null，因为 B 是另一个任务', '抛异常，因为线程状态冲突', 'A 设的那个值，因为线程被复用、threadLocals 挂在线程上', '默认值，因为槽位被自动清了'],
      answer: 2,
      why: '本机输出：task B on [pool-1-thread-1] reads = task-A-value。换任务 C 在 finally 里 remove 之后，D 读到 null。'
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

