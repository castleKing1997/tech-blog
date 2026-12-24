---
layout: default
title: 落桶演算器与自测卡
description: 输入一个 hash 和一个容量，看它扰动前后落在几号桶、扩容后又去哪；下面五张自测卡可以直接对答案。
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
  .cards { margin-top: 2.4rem; }
  .cards details { border: 1px solid #e5e5e5; border-left: 3px solid #d8d5cc; padding: .7rem .9rem; margin: .7rem 0; background: #fff; }
  .cards details[open] { border-left-color: #b3261e; background: #fffdf8; }
  .cards summary { cursor: pointer; font-size: .95rem; }
  .cards summary::marker { color: #b3261e; }
  .cards p { margin: .6rem 0 0; font-size: .9rem; color: #333; }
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
  <p style="font-size:.8rem;color:#666;margin:.8rem 0 0">红色那几位就是 mask 之外、参与不了下标计算的高位——第 2 行的红色部分被扰动搬到了低位，才让它们有用。</p>
</div>

<p>三个先手算再对照的例子：容量 16 时，<code>4097</code> 落在哪？<code>65536</code> 这种「只有高位是 1」的 hash 又会怎样？点上面的按钮就能看。</p>

<div class="cards">

<h2>五张自测卡</h2>

<p style="font-size:.9rem;color:#555">先出声讲一遍，再点开对答案。磕巴就是没通。</p>

<details>
  <summary>1. 默认容量 16，阈值是多少，怎么来的？</summary>
  <p>12，等于 16 × 0.75。第一次 <code>put</code> 时才建表，建完 <code>table.length=16</code>、<code>threshold=12</code>；本仓库 <code>PutWalkthrough</code> 的第一行输出就是这个。</p>
</details>

<details>
  <summary>2. 一个桶里已经有 8 个节点，第 9 个元素进来会树化吗？</summary>
  <p>不会。第 9 个元素把链撑到 9 个、确实触发了 <code>treeifyBin</code>，但它先看表长：16 不够 64，于是只做一次扩容到 32。到第 11 个元素、表长已经是 64，才真的变 <code>TreeNode</code>。见 <code>TreeifyGate</code>。</p>
</details>

<details>
  <summary>3. 扩容之后，同一条链上的顺序会变吗？凭什么？</summary>
  <p>不会变。JDK 8 的 <code>resize</code> 里那条链是尾插（<code>loTail.next = e</code>），只看 <code>e.hash &amp; oldCap</code> 一位决定留在 <code>j</code> 还是去 <code>j + oldCap</code>，源码注释写的就是 <code>// preserve order</code>。倒序是 JDK 7 头插 <code>transfer</code> 的行为。</p>
</details>

<details>
  <summary>4. 容量为什么必须是 2 的幂？</summary>
  <p>三个理由叠在一起：<code>n-1</code> 只有在 2 的幂时二进制才全是低位 1，<code>&amp;</code> 才等价于取模、且每个桶都用得上；mask 低位全 1 也才保证扰动后的值能铺开；扩容后 mask 只多一位，才可能「只看一位」定去向。</p>
</details>

<details>
  <summary>5. 树退回链表的阈值是几，为什么不能也是 8？</summary>
  <p>6。实测：树里剩 6 个节点时还是 <code>TreeNode</code>，再删一个到 5 就退回 <code>Node</code>。和 8 之间留一格，是为了避免卡在第 8 个节点上反复增删导致「树化—退化」来回抖，每次转换都要新建一堆节点，比链表本身还贵。</p>
</details>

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

    var h = Number(raw);                       // 当作 uint32 用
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
})();
</script>

