---
layout: default
title: JVM 读牌器与自测题
description: 粘一行 GC 日志或一句 OOM 异常，它告诉你这是哪个收集器、对应哪个内存区域、由哪个参数控制；下面八道选择题点一下就能对答案。
---

<p>线上拿到的证据通常只有两样：<b>一行 GC 日志</b>，或者<b>一句异常信息</b>。把任意一种粘进下面的框，看它对应哪个区域、被哪个参数管着。</p>

<style>
  .board { border: 1px solid #e5e5e5; background: #f8f6f1; padding: 1rem 1.1rem; margin: 1.2rem 0 1.6rem; }
  .board label { font-size: .85rem; color: #555; display: block; margin-bottom: .35rem; }
  .board textarea { width: 100%; min-height: 5.2rem; font-family: "JetBrains Mono", Consolas, monospace; font-size: .82rem; line-height: 1.6; padding: .5rem .6rem; border: 1px solid #d8d5cc; background: #fff; resize: vertical; }
  .board .presets { display: flex; gap: .4rem; flex-wrap: wrap; margin: .6rem 0 .9rem; }
  .board button { font: inherit; font-size: .8rem; padding: .22rem .6rem; border: 1px solid #d8d5cc; background: #fff; cursor: pointer; border-radius: 3px; }
  .board button:hover { border-color: #b3261e; color: #b3261e; }
  .out { width: 100%; border-collapse: collapse; font-size: .88rem; }
  .out th, .out td { border-bottom: 1px solid #e5e5e5; padding: .45rem .6rem; text-align: left; vertical-align: top; }
  .out th { width: 11rem; font-weight: 600; background: #f7f6f2; }
  .out code { background: #fff; border: 1px solid #eee; }
  .tag { display: inline-block; font-size: .78rem; padding: .05rem .45rem; border-radius: 2px; margin-right: .35rem; }
  .tag.heap { background: #fdf3f2; color: #b3261e; }
  .tag.off { background: #eef3fb; color: #1f4f8b; }
  .tag.ok { background: #f2f8f2; color: #1d6f42; }
  .none { color: #888; }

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

<div class="board">
  <label for="src">粘一行 GC 日志，或者一句 OOM 报错</label>
  <textarea id="src" spellcheck="false"></textarea>
  <div class="presets">
    <button data-sample="serial">Serial 日志</button>
    <button data-sample="parallel">Parallel 日志</button>
    <button data-sample="cms">CMS 日志</button>
    <button data-sample="g1">G1 日志</button>
    <button data-sample="ergonomics">Full GC (Ergonomics)</button>
    <button data-sample="oomheap">Java heap space</button>
    <button data-sample="oommeta">Metaspace</button>
    <button data-sample="oomdirect">Direct buffer memory</button>
  </div>
  <table class="out">
    <tbody>
      <tr><th>识别结果</th><td id="kind"></td></tr>
      <tr><th>收集器</th><td id="collector"></td></tr>
      <tr><th>这次回收是什么</th><td id="phase"></td></tr>
      <tr><th>哪块内存</th><td id="region"></td></tr>
      <tr><th>谁管它的上限</th><td id="valve"></td></tr>
      <tr><th>数字怎么读</th><td id="numbers"></td></tr>
      <tr><th>第一句该说</th><td id="advice"></td></tr>
    </tbody>
  </table>
  <p style="font-size:.8rem;color:#666;margin:.8rem 0 0">日志里的 <code>前K-&gt;后K(容量K)</code>：箭头前是回收前占用，箭头后是回收后占用，括号里是这块内存的当前容量。三个数都不是「用了多少百分比」。</p>
</div>

<div class="quiz">
  <h2 style="border:0;padding-top:0">八道选择题</h2>
  <div class="bar">
    <span id="score">答对 0 / 8</span>
    <button id="resetQuiz" type="button">重做一遍</button>
  </div>
  <div id="quizBody"></div>
</div>

<script>
(function () {
  var src = document.getElementById('src');
  var el = function (id) { return document.getElementById(id); };

  var samples = {
    serial: '0.101: [GC (Allocation Failure) 0.102: [DefNew: 19686K->536K(22144K), 0.0012682 secs] 19686K->536K(63104K), 0.0018847 secs]',
    parallel: '0.087: [GC (Allocation Failure) [PSYoungGen: 18377K->872K(21504K)] 18377K->880K(62464K), 0.0010774 secs]',
    cms: '0.086: [GC (Allocation Failure) 0.086: [ParNew: 19686K->643K(22144K), 0.0010163 secs] 19686K->643K(63104K), 0.0012251 secs]',
    g1: '0.096: [GC pause (G1 Evacuation Pause) (young), 0.0014617 secs]',
    ergonomics: '0.165: [Full GC (Ergonomics) [PSYoungGen: 64K->0K(23040K)] [ParOldGen: 37746K->19165K(40960K)] 37810K->19165K(64000K), 0.0048113 secs]',
    oomheap: 'Exception in thread "main" java.lang.OutOfMemoryError: Java heap space',
    oommeta: 'Exception in thread "main" java.lang.OutOfMemoryError: Metaspace',
    oomdirect: 'Exception in thread "main" java.lang.OutOfMemoryError: Direct buffer memory'
  };

  var oomMap = [
    { match: /Java heap space/i, region: '堆', tag: 'heap', valve: '-Xmx',
      advice: '调 -Xmx 有用。先 jmap -histo:live 看头几行是哪个类在涨，确认是漏还是量本来就这么大。' },
    { match: /GC overhead limit exceeded/i, region: '堆（回收太费时间）', tag: 'heap', valve: '-Xmx',
      advice: '98% 的时间在回收，却只收回不到 2% 的空间。跟 Java heap space 同源，先查谁在吃堆，不要先关这个开关。' },
    { match: /Metaspace/i, region: '元空间（方法区在 JDK 8 的实现）', tag: 'off', valve: '-XX:MaxMetaspaceSize',
      advice: '调 -Xmx 一点用没有。先看是不是动态生成类失控（CGLIB、反射、热部署、脚本引擎），或者某个 ClassLoader 泄漏。' },
    { match: /Compressed class space/i, region: '压缩类指针空间（与元空间同一家族）', tag: 'off', valve: '-XX:MaxMetaspaceSize',
      advice: '和 Metaspace 一起算账：jcmd VM.metaspace 能看到 class 与 non-class 各占多少。' },
    { match: /Direct buffer memory/i, region: '直接内存（堆外，堆 dump 里看不到）', tag: 'off', valve: '-XX:MaxDirectMemorySize',
      advice: '堆还很空也会抛这一句。查 NIO / Netty 的 ByteBuf 有没有释放，或者这个参数给得比实际需要小。' },
    { match: /unable to create (new )?native thread/i, region: '线程数 / 本地内存', tag: 'off', valve: '-Xss、系统线程上限',
      advice: '不是堆的问题。先看线程数（jstack | grep 计数）和 ulimit -u，再看每个线程的栈大小 -Xss。' },
    { match: /StackOverflowError/i, region: '虚拟机栈', tag: 'ok', valve: '-Xss',
      advice: '它不是 OutOfMemoryError，是 Error 下面并列的另一个类。撞的是深度上限：先找死递归，再考虑加 -Xss。' },
    { match: /unable to create new native thread|Out of Memory Error/i, region: '其他', tag: 'off', valve: '视情况',
      advice: '这句没指出具体区域，去看完整堆栈的第一行和 jstat 的 O / FGC 两列。' }
  ];

  var collectorMap = [
    { match: /DefNew/, name: 'Serial', note: '日志里年轻代叫 DefNew，单线程' },
    { match: /ParNew/, name: 'ParNew（多配 CMS）', note: '日志里年轻代叫 ParNew，Serial 的多线程版' },
    { match: /PSYoungGen|ParOldGen|PS MarkSweep|PS Scavenge/, name: 'Parallel Scavenge / Parallel Old', note: 'PS 前缀就是 Parallel，JDK 8 的默认组合' },
    { match: /G1 Evacuation Pause|G1 Humongous Allocation|GC pause \(G1/, name: 'G1', note: '日志是 GC pause，分 young / mixed / full 三种' },
    { match: /CMS-initial-mark|CMS-concurrent-mark|concurrent mode failure/, name: 'CMS', note: '日志是分阶段的并发标记行' }
  ];

  function nums(text) {
    var m = text.match(/([\d,]+)K->([\d,]+)K\(([\d,]+)K\)/g);
    if (!m) return [];
    return m.map(function (s) {
      var p = s.match(/([\d,]+)K->([\d,]+)K\(([\d,]+)K\)/);
      return { before: +p[1].replace(/,/g, ''), after: +p[2].replace(/,/g, ''), cap: +p[3].replace(/,/g, '') };
    });
  }

  function render() {
    var text = String(src.value || '').trim();
    var ids = ['kind', 'collector', 'phase', 'region', 'valve', 'numbers', 'advice'];
    if (!text) {
      ids.forEach(function (id) { el(id).innerHTML = '<span class="none">粘点东西进来</span>'; });
      return;
    }

    var isOom = /OutOfMemoryError|StackOverflowError|unable to create/i.test(text);
    if (isOom && !/\[GC|Full GC/.test(text)) {
      var hit = null;
      for (var i = 0; i < oomMap.length; i++) {
        if (oomMap[i].match.test(text)) { hit = oomMap[i]; break; }
      }
      if (!hit) hit = oomMap[oomMap.length - 1];
      el('kind').innerHTML = '<span class="tag ' + hit.tag + '">异常信息</span>这一句是异常，不是 GC 日志';
      el('collector').innerHTML = '<span class="none">—</span>';
      el('phase').innerHTML = '<span class="none">—</span>';
      el('region').innerHTML = '<b>' + hit.region + '</b>';
      el('valve').innerHTML = '<code>' + hit.valve + '</code>';
      el('numbers').innerHTML = '<span class="none">这句异常里没有读数，读数是现场查出来的</span>';
      el('advice').textContent = hit.advice;
      return;
    }

    var isGc = /\[GC|Full GC|GC pause/.test(text);
    if (!isGc) {
      el('kind').innerHTML = '<span class="tag off">看不懂</span>既不是 GC 日志，也不是 OOM 异常';
      el('collector').innerHTML = el('phase').innerHTML = el('region').innerHTML = el('valve').innerHTML = el('numbers').innerHTML = el('advice').innerHTML = '<span class="none">—</span>';
      return;
    }

    var c = null;
    for (var k = 0; k < collectorMap.length; k++) {
      if (collectorMap[k].match.test(text)) { c = collectorMap[k]; break; }
    }
    el('kind').innerHTML = '<span class="tag ok">GC 日志</span>这是一行回收记录';
    el('collector').innerHTML = c ? '<b>' + c.name + '</b>　' + c.note : '<span class="none">没认出收集器，检查是不是贴漏了前半行</span>';

    var isFull = /Full GC/.test(text);
    var reason = text.match(/Full GC \(([^)]+)\)/);
    var yreason = text.match(/\[GC \(([^)]+)\)/);
    if (isFull) {
      el('phase').innerHTML = '整堆回收（Full GC）' + (reason ? '，触发原因 <code>' + reason[1] + '</code>' : '') +
        (reason && reason[1] === 'Ergonomics' ? '　—— 这个词出现说明是收集器自己判断撑不住，不是有人调了 System.gc()' : '') +
        (reason && reason[1] === 'System.gc()' ? '　—— 有人显式调了 System.gc()，或者用了带 live 的 jmap' : '');
    } else {
      el('phase').innerHTML = '新生代回收（Minor / young GC）' +
        (yreason ? '，触发原因 <code>' + yreason[1] + '</code>' : '') +
        (yreason && /Allocation Failure/i.test(yreason[1]) ? '　—— Eden 满了，不是堆满了' : '');
    }

    el('region').innerHTML = isFull ? '<b>堆（整堆）</b>，老年代 + 新生代一起扫' : '<b>堆 · 新生代</b>（Eden + 一块 Survivor）';
    el('valve').innerHTML = isFull ? '<code>-Xmx</code>（老年代放不下、元空间不够、显式 System.gc() 都会走到这里）' : '<code>-Xmn</code> / <code>-XX:SurvivorRatio</code>';

    var arr = nums(text);
    if (!arr.length) {
      el('numbers').innerHTML = '<span class="none">这一行没带内存数字（G1 的摘要行就是这样，明细在后面几行）</span>';
    } else {
      var rows = arr.map(function (n, idx) {
        var label = idx === 0 ? '年轻代' : (idx === arr.length - 1 ? '整堆' : '老年代 / 其他');
        var freed = n.before - n.after;
        var pct = n.cap > 0 ? Math.round(n.before / n.cap * 100) : 0;
        return label + '：回收前 ' + n.before.toLocaleString() + ' KB → 回收后 ' + n.after.toLocaleString() +
          ' KB，容量 ' + n.cap.toLocaleString() + ' KB；回收前占 ' + pct + '%，这次腾出 ' + freed.toLocaleString() + ' KB';
      });
      el('numbers').innerHTML = rows.join('<br>');
    }

    var secs = text.match(/([\d.]+) secs/);
    var advice = [];
    if (secs) advice.push('这次耗时 ' + secs[1] + ' 秒');
    if (isFull) advice.push('整堆回收的耗时通常是新生代的几十倍，出现就要问：是漏了，还是提前晋升把老年代顶满了');
    else advice.push('新生代回收很便宜，频率高不要紧；要紧的是老年代是否在单边上涨');
    el('advice').textContent = advice.join('；') + '。';
  }

  var buttons = document.querySelectorAll('.presets button');
  Array.prototype.forEach.call(buttons, function (btn) {
    btn.addEventListener('click', function () {
      src.value = samples[btn.getAttribute('data-sample')] || '';
      render();
    });
  });
  src.addEventListener('input', render);
  src.value = samples.parallel;
  render();

  var questions = [
    {
      q: '哪一块内存<b>不会</b>抛 OutOfMemoryError？',
      opts: ['程序计数器', '虚拟机栈', '元空间', '直接内存'],
      answer: 0,
      why: '程序计数器每个线程只有一条地址，指当前执行到哪条字节码，没有「装满」这回事。栈撞的是深度，报 StackOverflowError；元空间报 Metaspace；堆外报 Direct buffer memory。'
    },
    {
      q: '堆参数给 <code>-Xmx64m</code>，为什么 Runtime.maxMemory() 报的是 62,464 KB？',
      opts: ['JVM 需要预留一块给元空间', '复制算法要留一块空的 Survivor 当复制目标，不算进可用容量', '64m 换算成 KB 就是 62,464', '因为开了指针压缩'],
      answer: 1,
      why: '实测：18,432（Eden）+ 3,072×2（两块 Survivor）+ 40,960（Old）= 65,536 KB，但 max 报 62,464 KB，正好少一块 Survivor 的 3,072 KB。所以别拿 -Xmx 的数值去对账。'
    },
    {
      q: '线上抛 <code>OutOfMemoryError: Metaspace</code>，第一步做什么？',
      opts: ['把 -Xmx 调大一倍', '先看是不是动态生成类失控或 ClassLoader 泄漏', '立刻重启，别查了', '把 -Xss 调小'],
      answer: 1,
      why: '元空间在本地内存里，-Xmx 管不到它。动态代理、CGLIB、热部署、脚本引擎都会让类数量不受控；每个类只有它自己的 ClassLoader 死了才能被卸载。'
    },
    {
      q: '日志里年轻代写作 <code>DefNew</code>，说明跑的是哪个收集器？',
      opts: ['Parallel Scavenge', 'Serial', 'CMS 的年轻代', 'G1'],
      answer: 1,
      why: '四个名字对应四个收集器：DefNew（Serial）、PSYoungGen（Parallel）、ParNew（CMS 的年轻代）、G1 Evacuation Pause（G1）。看日志认收集器，比翻启动参数快。'
    },
    {
      q: '<code>[GC (Allocation Failure) ...</code> 里的 Allocation Failure 是什么意思？',
      opts: ['堆满了，整堆回收', 'Eden 满了，申请新对象时放不下', '操作系统分配物理内存失败', '元空间申请失败'],
      answer: 1,
      why: '触发的是新生代回收：Eden 装不下新对象了。此时堆可能还很空——实测 Parallel 下这一次回收，老年代只从 8 KB 涨到 24 KB。'
    },
    {
      q: '两个对象互相引用、外部引用已全部置空，会被回收吗？',
      opts: ['不会，引用计数都还是 1', '会，可达性分析从 GC Roots 走不到就判死', '看是否调用了 System.gc()', '看它们是否在 Eden'],
      answer: 1,
      why: '实测：互相引用的两个对象，System.gc() 之后两个弱引用都被清空。这也是为什么用可达性分析而不是引用计数——引用计数解决不了循环引用。'
    },
    {
      q: '<code>-XX:PretenureSizeThreshold=1m</code> 在哪个收集器下有效？',
      opts: ['所有收集器', '只有 Serial 和 ParNew', '只有 G1', '只有 CMS 的老年代'],
      answer: 1,
      why: 'JDK 8 默认的 Parallel 根本不读这个参数，所以「设了 1 MB 阈值，大对象还是先进 Eden」是常见事故。G1 管大对象靠的是 Humongous Region（超过 Region 一半）。'
    },
    {
      q: '日志里出现 <code>[Full GC (Ergonomics) ...</code>，说明什么？',
      opts: ['有人调了 System.gc()', '老年代已经 100% 满了', '收集器自己判断晋升速度撑不住，主动做了一次整堆回收', '元空间触发的'],
      answer: 2,
      why: '实测那一行是 ParOldGen 37746K->19165K(40960K)，上限 40,960 KB 并没满。Parallel 的自适应策略判断按这个晋升速度撑不住，于是主动整堆回收——这类 Full GC 调 -Xmx 基本没用，要从减少晋升下手。'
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
          var all = wrap.querySelectorAll('.opt');
          Array.prototype.forEach.call(all, function (b) { b.disabled = true; });
          if (oi === item.answer) {
            btn.classList.add('ok');
            correct++;
          } else {
            btn.classList.add('bad');
            all[item.answer].classList.add('ok');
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
