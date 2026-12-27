---
layout: default
title: volatile 判定器与自测题
description: 选一种字段、一种动作，看可见性、原子性、x86 上写侧那条 lock 到底有没有，再往下是五道点一下就对答案的选择题。
---

<p>同一个字段，写一次、读一次、读很多次、`i++`，答案完全不一样。把字段和动作选好，四列结论直接给你，读数都用本机实测。</p>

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
      <label>字段</label>
      <select id="kind">
        <option value="plain">static int plainInt（没有 volatile）</option>
        <option value="vol" selected>static volatile int volInt</option>
        <option value="arr">static volatile int[] volArr 的一个元素</option>
      </select>
    </div>
    <div>
      <label>动作</label>
      <select id="act">
        <option value="write">写一个值</option>
        <option value="read" selected>在 while 里反复读</option>
        <option value="loop">在累加循环里读 16 次</option>
        <option value="inc">i++</option>
      </select>
    </div>
  </div>

  <table class="out">
    <thead>
      <tr><th>看什么</th><th>结论</th><th>依据</th></tr>
    </thead>
    <tbody id="simBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
</div>

<script>
(function () {
  // 每个格子都是「本机能测到的结论」，读数来自 2026-12-27 这一轮
  var data = {
    plain: {
      write: [
        ['别人什么时候看见', '不保证', '#b3261e', '普通写只进 store buffer，没有任何指令保证它什么时候出去'],
        ['单步写的原子性', '单字存储在 x86 上是原子的一步', '#1d6f42', '32 位对齐的 mov 不会被拆开；但看不见不等于没写'],
        ['x86 写侧 lock', '0 条', '#1d6f42', 'C2 产物：mov %edx,0x6c(%r10) ;*putstatic plainInt']
      ],
      read: [
        ['能不能一直看见新值', '不保证', '#b3261e', '默认 JIT 下 3000ms 窗口里一次都没看见（TIMEOUT）'],
        ['读会不会被提出循环', '会', '#b3261e', '汇编里 movzbl 0x7c(%r10) 只在进循环前出现一次，循环体只剩 nanoTime 与比较'],
        ['换 -Xint 呢', '52357us 就看见了', '#1d6f42', '解释器每轮都真读字段，没有外提这回事']
      ],
      loop: [
        ['每轮读几次', '1 次（提到环外），之后靠寄存器', '#b3261e', '循环体只剩 add %r9d,%eax，8 次合并成一条'],
        ['看到的是什么', '进循环那一刻的旧值', '#b3261e', '这就是外提：循环里再没有人去读内存']
      ],
      inc: [
        ['会不会丢更新', '会', '#b3261e', 'getstatic / iconst_1 / iadd / putstatic，四步之间别的线程可以插进来'],
        ['本机读数', '120442 / 200000', '#b3261e', '两次各 10 万次，三次连跑另外两次是 132366、120582']
      ]
    },
    vol: {
      write: [
        ['别人什么时候看见', '保证：这条 lock 之后的读都能看见', '#1d6f42', '写侧排空 + 屏障，之后任何线程的读都拿得到这个值'],
        ['单步写的原子性', '保证（单字）', '#1d6f42', 'JLS 对 volatile 单次读写的规定，x86 上 mov 本身也不拆'],
        ['x86 写侧 lock', '1 条', '#b3261e', 'mov %edx,0x70(%r10) 后面跟着 lock addl $0x0,(%rsp)']
      ],
      read: [
        ['能不能一直看见新值', '能', '#1d6f42', '65669us 看见（子线程 50ms 才置位）'],
        ['读会不会被提出循环', '不会', '#1d6f42', 'movzbl 0x7d(%rbp) 在循环体里，跳回目标在它前面，每轮都读'],
        ['代价', '每轮重读，不能合并', '#b3261e', '读侧一条额外指令都没有，省下来的是次数']
      ],
      loop: [
        ['每轮读几次', '4 次（展开后每轮四次重读）', '#b3261e', '循环体里连着四条 mov 0x70(%r8),%r9d'],
        ['看到的是什么', '每次都是当时内存里的值', '#1d6f42', '不能缓存进寄存器，这正是它要的效果']
      ],
      inc: [
        ['会不会丢更新', '会，丢得比普通字段少', '#b3261e', '155961 / 200000；三次连跑另外两次 169653、157872'],
        ['为什么', 'lock 只护住最后那一步 putstatic', '#b3261e', '前面 getstatic 已经可能读到别人没写完的值']
      ]
    },
    arr: {
      write: [
        ['元素有 volatile 语义吗', '没有', '#b3261e', 'volatile 修饰的是引用；元素写是 iastore，字节码里没有标志位'],
        ['x86 写侧 lock', '0 条', '#1d6f42', 'C2 产物：mov %edx,0x10(%r10) ;*getstatic volArr'],
        ['别人什么时候看见', '不保证', '#b3261e', '和普通字段写一样，没有任何屏障']
      ],
      read: [
        ['元素读能被外提吗', '能', '#b3261e', '元素读没有 volatile 语义，按普通读处理'],
        ['getstatic 那一步呢', '那一步是 volatile 的', '#1d6f42', '读引用本身有语义，读元素没有']
      ],
      loop: [
        ['每轮读几次', '和外提判定一样，可能只读 1 次', '#b3261e', '元素不是 volatile 字段，规则与普通字段读相同']
      ],
      inc: [
        ['会不会丢更新', '会', '#b3261e', '元素 ++ 一样是读、加、写三步'],
        ['想让它有语义', '换 AtomicIntegerArray，或每槽单独 volatile 字段', '#1d6f42', '这是替代方案，不是这一轮的读数']
      ]
    }
  };

  function run() {
    var kind = document.getElementById('kind').value;
    var act = document.getElementById('act').value;
    var rows = data[kind][act];
    var body = document.getElementById('simBody');
    body.innerHTML = '';
    rows.forEach(function (r) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td>' + r[0] + '</td><td class="' + (r[2] === '#1d6f42' ? 'yes' : 'no') + '">' + r[1] +
        '</td><td>' + r[3] + '</td>';
      body.appendChild(tr);
    });

    var label = document.querySelector('#kind option[value="' + kind + '"]').textContent;
    var labels = { write: '写一个值', read: '在 while 里反复读', loop: '累加循环里读 16 次', inc: 'i++' };
    var summary = {
      'plain-write': '出生在 0x…01，写出去只进 store buffer。<b>没有任何屏障</b>，别人什么时候看见不保证。',
      'plain-read': '默认 JIT 下这个 while 会 <b>TIMEOUT 3000ms</b>：读被提到环外，循环不再碰内存；加 `-Xint` 后 52357us 就看见。',
      'plain-loop': '读被提到环外一次，循环体里 8 次累加合成一条 `add`。读到的是进循环那一刻的值。',
      'plain-inc': '20 万次 `i++` 做完只剩 <b>120442</b>，丢 79558 次。',
      'vol-write': '写侧多一条 `lock addl $0x0,(%rsp)`：加的是 0，唯一效果是那道屏障。',
      'vol-read': '写侧那条 lock 之后，读侧 <b>65669us</b> 看见新值；读本身 0 条额外指令，条件是每轮都真读。',
      'vol-loop': '循环体里四次重读，不能缓存、不能合并。',
      'vol-inc': '20 万次只剩 <b>155961</b>：lock 只护住 putstatic 那一步，读、加两步不管。',
      'arr-write': '元素写只有一条 `mov`，<b>0 条 lock</b>：volatile 修饰的是引用。',
      'arr-read': '元素读按普通读处理，可能被提出循环。',
      'arr-loop': '元素读没有 volatile 语义，规则和普通字段一样。',
      'arr-inc': '元素 ++ 也是三步，照样丢更新。'
    }[kind + '-' + act];

    document.getElementById('sumLine').innerHTML =
      '<b>' + label + '</b> · ' + labels[act] + '<br>' + summary;
  }

  document.getElementById('kind').addEventListener('change', run);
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
      q: '默认 JIT 下，非 volatile 标志位等了 3000ms 一次都没看见；同一份代码加 <code>-Xint</code> 却 52357us 就看见了。为什么？',
      opts: ['因为 volatile 才有可见性，普通字段永远读不到', '因为 JIT 把那句读提出循环了，循环里根本没有再读内存', '因为 -Xint 顺手关了 CPU 缓存', '因为 3000ms 太短，普通字段要多等一会'],
      answer: 1,
      why: '汇编里 <code>movzbl 0x7c(%r10)</code> 只在进循环前出现一次，循环体只剩 <code>nanoTime</code> 与比较。加 <code>-Xint</code> 后每轮真读字段，所以普通字段也看见了——「看不见」的原因在执行方式，不在缓存。'
    },
    {
      q: '同一个 <code>putstatic</code>，volatile 字段写编译出来多出来的那条指令是？',
      opts: ['lock addl $0x0,(%rsp)', 'mfence', 'xchg %ax,%ax', 'lfence'],
      answer: 0,
      why: '本机 C2 产物：<code>mov %edx,0x70(%r10)</code> 后面紧跟 <code>lock addl $0x0,(%rsp)</code>，下一行注释直接标着 <code>;*putstatic volInt</code>。普通字段那版只有一条 <code>mov</code>。'
    },
    {
      q: '这条 <code>lock addl $0x0,(%rsp)</code> 为什么加的是 0？',
      opts: ['因为栈地址上本来就存着 0', '因为要凑出一个带 lock 前缀的指令，加 0 不改变任何值，只需要前缀带来的屏障', '因为 JIT 算错了偏移', '因为这是给 GC 看的标记位'],
      answer: 1,
      why: 'JVM 需要的只是 <code>lock</code> 前缀：它会把此前的写排空、并禁止跨越它重排。对栈地址加 0 不改任何值，CPU 只出力不出结果。'
    },
    {
      q: '两个线程各把 <code>volatile int</code> 加 10 万次，本机跑出 155961。这说明？',
      opts: ['volatile 保证了原子性，是计数器初始值不对', 'volatile 只护住 putstatic 那一步，读、加两步不管，所以照样丢更新', 'volatile 写太慢，线程被饿死了', '说明 CPU 有 12 个核'],
      answer: 1,
      why: '字节码是 <code>getstatic / iconst_1 / iadd / putstatic</code>，四步之间别的线程可以插进来。三次连跑另两次是 169653、157872，都丢了三四万。普通字段那边丢得更多：120442。'
    },
    {
      q: '<code>static volatile int[] volArr</code>，往 <code>volArr[0]</code> 写一个值，汇编里是什么样？',
      opts: ['mov 后面跟一条 lock', '只有一条 mov，和普通字段写一样，0 条 lock', '两条 mfence', 'JIT 直接拒绝编译'],
      answer: 1,
      why: '本机产物是 <code>mov %edx,0x10(%r10) ;*getstatic volArr</code>，没有 lock。volatile 修饰的是那个引用，元素写是 <code>iastore</code>，不带任何标志位。'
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


