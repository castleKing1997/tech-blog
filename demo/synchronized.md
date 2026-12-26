---
layout: default
title: 对象头推演器与自测题
description: 选几个条件，看这个对象进门时头落在哪一级、谁持锁记在哪儿、线程是什么状态；下面五道选择题点一下就对答案。
---

<p>进门先看低 3 位：<code>101</code> 偏向、<code>00</code> 轻量级、<code>10</code> 重量级。决定走哪条的都是「有没有别人来抢、原来那个人还在不在里面」，把条件填进去，每个线程进来时的头都能推出来。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; }
  .lab input[type=number] {
    font-family: "JetBrains Mono", Consolas, monospace; font-size: .88rem; padding: .35rem .5rem;
    border: 1px solid #d8d5cc; background: #fff; width: 6rem;
  }
  .lab label.check { display: flex; align-items: center; gap: .35rem; font-size: .85rem; margin-bottom: .45rem; }
  .lab .presets { display: flex; gap: .4rem; flex-wrap: wrap; }
  .lab button { font: inherit; font-size: .8rem; padding: .22rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; border-radius: 3px; font-family: "JetBrains Mono", Consolas, monospace; }
  .lab button:hover { border-color: #b3261e; color: #b3261e; }
  .out { width: 100%; border-collapse: collapse; font-size: .86rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .38rem .55rem; text-align: left; vertical-align: top; }
  .out thead th { background: #f7f6f2; font-weight: 600; font-size: .8rem; color: #444; white-space: nowrap; }
  .out th:nth-child(1), .out td:nth-child(1) { width: 3.4rem; }
  .out th:nth-child(2), .out td:nth-child(2) { width: 5.2rem; }
  .out th:nth-child(4), .out td:nth-child(4) { width: 6.2rem; }
  .out td.mono { font-family: "JetBrains Mono", Consolas, monospace; }
  .out td.biased { color: #1d6f42; font-weight: 600; }
  .out td.light  { color: #1a4fa0; font-weight: 600; }
  .out td.heavy  { color: #7a5c00; font-weight: 600; }
  .sum { font-size: .88rem; margin: .9rem 0 .2rem; line-height: 1.9; }
  .sum b { font-family: "JetBrains Mono", Consolas, monospace; }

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
    <div><label>进来几个线程（后面的都撞在前一个的临界区里）</label><input id="n" type="number" min="1" max="3" value="3"></div>
    <div><label>这个类已经被撤销过几次</label><input id="rev" type="number" min="0" max="60" value="0"></div>
    <div>
      <label class="check"><input id="biased" type="checkbox" checked> 偏向锁开着（-XX:BiasedLockingStartupDelay=0）</label>
      <label class="check"><input id="hash" type="checkbox"> 算过 identityHashCode</label>
    </div>
  </div>
  <div class="row">
    <div class="presets">
      <button data-p="3,0,1,0">三个线程依次碰</button>
      <button data-p="1,0,1,0">A 单独进出</button>
      <button data-p="2,0,1,0">A 出、B 来抢</button>
      <button data-p="2,19,1,0">正好第 20 次撤销</button>
      <button data-p="2,39,1,0">正好第 40 次撤销</button>
      <button data-p="1,40,1,0">第 41 个新对象</button>
      <button data-p="2,0,1,1">算过 hash 还想偏</button>
      <button data-p="2,0,0,0">关掉偏向锁</button>
    </div>
  </div>

  <table class="out">
    <thead>
      <tr><th>线程</th><th>进门时的头</th><th>谁持锁记在哪</th><th>线程状态</th><th>虚拟机那侧的动静</th></tr>
    </thead>
    <tbody id="simBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
  <p style="font-size:.8rem;color:#666;margin:.2rem 0 0">
    推的是「头落在哪一级」和「主人记在哪」，不是具体十六进制：那几位每次运行都不一样。
  </p>
</div>

<script>
(function () {
  function run() {
    var n = parseInt(document.getElementById('n').value, 10);
    var rev = parseInt(document.getElementById('rev').value, 10);
    var biasedOn = document.getElementById('biased').checked;
    var hashDone = document.getElementById('hash').checked;

    if (isNaN(n) || n < 1) n = 1;
    if (n > 3) n = 3;
    if (isNaN(rev) || rev < 0) rev = 0;

    // 出生时这个对象有没有偏向资格
    var canBias = biasedOn && !hashDone && rev < 40;
    var rows = [];
    var headerAtBirth = canBias ? '0x…05' : '0x…01';
    var nextRevoke = rev + 1;

    for (var i = 1; i <= n; i++) {
      var head, owner, state, note, cls;
      if (i === 1) {
        if (canBias) {
          head = '101'; owner = '记在对象头里（' + '第 1 个线程' + '的线程指针）';
          state = 'RUNNABLE'; note = '一次 CAS 写进去，之后进出都不再写'; cls = 'biased';
        } else {
          head = '00'; owner = '记在第 1 个线程的栈上 Lock Record';
          state = 'RUNNABLE'; note = hashDone ? 'bit2 被 hash 占着，偏不了向' : '这个类已经没有偏向资格';
          cls = 'light';
        }
      } else if (i === 2) {
        if (canBias && nextRevoke === 20) {
          head = '101'; owner = '记在对象头里（已经换成第 2 个线程）';
          state = 'RUNNABLE'; note = '批量重偏向：头只被写这一次，不拆';
          cls = 'biased';
        } else {
          head = '00'; owner = '记在第 2 个线程的栈上 Lock Record';
          state = 'RUNNABLE';
          if (canBias && nextRevoke === 40) note = '撤销之后整类除名，此后新建对象 0x…01';
          else if (canBias) note = '撤销：翻前一个线程的栈，头先改 001 再拿轻量级';
          else note = '没有偏向资格，直接拿轻量级锁';
          cls = 'light';
        }
      } else {
        head = '10'; owner = '记在堆外的 ObjectMonitor（owner 字段）';
        state = 'BLOCKED'; note = 'CAS 失败就膨胀，等着被 monitor 唤醒';
        cls = 'heavy';
      }
      rows.push({ i: i, head: head, owner: owner, state: state, note: note, cls: cls });
    }

    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td class="mono">#' + r.i + '</td><td class="mono ' + r.cls + '">' + r.head +
        '</td><td>' + r.owner + '</td><td class="mono">' + r.state + '</td><td>' + r.note + '</td>';
      body.appendChild(tr);
    });

    var last = rows[rows.length - 1];
    var sum = '出生时的头 <b>' + headerAtBirth + '</b>　走到最后落在 <b>' + last.head + '</b>';
    if (canBias && n >= 2) {
      sum += '　这一次是第 <b>' + nextRevoke + '</b> 次撤销';
      if (nextRevoke < 20) sum += '，离批量重偏向还差 <b>' + (20 - nextRevoke) + '</b> 次';
      else if (nextRevoke === 20) sum += '　← 当场换主人';
      else if (nextRevoke === 40) sum += '　← 整类除名，此后新建对象直接 0x…01';
      else if (nextRevoke > 40) sum += '';
      else sum += '，离整类除名还差 <b>' + (40 - nextRevoke) + '</b> 次';
    } else if (n === 1 && !canBias) {
      sum += '　没有竞争者，出锁时把头还原成 0x…01';
    }
    document.getElementById('sumLine').innerHTML = sum;
  }

  document.querySelectorAll('.presets button').forEach(function (b) {
    b.addEventListener('click', function () {
      var p = b.getAttribute('data-p').split(',');
      document.getElementById('n').value = p[0];
      document.getElementById('rev').value = p[1];
      document.getElementById('biased').checked = p[2] === '1';
      document.getElementById('hash').checked = p[3] === '1';
      run();
    });
  });
  ['n', 'rev'].forEach(function (id) {
    document.getElementById(id).addEventListener('input', run);
  });
  document.getElementById('biased').addEventListener('change', run);
  document.getElementById('hash').addEventListener('change', run);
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
      q: '线程 A 出自己的 <code>synchronized</code> 块之后，对象头一个字节都没变，还是 <code>0x…05</code> 加一截指针。为什么？',
      opts: ['因为 A 还没退出这个线程，锁没放', '因为偏向锁退出不写回，省的就是这一次写', '因为对象头的值被缓存了，读不到最新值', '因为 JIT 把退出路径优化掉了'],
      answer: 1,
      why: '实测第 2 行和第 3 行完全一样：<code>0x000000001605D805</code>。偏向锁的价值就在这儿——下次同一个线程进来，只比一下中间 54 位，一次 CAS 都省了。'
    },
    {
      q: 'A 还在，B 来抢，进门那一刻头变成 <code>00</code>，后半截指向哪里？',
      opts: ['指向 B 的栈上一块 Lock Record', '指向堆里的 ObjectMonitor', '指向方法区的类元数据', '指向 A 的栈帧'],
      answer: 0,
      why: '低 2 位 <code>00</code> 是轻量级，高位是抢锁那个线程栈上的 Lock Record。实测第 4 行 <code>head=0x0000000017CFF208 low3=00</code>。撤销那一步要停安全点、翻 A 的栈，就是为了把头里那 54 位拆下来。'
    },
    {
      q: 'C 撞门那一刻，想知道「谁持有这把锁」，该去哪读？',
      opts: ['对象头的高 62 位', '线程面板的 <code>lockOwnerName</code>，它读的是 monitor 里的 owner', 'C 自己的栈上', '类元数据里的偏移表'],
      answer: 1,
      why: '实测第 5 行头已经是 <code>10</code>，高位只剩 monitor 的地址；同一时刻线程面板给出 <code>lockName=java.lang.Object@70dea4e lockOwner=B blockedCount=1</code>。从这个状态开始，谁持锁跟对象头没关系了。'
    },
    {
      q: '200 轮「A 持锁 500µs、B 立刻来抢」，两个线程都结束后读头，停在 <code>00</code> 的是 0 个。这说明什么？',
      opts: ['说明 B 每次都到得太晚，没赶上', '说明轻量级上没有「先自旋一轮再膨胀」这一档，等待发生在 monitor 里', '说明轻量级锁根本没被用过', '说明 200 轮里有一半对象没被锁过'],
      answer: 1,
      why: '关掉偏向锁的实测是 <code>heavy=200 light=0 free=0</code>；开着偏向锁是 <code>heavy=181 light=0 free=19</code>。两次 <code>light</code> 都是 0，而 <code>heavy</code> 的个数会随线程启动快慢抖——所以「停在 00 = 0」这条才是不抖的。'
    },
    {
      q: '同一个类的 40 个对象轮流被两个线程锁过之后，<code>new</code> 出来的第 41 个对象头直接是 <code>0x…01</code>。为什么？',
      opts: ['因为第 41 个对象还没被锁过', '因为撤销计数到 40 触发整类撤销，这个类永久失去偏向资格', '因为堆内存不够了，虚拟机关掉了偏向', '因为第 41 个对象的 hash 已经算过了'],
      answer: 1,
      why: '实测 <code>rounds=40 afterReleaseBiased=1 afterReleaseTornDown=39</code>，紧接着 <code>a fresh H() now: head=0x0000000000000001</code>。加 <code>-XX:+TraceBiasedLocking</code> 能看到 <code>Beginning bulk revocation (kind == rebias)</code>（第 20 个）和 <code>(kind == revoke)</code>（第 40 个）。'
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

