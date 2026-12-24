---
layout: default
title: 落桶演算器与自测题
description: 输入一个 hash 和一个容量，看它扰动前后落在几号桶、扩容后又去哪；下面五道选择题点一下就能对答案。
---

<p>`HashMap` 取下标只有一行：<code>(n - 1) &amp; hash</code>。把 hash 和容量填进去，三步都能自己算出来，不用背。</p>

<style>
  .lab { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .lab .row { display: flex; gap: 1.2rem; flex-wrap: wrap; align-items: flex-end; margin-bottom: .8rem; }
  .lab label { font-size: .85rem; color: #555; display: block; }
  .lab input, .lab select { font-family: inherit; font-size: .95rem; padding: .35rem .5rem; border: 1px solid #d8d5cc; background: #fff; min-width: 9rem; }
  .lab .presets { display: flex; gap: .4rem; flex-wrap: wrap; }
  .lab button { font: inherit; font-size: .8rem; padding: .22rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; border-radius: 3px; }
  .lab button:hover { border-color: #b3261e; color: #b3261e; }
  .out { width: 100%; border-collapse: collapse; font-size: .88rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .45rem .6rem; text-align: left; vertical-align: middle; }
  .out th { width: 12rem; font-weight: 600; background: #f7f6f2; }
  .out code { background: #fff; border: 1px solid #eee; }
  .bits { font-family: "JetBrains Mono", Consolas, monospace; font-size: .82rem; letter-spacing: .02em; word-break: break-all; }
  .bits .hi { color: #b3261e; }
  .verdict { font-weight: 600; }
  .verdict.stay { color: #1d6f42; }
  .verdict.move { color: #b3261e; }

  .quiz { margin-top: 2.6rem; }
  .quiz .bar { display: flex; align-items: baseline; gap: 1rem; font-size: .85rem; color: #555; margin-bottom: 1rem; }
  .quiz .bar button { font: inherit; font-size: .8rem; padding: .2rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; }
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
    <label>hash（十进制，可填 0x 十六进制）
      <input id="hashInput" value="4097" inputmode="numeric" spellcheck="false">
    </label>
    <label>容量
      <select id="capInput">
        <option>16</option>
        <option>32</option>
        <option>64</option>
      </select>
    </label>
  </div>
  <div class="row">
    <div class="presets">
      <button data-hash="4097">4097</button>
      <button data-hash="1">1</button>
      <button data-hash="65537">65537</button>
      <button data-hash="31">31</button>
      <button data-hash="65536">65536</button>
    </div>
  </div>
  <table class="out">
    <tbody>
      <tr><th>hash 原始值</th><td id="raw"></td></tr>
      <tr><th>原始值的二进制</th><td class="bits" id="rawBits"></td></tr>
      <tr><th>扰动后 hash = h ^ (h &gt;&gt;&gt; 16)</th><td id="spread"></td></tr>
      <tr><th>扰动后的二进制</th><td class="bits" id="spreadBits"></td></tr>
      <tr><th>取下标用的 mask（n - 1）</th><td id="mask"></td></tr>
      <tr><th>落桶（扰动后）</th><td class="verdict" id="bucket"></td></tr>
      <tr><th>落桶（不扰动，做对照）</th><td id="naive"></td></tr>
      <tr><th>扩容到 <span id="nextCapLabel"></span> 之后</th><td id="after"></td></tr>
    </tbody>
  </table>
  <p style="font-size:.8rem;color:#666;margin:.8rem 0 0">红色那几位就是 mask 之外、参与不了下标计算的高位——扰动把其中低半个字的部分搬进了低位，才让它们有用。</p>
</div>

<p>三个先手算再对照的例子：容量 16 时，<code>4097</code> 落在哪？<code>65536</code> 这种「只有高位是 1」的 hash 又会怎样？点上面的按钮就能看。</p>

<div class="quiz">
  <h2 style="border:0;padding-top:0">五道选择题</h2>
  <div class="bar">
    <span id="score">答对 0 / 5</span>
    <button id="resetQuiz" type="button">重做一遍</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var hashInput = document.getElementById('hashInput');
  var capInput = document.getElementById('capInput');
  var presets = document.querySelectorAll('.presets button');
  var el = function (id) { return document.getElementById(id); };

  function parseHash(text) {
    var s = String(text).trim().toLowerCase();
    var neg = s.charAt(0) === '-';
    if (neg) s = s.slice(1);
    var base = s.indexOf('0x') === 0 ? 16 : 10;
    if (base === 16) s = s.slice(2);
    if (s === '' || !/^[0-9a-f]+$/.test(s)) return null;
    var big = BigInt((base === 16 ? '0x' : '') + s);
    if (neg) big = -big;
    return BigInt.asUintN(32, big);
  }

  function bits(value, maskBits) {
    var s = value.toString(2).padStart(32, '0');
    var out = '';
    for (var i = 0; i < 32; i++) {
      if (i > 0 && i % 4 === 0) out += ' ';
      var ch = s.charAt(i);
      out += i < 32 - maskBits ? '<span class="hi">' + ch + '</span>' : ch;
    }
    return out;
  }

  function render() {
    var raw = parseHash(hashInput.value);
    var cap = parseInt(capInput.value, 10);
    if (raw === null) {
      el('raw').textContent = '看不懂这个输入，填十进制或 0x 开头的十六进制';
      ['rawBits', 'spread', 'spreadBits', 'mask', 'bucket', 'naive', 'after'].forEach(function (id) {
        el(id).textContent = '';
      });
      return;
    }

    var h = Number(raw);
    var hSigned = h > 0x7fffffff ? h - 0x100000000 : h;
    var spread = (h ^ (h >>> 16)) >>> 0;
    var mask = cap - 1;
    var maskBits = Math.log2(cap);
    var idx = spread & mask;
    var naiveIdx = h & mask;
    var nextCap = cap * 2;
    var stay = (spread & cap) === 0;
    var afterIdx = spread & (nextCap - 1);

    el('raw').innerHTML = h + '（作为 int 是 ' + hSigned + '）';
    el('rawBits').innerHTML = bits(raw, maskBits);
    el('spread').innerHTML = '<code>' + spread + '</code>';
    el('spreadBits').innerHTML = bits(BigInt(spread), maskBits);
    el('mask').innerHTML = '<code>' + mask + '</code>，二进制 ' +
      '<code>' + mask.toString(2).padStart(maskBits, '0') + '</code>';
    el('bucket').innerHTML = '<span class="stay">' + idx + ' 号桶</span>' +
      '（<code>' + spread + ' &amp; ' + mask + ' = ' + idx + '</code>）';
    el('naive').textContent = naiveIdx + ' 号桶' +
      (naiveIdx === idx ? '（和扰动后一致）' : '（扰动把它挪开了）');
    el('nextCapLabel').textContent = nextCap;
    el('after').innerHTML = stay
      ? '<span class="verdict stay">留在 ' + afterIdx + ' 号桶</span>，因为 <code>hash &amp; ' + cap + ' = 0</code>'
      : '<span class="verdict move">搬到 ' + afterIdx + ' 号桶 = ' + idx + ' + ' + cap + '</span>，因为 <code>hash &amp; ' + cap + ' = ' + cap + '</code>';
  }

  hashInput.addEventListener('input', render);
  capInput.addEventListener('change', render);
  Array.prototype.forEach.call(presets, function (btn) {
    btn.addEventListener('click', function () {
      hashInput.value = btn.getAttribute('data-hash');
      render();
    });
  });
  render();

  var questions = [
    {
      q: '第一次 put 之后，table 的容量和 threshold 各是多少？',
      opts: ['16 / 12', '16 / 16', '12 / 16', '8 / 6'],
      answer: 0,
      why: '默认容量 16、负载因子 0.75，阈值 = 16 × 0.75 = 12。建表是懒加载的，第一次 put 才发生，<b>PutWalkthrough</b> 的第一行读数就是 table=16 thr=12。'
    },
    {
      q: '一个桶里已经有 8 个节点，第 9 个元素 put 进来会怎样？',
      opts: ['立刻转成红黑树', '只把表从 16 扩到 32，桶里还是链表', '抛 IllegalStateException', '先删掉最早插入的那个节点'],
      answer: 1,
      why: '<b>treeifyBin</b> 进门先看 <code>table.length &lt; MIN_TREEIFY_CAPACITY(64)</code>，不够就只 resize()。实测：第 9 个 16→32，第 10 个 32→64，第 11 个才变 TreeNode。'
    },
    {
      q: '扩容到 32 之后，原来 1 号桶里的那条 <code>h1 → h33</code> 会变成什么样？',
      opts: ['h33 → h1，顺序被反转', 'h1 → h33，相对顺序不变', '拆成两条链，每个桶各一个节点', '按 hash 大小重新排序'],
      answer: 1,
      why: '<b>resize</b> 里是尾插，且只看 <code>e.hash &amp; oldCap</code> 一位：1 和 33 这一位都是 0，都留在 1 号桶，相对顺序不变。倒序是 JDK 7 头插 <b>transfer</b> 的行为。'
    },
    {
      q: '扰动函数 <code>h ^ (h >>> 16)</code> 到底在做什么？',
      opts: ['把 hash 搅得更随机，降低碰撞概率', '把被 (n-1) 掩掉的高 16 位补到低位，让高位也参与落桶', '对 hash 做加密，防止哈希攻击', '把 64 位 hash 压成 32 位'],
      answer: 1,
      why: '源码注释原话：incorporate impact of the highest bits that would otherwise never be used in index calculations。容量 16 时只有低 4 位参与下标，剩下 28 位本来白扔。'
    },
    {
      q: '树化的桶里只剩 6 个节点，再 remove 一个，这个桶会变成什么？',
      opts: ['还是红黑树', '退回普通链表，阈值常量是 6', '整桶被清空', '重新树化一次'],
      answer: 1,
      why: '实测：剩 6 个时还是 TreeNode，删到 5 个就退回 Node。与 8 之间留一格，是为了避免卡在第 8 个节点上反复增删导致树化—退化来回抖。'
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
