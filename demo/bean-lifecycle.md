---
layout: default
title: 身份账本：@PostConstruct 里拿到的自己，是不是池里那个
description: 选「注入方式 + 有没有切面 + 有没有环」，看 @PostConstruct 里的 this 是原身还是代理、getBean(自己) 回来的是谁、三级缓存那一刻长什么样；依据全部来自本仓库这一轮 spring-context 5.3.31 的实测，下面六道点一下就对答案。
---

<p>同一个 Bean，内存里可能同时存在两个对象：原身和代理。把「注入方式、有没有切面、有没有环」挑出来，四列结论直接给你。</p>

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
      <label>组合：注入方式 × 有没有切面 × 有没有环</label>
      <select id="comb">
        <option value="plain" selected>属性注入　无切面　无环</option>
        <option value="aop">属性注入　有切面　无环</option>
        <option value="cycle">属性注入　有切面　环（A ↔ B）</option>
        <option value="ctor">构造器注入　有环（A ↔ B）</option>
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
  // 读数全部来自 code/bean-lifecycle：JDK 1.8.0_171 + spring-context 5.3.31
  var S = {
    plain: {
      name: "属性注入 · 无切面 · 无环",
      self: "原身（isAopProxy = false）",
      selfOk: true,
      get: "原身，sameAsThis = true",
      getOk: true,
      cache: "三级有工厂、二级空（13 / 0 / 1）→ 调用后二级有、三级空（13 / 1 / 0）",
      pool: "原身",
      note: "没有切面，工厂吐出来的就是自己；池里那个和 this 是同一个引用"
    },
    aop: {
      name: "属性注入 · 有切面 · 无环",
      self: "原身（isAopProxy = false）",
      selfOk: true,
      get: "CGLIB 代理，sameAsThis = false",
      getOk: false,
      cache: "三级有工厂、二级空（14 / 0 / 1）→ 调用后二级有、三级空（14 / 1 / 0）",
      pool: "代理",
      note: "代理原本该在第 8 步造；因为你在第 5 步就要了，它被提前造出来并进了二级"
    },
    cycle: {
      name: "属性注入 · 有切面 · 环（A ↔ B）",
      self: "原身（isAopProxy = false）",
      selfOk: true,
      get: "CGLIB 代理，!= this",
      getOk: false,
      cache: "@PostConstruct 那一刻二级已经有货（15 / 1 / 0），工厂已删",
      pool: "代理，且 B 里那个就是它（aInB == pooledA → true）",
      note: "B 在填属性时先要走了 A，A 的 @PostConstruct 才执行 —— 所以是 B 先见到代理"
    },
    ctor: {
      name: "构造器注入 · 有环（A ↔ B）",
      self: "起不来，没有 @PostConstruct",
      selfOk: false,
      get: "没有机会调用",
      getOk: false,
      cache: "三级缓存里什么都没有：工厂要等实例化之后才挂",
      pool: "没有对象进池",
      note: "BeanCurrentlyInCreationException: Requested bean is currently in creation"
    }
  };

  function build(key) {
    var s = S[key];
    var good = '#1d6f42', bad = '#b3261e';
    var rows = [];
    rows.push(['@PostConstruct 里的 this', s.self, s.selfOk ? good : bad, 'isAopProxy(this) 的原样读数']);
    rows.push(['getBean(自己) 回来什么', s.get, s.getOk ? good : bad, 'sameAsThis / isProxy 两个字段一起看']);
    rows.push(['那一刻的三级缓存', s.cache, '', '反射读 singletonObjects / earlySingletonObjects / singletonFactories']);
    rows.push(['启动后池里是谁', s.pool, s.pool.indexOf('代理') === 0 ? bad : '', s.note]);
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
    if (key === 'plain') {
      tail = '没有切面，工厂吐的就是原身；<b>三级缓存里那条工厂挂着没执行过，直到你 getBean 才被执行一次</b>。';
    } else if (key === 'aop') {
      tail = '带切面又要自己，<b>你会提前看到一个代理，而 this 还是原身</b> —— 两个对象同时存在。';
    } else if (key === 'cycle') {
      tail = '有环时 B 先要 A，<b>代理在 A 的 @PostConstruct 之前就造好了</b>，所以 B 和池里拿到的是同一个引用。';
    } else {
      tail = '构造器的参数必须在实例化之前齐，<b>而工厂是实例化之后才挂的</b>，所以这条路没有早期引用可用。';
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
      q: '一个 Bean 从实例化到销毁有十二个动作，其中哪几步能把「容器手里的对象」换掉？',
      opts: ['第 1 步实例化和第 2 步属性填充', '第 4 步 BPP 前置和第 8 步 BPP 后置', '第 5 步 @PostConstruct 和第 6 步 afterPropertiesSet', '第 10 步 @PreDestroy 和第 12 步 destroy-method'],
      answer: 1,
      why: '本机日志顺序是 01 实例化 → 02 填充 → 03 Aware → 04 BPP 前置 → 05 @PostConstruct → 06 afterPropertiesSet → 07 init-method → 08 BPP 后置。只有 4、8 两步是把对象交出去再拿回来，其余都是容器叫对象自己的方法。'
    },
    {
      q: '一个 Bean 被切面命中，它在自己的 <code>@PostConstruct</code> 里执行 <code>ctx.getBean(自己的名字)</code>。会怎样？',
      opts: ['抛 BeanCurrentlyInCreationException', '返回 this，因为还在创建中', '返回 CGLIB 代理，<code>sameAsThis = false</code>', '返回 null'],
      answer: 2,
      why: '本机读数：<code>sameAsThis=false isProxy=true class=...$$EnhancerBySpringCGLIB$$50f03f22</code>。摘掉切面再跑，同一行变成 <code>sameAsThis=true isProxy=false</code>。'
    },
    {
      q: '<code>@PostConstruct</code> 那一刻的快照是「三级缓存有 1 条、二级 0 条」，说明什么？',
      opts: ['工厂还没挂上，后面才挂', '工厂已经挂上但一次都没执行，二级要等有人来要才有货', '这个 Bean 是 prototype 作用域', '二级缓存被关掉了'],
      answer: 1,
      why: '同一个 Bean 调一次 <code>getBean(自己)</code> 之后，快照变成二级 1 条、三级 0 条（14 / 1 / 0）。挂上不等于执行，执行只发生在有人来要的那一刻，而且工厂是一次性的。'
    },
    {
      q: 'A ↔ B 互相依赖，属性注入能起来，换成构造器注入就报 <code>Requested bean is currently in creation</code>。根因在哪？',
      opts: ['构造器注入不允许循环依赖，是配置开关的问题', '工厂要等实例化之后才挂，而构造器的参数必须在实例化之前齐', '构造器注入的对象不会被代理', 'B 的构造器比 A 的先执行'],
      answer: 1,
      why: '本机读数：属性注入那版 <code>b.getA() == ctx.getBean(a)</code> 是 true；构造器那版 rootCause 就是 <code>BeanCurrentlyInCreationException</code>，消息里点名 <code>ctorA</code>。差别只在工厂挂上的时机。'
    },
    {
      q: '有环（A ↔ B）且 A 带切面时，<code>B</code> 里注入的 A 和启动后池里的 A 是什么关系？',
      opts: ['B 拿到原身，池里是代理，两个对象', 'B 拿到代理，池里也是代理，是同一个引用', 'B 拿到代理，池里是原身', 'B 拿到 null，等 A 初始化完再补'],
      answer: 1,
      why: '本机读数：<code>B populated with A: isProxy=true</code>；启动后 <code>aInB == pooledA ? true</code>。二级缓存里那个代理，最后被搬进一级，池里放的就是它。'
    },
    {
      q: '三个 Bean 按 first、second、third 的顺序创建，容器 close 时销毁顺序是什么？',
      opts: ['first、second、third', 'third、second、first', '三个同时销毁，顺序不定', '只有配了 @PreDestroy 的才销毁'],
      answer: 1,
      why: '本机读数：created first / second / third，然后 destroyed third / second / first。容器是倒着遍历「登记过销毁方法的 Bean」，所以后建的后死；没配销毁方法的不进这份名单。'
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
