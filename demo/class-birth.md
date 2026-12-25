---
layout: default
title: 对象字节演算器与自测题
description: 填几个字段，看它们各自落在哪个偏移、这个对象一共几字节；下面五道选择题点一下就能对答案。
---

<p>字段怎么摆只有一条规则：按宽度从大到小分组，每个字段放进第一个既满足对齐、又还空着的位置，最后整体向上取整到 8。把字段填进去，偏移和总字节都能自己算出来。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; }
  .lab input[type=text], .lab select, .lab textarea {
    font-family: "JetBrains Mono", Consolas, monospace; font-size: .88rem; padding: .35rem .5rem;
    border: 1px solid #d8d5cc; background: #fff; min-width: 9rem;
  }
  .lab textarea { width: 100%; min-height: 7.4rem; line-height: 1.7; resize: vertical; }
  .lab .presets { display: flex; gap: .4rem; flex-wrap: wrap; }
  .lab button { font: inherit; font-size: .8rem; padding: .22rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; border-radius: 3px; font-family: "JetBrains Mono", Consolas, monospace; }
  .lab button:hover { border-color: #b3261e; color: #b3261e; }
  .out { width: 100%; border-collapse: collapse; font-size: .88rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .42rem .6rem; text-align: left; vertical-align: middle; }
  .out thead th { background: #f7f6f2; font-weight: 600; font-size: .82rem; color: #444; }
  .out td.mono, .out td b { font-family: "JetBrains Mono", Consolas, monospace; }
  .out .pad td { color: #b3261e; }
  .sum { font-size: .88rem; margin: .9rem 0 .2rem; }
  .sum b { font-family: "JetBrains Mono", Consolas, monospace; }
  .bar { display: flex; height: 2.1rem; margin: .8rem 0 .4rem; border: 1px solid #cfccc4; }
  .bar div { display: flex; align-items: center; justify-content: center; font-size: .72rem; font-family: "JetBrains Mono", Consolas, monospace; border-right: 1px solid #e0ddd5; overflow: hidden; white-space: nowrap; }
  .bar div:last-child { border-right: none; }
  .bar .mark { background: #efece4; }
  .bar .klass { background: #e6ecf2; }
  .bar .field { background: #fff; }
  .bar .padbox { background: repeating-linear-gradient(45deg,#f6f2ea,#f6f2ea 5px,#efe9dd 5px,#efe9dd 10px); color: #8a7c62; }
  .ruler { position: relative; height: 1.1rem; font-family: "JetBrains Mono", Consolas, monospace; font-size: .68rem; color: #888; }
  .ruler span { position: absolute; transform: translateX(-50%); }
  .num { font-family: "JetBrains Mono", Consolas, monospace; }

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
  <div class="row" style="display:block">
    <label>字段（一行一个，写「类型 名字」；支持 byte boolean char short int float long double 和 ref）
      <textarea id="fieldsInput" spellcheck="false">boolean b
long l</textarea>
    </label>
  </div>
  <div class="row">
    <div class="presets">
      <button data-fields="boolean b&#10;long l">boolean b / long l</button>
      <button data-fields="long x&#10;boolean b">long x / boolean b</button>
      <button data-fields="long a&#10;long b">long a / long b</button>
      <button data-fields="int a&#10;int b&#10;long l">int a / int b / long l</button>
      <button data-fields="boolean b&#10;long l&#10;char c&#10;int i">b / l / c / i</button>
      <button data-fields="char c&#10;short s&#10;byte b">char / short / byte</button>
    </div>
  </div>

  <table class="out">
    <thead>
      <tr><th>字段</th><th>类型</th><th>偏移</th><th>占</th></tr>
    </thead>
    <tbody id="layoutBody"></tbody>
  </table>
  <p class="sum" id="sumLine"></p>
  <div class="bar" id="byteBar"></div>
  <div class="ruler" id="byteRuler"></div>
  <p style="font-size:.8rem;color:#666;margin:.2rem 0 0">
    斜纹是对齐补位。对象头固定 12 字节：8 字节 Mark Word 加 4 字节压缩类指针；关掉压缩指针就是 16 字节。
  </p>
</div>

<script>
(function () {
  var SIZES = { long: 8, double: 8, int: 4, float: 4, ref: 4, object: 4, short: 2, char: 2, byte: 1, boolean: 1 };
  var HEADER = 12;

  function layout(fields) {
    var placed = [];
    var occupied = [];
    var cursor = HEADER;

    function free(o, n) {
      if (o < HEADER) return false;
      for (var i = 0; i < occupied.length; i++) {
        var seg = occupied[i];
        if (o < seg.o + seg.n && seg.o < o + n) return false;
      }
      return true;
    }

    function place(f) {
      // 每一宽度都从 12 开始找第一个既对齐又空着的位置：
      // 大字段先占位，小的回头填缝，这才是实测出来的摆法。
      var start = Math.ceil(HEADER / f.size) * f.size;
      while (!free(start, f.size)) start += f.size;
      return start;
    }

    [8, 4, 2, 1].forEach(function (w) {
      fields.forEach(function (f) {
        if (f.size !== w) return;
        f.offset = place(f);
        occupied.push({ o: f.offset, n: f.size });
        placed.push(f);
        if (f.offset + f.size > cursor) cursor = f.offset + f.size;
      });
    });

    var end = HEADER;
    placed.forEach(function (f) { end = Math.max(end, f.offset + f.size); });
    var total = Math.ceil(end / 8) * 8;

    var gaps = [];
    var pos = HEADER;
    var byOffset = placed.slice().sort(function (a, b) { return a.offset - b.offset; });
    byOffset.forEach(function (f) {
      if (f.offset > pos) gaps.push({ o: pos, n: f.offset - pos });
      pos = Math.max(pos, f.offset + f.size);
    });
    if (total > pos) gaps.push({ o: pos, n: total - pos });

    return { placed: byOffset, total: total, gaps: gaps, dataEnd: end };
  }

  function parse(text) {
    var out = [];
    text.split('\n').forEach(function (line, idx) {
      var s = line.trim().replace(/[,;]$/, '');
      if (!s) return;
      var parts = s.split(/\s+/);
      if (parts.length < 2) return;
      var type = parts[0].toLowerCase();
      var typeText = parts[0];
      if (typeText === 'Object' || typeText === 'String') typeText = 'ref';
      if (/^[A-Z]/.test(typeText) && typeText !== 'Object' && typeText !== 'String') typeText = 'ref';
      var size = SIZES[typeText];
      if (!size) return;
      out.push({ name: parts.slice(1).join(' '), type: parts[0], size: size, idx: idx });
    });
    return out;
  }

  function render() {
    var fields = parse(document.getElementById('fieldsInput').value);
    var body = document.getElementById('layoutBody');
    body.innerHTML = '';

    if (!fields.length) {
      body.innerHTML = '<tr><td colspan="4" style="color:#b3261e">至少写一个字段，格式是「类型 名字」</td></tr>';
      document.getElementById('sumLine').textContent = '';
      document.getElementById('byteBar').innerHTML = '';
      document.getElementById('byteRuler').innerHTML = '';
      return;
    }

    var r = layout(fields);

    r.placed.forEach(function (f) {
      var tr = document.createElement('tr');
      tr.innerHTML = '<td class="mono">' + f.name + '</td><td class="mono">' + f.type +
        '</td><td class="mono">' + f.offset + '</td><td class="mono">' + f.size + ' 字节</td>';
      body.appendChild(tr);
    });

    r.gaps.forEach(function (g) {
      var tr = document.createElement('tr');
      tr.className = 'pad';
      tr.innerHTML = '<td class="mono">—</td><td>对齐补位</td><td class="mono">' + g.o +
        '</td><td class="mono">' + g.n + ' 字节</td>';
      body.appendChild(tr);
    });

    var fieldSum = fields.reduce(function (a, f) { return a + f.size; }, 0);
    var pad = r.total - HEADER - fieldSum;
    document.getElementById('sumLine').innerHTML = '对象总大小 <b>' + r.total + ' 字节</b>　' +
      '（头 12 + 字段 ' + fieldSum + ' + 对齐补位 ' + pad + '，再向上取整到 8）';

    // 字节条
    var bar = document.getElementById('byteBar');
    bar.innerHTML = '';
    var scale = 100 / r.total;
    function seg(cls, from, to, label) {
      var d = document.createElement('div');
      d.className = cls;
      d.style.width = ((to - from) * scale) + '%';
      d.title = from + '–' + to + ' 字节';
      d.textContent = label || '';
      bar.appendChild(d);
    }
    seg('mark', 0, 8, 'Mark Word');
    seg('klass', 8, 12, 'klass');
    var pos = 12;
    r.placed.forEach(function (f) {
      if (f.offset > pos) seg('padbox', pos, f.offset, '');
      seg('field', f.offset, f.offset + f.size, f.size >= 4 ? f.name : '');
      pos = f.offset + f.size;
    });
    if (r.total > pos) seg('padbox', pos, r.total, '');

    // 标尺
    var ruler = document.getElementById('byteRuler');
    ruler.innerHTML = '';
    var marks = [0];
    r.placed.forEach(function (f) { marks.push(f.offset); });
    marks.push(r.total);
    var uniq = marks.filter(function (v, i, a) { return a.indexOf(v) === i; }).sort(function (a, b) { return a - b; });
    uniq.forEach(function (v) {
      var s = document.createElement('span');
      s.style.left = (v * scale) + '%';
      s.textContent = v;
      ruler.appendChild(s);
    });
  }

  document.querySelectorAll('.presets button').forEach(function (b) {
    b.addEventListener('click', function () {
      document.getElementById('fieldsInput').value = b.getAttribute('data-fields');
      render();
    });
  });
  document.getElementById('fieldsInput').addEventListener('input', render);
  render();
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
      q: '同一个 <code>Demo.class</code>，用两个不同的加载器各加载一次，得到两个 <code>Class</code>。下面哪句是对的？',
      opts: ['两个是同一个类，只是引用不同', '是两个类：身份由名字加定义它的加载器决定', '第二个加载会复用第一个的结果，除非文件被改过', '只有自定义加载器才会造出新类，App 加载器不会'],
      answer: 1,
      why: '实测 <code>k1 == k2</code> 是 <b>false</b>，<code>k1 == Demo.class</code> 也是 false，强转会抛 <code>ClassCastException</code>。静态块还会各跑一次，静态状态也是两份。'
    },
    {
      q: '班级里一个只有 <code>boolean b; long l;</code> 两个字段的对象，占多少字节？',
      opts: ['9 字节：8 字节头加两个字段', '16 字节：头 12 加 1 加 8，向上取整到 8', '24 字节：<code>l</code> 抬到 16，剩下的缝被 <code>b</code> 填上', '32 字节：<code>long</code> 必须独占 8 字节对齐的一段'],
      answer: 2,
      why: '实测 <code>b@12 l@16</code>，一共 <b>24</b> 字节，中间没有补位。把字段顺序反过来写成 <code>long x; boolean b;</code>，结果一模一样。'
    },
    {
      q: '把 <code>{boolean b; long l;}</code> 换成 <code>{long a; long b;}</code>，为什么从 24 变成 32？',
      opts: ['两个 long 必须连续摆放，中间不能有空', '12 到 16 那 4 字节只为 4 字节以下字段准备，没有小字段就空着', 'long 占 12 字节，只是按 8 字节对齐', '第二个 long 需要额外的对象头'],
      answer: 1,
      why: '实测 <code>a@16 b@24</code>，总 32。补位不是自动回收：只有 1/2/4 字节的字段才会去填 12–16 那道缝，比如 <code>{int a; long l;}</code> 的 <code>a</code> 就落在 12，还是 24 字节。'
    },
    {
      q: '<code>Class.forName("X")</code> 和 <code>loader.loadClass("X")</code> 拿到的 <code>Class</code> 有什么关系？',
      opts: ['两个不同的 Class 对象', '同一个 Class，区别是 <code>forName</code> 默认连初始化一起做', '同一个 Class，区别是 <code>loadClass</code> 会初始化', '取决于用的是哪个加载器，可能相同也可能不同'],
      answer: 1,
      why: '实测 <code>c1 == c2</code> 为 <b>true</b>，静态块只在 <code>forName</code> 那次执行。<code>forName(name, false, loader)</code> 就能关掉初始化。'
    },
    {
      q: '循环 <code>new</code> 两千万个只有两个 <code>int</code> 的对象，<code>-Xmx128m</code> 下一次 GC 都没有，为什么？',
      opts: ['小对象都分配在栈上，所以不进堆', 'TLAB 足够大，装得下两千万个对象', '逃逸分析生效，对象被拆成局部变量，压根没分配', '两个 int 的对象太小，被编译器直接优化成常量'],
      answer: 2,
      why: '实测 <code>-XX:+DoEscapeAnalysis</code> 下 14 ms、零 GC；加 <code>-XX:-DoEscapeAnalysis</code> 后 79 ms、8 次 <code>Allocation Failure</code>。栈上分配两千万个对象会直接栈溢出，实际是<b>标量替换</b>，new、&lt;init&gt;、putfield 三条指令一起消失。'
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
