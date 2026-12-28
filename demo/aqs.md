---
layout: default
title: AQS 队列推演器与自测题
description: 选队伍里有几个人、再做一次 unlock（或者有人被 interrupt），看 head 前进到哪、谁被 unpark、剩下的人是什么状态，再往下是五道点一下就对答案的选择题。
---

<p>队列里排着几个人，你 <code>unlock()</code> 一次，到底谁醒？把人数和动作选好，四列结论直接给你，读数与源码入口都来自本机这一轮实测。</p>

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
      <label>队列里有几个等待者</label>
      <select id="waiters">
        <option value="0">0 个（还没人排）</option>
        <option value="1">1 个</option>
        <option value="3" selected>3 个</option>
        <option value="5">5 个</option>
      </select>
    </div>
    <div>
      <label>这时候你做什么</label>
      <select id="act">
        <option value="unlock" selected>持锁的人 unlock() 一次</option>
        <option value="relock">unlock() 之后同线程立刻再 lock()</option>
        <option value="dump">什么都不做，只看队列</option>
        <option value="cancel">把 head.next 那个线程 interrupt 掉，再 unlock</option>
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
  // 结论来自 code/aqs-lab 的 queue 模式（4 人那次 dump），以及 AQS.release / unparkSuccessor 源码
  function build(n, act) {
    var rows = [];
    var locked = act !== 'dump' ? '被持有，state = 1' : '被持有，state = 1';

    if (n === 0) {
      rows.push(['队列长什么样', 'head = tail = null', '#8f8a82', '还没人调过 lock()，AQS 连哨兵节点都没建']);
      if (act === 'unlock' || act === 'relock') {
        rows.push(['unpark 了谁', '一个都没有', '#1d6f42', 'release() 里 h = head 是 null，直接跳过 unparkSuccessor']);
        rows.push(['state 变成', '0', '#1d6f42', 'tryRelease 扣掉重入计数，队列没有可唤醒对象']);
      } else {
        rows.push(['unpark 了谁', '没人被 unpark（没 unlock）', '#8f8a82', '不释放锁就没人出队']);
        rows.push(['线程状态', '持锁线程 RUNNABLE / 无其他等待者', '#8f8a82', '队列是空的']);
      }
      if (act === 'relock') {
        rows.push(['同线程再 lock', '第一次 CAS 就成功，200/200，avg 637ns', '#1d6f42', 'state 是 0，NonfairSync.lock 直接 compareAndSetState(0, 1)']);
      }
      return rows;
    }

    rows.push(['节点数（含哨兵）', String(n + 1) + ' 个：head 哨兵 + ' + n + ' 个等待者', '#8f8a82', 'head 是上一个持锁者留下的空壳，thread 被 setHead 清成 null']);
    rows.push(['head.waitStatus', '-1 SIGNAL', '#b3261e', '它承诺的是「叫醒 head.next」。本机 4 人 dump 里 head=-1']);
    rows.push(['tail.waitStatus', '0 fresh', '#3f6b3f', '队尾身后没人，没有可承诺的对象。本机 4 人 dump 里 T4=0']);

    if (act === 'dump') {
      rows.push(['谁被 unpark', '没人（你还没 unlock）', '#8f8a82', '四个线程在 park，状态全 WAITING']);
      rows.push(['队列会变吗', '不会', '#8f8a82', '只有 release 或 cancel 会动 head']);
      return rows;
    }

    if (act === 'cancel') {
      rows.push(['head.next 那个线程', '被 interrupt 后 waitStatus = 1 CANCELLED', '#b3261e', 'park 返回后检查中断标志，节点标取消再出队']);
      rows.push(['unpark 了谁', '跳过取消节点，叫醒它后面的第一个', '#b3261e', 'unparkSuccessor 里 s = head.next 若 ws > 0，就从 tail 往前找第一个 ws <= 0 的']);
      rows.push(['醒来的人做什么', '重新 tryAcquire，失败就再 park', '#8f8a82', '被叫醒不等于拿到锁']);
      return rows;
    }

    if (act === 'relock') {
      rows.push(['unpark 了谁', 'head.next 一个，但它大概率拿不到', '#b3261e', 'unpark 只叫人，不交锁']);
      rows.push(['同线程再 lock', '第一次 CAS 就成功，200/200，avg 637ns', '#1d6f42', 'state 刚被扣到 0，NonfairSync.lock 第一句 compareAndSetState(0, 1)']);
      rows.push(['被叫醒的人', '还在等调度，本机平均 4978us 后才进', '#b3261e', '200 轮里主线程一次都没 park 回去']);
      rows.push(['队列怎么变', 'head 是刚 re-lock 那个线程的节点，被叫醒的人留在队里', '#8f8a82', '它 tryAcquire 失败就重新 park，等下一次释放']);
      return rows;
    }

    rows.push(['unpark 了谁', '只有 head.next 那一个', '#b3261e', '本机实测：unlock 后 30ms 采样，一个 TIMED_WAITING，其余三个还是 WAITING']);
    rows.push(['醒来之后', 'CAS state 0→1，成功才进临界区', '#1d6f42', 'NonfairSync.lock 第一句就是 compareAndSetState(0, 1)']);
    rows.push(['head 变成谁', '刚出队那个人的节点，thread 清成 null', '#8f8a82', 'setHead(node)：thread=null，prev=null，head=node']);

    if (n > 1) {
      rows.push(['剩下的人', (n - 1) + ' 个仍在 WAITING', '#8f8a82', '没被 unpark 的人连碰都没被碰，下次 unlock 才轮到他们']);
    } else {
      rows.push(['队列之后', '空了（head 就是那个出队节点的空壳）', '#1d6f42', 'one waiter, one unpark，tail 也指回它']);
    }
    return rows;
  }

  function run() {
    var n = parseInt(document.getElementById('waiters').value, 10);
    var act = document.getElementById('act').value;
    var rows = build(n, act);
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : (r[2] === '#b3261e' ? 'no' : '')) + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var head = '<b>' + n + ' 个等待者</b> · ' + {
      unlock: 'unlock() 一次',
      relock: 'unlock() 后同线程立刻 lock()',
      dump: '只看不释放',
      cancel: 'head.next 先被 interrupt，再 unlock'
    }[act];

    var tail = {
      0: '队列是空的，release 里 <code>h = head</code> 为 null，连 unparkSuccessor 都不进。',
      1: '一个人排队时，一次 unlock 正好把他叫醒：醒来先 CAS state，成功才进临界区。',
      3: '三个人排队，unlock 一次只醒一个：本机采样看到 <b>1 个 TIMED_WAITING + 3 个 WAITING</b>。',
      5: '五个人排队还是一个一个放行。被叫醒的那个如果被别人抢先 CAS，会重新入队 park 回去。'
    }[n];

    if (act === 'cancel') {
      tail = '被 interrupt 的节点标成 <b>CANCELLED(1)</b>，unparkSuccessor 会跳过它往后找，所以醒来的是它后面那位。';
    }
    if (act === 'dump') {
      tail = '不释放锁时队列纹丝不动：head=-1，tail=0，四个线程全 WAITING（本机 4 人 dump 的原样）。';
    }
    if (act === 'relock') {
      tail = '同线程 re-lock 在第一次 CAS 就成功：<b>200 / 200，avg 637ns</b>；被它 unpark 的人平均又等了 <b>4978us</b>。';
    }

    document.getElementById('sumLine').innerHTML = head + '<br>' + tail;
  }

  document.getElementById('waiters').addEventListener('change', run);
  document.getElementById('act').addEventListener('change', run);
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
      q: '四个线程排队后，反射 dump 出来 <code>head.waitStatus = -1</code>，队尾那个 <code>waitStatus = 0</code>。为什么？',
      opts: ['因为队尾线程还没睡够，状态没刷新', '因为 waitStatus 记的是「我对后继的承诺」，队尾身后没人就没什么可承诺的', '因为 head 是哨兵，哨兵的字段永远填 -1', '因为 -1 表示「持锁」，0 表示「没锁」'],
      answer: 1,
      why: '本机 4 人 dump：head=-1、T1=-1、T2=-1、T3=-1、T4(tail)=0。head 的 -1 说的是「我负责叫醒 head.next」；T4 身后没人，所以是 0。`release()` 里那句 <code>if (h != null && h.waitStatus != 0)</code> 正是靠这个 0 判断「后面没人，不用叫」。'
    },
    {
      q: '主线程持锁、四个线程 park 在队列里，主线程 <code>unlock()</code> 一次之后，30ms 采样的线程状态是？',
      opts: ['四个都变 RUNNABLE', '一个 TIMED_WAITING（拿到锁在 sleep），三个仍 WAITING', '四个都 TIMED_WAITING', '全部 BLOCKED'],
      answer: 1,
      why: '本机输出：<code>T1=TIMED_WAITING  T2=WAITING  T3=WAITING  T4=WAITING</code>。AQS 释放锁时只 <code>unpark(head.next)</code> 一个，其余人没被碰。拿锁时刻 54183 → 54395 → 54599 → 54803ms，每 200ms 放行一个。'
    },
    {
      q: '单线程跑 20 万次 CAS 自增，attempts/op = 1.00；8 线程同样 20 万次，跑出 2.81。这个 2.81 的含义是？',
      opts: ['8 个线程一共只成功了 2.81 次', '平均每一次成功自增背后花了 2.81 次 CAS 尝试，多出来的都失败了', 'CAS 在 8 线程下慢了 2.81 倍', 'CPU 主频降到了 2.81GHz'],
      answer: 1,
      why: '本机读数：8 线程 160 万次成功自增，attempts 4496510、fails 2896510、attempts/op 2.81。同一份代码再跑一次是 2.40，数字会飘，但趋势是线程越多、失败越多。'
    },
    {
      q: '<code>ReentrantReadWriteLock</code> 加了 1 次写锁、1 次读锁，反射读到 state = 65537（0x10001）。怎么读？',
      opts: ['65537 是溢出，应该报错', '低 16 位是写锁计数 1，高 16 位是读锁计数 1', '高位是写、低位是读', 'state 在这里表示等待线程数'],
      answer: 1,
      why: '本机读数：idle 是 0；加 1 次写锁是 1（0x1）；再加 1 次读锁是 65537（0x10001）；再加 1 次读锁是 131073（0x20001）。低 16 位写计数、高 16 位读计数，一个 int 装两把锁。'
    },
    {
      q: '先 <code>unpark</code> 两次、再 <code>park()</code>，会发生什么？',
      opts: ['park 立即返回，许可最多存一张，第二次 unpark 被丢掉', 'park 立刻返回，并且还能再 park 一次不阻塞', 'park 会阻塞，因为许可要在 park 之后才有效', '两次 unpark 会让 park 抛异常'],
      answer: 0,
      why: '本机读数：两次 unpark 后第一次 <code>park()</code> 6600ns 就返回；紧接着第二次 park 阻塞了 101630us（waker 在 +100ms 叫它）。三连 unpark 之后 <code>parkNanos(20ms)</code> 仍等到 30ms 超时——许可不会叠加。'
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
